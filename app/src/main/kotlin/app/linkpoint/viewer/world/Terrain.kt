package app.linkpoint.viewer.world

import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt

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

    internal val EMPTY_INDICES = IntArray(0)

    /**
     * Populate world positions, central-difference normals (sampled from the full 256x256
     * [heights] grid so chunk seams match), and global UVs into caller-supplied scratch arrays.
     */
    fun fillChunkVertices(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        pos: FloatArray,
        nrm: FloatArray,
        uv: FloatArray,
    ) {
        val n = Heightmap.SIZE
        val invMax = 1f / (n - 1f)
        val bounds = chunkBounds(cx, cy)

        var v = 0
        for (j in bounds.yStart..bounds.yEnd) {
            val jDown = maxOf(j - 1, 0)
            val jUp = minOf(j + 1, n - 1)
            val dySpan = (jUp - jDown).toFloat()
            val rowOffset = j * n
            val downOffset = jDown * n
            val upOffset = jUp * n
            for (i in bounds.xStart..bounds.xEnd) {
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
     * composition texture, and central-difference normals sampled from the full [heights] grid.
     */
    fun buildChunkMesh(heights: FloatArray, cx: Int, cy: Int): MeshFace {
        val bounds = chunkBounds(cx, cy)
        val w = bounds.width
        val h = bounds.height
        val vertCount = bounds.vertexCount
        val pos = FloatArray(vertCount * 3)
        val nrm = FloatArray(vertCount * 3)
        val uv = FloatArray(vertCount * 2)
        fillChunkVertices(heights, cx, cy, pos, nrm, uv)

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
 * The region's ground: a 256 x 256 height grid partitioned into an 8 x 8 grid of frustum-culled
 * lit chunks sharing one PBR terrain [MaterialInstance].
 */
class TerrainRenderer(
    private val engine: Engine,
    private val scene: Scene,
    private val materials: Materials,
    private val textures: GpuTextures,
) {
    private val detailApplied = BooleanArray(4)
    private val detailTex = arrayOfNulls<Texture>(4)
    private val detailIds = arrayOfNulls<UUID>(4)
    private val detailIsPreview = BooleanArray(4)
    private val chunkEntities = IntArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkFaces = arrayOfNulls<GpuFace>(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkInScene = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private var composition: Texture? = null
    private var compositionValues: FloatArray? = null
    private var compositionBytes: ByteArray? = null
    private val compositionUploadBuffers = TerrainCompositionUploadBuffers()
    private val chunkUpdateScratch = HashMap<Int, MeshFace>(3)
    private val instance: MaterialInstance = materials.terrain.createInstance()
    private val clampSampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR,
        TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.CLAMP_TO_EDGE,
    )
    private val rebuildThrottle = TerrainRebuildThrottle()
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
        instance.setParameter("uComposition", materials.white, clampSampler)
        for (i in 0..3) {
            instance.setParameter("uDetail$i", materials.white, materials.sampler)
            val c = TerrainComposition.FALLBACK_COLORS[i]
            instance.setParameter("uFallback$i", c[0], c[1], c[2])
        }
        instance.setParameter("uDetailUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uTileScale", 256f / TerrainComposition.DETAIL_TILE_METRES)
        materials.registerTerrainInstance(instance)
    }

    /** Bind the four detail textures as they finish downloading; until then each layer shows its fallback colour. */
    fun updateDetail(info: TerrainInfo?) {
        if (info == null) return
        reconcileTerrainDetailSlots(
            detailTextureIds = info.detailTextureIds,
            detailApplied = detailApplied,
            detailTex = detailTex,
            detailIds = detailIds,
            detailIsPreview = detailIsPreview,
            fallbackTexture = materials.white,
            resolveTexture = { id -> textures.get(id)?.let { it.texture to it.isPreviewMip } },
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

    /** Rebind or unbind any terrain detail sampler referencing [oldTexture] before Filament destroys it. */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) {
        handleTerrainDetailTextureDestroy(
            oldTexture = oldTexture,
            replacement = replacement,
            detailApplied = detailApplied,
            detailTex = detailTex,
            detailIds = detailIds,
            detailIsPreview = detailIsPreview,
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

    /** Rebuild dirty terrain chunks and composition texture when new patches have arrived (at most about once a second). */
    fun update(h: Heightmap, info: TerrainInfo?, gridX: Int, gridY: Int, nowNanos: Long): Boolean {
        if (!rebuildThrottle.shouldRebuild(h, nowNanos)) return false

        val n = Heightmap.SIZE
        val sampleCount = n * n
        val (heights, dirtyPatches) = h.snapshotHeightsAndConsumeDirty()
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

        val dirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)
        val rm = engine.renderableManager
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val idx = TerrainChunkGrid.chunkIndex(cx, cy)
                if (!dirtyChunks[idx]) continue
                val existingFace = chunkFaces[idx]
                val existingEntity = chunkEntities[idx]
                if (existingFace != null && existingEntity != 0) {
                    val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
                    val vertCount = bounds.vertexCount
                    val scratch = chunkUpdateScratch.getOrPut(vertCount) {
                        MeshFace(
                            0,
                            FloatArray(vertCount * 3),
                            FloatArray(vertCount * 3),
                            FloatArray(vertCount * 2),
                            TerrainChunkGrid.EMPTY_INDICES,
                        )
                    }
                    TerrainChunkGrid.fillChunkVertices(heights, cx, cy, scratch.positions, scratch.normals, scratch.uvs)
                    val updatedBounds = Geometry.updateVertices(engine, existingFace, scratch)
                    if (updatedBounds != null) {
                        val ri = rm.getInstance(existingEntity)
                        if (ri != 0) {
                            rm.setAxisAlignedBoundingBox(ri, updatedBounds)
                        }
                    }
                } else {
                    val meshFace = TerrainChunkGrid.buildChunkMesh(heights, cx, cy)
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
        for (i in 0..3) {
            detailTex[i] = null
            detailApplied[i] = false
            detailIds[i] = null
            detailIsPreview[i] = false
        }
    }
}

internal fun <T : Any> reconcileTerrainDetailSlots(
    detailTextureIds: List<UUID>,
    detailApplied: BooleanArray,
    detailTex: Array<T?>,
    detailIds: Array<UUID?>,
    detailIsPreview: BooleanArray,
    fallbackTexture: T,
    resolveTexture: (UUID) -> Pair<T, Boolean>?,
    bindSlot: (slot: Int, texture: T) -> Unit,
    updateDetailUse: (BooleanArray) -> Unit,
) {
    var detailUseChanged = false
    for (i in 0..3) {
        val id = detailTextureIds.getOrNull(i) ?: app.linkpoint.core.scene.FaceAppearance.NULL_ID
        if (id == app.linkpoint.core.scene.FaceAppearance.NULL_ID) {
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
