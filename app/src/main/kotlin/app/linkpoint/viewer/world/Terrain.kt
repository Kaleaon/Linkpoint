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
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
}

/**
 * Pure-Kotlin 8x8 chunk partitioning and mesh construction for a 256x256 region heightmap.
 * Each chunk covers a 2x2 block of 16x16 simulator patches (at most 33x33 vertices and 2,048
 * triangles, guaranteeing 16-bit USHORT index buffers) and computes central-difference normals
 * across the full 256x256 height array so adjacent chunk seams share identical normals.
 */
internal object TerrainChunkGrid {
    const val CHUNKS_PER_EDGE = 8
    const val CHUNK_COUNT = CHUNKS_PER_EDGE * CHUNKS_PER_EDGE
    const val PATCHES_PER_CHUNK = 2
    const val SAMPLES_PER_CHUNK = 32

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
     * vertices.
     */
    internal fun buildChunkIndices(w: Int, h: Int): IntArray {
        val idx = IntArray((w - 1) * (h - 1) * 6)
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
        return idx
    }

    /**
     * Populate world positions, central-difference normals (sampled from the full 256x256
     * [heights] grid so chunk seams match), and global UVs into caller-supplied scratch arrays
     * at power-of-two sample stride [step] (`1`, `2`, or `4`).
     */
    fun fillChunkVertices(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        pos: FloatArray,
        nrm: FloatArray,
        uv: FloatArray,
        step: Int = TerrainLodPolicy.STEP_FULL,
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
    }

    /**
     * Build one chunk's [MeshFace] with world positions, global UVs matching the 256x256
     * composition texture, and central-difference normals sampled from the full [heights] grid
     * at power-of-two sample stride [step] (`1`, `2`, or `4`).
     */
    fun buildChunkMesh(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        step: Int = TerrainLodPolicy.STEP_FULL,
    ): MeshFace {
        val stride = TerrainLodPolicy.sanitizeStep(step)
        val bounds = chunkBounds(cx, cy)
        val w = (bounds.xEnd - bounds.xStart + stride - 1) / stride + 1
        val h = (bounds.yEnd - bounds.yStart + stride - 1) / stride + 1
        val vertCount = w * h
        val pos = FloatArray(vertCount * 3)
        val nrm = FloatArray(vertCount * 3)
        val uv = FloatArray(vertCount * 2)
        fillChunkVertices(heights, cx, cy, pos, nrm, uv, stride)

        val idx = buildChunkIndices(w, h)
        return MeshFace(0, pos, nrm, uv, idx)
    }
}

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
 * Leases isolated native-order direct [ByteBuffer]s for asynchronous Filament PBR slice uploads
 * and recycles them only after Filament invokes each upload's completion callback.
 */
internal class TerrainSliceUploadBufferPool(
    private val maxPooledBuffers: Int = 4,
) {
    private val lock = Any()
    private val available = ArrayDeque<ByteBuffer>()
    private var generation: Long = 0L

    data class Lease(
        val buffer: ByteBuffer,
        val release: Runnable,
    )

    fun lease(byteCount: Int): Lease {
        val safeBytes = byteCount.coerceAtLeast(1)
        val gen: Long
        val buf: ByteBuffer
        synchronized(lock) {
            gen = generation
            var reused: ByteBuffer? = null
            while (available.isNotEmpty()) {
                val candidate = available.removeLast()
                if (candidate.capacity() >= safeBytes) {
                    reused = candidate
                    break
                }
            }
            buf = reused ?: ByteBuffer.allocateDirect(safeBytes).order(ByteOrder.nativeOrder())
        }
        buf.clear()
        buf.limit(safeBytes)
        val released = AtomicBoolean(false)
        return Lease(
            buffer = buf,
            release = Runnable {
                if (!released.compareAndSet(false, true)) return@Runnable
                synchronized(lock) {
                    if (generation == gen && available.size < maxPooledBuffers) {
                        available.addLast(buf)
                    }
                }
            },
        )
    }

    fun clear() {
        synchronized(lock) {
            generation++
            available.clear()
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
) {
    private val pbrState = TerrainPbrLayerState(arrayOfNulls<Texture>(4))
    private var pbrArrayDimension: Int = resolveTerrainPbrArrayDimension(deviceTier, maxTextureDimension)
    private val sliceCache = TerrainPbrSliceCache(
        dim = pbrArrayDimension,
        maxEntries = resolveTerrainPbrSliceCacheMaxEntries(deviceTier),
    )
    private var lastTextureCapabilityUrl: String? = null
    private val chunkEntities = IntArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkFaces = arrayOfNulls<GpuFace>(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkInScene = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private var composition: Texture? = null
    private var compositionValues: FloatArray? = null
    private var compositionBytes: ByteArray? = null
    private val compositionUploadBuffers = TerrainCompositionUploadBuffers()
    private val defaultNormalArray: Texture
    private val defaultMrArray: Texture
    private var normalArrayTex: Texture? = null
    private var mrArrayTex: Texture? = null
    private val sliceUploadPool = TerrainSliceUploadBufferPool()
    private val chunkUpdateScratch = HashMap<Int, MeshFace>(4)
    private val instance: MaterialInstance = materials.terrain.createInstance()
    private val clampSampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR,
        TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.CLAMP_TO_EDGE,
    )
    private val rebuildThrottle = TerrainRebuildThrottle()
    private var appliedStep = TerrainLodPolicy.STEP_FULL
    private var lastStrideRebuildNanos = 0L
    private var hasBuiltAnyChunk = false
    private var visible = true

    val isVisibleInScene: Boolean get() = chunkInScene.any { it }

    fun setVisible(show: Boolean) {
        visible = show
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            val e = chunkEntities[idx]
            if (e == 0) continue
            if (show && !chunkInScene[idx]) {
                scene.addEntity(e)
                chunkInScene[idx] = true
            } else if (!show && chunkInScene[idx]) {
                scene.remove(e)
                chunkInScene[idx] = false
            }
        }
    }

    init {
        defaultNormalArray = createSolidLayerArrayTexture(128, 128, 255, 255)
        defaultMrArray = createSolidLayerArrayTexture(255, 255, 255, 255)
        instance.setParameter("uComposition", materials.white, clampSampler)
        for (i in 0..3) {
            instance.setParameter("uDetail$i", materials.white, materials.sampler)
            val c = pbrState.appliedFallbacks[i]
            instance.setParameter("uFallback$i", c[0], c[1], c[2])
            instance.setParameter("uBaseColorFactor$i", 1f, 1f, 1f)
            instance.setParameter("uBaseXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uNormalXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uMrXform$i", 1f, 0f, 0f, 1f)
        }
        instance.setParameter("uNormalArray", defaultNormalArray, materials.sampler)
        instance.setParameter("uMrArray", defaultMrArray, materials.sampler)
        instance.setParameter("uDetailUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uNormalUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uMrUse", 0f, 0f, 0f, 0f)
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
        instance.setParameter("uTileScale", 256f / TerrainComposition.DETAIL_TILE_METRES)
        materials.registerTerrainInstance(instance)
    }

    private fun createSolidLayerArrayTexture(r: Int, g: Int, b: Int, a: Int): Texture {
        val tex = Texture.Builder()
            .width(1)
            .height(1)
            .depth(4)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D_ARRAY)
            .format(Texture.InternalFormat.RGBA8)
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

    private fun ensureArrayTexture(
        existing: Texture?,
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        paramName: String,
    ): Texture {
        if (existing != null) return existing
        val dim = pbrArrayDimension
        val levels = (floor(log2(dim.toDouble())).toInt() + 1).coerceAtLeast(1)
        val created = Texture.Builder()
            .width(dim)
            .height(dim)
            .depth(4)
            .levels(levels)
            .sampler(Texture.Sampler.SAMPLER_2D_ARRAY)
            .format(Texture.InternalFormat.RGBA8)
            .build(engine)
        val totalPixels = dim * dim * 4
        val buf = ByteBuffer.allocateDirect(totalPixels * 4).order(ByteOrder.nativeOrder())
        val rb = r.toByte()
        val gb = g.toByte()
        val bb = b.toByte()
        val ab = a.toByte()
        for (p in 0 until totalPixels) {
            buf.put(rb)
            buf.put(gb)
            buf.put(bb)
            buf.put(ab)
        }
        buf.flip()
        created.uploadImage(
            engine,
            0,
            0,
            0,
            0,
            dim,
            dim,
            4,
            buf,
            Texture.Format.RGBA,
            Texture.Type.UBYTE,
        )
        instance.setParameter(paramName, created, materials.sampler)
        return created
    }

    private fun uploadArraySlice(tex: Texture, slot: Int, rgba: ByteArray) {
        val dim = pbrArrayDimension
        val lease = sliceUploadPool.lease(rgba.size)
        lease.buffer.put(rgba)
        lease.buffer.flip()
        try {
            tex.uploadImage(
                engine,
                0,
                0,
                0,
                slot,
                dim,
                dim,
                1,
                lease.buffer,
                Texture.Format.RGBA,
                Texture.Type.UBYTE,
                callbackExecutor = DIRECT_EXECUTOR,
                callback = lease.release,
            )
        } catch (t: Throwable) {
            lease.release.run()
            throw t
        }
    }

    private fun uploadNormalArraySlice(slot: Int, rgba: ByteArray) {
        val tex = ensureArrayTexture(normalArrayTex, 128, 128, 255, 255, "uNormalArray")
        normalArrayTex = tex
        uploadArraySlice(tex, slot, rgba)
    }

    private fun uploadMrArraySlice(slot: Int, rgba: ByteArray) {
        val tex = ensureArrayTexture(mrArrayTex, 255, 255, 255, 255, "uMrArray")
        mrArrayTex = tex
        uploadArraySlice(tex, slot, rgba)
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
        val oldNormal = normalArrayTex
        val oldMr = mrArrayTex
        normalArrayTex = null
        mrArrayTex = null
        releaseTerrainPbrArrays(
            state = pbrState,
            normalArray = oldNormal,
            mrArray = oldMr,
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
            retireTexture = ::retireTexture,
        )
    }

    /**
     * Trim terrain PBR staging caches and, under [MemoryTrimTier.AGGRESSIVE], release the PBR
     * normal and metallic-roughness array textures after safely rebinding defaults.
     */
    fun trimMemory(tier: MemoryTrimTier) {
        sliceCache.trim()
        sliceUploadPool.clear()
        if (tier.isAggressive) {
            releasePbrArrayTextures()
        }
    }

    /**
     * Update terrain PBR array resolution and slice cache capacity for a runtime [DeviceTier] or
     * [maxTextureDimension] change. Retires oversized/mismatched array textures cleanly so active
     * layers re-upload at the target resolution on subsequent [updateDetail] calls.
     */
    fun updateDeviceTier(tier: DeviceTier, maxTextureDimension: Int) {
        val nextDim = resolveTerrainPbrArrayDimension(tier, maxTextureDimension)
        val nextCacheEntries = resolveTerrainPbrSliceCacheMaxEntries(tier)
        val dimChanged = sliceCache.updateConfig(nextDim, nextCacheEntries)
        pbrArrayDimension = nextDim
        if (dimChanged) {
            sliceUploadPool.clear()
            releasePbrArrayTextures()
        }
    }

    /** Record all texture UUIDs currently bound to terrain detail and PBR material channels. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        pbrState.collectActiveTextures(out)
    }

    /** Bind legacy diffuse or glTF 2.0 PBR terrain channels as they finish downloading. */
    fun updateDetail(info: TerrainInfo?, textureCapabilityUrl: String? = null) {
        if (textureCapabilityUrl != lastTextureCapabilityUrl) {
            lastTextureCapabilityUrl = textureCapabilityUrl
            sliceCache.clearRetryBackoffs()
        }
        if (info == null) return
        val expectedSliceBytes = pbrArrayDimension * pbrArrayDimension * 4
        var normalArrayDirty = false
        var mrArrayDirty = false
        reconcileTerrainPbrLayers(
            info = info,
            state = pbrState,
            fallbackTexture = materials.white,
            requestMaterial = { id -> val _ = materialFetcher?.request(id) },
            peekMaterial = { id -> materialFetcher?.peek(id) },
            resolveBaseColorTexture = { id ->
                textures.get(id, colorSpace = TERRAIN_DETAIL_COLOR_SPACE, allowCompactRgb565 = false)?.let { it.texture to it.isPreviewMip }
            },
            resolveNormalSlice = { id ->
                sliceCache.requestOrGet(id, textureFetcher)?.takeIf { it.size == expectedSliceBytes }
            },
            resolveMrSlice = { id ->
                sliceCache.requestOrGet(id, textureFetcher)?.takeIf { it.size == expectedSliceBytes }
            },
            bindDetailSlot = { slot, texture -> instance.setParameter("uDetail$slot", texture, materials.sampler) },
            uploadNormalSlice = { slot, rgba ->
                uploadNormalArraySlice(slot, rgba)
                normalArrayDirty = true
            },
            uploadMrSlice = { slot, rgba ->
                uploadMrArraySlice(slot, rgba)
                mrArrayDirty = true
            },
            updateDetailUse = { applied ->
                instance.setParameter(
                    "uDetailUse",
                    if (applied[0]) 1f else 0f,
                    if (applied[1]) 1f else 0f,
                    if (applied[2]) 1f else 0f,
                    if (applied[3]) 1f else 0f,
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
            updateFallbackColor = { slot, r, g, b -> instance.setParameter("uFallback$slot", r, g, b) },
            updateBaseColorFactor = { slot, r, g, b -> instance.setParameter("uBaseColorFactor$slot", r, g, b) },
            updateRoughnessFactors = { f -> instance.setParameter("uRoughnessFactors", f[0], f[1], f[2], f[3]) },
            updateMetallicFactors = { f -> instance.setParameter("uMetallicFactors", f[0], f[1], f[2], f[3]) },
            updateNormalScales = { f -> instance.setParameter("uNormalScales", f[0], f[1], f[2], f[3]) },
            updateOcclusionStrengths = { f -> instance.setParameter("uOcclusionStrengths", f[0], f[1], f[2], f[3]) },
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
            onUnbindTexture = { textures.touch(it) },
        )
        if (normalArrayDirty) {
            normalArrayTex?.generateMipmaps(engine)
        }
        if (mrArrayDirty) {
            mrArrayTex?.generateMipmaps(engine)
        }
    }

    /** Rebind all terrain detail and PBR array samplers with the updated [Materials.sampler]. */
    fun rebindDetailSamplers() {
        if (safeMaterialNativeObject(instance) == 0L) return
        rebindTerrainDetailSlots(
            detailTex = pbrState.detailTex,
            fallbackTexture = materials.white,
            isTextureAlive = { safeTextureNativeObject(it) != 0L },
            bindSlot = { slot, texture -> instance.setParameter("uDetail$slot", texture, materials.sampler) },
        )
        val activeNormal = normalArrayTex?.takeIf { safeTextureNativeObject(it) != 0L } ?: defaultNormalArray
        if (safeTextureNativeObject(activeNormal) != 0L) {
            instance.setParameter("uNormalArray", activeNormal, materials.sampler)
        }
        val activeMr = mrArrayTex?.takeIf { safeTextureNativeObject(it) != 0L } ?: defaultMrArray
        if (safeTextureNativeObject(activeMr) != 0L) {
            instance.setParameter("uMrArray", activeMr, materials.sampler)
        }
    }

    /** Rebind or unbind any terrain detail sampler referencing [oldTexture] before Filament destroys it. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        handleTerrainDetailTextureDestroy(
            oldTexture = oldTexture,
            replacement = replacement,
            detailApplied = pbrState.detailApplied,
            detailTex = pbrState.detailTex,
            detailIds = pbrState.detailIds,
            detailIsPreview = pbrState.detailIsPreview,
            fallbackTexture = materials.white,
            bindSlot = { slot, texture -> instance.setParameter("uDetail$slot", texture, materials.sampler) },
            updateDetailUse = { applied ->
                instance.setParameter(
                    "uDetailUse",
                    if (applied[0]) 1f else 0f,
                    if (applied[1]) 1f else 0f,
                    if (applied[2]) 1f else 0f,
                    if (applied[3]) 1f else 0f,
                )
            },
        )
    }

    /** Rebuild dirty terrain chunks and composition texture when new patches have arrived or stride changed. */
    fun update(
        h: Heightmap,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        nowNanos: Long,
        step: Int = TerrainLodPolicy.STEP_FULL,
    ): Boolean {
        if (h.patchCount == 0) return false
        val sanitizedStep = TerrainLodPolicy.sanitizeStep(step)
        val strideChanged = hasBuiltAnyChunk && sanitizedStep != appliedStep
        val versionRebuild = rebuildThrottle.shouldRebuild(h, nowNanos)
        if (!versionRebuild && !strideChanged) return false
        if (!versionRebuild && strideChanged &&
            nowNanos - lastStrideRebuildNanos < TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS
        ) {
            return false
        }

        val n = Heightmap.SIZE
        val sampleCount = n * n
        val heights: FloatArray
        val dirtyChunks: BooleanArray
        if (versionRebuild) {
            val (snapHeights, dirtyPatches) = h.snapshotHeightsAndConsumeDirty()
            heights = snapHeights
            if (!hasBuiltAnyChunk && dirtyPatches.none { it }) {
                // Renderer attached to a Heightmap whose patches were already consumed earlier.
                val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
                for (py in 0 until patchesPerEdge) {
                    for (px in 0 until patchesPerEdge) {
                        if (h.has(px, py)) dirtyPatches[py * patchesPerEdge + px] = true
                    }
                }
            }

            // Composition colours into reusable scratch arrays and persistent R8 texture.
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

            dirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)
            if (strideChanged) {
                for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                    if (chunkEntities[idx] != 0) dirtyChunks[idx] = true
                }
            }
        } else {
            heights = h.heights.copyOf()
            dirtyChunks = BooleanArray(TerrainChunkGrid.CHUNK_COUNT) { idx -> chunkEntities[idx] != 0 }
        }
        if (!hasBuiltAnyChunk || strideChanged) {
            lastStrideRebuildNanos = nowNanos
        }
        appliedStep = sanitizedStep

        val rm = engine.renderableManager
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val idx = TerrainChunkGrid.chunkIndex(cx, cy)
                if (!dirtyChunks[idx]) continue
                val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
                val w = (bounds.xEnd - bounds.xStart + sanitizedStep - 1) / sanitizedStep + 1
                val hSamples = (bounds.yEnd - bounds.yStart + sanitizedStep - 1) / sanitizedStep + 1
                val vertCount = w * hSamples
                val indexCount = (w - 1) * (hSamples - 1) * 6
                val existingFace = chunkFaces[idx]
                val existingEntity = chunkEntities[idx]
                if (existingFace != null && existingEntity != 0 &&
                    existingFace.vertexCount == vertCount &&
                    existingFace.indexCount == indexCount
                ) {
                    val shapeKey = (w shl 16) or hSamples
                    val scratch = chunkUpdateScratch.getOrPut(shapeKey) {
                        MeshFace(
                            0,
                            FloatArray(vertCount * 3),
                            FloatArray(vertCount * 3),
                            FloatArray(vertCount * 2),
                            TerrainChunkGrid.buildChunkIndices(w, hSamples),
                        )
                    }
                    TerrainChunkGrid.fillChunkVertices(
                        heights,
                        cx,
                        cy,
                        scratch.positions,
                        scratch.normals,
                        scratch.uvs,
                        sanitizedStep,
                    )
                    val updatedBounds = Geometry.updateVertices(engine, existingFace, scratch)
                    if (updatedBounds != null) {
                        val ri = rm.getInstance(existingEntity)
                        if (ri != 0) {
                            rm.setAxisAlignedBoundingBox(ri, updatedBounds)
                        }
                    }
                } else {
                    if (existingEntity != 0) {
                        if (chunkInScene[idx]) {
                            scene.remove(existingEntity)
                            chunkInScene[idx] = false
                        }
                        engine.destroyEntity(existingEntity)
                        EntityManager.get().destroy(existingEntity)
                        chunkEntities[idx] = 0
                    }
                    existingFace?.destroy(engine)
                    chunkFaces[idx] = null
                    val meshFace = TerrainChunkGrid.buildChunkMesh(heights, cx, cy, step = sanitizedStep)
                    val newFace = Geometry.upload(engine, meshFace)
                    val e = EntityManager.get().create()
                    RenderableManager.Builder(1)
                        .boundingBox(newFace.bounds)
                        .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, newFace.vb, newFace.ib, 0, newFace.indexCount)
                        .material(0, instance)
                        .culling(true)
                        // Spot shadows (design §6, E-3): terrain casts into the spot
                        // shadow maps, like the viewer terrain pool's renderShadow.
                        // receiveShadows stays the Filament default (true).
                        .castShadows(true)
                        .build(engine, e)
                    chunkEntities[idx] = e
                    chunkFaces[idx] = newFace
                    if (visible) {
                        scene.addEntity(e)
                        chunkInScene[idx] = true
                    }
                }
                hasBuiltAnyChunk = true
            }
        }
        return true
    }

    fun destroy() {
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            val e = chunkEntities[idx]
            if (e != 0) {
                if (chunkInScene[idx]) scene.remove(e)
                chunkInScene[idx] = false
                engine.destroyEntity(e)
                EntityManager.get().destroy(e)
                chunkEntities[idx] = 0
            }
            chunkFaces[idx]?.destroy(engine)
            chunkFaces[idx] = null
        }
        chunkUpdateScratch.clear()
        compositionValues = null
        compositionBytes = null
        compositionUploadBuffers.clear()
        rebuildThrottle.reset()
        hasBuiltAnyChunk = false
        materials.unregisterTerrainInstance(instance)
        engine.destroyMaterialInstance(instance)
        composition?.let { engine.destroyTexture(it) }
        composition = null
        normalArrayTex?.let { engine.destroyTexture(it) }
        normalArrayTex = null
        mrArrayTex?.let { engine.destroyTexture(it) }
        mrArrayTex = null
        engine.destroyTexture(defaultNormalArray)
        engine.destroyTexture(defaultMrArray)
        sliceUploadPool.clear()
        sliceCache.clear()
        lastTextureCapabilityUrl = null
        pbrState.clearAll { textures.touch(it) }
        appliedStep = TerrainLodPolicy.STEP_FULL
        lastStrideRebuildNanos = 0L
    }

    private companion object {
        val DIRECT_EXECUTOR = Executor { command -> command.run() }
    }
}

internal val TERRAIN_DETAIL_COLOR_SPACE: TextureColorSpace = TextureColorSpace.SRGB
internal val TERRAIN_PBR_DATA_COLOR_SPACE: TextureColorSpace = TextureColorSpace.LINEAR
internal const val TERRAIN_LEGACY_ROUGHNESS: Float = 0.9f
internal const val TERRAIN_LEGACY_METALLIC: Float = 0.0f
internal const val TERRAIN_PBR_ARRAY_DIMENSION: Int = 512
internal const val TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED: Int = 256
internal const val TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES: Int = 8
internal const val TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES_CONSTRAINED: Int = 4

internal fun resolveTerrainPbrArrayDimension(
    deviceTier: DeviceTier,
    maxTextureDimension: Int,
): Int = if (deviceTier == DeviceTier.CONSTRAINED || maxTextureDimension <= TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED) {
    TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED
} else {
    TERRAIN_PBR_ARRAY_DIMENSION
}

internal fun resolveTerrainPbrSliceCacheMaxEntries(
    deviceTier: DeviceTier,
): Int = if (deviceTier == DeviceTier.CONSTRAINED) {
    TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES_CONSTRAINED
} else {
    TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES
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
): ByteArray {
    val dstBytes = dstDim * dstDim * 4
    if (srcWidth == dstDim && srcHeight == dstDim && srcRgba.size >= dstBytes) {
        return if (srcRgba.size == dstBytes) srcRgba else srcRgba.copyOf(dstBytes)
    }
    val out = ByteArray(dstBytes)
    if (srcWidth <= 0 || srcHeight <= 0 || srcRgba.size < srcWidth * srcHeight * 4) return out
    val scaleX = srcWidth.toFloat() / dstDim.toFloat()
    val scaleY = srcHeight.toFloat() / dstDim.toFloat()
    for (dy in 0 until dstDim) {
        val sy = (dy * scaleY).toInt().coerceIn(0, srcHeight - 1)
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
    private val fetchTexture: suspend (TextureFetcher, UUID) -> TextureData? = { fetcher, id ->
        fetcher.awaitTexture(id)
    },
    private val onJobSettled: (UUID) -> Unit = {},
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
    private val ready = ConcurrentHashMap<UUID, ByteArray>()
    private val inFlight = ConcurrentHashMap<UUID, Int>()
    private val retryAfter = ConcurrentHashMap<UUID, FailureBackoff>()
    private val generation = AtomicInteger(0)

    val currentDim: Int get() = dim
    val currentMaxEntries: Int get() = maxEntries
    val readyCount: Int get() = ready.size
    val failedCount: Int get() = retryAfter.size
    val inFlightCount: Int get() = inFlight.size

    fun requestOrGet(id: UUID, fetcher: TextureFetcher?): ByteArray? {
        if (fetcher == null) return ready[id]
        return requestOrGet(id) { fetchTexture(fetcher, it) }
    }

    fun requestOrGet(id: UUID, fetch: suspend (UUID) -> TextureData?): ByteArray? {
        ready[id]?.let { return it }
        val backoff = retryAfter[id]
        if (backoff != null && (clockNanos() - backoff.retryAtNanos) < 0L) return null
        val startGen = generation.get()
        val targetDim = dim
        if (inFlight.putIfAbsent(id, startGen) != null) return null
        val _ = scope.launch {
            try {
                val data = fetch(id)
                if (generation.get() != startGen) return@launch
                val level0 = data?.levels?.firstOrNull()
                if (data != null && level0 != null && !data.pixelFormat.isCompressed) {
                    val resampled = resampleRgba8Slice(level0, data.width, data.height, targetDim)
                    if (generation.get() != startGen) return@launch
                    val cap = maxEntries.coerceAtLeast(1)
                    while (ready.size >= cap) {
                        val oldest = ready.keys.firstOrNull() ?: break
                        val _ = ready.remove(oldest)
                    }
                    ready[id] = resampled
                    val _ = retryAfter.remove(id)
                } else {
                    if (generation.get() == startGen) {
                        recordFailure(id)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (generation.get() == startGen) {
                    recordFailure(id)
                }
            } finally {
                val _ = inFlight.remove(id, startGen)
                onJobSettled(id)
            }
        }
        return null
    }

    /**
     * Non-destructive runtime trim: clears cached slices and retry backoff markers and cancels
     * in-flight child downloads while keeping the parent [CoroutineScope] active for future requests.
     */
    fun trim() {
        val _ = generation.incrementAndGet()
        scope.coroutineContext.cancelChildren()
        ready.clear()
        inFlight.clear()
        retryAfter.clear()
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
            while (ready.size > cap) {
                val oldest = ready.keys.firstOrNull() ?: break
                val _ = ready.remove(oldest)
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

    fun clear() {
        val _ = generation.incrementAndGet()
        scope.cancel()
        ready.clear()
        inFlight.clear()
        retryAfter.clear()
    }

    companion object {
        const val INITIAL_RETRY_BACKOFF_NANOS: Long = 1_000_000_000L
        const val MAX_RETRY_BACKOFF_NANOS: Long = 60_000_000_000L
    }
}

/**
 * Unbind terrain PBR normal and metallic-roughness array samplers to default textures, reset
 * applied flags and shader use uniforms, and retire the old array textures in strict
 * unbind-before-retire order.
 */
internal inline fun <T : Any> releaseTerrainPbrArrays(
    state: TerrainPbrLayerState<T>,
    normalArray: T?,
    mrArray: T?,
    rebindNormalDefault: () -> Unit,
    rebindMrDefault: () -> Unit,
    resetNormalUse: () -> Unit,
    resetMrUse: () -> Unit,
    retireTexture: (T) -> Unit,
) {
    var normalChanged = false
    var mrChanged = false
    for (i in 0..3) {
        if (state.normalApplied[i]) {
            state.normalApplied[i] = false
            normalChanged = true
        }
        if (state.mrApplied[i]) {
            state.mrApplied[i] = false
            mrChanged = true
        }
    }
    if (normalArray != null) {
        rebindNormalDefault()
    }
    if (mrArray != null) {
        rebindMrDefault()
    }
    if (normalChanged || normalArray != null) {
        resetNormalUse()
    }
    if (mrChanged || mrArray != null) {
        resetMrUse()
    }
    if (normalArray != null) {
        retireTexture(normalArray)
    }
    if (mrArray != null) {
        retireTexture(mrArray)
    }
}

internal class TerrainPbrLayerState<T : Any>(
    val detailTex: Array<T?>,
) {
    val detailApplied = BooleanArray(4)
    val detailIds = arrayOfNulls<UUID>(4)
    val detailIsPreview = BooleanArray(4)

    val normalApplied = BooleanArray(4)
    val normalIds = arrayOfNulls<UUID>(4)

    val mrApplied = BooleanArray(4)
    val mrIds = arrayOfNulls<UUID>(4)

    val activeMaterialIds = arrayOfNulls<UUID>(4)
    val resolvedMaterials = arrayOfNulls<GltfMaterial>(4)

    val appliedFallbacks = Array(4) { TERRAIN_LINEAR_FALLBACK_COLORS[it].copyOf() }
    val appliedBaseColorFactors = Array(4) { floatArrayOf(1f, 1f, 1f) }
    val appliedRoughness = FloatArray(4) { TERRAIN_LEGACY_ROUGHNESS }
    val appliedMetallic = FloatArray(4) { TERRAIN_LEGACY_METALLIC }
    val appliedNormalScale = FloatArray(4) { 1f }
    val appliedOcclusionStrength = FloatArray(4) { 0f }
    val appliedBaseTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedNormalTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedMrTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedRegionTransforms = Array(4) { TERRAIN_IDENTITY_TRANSFORM }
    val appliedTransformMaterials = arrayOfNulls<GltfMaterial>(4)

    val resolvedBaseColorIds = MutableList(4) { FaceAppearance.NULL_ID }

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
        }
    }

    fun clearAll(onUnbindTexture: (UUID) -> Unit = {}) {
        for (i in 0..3) {
            if (detailApplied[i]) detailIds[i]?.let(onUnbindTexture)
            if (normalApplied[i]) normalIds[i]?.let(onUnbindTexture)
            if (mrApplied[i]) mrIds[i]?.let(onUnbindTexture)
            detailTex[i] = null
            detailApplied[i] = false
            detailIds[i] = null
            detailIsPreview[i] = false
            normalApplied[i] = false
            normalIds[i] = null
            mrApplied[i] = false
            mrIds[i] = null
            activeMaterialIds[i] = null
            resolvedMaterials[i] = null
            appliedRegionTransforms[i] = TERRAIN_IDENTITY_TRANSFORM
            appliedTransformMaterials[i] = null
            resolvedBaseColorIds[i] = FaceAppearance.NULL_ID
        }
    }
}

internal inline fun <T : Any> reconcileTerrainPbrLayers(
    info: TerrainInfo,
    state: TerrainPbrLayerState<T>,
    fallbackTexture: T,
    requestMaterial: (UUID) -> Unit,
    peekMaterial: (UUID) -> GltfMaterial?,
    resolveBaseColorTexture: (UUID) -> Pair<T, Boolean>?,
    resolveNormalSlice: (UUID) -> ByteArray?,
    resolveMrSlice: (UUID) -> ByteArray?,
    bindDetailSlot: (slot: Int, texture: T) -> Unit,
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
) {
    var normalUseChanged = false
    var mrUseChanged = false
    var roughnessChanged = false
    var metallicChanged = false
    var normalScaleChanged = false
    var occlusionChanged = false
    var baseOffsetsChanged = false
    var normalOffsetsChanged = false
    var mrOffsetsChanged = false

    for (i in 0..3) {
        val rawMatId = info.materialIds.getOrNull(i)?.takeIf { it != FaceAppearance.NULL_ID }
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

        val desiredBaseColorId: UUID
        val desiredFallbackR: Float
        val desiredFallbackG: Float
        val desiredFallbackB: Float
        val desiredFactorR: Float
        val desiredFactorG: Float
        val desiredFactorB: Float
        val desiredRoughness: Float
        val desiredMetallic: Float
        val desiredNormalScale: Float
        val desiredOcclusion: Float
        val desiredNormalId: UUID?
        val desiredMrId: UUID?
        val desiredBaseXform: TerrainAffineTransform
        val desiredNormalXform: TerrainAffineTransform
        val desiredMrXform: TerrainAffineTransform

        if (mat != null) {
            val matBaseTex = mat.textures[TextureSlot.BASE_COLOR]?.takeIf { it != FaceAppearance.NULL_ID }
            if (matBaseTex != null) {
                desiredBaseColorId = matBaseTex
                val defFb = TERRAIN_LINEAR_FALLBACK_COLORS[i]
                desiredFallbackR = defFb[0]
                desiredFallbackG = defFb[1]
                desiredFallbackB = defFb[2]
                desiredFactorR = mat.baseColor.getOrElse(0) { 1f }
                desiredFactorG = mat.baseColor.getOrElse(1) { 1f }
                desiredFactorB = mat.baseColor.getOrElse(2) { 1f }
            } else {
                desiredBaseColorId = FaceAppearance.NULL_ID
                desiredFallbackR = mat.baseColor.getOrElse(0) { 1f }
                desiredFallbackG = mat.baseColor.getOrElse(1) { 1f }
                desiredFallbackB = mat.baseColor.getOrElse(2) { 1f }
                desiredFactorR = 1f
                desiredFactorG = 1f
                desiredFactorB = 1f
            }
            desiredRoughness = mat.roughnessFactor
            desiredMetallic = mat.metallicFactor
            desiredNormalScale = mat.normalScale
            desiredOcclusion = mat.occlusionStrength
            desiredNormalId = mat.textures[TextureSlot.NORMAL]?.takeIf { it != FaceAppearance.NULL_ID }
            desiredMrId = mat.textures[TextureSlot.METALLIC_ROUGHNESS]?.takeIf { it != FaceAppearance.NULL_ID }
            if (state.appliedTransformMaterials[i] !== mat || state.appliedRegionTransforms[i] != regionXform) {
                desiredBaseXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.BASE_COLOR] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredNormalXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.NORMAL] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredMrXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.METALLIC_ROUGHNESS] ?: TERRAIN_IDENTITY_TRANSFORM)
                state.appliedTransformMaterials[i] = mat
                state.appliedRegionTransforms[i] = regionXform
            } else {
                desiredBaseXform = state.appliedBaseTransforms[i]
                desiredNormalXform = state.appliedNormalTransforms[i]
                desiredMrXform = state.appliedMrTransforms[i]
            }
        } else {
            desiredBaseColorId = info.detailTextureIds.getOrNull(i) ?: FaceAppearance.NULL_ID
            val defFb = TERRAIN_LINEAR_FALLBACK_COLORS[i]
            desiredFallbackR = defFb[0]
            desiredFallbackG = defFb[1]
            desiredFallbackB = defFb[2]
            desiredFactorR = 1f
            desiredFactorG = 1f
            desiredFactorB = 1f
            desiredRoughness = TERRAIN_LEGACY_ROUGHNESS
            desiredMetallic = TERRAIN_LEGACY_METALLIC
            desiredNormalScale = 1f
            desiredOcclusion = 0f
            desiredNormalId = null
            desiredMrId = null
            desiredBaseXform = TerrainAffineTransform.IDENTITY
            desiredNormalXform = TerrainAffineTransform.IDENTITY
            desiredMrXform = TerrainAffineTransform.IDENTITY
            state.appliedTransformMaterials[i] = null
            state.appliedRegionTransforms[i] = TERRAIN_IDENTITY_TRANSFORM
        }

        state.resolvedBaseColorIds[i] = desiredBaseColorId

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
        if (state.appliedBaseTransforms[i] != desiredBaseXform) {
            val prev = state.appliedBaseTransforms[i]
            if (prev.offsetU != desiredBaseXform.offsetU || prev.offsetV != desiredBaseXform.offsetV) {
                baseOffsetsChanged = true
            }
            state.appliedBaseTransforms[i] = desiredBaseXform
            updateBaseTransform(i, desiredBaseXform)
        }
        if (state.appliedNormalTransforms[i] != desiredNormalXform) {
            val prev = state.appliedNormalTransforms[i]
            if (prev.offsetU != desiredNormalXform.offsetU || prev.offsetV != desiredNormalXform.offsetV) {
                normalOffsetsChanged = true
            }
            state.appliedNormalTransforms[i] = desiredNormalXform
            updateNormalTransform(i, desiredNormalXform)
        }
        if (state.appliedMrTransforms[i] != desiredMrXform) {
            val prev = state.appliedMrTransforms[i]
            if (prev.offsetU != desiredMrXform.offsetU || prev.offsetV != desiredMrXform.offsetV) {
                mrOffsetsChanged = true
            }
            state.appliedMrTransforms[i] = desiredMrXform
            updateMrTransform(i, desiredMrXform)
        }

        // Reconcile linear normal map slice for layer i.
        if (desiredNormalId == null) {
            if (state.normalApplied[i]) {
                state.normalIds[i]?.let(onUnbindTexture)
                state.normalApplied[i] = false
                normalUseChanged = true
            }
            state.normalIds[i] = null
        } else {
            if (state.normalIds[i] != desiredNormalId) {
                if (state.normalApplied[i]) {
                    state.normalIds[i]?.let(onUnbindTexture)
                    state.normalApplied[i] = false
                    normalUseChanged = true
                }
                state.normalIds[i] = desiredNormalId
            }
            if (!state.normalApplied[i]) {
                val slice = resolveNormalSlice(desiredNormalId)
                if (slice != null) {
                    uploadNormalSlice(i, slice)
                    state.normalApplied[i] = true
                    normalUseChanged = true
                }
            }
        }

        // Reconcile linear metallic-roughness-AO map slice for layer i.
        if (desiredMrId == null) {
            if (state.mrApplied[i]) {
                state.mrIds[i]?.let(onUnbindTexture)
                state.mrApplied[i] = false
                mrUseChanged = true
            }
            state.mrIds[i] = null
        } else {
            if (state.mrIds[i] != desiredMrId) {
                if (state.mrApplied[i]) {
                    state.mrIds[i]?.let(onUnbindTexture)
                    state.mrApplied[i] = false
                    mrUseChanged = true
                }
                state.mrIds[i] = desiredMrId
            }
            if (!state.mrApplied[i]) {
                val slice = resolveMrSlice(desiredMrId)
                if (slice != null) {
                    uploadMrSlice(i, slice)
                    state.mrApplied[i] = true
                    mrUseChanged = true
                }
            }
        }
    }

    reconcileTerrainDetailSlots(
        detailTextureIds = state.resolvedBaseColorIds,
        detailApplied = state.detailApplied,
        detailTex = state.detailTex,
        detailIds = state.detailIds,
        detailIsPreview = state.detailIsPreview,
        fallbackTexture = fallbackTexture,
        resolveTexture = resolveBaseColorTexture,
        bindSlot = bindDetailSlot,
        updateDetailUse = updateDetailUse,
        onUnbindTexture = onUnbindTexture,
    )

    if (normalUseChanged) updateNormalUse(state.normalApplied)
    if (mrUseChanged) updateMrUse(state.mrApplied)
    if (roughnessChanged) updateRoughnessFactors(state.appliedRoughness)
    if (metallicChanged) updateMetallicFactors(state.appliedMetallic)
    if (normalScaleChanged) updateNormalScales(state.appliedNormalScale)
    if (occlusionChanged) updateOcclusionStrengths(state.appliedOcclusionStrength)
    if (baseOffsetsChanged) updateBaseOffsets(state.appliedBaseTransforms)
    if (normalOffsetsChanged) updateNormalOffsets(state.appliedNormalTransforms)
    if (mrOffsetsChanged) updateMrOffsets(state.appliedMrTransforms)
}

internal fun linearizeTerrainFallbackColor(srgb: FloatArray): FloatArray = floatArrayOf(
    DynamicSH.srgbToLinear(srgb[0].toDouble()).toFloat(),
    DynamicSH.srgbToLinear(srgb[1].toDouble()).toFloat(),
    DynamicSH.srgbToLinear(srgb[2].toDouble()).toFloat(),
)

internal inline fun <T : Any> reconcileTerrainDetailSlots(
    detailTextureIds: List<UUID>,
    detailApplied: BooleanArray,
    detailTex: Array<T?>,
    detailIds: Array<UUID?>,
    detailIsPreview: BooleanArray,
    fallbackTexture: T,
    resolveTexture: (UUID) -> Pair<T, Boolean>?,
    bindSlot: (slot: Int, texture: T) -> Unit,
    updateDetailUse: (BooleanArray) -> Unit,
    onUnbindTexture: (UUID) -> Unit = {},
) {
    var detailUseChanged = false
    for (i in 0..3) {
        val id = detailTextureIds.getOrNull(i) ?: app.linkpoint.core.scene.FaceAppearance.NULL_ID
        if (id == app.linkpoint.core.scene.FaceAppearance.NULL_ID) {
            if (detailApplied[i] || detailTex[i] != null) {
                detailIds[i]?.let(onUnbindTexture)
            }
            if (detailTex[i] != null) {
                bindSlot(i, fallbackTexture)
                detailTex[i] = null
            }
            if (detailApplied[i]) {
                detailApplied[i] = false
                detailUseChanged = true
            }
            detailIds[i] = null
            detailIsPreview[i] = false
            continue
        }
        if (detailIds[i] != id) {
            if (detailApplied[i] || detailTex[i] != null) {
                detailIds[i]?.let(onUnbindTexture)
            }
            if (detailTex[i] != null) {
                bindSlot(i, fallbackTexture)
                detailTex[i] = null
            }
            if (detailApplied[i]) {
                detailApplied[i] = false
                detailUseChanged = true
            }
            detailIds[i] = id
            detailIsPreview[i] = false
        }
        if (detailApplied[i] && !detailIsPreview[i]) continue
        val resolved = resolveTexture(id)
        if (resolved == null) {
            if (detailTex[i] != null) {
                bindSlot(i, fallbackTexture)
                detailTex[i] = null
            }
            if (detailApplied[i]) {
                detailApplied[i] = false
                detailUseChanged = true
            }
            detailIsPreview[i] = false
            continue
        }
        val (texture, isPreview) = resolved
        if (detailTex[i] !== texture || !detailApplied[i] || detailIsPreview[i] != isPreview) {
            bindSlot(i, texture)
            detailTex[i] = texture
            detailIds[i] = id
            detailIsPreview[i] = isPreview
            if (!detailApplied[i]) {
                detailApplied[i] = true
                detailUseChanged = true
            }
        }
    }
    if (detailUseChanged) {
        updateDetailUse(detailApplied)
    }
}

internal fun <T : Any> handleTerrainDetailTextureDestroy(
    oldTexture: T,
    replacement: T?,
    detailApplied: BooleanArray,
    detailTex: Array<T?>,
    detailIds: Array<UUID?>,
    detailIsPreview: BooleanArray,
    fallbackTexture: T,
    bindSlot: (slot: Int, texture: T) -> Unit,
    updateDetailUse: (BooleanArray) -> Unit,
) {
    var changed = false
    val target = replacement ?: fallbackTexture
    for (i in 0..3) {
        if (detailTex[i] === oldTexture) {
            bindSlot(i, target)
            detailTex[i] = replacement
            if (replacement == null) {
                detailApplied[i] = false
                detailIds[i] = null
                detailIsPreview[i] = false
                changed = true
            } else {
                detailIsPreview[i] = false
            }
        }
    }
    if (changed) {
        updateDetailUse(detailApplied)
    }
}

internal fun <T : Any> rebindTerrainDetailSlots(
    detailTex: Array<T?>,
    fallbackTexture: T,
    isTextureAlive: (T) -> Boolean = { true },
    bindSlot: (slot: Int, texture: T) -> Unit,
) {
    for (i in 0..3) {
        val target = detailTex[i]?.takeIf(isTextureAlive) ?: fallbackTexture
        bindSlot(i, target)
    }
}
