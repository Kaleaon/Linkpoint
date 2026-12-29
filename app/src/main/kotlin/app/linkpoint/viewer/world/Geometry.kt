package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.composeTrsMatrix
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.IndexBuffer
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Reference-counted ownership handle for a Filament [VertexBuffer]/[IndexBuffer] pair shared across
 * one or more [GpuFace] slices of a consolidated object.
 *
 * Each referencing [GpuFace] releases its claim at most once via [GpuFace.destroy]; the underlying
 * GPU buffers are destroyed exactly once when the last referencing face retires.
 */
class SharedGpuBufferHandle internal constructor(
    initialRefCount: Int,
    private val destroyBuffers: () -> Unit,
) {
    private val refCount = AtomicInteger(initialRefCount.coerceAtLeast(1))
    private val destroyed = AtomicBoolean(false)

    val activeReferences: Int
        get() = refCount.get().coerceAtLeast(0)

    val isDestroyed: Boolean
        get() = destroyed.get()

    /** Decrement the reference count and destroy the shared buffers when it reaches zero. */
    fun release(): Boolean {
        val remaining = refCount.decrementAndGet()
        if (remaining <= 0 && destroyed.compareAndSet(false, true)) {
            destroyBuffers()
            return true
        }
        return false
    }
}

/**
 * Lazily allocates and manages a [DirectVertexBufferRing] for dynamic [GpuFace] vertex uploads.
 *
 * Static faces allocate zero direct buffers until the first dynamic update. Once active, CPU
 * writes rotate across [slotCount] (default 3) persistent native-order direct [ByteBuffer] slots
 * to match Android's triple-buffered swapchain and Filament's asynchronous `setBufferAt` upload
 * lifetime with zero steady-state allocations.
 */
internal class LazyDirectVertexBufferRing(
    val slotCount: Int = DirectVertexBufferRing.DEFAULT_SLOT_COUNT,
) {
    private var ring: DirectVertexBufferRing? = null

    init {
        require(slotCount >= 2) { "slotCount must be at least 2 (was $slotCount)" }
    }

    val isAllocated: Boolean
        get() = ring != null

    val byteCapacity: Int
        get() = ring?.byteCapacity ?: 0

    fun acquire(byteCount: Int): ByteBuffer {
        require(byteCount > 0) { "byteCount must be positive (was $byteCount)" }
        var current = ring
        if (current == null || current.byteCapacity < byteCount) {
            // Allocate a fresh ring without mutating or reusing the previous ring's buffers so
            // duplicated slices already handed to Filament remain intact while in flight.
            current = DirectVertexBufferRing(byteCapacity = byteCount, slotCount = slotCount)
            ring = current
        }
        val buf = current.acquire()
        buf.limit(byteCount)
        return buf
    }

    fun release() {
        ring?.release()
        ring = null
    }
}

/** GPU buffers for one face. Positions are in unit space; the entity transform scales and places them. */
class GpuFace(
    val vb: VertexBuffer,
    val ib: IndexBuffer,
    val indexCount: Int,
    val bounds: Box,
    val faceIndex: Int,
    val vertexCount: Int = 0,
    val isGpuSkinned: Boolean = false,
    val indexOffset: Int = 0,
    val useUintIndices: Boolean = vertexCount > 65535,
    internal val sharedBufferHandle: SharedGpuBufferHandle? = null,
) {
    private val released = AtomicBoolean(false)
    private var dynamicVertexBufferRing: LazyDirectVertexBufferRing? = null
    private var dynamicTangentScratch: FloatArray? = null
    private var dynamicBitangentScratch: FloatArray? = null

    /**
     * Lazily allocates and rotates across three persistent native-order direct vertex buffers so
     * Filament's asynchronous `setBufferAt` uploads never race with subsequent frames on Android's
     * triple-buffered swapchain while steady-state updates perform zero `ByteBuffer.allocateDirect`
     * allocations.
     */
    internal fun nextDynamicVertexBuffer(byteCount: Int): ByteBuffer {
        val ring = dynamicVertexBufferRing ?: LazyDirectVertexBufferRing().also { dynamicVertexBufferRing = it }
        return ring.acquire(byteCount)
    }

    internal fun tangentScratch(floatCount: Int): FloatArray {
        val existing = dynamicTangentScratch
        if (existing != null && existing.size >= floatCount) return existing
        return FloatArray(floatCount).also { dynamicTangentScratch = it }
    }

    internal fun bitangentScratch(floatCount: Int): FloatArray {
        val existing = dynamicBitangentScratch
        if (existing != null && existing.size >= floatCount) return existing
        return FloatArray(floatCount).also { dynamicBitangentScratch = it }
    }

    fun estimatedGpuBytes(): Long = estimatedGpuBytes(vertexCount, indexCount, isGpuSkinned, useUintIndices)

    fun destroy(engine: Engine) {
        if (!released.compareAndSet(false, true)) return
        dynamicVertexBufferRing?.release()
        dynamicVertexBufferRing = null
        dynamicTangentScratch = null
        dynamicBitangentScratch = null
        val handle = sharedBufferHandle
        if (handle != null) {
            val _ = handle.release()
        } else {
            engine.destroyVertexBuffer(vb)
            engine.destroyIndexBuffer(ib)
        }
    }

    companion object {
        internal fun estimatedGpuBytes(
            vertexCount: Int,
            indexCount: Int,
            isGpuSkinned: Boolean,
            useUintIndices: Boolean = vertexCount > 65535,
        ): Long {
            val vertexStride = if (isGpuSkinned) Geometry.STRIDE + Geometry.SKIN_STRIDE.toLong() else Geometry.STRIDE.toLong()
            val indexStride = if (useUintIndices) 4L else 2L
            return vertexCount.toLong().coerceAtLeast(1L) * vertexStride +
                indexCount.toLong().coerceAtLeast(0L) * indexStride
        }
    }
}

object Geometry {
    internal const val STRIDE = 12 + 8 + 8 // position (FLOAT3), tangent frame quaternion (SHORT4), uv (FLOAT2)
    internal const val SKIN_STRIDE = 4 + 4 // BONE_INDICES (4 x ubyte) + BONE_WEIGHTS (4 x normalized ubyte)
    private const val QUAT_SHORT_SCALE = 32767f
    private val DIRECT_CALLBACK_EXECUTOR = Executor { runnable -> runnable.run() }

    /**
     * Sanitize a UV coordinate for `FLOAT2` vertex attributes. Non-finite values (`NaN`, `±Inf`)
     * are clamped to `0f` so malformed meshes never emit `NaN` or infinity into GPU vertex
     * attributes.
     */
    internal fun sanitizeUv(value: Float): Float = if (value.isFinite()) value else 0f

    /** Write a `FLOAT2` UV pair (8 bytes) into [out] at its current position. */
    internal fun putUvFloat2(out: ByteBuffer, u: Float, v: Float) {
        out.putFloat(sanitizeUv(u)).putFloat(sanitizeUv(v))
    }

    /** Layout metadata for consolidating multiple faces into one shared VertexBuffer and IndexBuffer. */
    internal class ConsolidatedIndexPlan(
        val totalVertices: Int,
        val totalIndices: Int,
        val useUintIndices: Boolean,
        val faceBaseVertices: IntArray,
        val faceIndexOffsets: IntArray,
    )

    internal fun computeConsolidatedLayout(
        vertexCounts: IntArray,
        indexCounts: IntArray,
    ): ConsolidatedIndexPlan {
        require(vertexCounts.size == indexCounts.size) {
            "vertexCounts (${vertexCounts.size}) and indexCounts (${indexCounts.size}) must match"
        }
        val count = vertexCounts.size
        val baseVertices = IntArray(count)
        val indexOffsets = IntArray(count)
        var totalVerts = 0
        var totalIdx = 0
        for (i in 0 until count) {
            baseVertices[i] = totalVerts
            indexOffsets[i] = totalIdx
            totalVerts += vertexCounts[i].coerceAtLeast(0)
            totalIdx += indexCounts[i].coerceAtLeast(0)
        }
        return ConsolidatedIndexPlan(
            totalVertices = totalVerts,
            totalIndices = totalIdx,
            useUintIndices = totalVerts > 65535,
            faceBaseVertices = baseVertices,
            faceIndexOffsets = indexOffsets,
        )
    }

    /** Pack all face indices into [out], offsetting each face's vertex indices by its base vertex. */
    internal fun packConsolidatedIndicesInto(
        faces: List<MeshFace>,
        plan: ConsolidatedIndexPlan,
        out: ByteBuffer,
    ) {
        val useUint = plan.useUintIndices
        for (faceIdx in faces.indices) {
            val baseVertex = plan.faceBaseVertices[faceIdx]
            val indices = faces[faceIdx].indices
            if (useUint) {
                for (i in indices) {
                    out.putInt(i + baseVertex)
                }
            } else {
                for (i in indices) {
                    out.putShort((i + baseVertex).toShort())
                }
            }
        }
    }

    /**
     * Pack pre-packed face index buffers into consolidated [out], widening `USHORT` to `UINT`
     * when [plan.useUintIndices] is true and offsetting each face's indices by its base vertex.
     */
    internal fun packConsolidatedPackedIndicesInto(
        packedFaces: List<PackedFilamentMeshFace>,
        plan: ConsolidatedIndexPlan,
        out: ByteBuffer,
    ) {
        val dstUint = plan.useUintIndices
        for (faceIdx in packedFaces.indices) {
            val p = packedFaces[faceIdx]
            val baseVertex = plan.faceBaseVertices[faceIdx]
            val src = p.indexBuffer.duplicate().order(ByteOrder.nativeOrder())
            src.position(0)
            val srcStride = if (p.useUintIndices) 4 else 2
            src.limit(minOf(src.capacity(), p.indexCount * srcStride))
            if (p.useUintIndices) {
                for (k in 0 until p.indexCount) {
                    val idx = src.getInt() + baseVertex
                    if (dstUint) out.putInt(idx) else out.putShort(idx.toShort())
                }
            } else {
                for (k in 0 until p.indexCount) {
                    val idx = (src.getShort().toInt() and 0xFFFF) + baseVertex
                    if (dstUint) out.putInt(idx) else out.putShort(idx.toShort())
                }
            }
        }
    }

    /** Pack bone indices and normalized weights for all [faces] sequentially into [out]. */
    internal fun packConsolidatedSkinInto(
        faces: List<MeshFace>,
        maxBoneIndex: Int,
        out: ByteBuffer,
    ) {
        val clampMax = maxBoneIndex.coerceIn(0, 255)
        for (f in faces) {
            val n = f.vertexCount
            val joints = f.skinJoints
            val weights = f.skinWeights
            for (i in 0 until n) {
                val base = i * 4
                packSkinVertexInto(
                    j0 = joints?.getOrNull(base) ?: 0,
                    j1 = joints?.getOrNull(base + 1) ?: 0,
                    j2 = joints?.getOrNull(base + 2) ?: 0,
                    j3 = joints?.getOrNull(base + 3) ?: 0,
                    w0 = weights?.getOrNull(base) ?: 0f,
                    w1 = weights?.getOrNull(base + 1) ?: 0f,
                    w2 = weights?.getOrNull(base + 2) ?: 0f,
                    w3 = weights?.getOrNull(base + 3) ?: 0f,
                    maxBoneIndex = clampMax,
                    out = out,
                )
            }
        }
    }

    /** Bitmask of negative object scale axes: bit 0 = X, bit 1 = Y, bit 2 = Z. */
    fun mirrorMask(sx: Float, sy: Float, sz: Float): Int = (if (sx < 0f) 1 else 0) or (if (sy < 0f) 2 else 0) or (if (sz < 0f) 4 else 0)

    /**
     * Mirror geometry vertices and normals across negative-scaled axes in unit space and flip
     * triangle winding when an odd number of axes are mirrored, keeping positive scale determinants
     * so backface culling never turns meshes inside-out.
     */
    fun mirrorFace(f: MeshFace, mask: Int): MeshFace {
        if (mask == 0) return f
        val mx = (mask and 1) != 0
        val my = (mask and 2) != 0
        val mz = (mask and 4) != 0
        val p = f.positions.copyOf()
        val n = f.normals.copyOf()
        var i = 0
        while (i + 2 < p.size) {
            if (mx) {
                p[i] = -p[i]
                n[i] = -n[i]
            }
            if (my) {
                p[i + 1] = -p[i + 1]
                n[i + 1] = -n[i + 1]
            }
            if (mz) {
                p[i + 2] = -p[i + 2]
                n[i + 2] = -n[i + 2]
            }
            i += 3
        }
        val flipWinding = (mask.countOneBits() and 1) == 1
        val idx = if (flipWinding) {
            f.indices.copyOf().also { out ->
                var t = 0
                while (t + 2 < out.size) {
                    val tmp = out[t + 1]
                    out[t + 1] = out[t + 2]
                    out[t + 2] = tmp
                    t += 3
                }
            }
        } else {
            f.indices
        }
        return MeshFace(f.faceIndex, p, n, f.uvs, idx, f.skinJoints, f.skinWeights)
    }

    /** Fallback pooled direct scratch slabs when callers do not supply a shared pool. */
    private val defaultScratchPool = NativeBufferPool(
        minSlabBytes = 4 * 1024,
        maxRetainedSlabBytes = 2 * 1024 * 1024,
        maxTotalRetainedBytes = 8L * 1024L * 1024L,
    )

    internal val scratchPoolPooledBytes: Long
        get() = defaultScratchPool.pooledBytes

    /** Release retained fallback native scratch slabs when tearing down the renderer or trimming memory. */
    fun releaseScratchBuffers() {
        defaultScratchPool.clear()
    }

    private fun packFaceVerticesInto(
        f: MeshFace,
        out: ByteBuffer,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ): Pair<FloatArray, FloatArray> {
        val n = f.vertexCount
        if (n <= 0) {
            return floatArrayOf(0f, 0f, 0f) to floatArrayOf(1e-4f, 1e-4f, 1e-4f)
        }
        val bounds = FloatArray(6)
        packVerticesAppendingInto(
            vertexCount = n,
            positions = f.positions,
            normals = f.normals,
            uvs = f.uvs,
            indices = f.indices,
            out = out,
            outBoundsMinMax = bounds,
            tangentScratch = tangentScratch,
            bitangentScratch = bitangentScratch,
        )
        val minX = bounds[0]
        val minY = bounds[1]
        val minZ = bounds[2]
        val maxX = bounds[3]
        val maxY = bounds[4]
        val maxZ = bounds[5]
        val c = floatArrayOf((minX + maxX) / 2f, (minY + maxY) / 2f, (minZ + maxZ) / 2f)
        val h = floatArrayOf(
            ((maxX - minX) / 2f).coerceAtLeast(1e-4f),
            ((maxY - minY) / 2f).coerceAtLeast(1e-4f),
            ((maxZ - minZ) / 2f).coerceAtLeast(1e-4f),
        )
        return c to h
    }

    private fun packVertices(
        f: MeshFace,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ): Triple<ByteBuffer, FloatArray, FloatArray> {
        val data = ByteBuffer.allocateDirect(f.vertexCount * STRIDE).order(ByteOrder.nativeOrder())
        val (c, h) = packFaceVerticesInto(f, data, tangentScratch, bitangentScratch)
        data.flip()
        return Triple(data, c, h)
    }

    private fun packIndexBuffer(f: MeshFace): Pair<ByteBuffer, Boolean> {
        val big = f.vertexCount > 65535
        val ibData = ByteBuffer.allocateDirect(f.indices.size * if (big) 4 else 2).order(ByteOrder.nativeOrder())
        if (big) for (i in f.indices) ibData.putInt(i) else for (i in f.indices) ibData.putShort(i.toShort())
        ibData.flip()
        return ibData to big
    }

    /** Pack a static [MeshFace] into reusable direct buffers for Filament (and shared pool retention) using pure-Kotlin tangent-frame quaternions. */
    fun packStaticFace(
        f: MeshFace,
        @Suppress("UNUSED_PARAMETER") scratchPool: NativeBufferPool = defaultScratchPool,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ): PackedFilamentMeshFace {
        val (data, c, h) = packVertices(f, tangentScratch, bitangentScratch)
        val (ibData, big) = packIndexBuffer(f)
        return PackedFilamentMeshFace(
            faceIndex = f.faceIndex,
            vertexCount = f.vertexCount,
            indexCount = f.indices.size,
            isGpuSkinned = false,
            useUintIndices = big,
            vertexBuffer = data,
            skinBuffer = null,
            indexBuffer = ibData,
            boundsCenter = c,
            boundsHalfExtents = h,
        )
    }

    /**
     * Pack one rigged vertex's 4 bone indices (`UBYTE4`) and 4 normalized bone weights (`UBYTE4`)
     * into [out] as an 8-byte ([SKIN_STRIDE]) record.
     *
     * Positive finite weights are normalized to sum to 1, scaled by 255, and rounded using the
     * largest-remainder method (deterministic tie-break by lowest slot index) so the four unsigned
     * bytes always sum to exactly 255 without overflow. Non-finite, negative, or all-zero weights
     * fall back to `(255, 0, 0, 0)` on slot 0.
     */
    internal fun packSkinVertexInto(
        j0: Int,
        j1: Int,
        j2: Int,
        j3: Int,
        w0: Float,
        w1: Float,
        w2: Float,
        w3: Float,
        maxBoneIndex: Int,
        out: ByteBuffer,
    ) {
        val clampMax = maxBoneIndex.coerceIn(0, 255)
        val cj0 = j0.coerceIn(0, clampMax)
        val cj1 = j1.coerceIn(0, clampMax)
        val cj2 = j2.coerceIn(0, clampMax)
        val cj3 = j3.coerceIn(0, clampMax)

        val allFinite = w0.isFinite() && w1.isFinite() && w2.isFinite() && w3.isFinite()
        val sw0 = if (allFinite && w0 > 0f) w0 else 0f
        val sw1 = if (allFinite && w1 > 0f) w1 else 0f
        val sw2 = if (allFinite && w2 > 0f) w2 else 0f
        val sw3 = if (allFinite && w3 > 0f) w3 else 0f
        val sum = sw0.toDouble() + sw1.toDouble() + sw2.toDouble() + sw3.toDouble()

        var q0: Int
        var q1: Int
        var q2: Int
        var q3: Int
        if (sum > 1e-5 && sum.isFinite()) {
            val scale = 255.0 / sum
            val s0 = sw0 * scale
            val s1 = sw1 * scale
            val s2 = sw2 * scale
            val s3 = sw3 * scale
            q0 = s0.toInt().coerceIn(0, 255)
            q1 = s1.toInt().coerceIn(0, 255)
            q2 = s2.toInt().coerceIn(0, 255)
            q3 = s3.toInt().coerceIn(0, 255)
            var r0 = s0 - q0
            var r1 = s1 - q1
            var r2 = s2 - q2
            var r3 = s3 - q3
            var rem = 255 - (q0 + q1 + q2 + q3)
            while (rem > 0) {
                var bestIdx = 0
                var bestRem = r0
                if (r1 > bestRem) {
                    bestIdx = 1
                    bestRem = r1
                }
                if (r2 > bestRem) {
                    bestIdx = 2
                    bestRem = r2
                }
                if (r3 > bestRem) {
                    bestIdx = 3
                }
                when (bestIdx) {
                    0 -> {
                        q0++
                        r0 = -1.0
                    }

                    1 -> {
                        q1++
                        r1 = -1.0
                    }

                    2 -> {
                        q2++
                        r2 = -1.0
                    }

                    else -> {
                        q3++
                        r3 = -1.0
                    }
                }
                rem--
            }
        } else {
            q0 = 255
            q1 = 0
            q2 = 0
            q3 = 0
        }

        out.put(cj0.toByte()).put(cj1.toByte()).put(cj2.toByte()).put(cj3.toByte())
        out.put(q0.toByte()).put(q1.toByte()).put(q2.toByte()).put(q3.toByte())
    }

    /**
     * Pack per-vertex bone indices and normalized `UBYTE4` weights for [vertexCount] vertices into
     * a direct native-order [ByteBuffer] of `vertexCount * SKIN_STRIDE` bytes.
     */
    internal fun packSkinBuffer(
        vertexCount: Int,
        joints: IntArray?,
        weights: FloatArray?,
        maxBoneIndex: Int,
    ): ByteBuffer {
        val skinData = ByteBuffer.allocateDirect(vertexCount * SKIN_STRIDE).order(ByteOrder.nativeOrder())
        val clampMax = maxBoneIndex.coerceIn(0, 255)
        for (i in 0 until vertexCount) {
            val base = i * 4
            packSkinVertexInto(
                j0 = joints?.getOrNull(base) ?: 0,
                j1 = joints?.getOrNull(base + 1) ?: 0,
                j2 = joints?.getOrNull(base + 2) ?: 0,
                j3 = joints?.getOrNull(base + 3) ?: 0,
                w0 = weights?.getOrNull(base) ?: 0f,
                w1 = weights?.getOrNull(base + 1) ?: 0f,
                w2 = weights?.getOrNull(base + 2) ?: 0f,
                w3 = weights?.getOrNull(base + 3) ?: 0f,
                maxBoneIndex = clampMax,
                out = skinData,
            )
        }
        skinData.flip()
        return skinData
    }

    /** Pack a bind-pose rigged [MeshFace] into reusable direct buffers for Filament GPU skinning. */
    fun packRiggedFace(
        f: MeshFace,
        maxBoneIndex: Int,
        @Suppress("UNUSED_PARAMETER") scratchPool: NativeBufferPool = defaultScratchPool,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ): PackedFilamentMeshFace {
        val n = f.vertexCount
        val (data, c, h) = packVertices(f, tangentScratch, bitangentScratch)
        val skinData = packSkinBuffer(n, f.skinJoints, f.skinWeights, maxBoneIndex)
        val (ibData, big) = packIndexBuffer(f)
        val paddedHalf = floatArrayOf(
            (h[0] + 0.5f).coerceAtLeast(1.0f),
            (h[1] + 0.5f).coerceAtLeast(1.0f),
            (h[2] + 0.5f).coerceAtLeast(1.2f),
        )
        return PackedFilamentMeshFace(
            faceIndex = f.faceIndex,
            vertexCount = n,
            indexCount = f.indices.size,
            isGpuSkinned = true,
            useUintIndices = big,
            vertexBuffer = data,
            skinBuffer = skinData,
            indexBuffer = ibData,
            boundsCenter = c,
            boundsHalfExtents = paddedHalf,
        )
    }

    private fun buildVertexBuffer(engine: Engine, vertexCount: Int, isGpuSkinned: Boolean): VertexBuffer {
        val vbBuilder = VertexBuffer.Builder()
            .bufferCount(if (isGpuSkinned) 2 else 1)
            .vertexCount(vertexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, STRIDE)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 0, VertexBuffer.AttributeType.SHORT4, 12, STRIDE)
            .normalized(VertexBuffer.VertexAttribute.TANGENTS)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 20, STRIDE)
        if (isGpuSkinned) {
            vbBuilder
                .attribute(VertexBuffer.VertexAttribute.BONE_INDICES, 1, VertexBuffer.AttributeType.UBYTE4, 0, SKIN_STRIDE)
                .attribute(VertexBuffer.VertexAttribute.BONE_WEIGHTS, 1, VertexBuffer.AttributeType.UBYTE4, 4, SKIN_STRIDE)
                .normalized(VertexBuffer.VertexAttribute.BONE_WEIGHTS)
        }
        return vbBuilder.build(engine)
    }

    private fun buildIndexBuffer(engine: Engine, indexCount: Int, useUintIndices: Boolean): IndexBuffer = IndexBuffer.Builder()
        .indexCount(indexCount)
        .bufferType(if (useUintIndices) IndexBuffer.Builder.IndexType.UINT else IndexBuffer.Builder.IndexType.USHORT)
        .build(engine)

    private fun releaseOnceCallback(pool: NativeBufferPool, buffer: ByteBuffer): Runnable {
        val released = AtomicBoolean(false)
        return Runnable {
            if (released.compareAndSet(false, true)) {
                pool.release(buffer)
            }
        }
    }

    private fun submitVertexBuffer(
        engine: Engine,
        vb: VertexBuffer,
        bufferIndex: Int,
        buffer: ByteBuffer,
        byteCount: Int,
        stagingPool: NativeBufferPool?,
    ) {
        if (stagingPool != null) {
            vb.setBufferAt(
                engine,
                bufferIndex,
                buffer,
                0,
                byteCount,
                DIRECT_CALLBACK_EXECUTOR,
                releaseOnceCallback(stagingPool, buffer),
            )
        } else {
            vb.setBufferAt(engine, bufferIndex, buffer, 0, byteCount)
        }
    }

    private fun submitIndexBuffer(
        engine: Engine,
        ib: IndexBuffer,
        buffer: ByteBuffer,
        byteCount: Int,
        stagingPool: NativeBufferPool?,
    ) {
        if (stagingPool != null) {
            ib.setBuffer(
                engine,
                buffer,
                0,
                byteCount,
                DIRECT_CALLBACK_EXECUTOR,
                releaseOnceCallback(stagingPool, buffer),
            )
        } else {
            ib.setBuffer(engine, buffer, 0, byteCount)
        }
    }

    /** Upload a pre-packed [PackedFilamentMeshFace] directly into Filament GPU buffers. */
    fun uploadPacked(engine: Engine, packed: PackedFilamentMeshFace): GpuFace {
        val vb = buildVertexBuffer(engine, packed.vertexCount, packed.isGpuSkinned)
        val vertexBytes = packed.vertexCount * STRIDE
        val vView = packed.vertexBuffer.duplicate().order(ByteOrder.nativeOrder())
        vView.position(0)
        vView.limit(minOf(vView.capacity(), vertexBytes))
        vb.setBufferAt(engine, 0, vView, 0, vView.remaining())
        val skin = packed.skinBuffer
        if (packed.isGpuSkinned && skin != null) {
            val sView = skin.duplicate().order(ByteOrder.nativeOrder())
            sView.position(0)
            sView.limit(minOf(sView.capacity(), packed.vertexCount * SKIN_STRIDE))
            vb.setBufferAt(engine, 1, sView, 0, sView.remaining())
        }
        val ib = buildIndexBuffer(engine, packed.indexCount, packed.useUintIndices)
        val indexBytes = packed.indexCount * if (packed.useUintIndices) 4 else 2
        val iView = packed.indexBuffer.duplicate().order(ByteOrder.nativeOrder())
        iView.position(0)
        iView.limit(minOf(iView.capacity(), indexBytes))
        ib.setBuffer(engine, iView, 0, iView.remaining())
        val c = packed.boundsCenter
        val h = packed.boundsHalfExtents
        return GpuFace(
            vb = vb,
            ib = ib,
            indexCount = packed.indexCount,
            bounds = Box(c[0], c[1], c[2], h[0], h[1], h[2]),
            faceIndex = packed.faceIndex,
            vertexCount = packed.vertexCount,
            isGpuSkinned = packed.isGpuSkinned,
            indexOffset = 0,
            useUintIndices = packed.useUintIndices,
        )
    }

    /**
     * Upload a list of pre-packed [PackedFilamentMeshFace]s into one consolidated Filament
     * [VertexBuffer] (plus optional skin stream) and one consolidated [IndexBuffer] shared across
     * all faces via a reference-counted [SharedGpuBufferHandle].
     *
     * When [stagingPool] is non-null (backend swap pin inactive), temporary consolidated staging
     * slabs are borrowed from [stagingPool] and returned inside Filament upload completion
     * callbacks. Input [PackedFilamentMeshFace] slabs are never released to [stagingPool].
     */
    fun uploadPacked(
        engine: Engine,
        packedFaces: List<PackedFilamentMeshFace>,
        stagingPool: NativeBufferPool? = null,
    ): List<GpuFace> {
        if (packedFaces.isEmpty()) return emptyList()
        if (packedFaces.size == 1) return listOf(uploadPacked(engine, packedFaces[0]))

        val plan = computeConsolidatedLayout(
            vertexCounts = IntArray(packedFaces.size) { packedFaces[it].vertexCount },
            indexCounts = IntArray(packedFaces.size) { packedFaces[it].indexCount },
        )
        if (plan.totalVertices <= 0 || plan.totalIndices <= 0) return emptyList()
        val isGpuSkinned = packedFaces.all { it.isGpuSkinned && it.skinBuffer != null }
        val vertexBytes = plan.totalVertices * STRIDE
        val skinBytes = if (isGpuSkinned) plan.totalVertices * SKIN_STRIDE else 0
        val indexBytes = plan.totalIndices * if (plan.useUintIndices) 4 else 2

        val vertexSlab = stagingPool?.acquire(vertexBytes)
            ?: ByteBuffer.allocateDirect(vertexBytes).order(ByteOrder.nativeOrder())
        var skinSlab: ByteBuffer? = null
        var indexSlab: ByteBuffer? = null
        var vertexHandedOff = false
        var skinHandedOff = false
        var indexHandedOff = false
        try {
            if (isGpuSkinned) {
                skinSlab = stagingPool?.acquire(skinBytes)
                    ?: ByteBuffer.allocateDirect(skinBytes).order(ByteOrder.nativeOrder())
            }
            indexSlab = stagingPool?.acquire(indexBytes)
                ?: ByteBuffer.allocateDirect(indexBytes).order(ByteOrder.nativeOrder())

            for (p in packedFaces) {
                val srcV = p.vertexBuffer.duplicate().order(ByteOrder.nativeOrder())
                srcV.position(0)
                srcV.limit(minOf(srcV.capacity(), p.vertexCount * STRIDE))
                vertexSlab.put(srcV)
                if (isGpuSkinned) {
                    val srcS = p.skinBuffer!!.duplicate().order(ByteOrder.nativeOrder())
                    srcS.position(0)
                    srcS.limit(minOf(srcS.capacity(), p.vertexCount * SKIN_STRIDE))
                    skinSlab!!.put(srcS)
                }
            }
            vertexSlab.flip()
            skinSlab?.flip()
            packConsolidatedPackedIndicesInto(packedFaces, plan, indexSlab)
            indexSlab.flip()

            val vb = buildVertexBuffer(engine, plan.totalVertices, isGpuSkinned)
            submitVertexBuffer(engine, vb, 0, vertexSlab, vertexBytes, stagingPool)
            vertexHandedOff = true
            if (isGpuSkinned && skinSlab != null) {
                submitVertexBuffer(engine, vb, 1, skinSlab, skinBytes, stagingPool)
                skinHandedOff = true
            }
            val ib = buildIndexBuffer(engine, plan.totalIndices, plan.useUintIndices)
            submitIndexBuffer(engine, ib, indexSlab, indexBytes, stagingPool)
            indexHandedOff = true

            val handle = SharedGpuBufferHandle(initialRefCount = packedFaces.size) {
                engine.destroyVertexBuffer(vb)
                engine.destroyIndexBuffer(ib)
            }
            return List(packedFaces.size) { i ->
                val p = packedFaces[i]
                val c = p.boundsCenter
                val h = p.boundsHalfExtents
                GpuFace(
                    vb = vb,
                    ib = ib,
                    indexCount = p.indexCount,
                    bounds = Box(c[0], c[1], c[2], h[0], h[1], h[2]),
                    faceIndex = p.faceIndex,
                    vertexCount = p.vertexCount,
                    isGpuSkinned = isGpuSkinned,
                    indexOffset = plan.faceIndexOffsets[i],
                    useUintIndices = plan.useUintIndices,
                    sharedBufferHandle = handle,
                )
            }
        } finally {
            if (stagingPool != null) {
                if (!indexHandedOff) stagingPool.release(indexSlab)
                if (!skinHandedOff) stagingPool.release(skinSlab)
                if (!vertexHandedOff) stagingPool.release(vertexSlab)
            }
        }
    }

    private fun uploadConsolidated(
        engine: Engine,
        faces: List<MeshFace>,
        isGpuSkinned: Boolean,
        maxBoneIndex: Int,
        stagingPool: NativeBufferPool,
    ): List<GpuFace> {
        if (faces.isEmpty()) return emptyList()
        val plan = computeConsolidatedLayout(
            vertexCounts = IntArray(faces.size) { faces[it].vertexCount },
            indexCounts = IntArray(faces.size) { faces[it].indices.size },
        )
        if (plan.totalVertices <= 0 || plan.totalIndices <= 0) return emptyList()
        val vertexBytes = plan.totalVertices * STRIDE
        val skinBytes = if (isGpuSkinned) plan.totalVertices * SKIN_STRIDE else 0
        val indexBytes = plan.totalIndices * if (plan.useUintIndices) 4 else 2

        val vertexSlab = stagingPool.acquire(vertexBytes)
        var skinSlab: ByteBuffer? = null
        var indexSlab: ByteBuffer? = null
        var vertexHandedOff = false
        var skinHandedOff = false
        var indexHandedOff = false
        try {
            val centers = Array(faces.size) { FloatArray(3) }
            val halfExtents = Array(faces.size) { FloatArray(3) }
            for (i in faces.indices) {
                val (c, h) = packFaceVerticesInto(faces[i], vertexSlab)
                centers[i] = c
                halfExtents[i] = if (isGpuSkinned) {
                    floatArrayOf(
                        (h[0] + 0.5f).coerceAtLeast(1.0f),
                        (h[1] + 0.5f).coerceAtLeast(1.0f),
                        (h[2] + 0.5f).coerceAtLeast(1.2f),
                    )
                } else {
                    h
                }
            }
            vertexSlab.flip()

            if (isGpuSkinned) {
                skinSlab = stagingPool.acquire(skinBytes)
                packConsolidatedSkinInto(faces, maxBoneIndex, skinSlab)
                skinSlab.flip()
            }

            indexSlab = stagingPool.acquire(indexBytes)
            packConsolidatedIndicesInto(faces, plan, indexSlab)
            indexSlab.flip()

            val vb = buildVertexBuffer(engine, plan.totalVertices, isGpuSkinned)
            submitVertexBuffer(engine, vb, 0, vertexSlab, vertexBytes, stagingPool)
            vertexHandedOff = true
            if (isGpuSkinned && skinSlab != null) {
                submitVertexBuffer(engine, vb, 1, skinSlab, skinBytes, stagingPool)
                skinHandedOff = true
            }
            val ib = buildIndexBuffer(engine, plan.totalIndices, plan.useUintIndices)
            submitIndexBuffer(engine, ib, indexSlab, indexBytes, stagingPool)
            indexHandedOff = true

            val handle = if (faces.size > 1) {
                SharedGpuBufferHandle(initialRefCount = faces.size) {
                    engine.destroyVertexBuffer(vb)
                    engine.destroyIndexBuffer(ib)
                }
            } else {
                null
            }
            return List(faces.size) { i ->
                val f = faces[i]
                val c = centers[i]
                val h = halfExtents[i]
                GpuFace(
                    vb = vb,
                    ib = ib,
                    indexCount = f.indices.size,
                    bounds = Box(c[0], c[1], c[2], h[0], h[1], h[2]),
                    faceIndex = f.faceIndex,
                    vertexCount = f.vertexCount,
                    isGpuSkinned = isGpuSkinned,
                    indexOffset = plan.faceIndexOffsets[i],
                    useUintIndices = plan.useUintIndices,
                    sharedBufferHandle = handle,
                )
            }
        } finally {
            if (!indexHandedOff) stagingPool.release(indexSlab)
            if (!skinHandedOff) stagingPool.release(skinSlab)
            if (!vertexHandedOff) stagingPool.release(vertexSlab)
        }
    }

    /**
     * Pack and upload all static [faces] of one object into a single consolidated Filament
     * [VertexBuffer] and [IndexBuffer], recycling transient staging slabs through [stagingPool]
     * inside Filament upload completion callbacks.
     */
    fun uploadConsolidatedStatic(
        engine: Engine,
        faces: List<MeshFace>,
        stagingPool: NativeBufferPool = defaultScratchPool,
    ): List<GpuFace> = uploadConsolidated(
        engine = engine,
        faces = faces,
        isGpuSkinned = false,
        maxBoneIndex = 0,
        stagingPool = stagingPool,
    )

    /**
     * Pack and upload all bind-pose GPU-skinned [faces] of one rigged mesh or avatar body into a
     * single consolidated Filament [VertexBuffer] (vertex + skin streams) and [IndexBuffer],
     * recycling transient staging slabs through [stagingPool] inside Filament completion callbacks.
     */
    fun uploadConsolidatedRigged(
        engine: Engine,
        faces: List<MeshFace>,
        maxBoneIndex: Int,
        stagingPool: NativeBufferPool = defaultScratchPool,
    ): List<GpuFace> = uploadConsolidated(
        engine = engine,
        faces = faces,
        isGpuSkinned = true,
        maxBoneIndex = maxBoneIndex,
        stagingPool = stagingPool,
    )

    /** Upload a face with an interleaved vertex layout of position, tangent-frame quaternion and FLOAT2 UV. */
    fun upload(
        engine: Engine,
        f: MeshFace,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): GpuFace = uploadConsolidatedStatic(engine, listOf(f), scratchPool).firstOrNull()
        ?: uploadPacked(engine, packStaticFace(f, scratchPool))

    /**
     * Upload a static bind-pose rigged face with GPU `BONE_INDICES` (`UBYTE4`) and normalized
     * `BONE_WEIGHTS` (`UBYTE4`) attributes so Filament skins vertices directly in the vertex shader
     * via `RenderableManager.setBonesAsMatrices(...)` with zero per-frame CPU vertex copies.
     */
    fun uploadRigged(
        engine: Engine,
        f: MeshFace,
        maxBoneIndex: Int,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): GpuFace = uploadConsolidatedRigged(engine, listOf(f), maxBoneIndex, scratchPool).firstOrNull()
        ?: uploadPacked(engine, packRiggedFace(f, maxBoneIndex, scratchPool))

    /**
     * Encode an orthonormalized TBN frame `(T, B, N)` with [handedness] (`>= 0f` right-handed,
     * `< 0f` left-handed / mirrored UV) into a Filament-compatible `SHORT4` normalized quaternion.
     *
     * Orthonormalizes `T` against `N` via Gram-Schmidt, constructs right-handed `B = cross(N, T)`
     * so `[T, B, N]` is a proper rotation matrix, converts it to a unit quaternion, and encodes
     * [handedness] in the sign of `qw` (clamped away from zero so Filament always reads the
     * intended handedness after `SHORT4` quantization). Falls back to
     * [packNormalToTangentQuatShort4] if `T` is near zero or parallel to `N`.
     */
    internal fun packTangentFrameToShort4(
        nxIn: Float,
        nyIn: Float,
        nzIn: Float,
        txIn: Float,
        tyIn: Float,
        tzIn: Float,
        handedness: Float,
        out: ByteBuffer,
    ) {
        val nLenSq = nxIn * nxIn + nyIn * nyIn + nzIn * nzIn
        val nx: Float
        val ny: Float
        val nz: Float
        if (nLenSq.isFinite() && nLenSq > 1e-12f) {
            val invN = 1f / sqrt(nLenSq)
            nx = nxIn * invN
            ny = nyIn * invN
            nz = nzIn * invN
        } else {
            nx = 0f
            ny = 0f
            nz = 1f
        }

        // Gram-Schmidt orthonormalize T against N.
        val nDotT = nx * txIn + ny * tyIn + nz * tzIn
        var tx = txIn - nx * nDotT
        var ty = tyIn - ny * nDotT
        var tz = tzIn - nz * nDotT
        val tLenSq = tx * tx + ty * ty + tz * tz
        if (!tLenSq.isFinite() || tLenSq <= 1e-12f) {
            packNormalToTangentQuatShort4(nx, ny, nz, out)
            return
        }
        val invT = 1f / sqrt(tLenSq)
        tx *= invT
        ty *= invT
        tz *= invT

        packOrthonormalTbnToShort4(nx, ny, nz, tx, ty, tz, handedness, out)
    }

    private fun packOrthonormalTbnToShort4(
        nx: Float,
        ny: Float,
        nz: Float,
        tx: Float,
        ty: Float,
        tz: Float,
        handedness: Float,
        out: ByteBuffer,
    ) {
        // Right-handed B = cross(N, T) so [T, B, N] has determinant +1.
        val bx = ny * tz - nz * ty
        val by = nz * tx - nx * tz
        val bz = nx * ty - ny * tx

        // Convert 3x3 rotation matrix with columns (T, B, N) to unit quaternion (qx, qy, qz, qw).
        val m00 = tx
        val m01 = bx
        val m02 = nx
        val m10 = ty
        val m11 = by
        val m12 = ny
        val m20 = tz
        val m21 = bz
        val m22 = nz
        val trace = m00 + m11 + m22
        var qx: Float
        var qy: Float
        var qz: Float
        var qw: Float
        if (trace > 0f) {
            val s = sqrt(trace + 1f) * 2f
            qw = 0.25f * s
            qx = (m21 - m12) / s
            qy = (m02 - m20) / s
            qz = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1f + m00 - m11 - m22) * 2f
            qw = (m21 - m12) / s
            qx = 0.25f * s
            qy = (m01 + m10) / s
            qz = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1f + m11 - m00 - m22) * 2f
            qw = (m02 - m20) / s
            qx = (m01 + m10) / s
            qy = 0.25f * s
            qz = (m12 + m21) / s
        } else {
            val s = sqrt(1f + m22 - m00 - m11) * 2f
            qw = (m10 - m01) / s
            qx = (m02 + m20) / s
            qy = (m12 + m21) / s
            qz = 0.25f * s
        }

        // Normalize quaternion.
        val qLen = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (qLen.isFinite() && qLen > 1e-6f) {
            val invQ = 1f / qLen
            qx *= invQ
            qy *= invQ
            qz *= invQ
            qw *= invQ
        } else {
            qx = 0f
            qy = 0f
            qz = 0f
            qw = 1f
        }
        // Canonicalize to qw >= 0, clamp qw away from zero, then flip sign for left-handed frames.
        if (qw < 0f) {
            qx = -qx
            qy = -qy
            qz = -qz
            qw = -qw
        }
        val minBias = 1f / QUAT_SHORT_SCALE
        if (qw < minBias) {
            qw = minBias
            val scale = sqrt((1f - minBias * minBias).coerceAtLeast(0f))
            val xyzLen = sqrt(qx * qx + qy * qy + qz * qz)
            if (xyzLen > 1e-6f) {
                val k = scale / xyzLen
                qx *= k
                qy *= k
                qz *= k
            }
        }
        val rightHanded = handedness >= 0f
        if (!rightHanded) {
            qx = -qx
            qy = -qy
            qz = -qz
            qw = -qw
        }
        out.putShort((qx * QUAT_SHORT_SCALE).roundToInt().coerceIn(-32767, 32767).toShort())
        out.putShort((qy * QUAT_SHORT_SCALE).roundToInt().coerceIn(-32767, 32767).toShort())
        out.putShort((qz * QUAT_SHORT_SCALE).roundToInt().coerceIn(-32767, 32767).toShort())
        val qwShort = if (rightHanded) {
            (qw * QUAT_SHORT_SCALE).roundToInt().coerceIn(1, 32767).toShort()
        } else {
            (qw * QUAT_SHORT_SCALE).roundToInt().coerceIn(-32767, -1).toShort()
        }
        out.putShort(qwShort)
    }

    /**
     * Encode a unit surface normal `(nx, ny, nz)` into a Filament-compatible right-handed TBN
     * quaternion packed as 4 signed normalized 16-bit integers (`SHORT4`) in pure Kotlin,
     * eliminating JNI `SurfaceOrientation` allocations on dynamic CPU-skinned / flex updates.
     */
    internal fun packNormalToTangentQuatShort4(
        nxIn: Float,
        nyIn: Float,
        nzIn: Float,
        out: ByteBuffer,
    ) {
        val lenSq = nxIn * nxIn + nyIn * nyIn + nzIn * nzIn
        val nx: Float
        val ny: Float
        val nz: Float
        if (lenSq.isFinite() && lenSq > 1e-12f) {
            val inv = 1f / sqrt(lenSq)
            nx = nxIn * inv
            ny = nyIn * inv
            nz = nzIn * inv
        } else {
            nx = 0f
            ny = 0f
            nz = 1f
        }

        // Build orthonormal right-handed basis [T, B, N] from N.
        var tx: Float
        var ty: Float
        var tz: Float
        if (abs(nz) < 0.999f) {
            // cross((0, 0, 1), N) = (-ny, nx, 0)
            tx = -ny
            ty = nx
            tz = 0f
        } else {
            // cross((1, 0, 0), N) = (0, -nz, ny)
            tx = 0f
            ty = -nz
            tz = ny
        }
        val tLen = sqrt(tx * tx + ty * ty + tz * tz)
        if (tLen > 1e-6f) {
            val invT = 1f / tLen
            tx *= invT
            ty *= invT
            tz *= invT
        } else {
            tx = 1f
            ty = 0f
            tz = 0f
        }
        packOrthonormalTbnToShort4(nx, ny, nz, tx, ty, tz, handedness = 1f, out = out)
    }

    /**
     * Allocation-free dynamic vertex packer that accumulates UV-aligned tangent frames from
     * triangle [indices], reads positions/normals/UVs from raw [FloatArray] scratch buffers, and
     * writes the packed AABB `[minX, minY, minZ, maxX, maxY, maxZ]` into [outBoundsMinMax]
     * (length >= 6) without allocating `FloatArray(3)`, `Pair`, or `Box` when caller supplies
     * reusable [tangentScratch] and [bitangentScratch] buffers (length >= `vertexCount * 3`).
     */
    internal fun packDynamicVerticesInto(
        vertexCount: Int,
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray,
        out: ByteBuffer,
        outBoundsMinMax: FloatArray,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ) {
        out.clear()
        packVerticesAppendingInto(
            vertexCount = vertexCount,
            positions = positions,
            normals = normals,
            uvs = uvs,
            indices = indices,
            out = out,
            outBoundsMinMax = outBoundsMinMax,
            tangentScratch = tangentScratch,
            bitangentScratch = bitangentScratch,
        )
        out.flip()
    }

    private fun packVerticesAppendingInto(
        vertexCount: Int,
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray,
        out: ByteBuffer,
        outBoundsMinMax: FloatArray,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ) {
        require(outBoundsMinMax.size >= 6) {
            "outBoundsMinMax too small: ${outBoundsMinMax.size} < 6"
        }
        val floatCount = vertexCount * 3
        val hasUvTriangles = indices.size >= 3 &&
            positions.size >= floatCount &&
            uvs.size >= vertexCount * 2
        var tangents: FloatArray? = null
        var bitangents: FloatArray? = null
        if (hasUvTriangles) {
            val tBuf = if (tangentScratch != null && tangentScratch.size >= floatCount) {
                tangentScratch
            } else {
                FloatArray(floatCount)
            }
            val bBuf = if (bitangentScratch != null && bitangentScratch.size >= floatCount) {
                bitangentScratch
            } else {
                FloatArray(floatCount)
            }
            tBuf.fill(0f, 0, floatCount)
            bBuf.fill(0f, 0, floatCount)
            var sawDegenerateUv = false
            var t = 0
            while (t + 2 < indices.size) {
                val i0 = indices[t]
                val i1 = indices[t + 1]
                val i2 = indices[t + 2]
                t += 3
                if (i0 < 0 || i0 >= vertexCount || i1 < 0 || i1 >= vertexCount || i2 < 0 || i2 >= vertexCount) {
                    continue
                }
                val p0 = i0 * 3
                val p1 = i1 * 3
                val p2 = i2 * 3
                val e1x = positions[p1] - positions[p0]
                val e1y = positions[p1 + 1] - positions[p0 + 1]
                val e1z = positions[p1 + 2] - positions[p0 + 2]
                val e2x = positions[p2] - positions[p0]
                val e2y = positions[p2 + 1] - positions[p0 + 1]
                val e2z = positions[p2 + 2] - positions[p0 + 2]

                val uv0 = i0 * 2
                val uv1 = i1 * 2
                val uv2 = i2 * 2
                val du1 = uvs[uv1] - uvs[uv0]
                val dv1 = uvs[uv1 + 1] - uvs[uv0 + 1]
                val du2 = uvs[uv2] - uvs[uv0]
                val dv2 = uvs[uv2 + 1] - uvs[uv0 + 1]

                val det = du1 * dv2 - du2 * dv1
                if (!det.isFinite() || abs(det) <= 1e-12f) {
                    sawDegenerateUv = true
                    continue
                }
                val invDet = 1f / det
                val tx = (dv2 * e1x - dv1 * e2x) * invDet
                val ty = (dv2 * e1y - dv1 * e2y) * invDet
                val tz = (dv2 * e1z - dv1 * e2z) * invDet
                val bx = (-du2 * e1x + du1 * e2x) * invDet
                val by = (-du2 * e1y + du1 * e2y) * invDet
                val bz = (-du2 * e1z + du1 * e2z) * invDet

                tBuf[p0] += tx
                tBuf[p0 + 1] += ty
                tBuf[p0 + 2] += tz
                tBuf[p1] += tx
                tBuf[p1 + 1] += ty
                tBuf[p1 + 2] += tz
                tBuf[p2] += tx
                tBuf[p2 + 1] += ty
                tBuf[p2 + 2] += tz

                bBuf[p0] += bx
                bBuf[p0 + 1] += by
                bBuf[p0 + 2] += bz
                bBuf[p1] += bx
                bBuf[p1 + 1] += by
                bBuf[p1 + 2] += bz
                bBuf[p2] += bx
                bBuf[p2 + 1] += by
                bBuf[p2 + 2] += bz
            }
            if (sawDegenerateUv) {
                var dt = 0
                while (dt + 2 < indices.size) {
                    val i0 = indices[dt]
                    val i1 = indices[dt + 1]
                    val i2 = indices[dt + 2]
                    dt += 3
                    if (i0 < 0 || i0 >= vertexCount || i1 < 0 || i1 >= vertexCount || i2 < 0 || i2 >= vertexCount) {
                        continue
                    }
                    val p0 = i0 * 3
                    val p1 = i1 * 3
                    val p2 = i2 * 3
                    val has0 = tBuf[p0] != 0f || tBuf[p0 + 1] != 0f || tBuf[p0 + 2] != 0f
                    val has1 = tBuf[p1] != 0f || tBuf[p1 + 1] != 0f || tBuf[p1 + 2] != 0f
                    val has2 = tBuf[p2] != 0f || tBuf[p2 + 1] != 0f || tBuf[p2 + 2] != 0f
                    val src = when {
                        has0 -> p0
                        has1 -> p1
                        has2 -> p2
                        else -> -1
                    }
                    if (src < 0) continue
                    if (!has0) {
                        tBuf[p0] = tBuf[src]
                        tBuf[p0 + 1] = tBuf[src + 1]
                        tBuf[p0 + 2] = tBuf[src + 2]
                        bBuf[p0] = bBuf[src]
                        bBuf[p0 + 1] = bBuf[src + 1]
                        bBuf[p0 + 2] = bBuf[src + 2]
                    }
                    if (!has1) {
                        tBuf[p1] = tBuf[src]
                        tBuf[p1 + 1] = tBuf[src + 1]
                        tBuf[p1 + 2] = tBuf[src + 2]
                        bBuf[p1] = bBuf[src]
                        bBuf[p1 + 1] = bBuf[src + 1]
                        bBuf[p1 + 2] = bBuf[src + 2]
                    }
                    if (!has2) {
                        tBuf[p2] = tBuf[src]
                        tBuf[p2 + 1] = tBuf[src + 1]
                        tBuf[p2 + 2] = tBuf[src + 2]
                        bBuf[p2] = bBuf[src]
                        bBuf[p2 + 1] = bBuf[src + 1]
                        bBuf[p2 + 2] = bBuf[src + 2]
                    }
                }
            }
            tangents = tBuf
            bitangents = bBuf
        }

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (i in 0 until vertexCount) {
            val p3 = i * 3
            val x = positions[p3]
            val y = positions[p3 + 1]
            val z = positions[p3 + 2]
            out.putFloat(x).putFloat(y).putFloat(z)
            val nxIn = if (p3 + 2 < normals.size) normals[p3] else 0f
            val nyIn = if (p3 + 2 < normals.size) normals[p3 + 1] else 0f
            val nzIn = if (p3 + 2 < normals.size) normals[p3 + 2] else 1f
            if (tangents != null && bitangents != null) {
                val txIn = tangents[p3]
                val tyIn = tangents[p3 + 1]
                val tzIn = tangents[p3 + 2]
                val nLenSq = nxIn * nxIn + nyIn * nyIn + nzIn * nzIn
                val nx: Float
                val ny: Float
                val nz: Float
                if (nLenSq.isFinite() && nLenSq > 1e-12f) {
                    val invN = 1f / sqrt(nLenSq)
                    nx = nxIn * invN
                    ny = nyIn * invN
                    nz = nzIn * invN
                } else {
                    nx = 0f
                    ny = 0f
                    nz = 1f
                }
                val nDotT = nx * txIn + ny * tyIn + nz * tzIn
                val otx = txIn - nx * nDotT
                val oty = tyIn - ny * nDotT
                val otz = tzIn - nz * nDotT
                val tLenSq = otx * otx + oty * oty + otz * otz
                if (tLenSq.isFinite() && tLenSq > 1e-12f) {
                    val invT = 1f / sqrt(tLenSq)
                    val tx = otx * invT
                    val ty = oty * invT
                    val tz = otz * invT
                    val cx = ny * tz - nz * ty
                    val cy = nz * tx - nx * tz
                    val cz = nx * ty - ny * tx
                    val handedness = if (cx * bitangents[p3] + cy * bitangents[p3 + 1] + cz * bitangents[p3 + 2] < 0f) {
                        -1f
                    } else {
                        1f
                    }
                    packOrthonormalTbnToShort4(nx, ny, nz, tx, ty, tz, handedness, out)
                } else {
                    packNormalToTangentQuatShort4(nx, ny, nz, out)
                }
            } else {
                packNormalToTangentQuatShort4(nxIn, nyIn, nzIn, out)
            }
            val u2 = i * 2
            val u = if (u2 + 1 < uvs.size) uvs[u2] else 0f
            val v = if (u2 + 1 < uvs.size) uvs[u2 + 1] else 0f
            putUvFloat2(out, u, v)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
        }
        outBoundsMinMax[0] = minX
        outBoundsMinMax[1] = minY
        outBoundsMinMax[2] = minZ
        outBoundsMinMax[3] = maxX
        outBoundsMinMax[4] = maxY
        outBoundsMinMax[5] = maxZ
    }

    /**
     * Pack dynamic (CPU-skinned or flex) vertex positions, pure-Kotlin UV-aligned tangent-frame
     * quaternions, and UVs directly into [out] without JNI `SurfaceOrientation` or direct buffer
     * allocations.
     */
    internal fun packDynamicVerticesInto(
        f: MeshFace,
        out: ByteBuffer,
        tangentScratch: FloatArray? = null,
        bitangentScratch: FloatArray? = null,
    ): Pair<FloatArray, FloatArray> {
        val bounds = FloatArray(6)
        packDynamicVerticesInto(
            f.vertexCount,
            f.positions,
            f.normals,
            f.uvs,
            f.indices,
            out,
            bounds,
            tangentScratch,
            bitangentScratch,
        )
        val minX = bounds[0]
        val minY = bounds[1]
        val minZ = bounds[2]
        val maxX = bounds[3]
        val maxY = bounds[4]
        val maxZ = bounds[5]
        val c = floatArrayOf((minX + maxX) / 2f, (minY + maxY) / 2f, (minZ + maxZ) / 2f)
        val h = floatArrayOf(
            ((maxX - minX) / 2f).coerceAtLeast(1e-4f),
            ((maxY - minY) / 2f).coerceAtLeast(1e-4f),
            ((maxZ - minZ) / 2f).coerceAtLeast(1e-4f),
        )
        return c to h
    }

    /**
     * Re-upload skinned or flex vertex arrays directly into an existing [GpuFace] and write
     * `[minX, minY, minZ, maxX, maxY, maxZ]` into [outBoundsMinMax] without allocating `MeshFace`,
     * `FloatArray(3)`, `Pair`, or `Box`.
     */
    fun updateVertices(
        engine: Engine,
        gpuFace: GpuFace,
        vertexCount: Int,
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray,
        outBoundsMinMax: FloatArray,
    ): Boolean {
        if (vertexCount != gpuFace.vertexCount || vertexCount <= 0) return false
        val data = gpuFace.nextDynamicVertexBuffer(vertexCount * STRIDE)
        val floatCount = vertexCount * 3
        packDynamicVerticesInto(
            vertexCount,
            positions,
            normals,
            uvs,
            indices,
            data,
            outBoundsMinMax,
            gpuFace.tangentScratch(floatCount),
            gpuFace.bitangentScratch(floatCount),
        )
        gpuFace.vb.setBufferAt(engine, 0, data.duplicate().order(ByteOrder.nativeOrder()))
        return true
    }

    /** Re-upload skinned or flex vertex positions and normals into an existing [GpuFace] with zero steady-state allocations or JNI tangent builds. */
    fun updateVertices(
        engine: Engine,
        gpuFace: GpuFace,
        f: MeshFace,
        @Suppress("UNUSED_PARAMETER") scratchPool: NativeBufferPool = defaultScratchPool,
    ): Box? {
        if (f.vertexCount != gpuFace.vertexCount || f.vertexCount <= 0) return null
        val data = gpuFace.nextDynamicVertexBuffer(f.vertexCount * STRIDE)
        val floatCount = f.vertexCount * 3
        val (c, h) = packDynamicVerticesInto(
            f,
            data,
            gpuFace.tangentScratch(floatCount),
            gpuFace.bitangentScratch(floatCount),
        )
        gpuFace.vb.setBufferAt(engine, 0, data.duplicate().order(ByteOrder.nativeOrder()))
        return Box(c[0], c[1], c[2], h[0], h[1], h[2])
    }

    /** Column-major 4x4 for translate * rotate(quaternion) * scale. */
    fun transform(px: Float, py: Float, pz: Float, qx: Float, qy: Float, qz: Float, qw: Float, sx: Float, sy: Float, sz: Float, out: FloatArray = FloatArray(16)): FloatArray = composeTrsMatrix(px, py, pz, qx, qy, qz, qw, sx, sy, sz, out)
}
