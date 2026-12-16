package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.composeTrsMatrix
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.IndexBuffer
import com.google.android.filament.SurfaceOrientation
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** GPU buffers for one face. Positions are in unit space; the entity transform scales and places them. */
class GpuFace(
    val vb: VertexBuffer,
    val ib: IndexBuffer,
    val indexCount: Int,
    val bounds: Box,
    val faceIndex: Int,
    val vertexCount: Int = 0,
    val isGpuSkinned: Boolean = false,
) {
    private var dynamicVertexBuffers: Array<ByteBuffer>? = null
    private var nextDynamicBufferIndex: Int = 0
    private var dynamicTangentScratch: FloatArray? = null
    private var dynamicBitangentScratch: FloatArray? = null

    /**
     * Alternates between two persistent native-order direct vertex buffers so Filament's
     * asynchronous `setBufferAt` uploads never race with the next frame's CPU write and
     * steady-state updates perform zero `ByteBuffer.allocateDirect` allocations.
     */
    internal fun nextDynamicVertexBuffer(byteCount: Int): ByteBuffer {
        var pair = dynamicVertexBuffers
        if (pair == null || pair[0].capacity() < byteCount) {
            pair = arrayOf(
                ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder()),
                ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder()),
            )
            dynamicVertexBuffers = pair
            nextDynamicBufferIndex = 0
        }
        val buf = pair[nextDynamicBufferIndex]
        nextDynamicBufferIndex = nextDynamicBufferIndex xor 1
        buf.clear()
        buf.limit(byteCount)
        return buf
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

    fun estimatedGpuBytes(): Long {
        val vertexStride = if (isGpuSkinned) Geometry.STRIDE + 20L else Geometry.STRIDE.toLong()
        val indexStride = if (vertexCount > 65535) 4L else 2L
        return vertexCount.toLong().coerceAtLeast(1L) * vertexStride +
            indexCount.toLong().coerceAtLeast(0L) * indexStride
    }

    fun destroy(engine: Engine) {
        dynamicVertexBuffers = null
        dynamicTangentScratch = null
        dynamicBitangentScratch = null
        engine.destroyVertexBuffer(vb)
        engine.destroyIndexBuffer(ib)
    }
}

object Geometry {
    internal const val STRIDE = 12 + 8 + 8 // position, tangent frame quaternion (4 x int16), uv
    private const val SKIN_STRIDE = 4 + 16 // BONE_INDICES (4 x ubyte) + BONE_WEIGHTS (4 x float32)
    private const val QUAT_SHORT_SCALE = 32767f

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
        val flipWinding = (Integer.bitCount(mask) and 1) == 1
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

    /** Release retained fallback native scratch slabs when tearing down the renderer. */
    fun releaseScratchBuffers() {
        defaultScratchPool.clear()
    }

    private fun packVertices(
        f: MeshFace,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): Triple<ByteBuffer, FloatArray, FloatArray> {
        val n = f.vertexCount
        val quats = scratchPool.acquire(n * 4 * 2)
        val normals = scratchPool.acquire(n * 12)
        var posBuf: ByteBuffer? = null
        var uvBuf: ByteBuffer? = null
        var triBuf: ByteBuffer? = null
        try {
            normals.asFloatBuffer().put(f.normals, 0, minOf(f.normals.size, n * 3))
            val so = run {
                val triCount = f.indices.size / 3
                if (triCount > 0 && f.uvs.size >= n * 2 && f.positions.size >= n * 3) {
                    val p = scratchPool.acquire(n * 12).also { posBuf = it }
                    p.asFloatBuffer().put(f.positions, 0, n * 3)
                    val u = scratchPool.acquire(n * 8).also { uvBuf = it }
                    u.asFloatBuffer().put(f.uvs, 0, n * 2)
                    val t = scratchPool.acquire(triCount * 12).also { triBuf = it }
                    t.asIntBuffer().put(f.indices, 0, triCount * 3)
                    runCatching<SurfaceOrientation> {
                        SurfaceOrientation.Builder()
                            .vertexCount(n)
                            .normals(normals.asFloatBuffer())
                            .positions(p.asFloatBuffer())
                            .uvs(u.asFloatBuffer())
                            .triangleCount(triCount)
                            .triangles_uint32(t.asIntBuffer())
                            .build()
                    }.getOrNull()
                } else {
                    null
                }
            } ?: SurfaceOrientation.Builder().vertexCount(n).normals(normals.asFloatBuffer()).build()
            so.getQuatsAsShort(quats.asShortBuffer())
            so.destroy()

            val data = ByteBuffer.allocateDirect(n * STRIDE).order(ByteOrder.nativeOrder())
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (i in 0 until n) {
                val x = f.positions[i * 3]
                val y = f.positions[i * 3 + 1]
                val z = f.positions[i * 3 + 2]
                data.putFloat(x).putFloat(y).putFloat(z)
                data.putShort(quats.getShort(i * 8)).putShort(quats.getShort(i * 8 + 2)).putShort(quats.getShort(i * 8 + 4)).putShort(quats.getShort(i * 8 + 6))
                data.putFloat(f.uvs[i * 2]).putFloat(f.uvs[i * 2 + 1])
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (z < minZ) minZ = z
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
            }
            data.flip()
            val c = floatArrayOf((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2)
            val h = floatArrayOf(((maxX - minX) / 2).coerceAtLeast(1e-4f), ((maxY - minY) / 2).coerceAtLeast(1e-4f), ((maxZ - minZ) / 2).coerceAtLeast(1e-4f))
            return Triple(data, c, h)
        } finally {
            scratchPool.release(triBuf)
            scratchPool.release(uvBuf)
            scratchPool.release(posBuf)
            scratchPool.release(normals)
            scratchPool.release(quats)
        }
    }

    private fun packIndexBuffer(f: MeshFace): Pair<ByteBuffer, Boolean> {
        val big = f.vertexCount > 65535
        val ibData = ByteBuffer.allocateDirect(f.indices.size * if (big) 4 else 2).order(ByteOrder.nativeOrder())
        if (big) for (i in f.indices) ibData.putInt(i) else for (i in f.indices) ibData.putShort(i.toShort())
        ibData.flip()
        return ibData to big
    }

    /** Pack a static [MeshFace] into reusable direct buffers for Filament (and shared pool retention). */
    fun packStaticFace(
        f: MeshFace,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): PackedFilamentMeshFace {
        val (data, c, h) = packVertices(f, scratchPool)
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

    /** Pack a bind-pose rigged [MeshFace] into reusable direct buffers for Filament GPU skinning. */
    fun packRiggedFace(
        f: MeshFace,
        maxBoneIndex: Int,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): PackedFilamentMeshFace {
        val n = f.vertexCount
        val (data, c, h) = packVertices(f, scratchPool)
        val joints = f.skinJoints
        val weights = f.skinWeights
        val skinData = ByteBuffer.allocateDirect(n * SKIN_STRIDE).order(ByteOrder.nativeOrder())
        val clampMax = maxBoneIndex.coerceIn(0, 255)
        for (i in 0 until n) {
            val base = i * 4
            val j0 = (joints?.getOrNull(base) ?: 0).coerceIn(0, clampMax)
            val j1 = (joints?.getOrNull(base + 1) ?: 0).coerceIn(0, clampMax)
            val j2 = (joints?.getOrNull(base + 2) ?: 0).coerceIn(0, clampMax)
            val j3 = (joints?.getOrNull(base + 3) ?: 0).coerceIn(0, clampMax)
            var w0 = (weights?.getOrNull(base) ?: 0f).coerceAtLeast(0f)
            var w1 = (weights?.getOrNull(base + 1) ?: 0f).coerceAtLeast(0f)
            var w2 = (weights?.getOrNull(base + 2) ?: 0f).coerceAtLeast(0f)
            var w3 = (weights?.getOrNull(base + 3) ?: 0f).coerceAtLeast(0f)
            val sum = w0 + w1 + w2 + w3
            if (sum > 1e-5f) {
                val inv = 1f / sum
                w0 *= inv
                w1 *= inv
                w2 *= inv
                w3 *= inv
            } else {
                w0 = 1f
                w1 = 0f
                w2 = 0f
                w3 = 0f
            }
            skinData.put(j0.toByte()).put(j1.toByte()).put(j2.toByte()).put(j3.toByte())
            skinData.putFloat(w0).putFloat(w1).putFloat(w2).putFloat(w3)
        }
        skinData.flip()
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

    /** Upload a pre-packed [PackedFilamentMeshFace] directly into Filament GPU buffers. */
    fun uploadPacked(engine: Engine, packed: PackedFilamentMeshFace): GpuFace {
        val vbBuilder = VertexBuffer.Builder()
            .bufferCount(if (packed.isGpuSkinned) 2 else 1)
            .vertexCount(packed.vertexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, STRIDE)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 0, VertexBuffer.AttributeType.SHORT4, 12, STRIDE)
            .normalized(VertexBuffer.VertexAttribute.TANGENTS)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 20, STRIDE)
        if (packed.isGpuSkinned) {
            vbBuilder
                .attribute(VertexBuffer.VertexAttribute.BONE_INDICES, 1, VertexBuffer.AttributeType.UBYTE4, 0, SKIN_STRIDE)
                .attribute(VertexBuffer.VertexAttribute.BONE_WEIGHTS, 1, VertexBuffer.AttributeType.FLOAT4, 4, SKIN_STRIDE)
        }
        val vb = vbBuilder.build(engine)
        vb.setBufferAt(engine, 0, packed.vertexBuffer.duplicate().order(ByteOrder.nativeOrder()))
        val skin = packed.skinBuffer
        if (packed.isGpuSkinned && skin != null) {
            vb.setBufferAt(engine, 1, skin.duplicate().order(ByteOrder.nativeOrder()))
        }
        val ib = IndexBuffer.Builder()
            .indexCount(packed.indexCount)
            .bufferType(if (packed.useUintIndices) IndexBuffer.Builder.IndexType.UINT else IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        ib.setBuffer(engine, packed.indexBuffer.duplicate().order(ByteOrder.nativeOrder()))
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
        )
    }

    /** Upload a face with an interleaved vertex layout of position, tangent-frame quaternion and UV. */
    fun upload(
        engine: Engine,
        f: MeshFace,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): GpuFace = uploadPacked(engine, packStaticFace(f, scratchPool))

    /**
     * Upload a static bind-pose rigged face with GPU `BONE_INDICES` (`UBYTE4`) and `BONE_WEIGHTS`
     * (`FLOAT4`) attributes so Filament skins vertices directly in the vertex shader via
     * `RenderableManager.setBonesAsMatrices(...)` with zero per-frame CPU vertex copies.
     */
    fun uploadRigged(
        engine: Engine,
        f: MeshFace,
        maxBoneIndex: Int,
        scratchPool: NativeBufferPool = defaultScratchPool,
    ): GpuFace = uploadPacked(engine, packRiggedFace(f, maxBoneIndex, scratchPool))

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
                if (!det.isFinite() || abs(det) <= 1e-12f) continue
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
            tangents = tBuf
            bitangents = bBuf
        }

        out.clear()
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
            out.putFloat(u).putFloat(v)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
        }
        out.flip()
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
