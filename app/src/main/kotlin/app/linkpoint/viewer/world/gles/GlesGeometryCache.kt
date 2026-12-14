package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import android.opengl.GLES30
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.NativeBufferPool
import app.linkpoint.viewer.world.shared.PackedGlesMeshFace
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GPU VBO + IBO buffers for one mesh face in the OpenGL ES renderer.
 *
 * Static faces use a 32-byte interleaved stride: `position(3f) + normal(3f) + uv(2f)`.
 * Rigged faces use a 64-byte interleaved stride: `position(3f) + normal(3f) + uv(2f) + joints(4f) + weights(4f)`.
 */
internal class GlesMeshBuffer(
    val vbo: Int,
    val ibo: Int,
    val indexCount: Int,
    val indexType: Int,
    val vertexCount: Int,
    val faceIndex: Int,
    val isRigged: Boolean,
    var boundsCenter: Vec3,
    var boundsHalfExtents: Vec3,
    val vao: Int = 0,
) {
    fun estimatedGpuBytes(): Long {
        val vertexStride = if (isRigged) GlesGeometryBuilder.RIGGED_STRIDE.toLong() else GlesGeometryBuilder.STATIC_STRIDE.toLong()
        val indexStride = if (indexType == GLES20.GL_UNSIGNED_INT) 4L else 2L
        return vertexCount.toLong().coerceAtLeast(1L) * vertexStride +
            indexCount.toLong().coerceAtLeast(0L) * indexStride
    }

    fun destroy() {
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        if (vbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (ibo != 0) GLES20.glDeleteBuffers(1, intArrayOf(ibo), 0)
    }
}

/**
 * Uploads static, dynamically updated (CPU-skinned / flex), and GPU-rigged [MeshFace]s into
 * OpenGL ES VBO/IBO pairs and handles attribute binding during draw calls.
 */
internal object GlesGeometryBuilder {
    const val STATIC_STRIDE: Int = 32 // 3f pos + 3f normal + 2f uv
    const val RIGGED_STRIDE: Int = 64 // 3f pos + 3f normal + 2f uv + 4f joints + 4f weights

    private val defaultScratchPool = NativeBufferPool(
        minSlabBytes = 4 * 1024,
        maxRetainedSlabBytes = 2 * 1024 * 1024,
        maxTotalRetainedBytes = 4L * 1024L * 1024L,
    )

    fun releaseScratchBuffers() {
        defaultScratchPool.clear()
    }

    fun packStatic(face: MeshFace, isEs3: Boolean = true): PackedGlesMeshFace? {
        val n = face.vertexCount
        if (n <= 0 || face.indices.isEmpty()) return null
        val (vertBuf, center, half) = packStaticVertices(face)
        val (idxBuf, useUint) = packIndexBuffer(face, isEs3)
        return PackedGlesMeshFace(
            faceIndex = face.faceIndex,
            vertexCount = n,
            indexCount = face.indices.size,
            isRigged = false,
            useUintIndices = useUint,
            vertexBuffer = vertBuf,
            indexBuffer = idxBuf,
            boundsCenter = center,
            boundsHalfExtents = half,
        )
    }

    fun packRigged(face: MeshFace, maxBoneIndex: Int, isEs3: Boolean = true): PackedGlesMeshFace? {
        val n = face.vertexCount
        if (n <= 0 || face.indices.isEmpty()) return null
        val data = ByteBuffer.allocateDirect(n * RIGGED_STRIDE).order(ByteOrder.nativeOrder())
        val joints = face.skinJoints
        val weights = face.skinWeights
        val clampMax = maxBoneIndex.coerceAtLeast(0)

        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        for (i in 0 until n) {
            val px = face.positions[i * 3]
            val py = face.positions[i * 3 + 1]
            val pz = face.positions[i * 3 + 2]
            val nx = face.normals.getOrElse(i * 3) { 0f }
            val ny = face.normals.getOrElse(i * 3 + 1) { 0f }
            val nz = face.normals.getOrElse(i * 3 + 2) { 1f }
            val u = face.uvs.getOrElse(i * 2) { 0f }
            val v = face.uvs.getOrElse(i * 2 + 1) { 0f }

            val base = i * 4
            val j0 = (joints?.getOrNull(base) ?: 0).coerceIn(0, clampMax).toFloat()
            val j1 = (joints?.getOrNull(base + 1) ?: 0).coerceIn(0, clampMax).toFloat()
            val j2 = (joints?.getOrNull(base + 2) ?: 0).coerceIn(0, clampMax).toFloat()
            val j3 = (joints?.getOrNull(base + 3) ?: 0).coerceIn(0, clampMax).toFloat()

            var w0 = (weights?.getOrNull(base) ?: 0f).coerceAtLeast(0f)
            var w1 = (weights?.getOrNull(base + 1) ?: 0f).coerceAtLeast(0f)
            var w2 = (weights?.getOrNull(base + 2) ?: 0f).coerceAtLeast(0f)
            var w3 = (weights?.getOrNull(base + 3) ?: 0f).coerceAtLeast(0f)
            val sum = w0 + w1 + w2 + w3
            if (sum > 1e-5f) {
                val inv = 1f / sum
                w0 *= inv; w1 *= inv; w2 *= inv; w3 *= inv
            } else {
                w0 = 1f; w1 = 0f; w2 = 0f; w3 = 0f
            }

            data.putFloat(px).putFloat(py).putFloat(pz)
            data.putFloat(nx).putFloat(ny).putFloat(nz)
            data.putFloat(u).putFloat(v)
            data.putFloat(j0).putFloat(j1).putFloat(j2).putFloat(j3)
            data.putFloat(w0).putFloat(w1).putFloat(w2).putFloat(w3)

            if (px < minX) minX = px; if (py < minY) minY = py; if (pz < minZ) minZ = pz
            if (px > maxX) maxX = px; if (py > maxY) maxY = py; if (pz > maxZ) maxZ = pz
        }
        data.flip()

        val (idxBuf, useUint) = packIndexBuffer(face, isEs3)
        val center = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val half = Vec3(
            ((maxX - minX) * 0.5f + 0.5f).coerceAtLeast(1.0f),
            ((maxY - minY) * 0.5f + 0.5f).coerceAtLeast(1.0f),
            ((maxZ - minZ) * 0.5f + 1.2f).coerceAtLeast(1.2f),
        )
        return PackedGlesMeshFace(
            faceIndex = face.faceIndex,
            vertexCount = n,
            indexCount = face.indices.size,
            isRigged = true,
            useUintIndices = useUint,
            vertexBuffer = data,
            indexBuffer = idxBuf,
            boundsCenter = center,
            boundsHalfExtents = half,
        )
    }

    fun uploadPacked(
        packed: PackedGlesMeshFace,
        dynamicUsage: Boolean = false,
        isEs3: Boolean = packed.useUintIndices,
    ): GlesMeshBuffer? {
        val usage = if (dynamicUsage) GLES20.GL_DYNAMIC_DRAW else GLES20.GL_STATIC_DRAW
        val vbo = createBuffer(
            GLES20.GL_ARRAY_BUFFER,
            packed.vertexBuffer.duplicate().order(ByteOrder.nativeOrder()),
            usage,
        )
        if (vbo == 0) return null
        val ibo = createBuffer(
            GLES20.GL_ELEMENT_ARRAY_BUFFER,
            packed.indexBuffer.duplicate().order(ByteOrder.nativeOrder()),
            GLES20.GL_STATIC_DRAW,
        )
        if (ibo == 0) {
            GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
            return null
        }
        val vao = if (isEs3) createVao(vbo, ibo, packed.isRigged) else 0
        return GlesMeshBuffer(
            vbo = vbo,
            ibo = ibo,
            indexCount = packed.indexCount,
            indexType = if (packed.useUintIndices) GLES20.GL_UNSIGNED_INT else GLES20.GL_UNSIGNED_SHORT,
            vertexCount = packed.vertexCount,
            faceIndex = packed.faceIndex,
            isRigged = packed.isRigged,
            boundsCenter = packed.boundsCenter,
            boundsHalfExtents = packed.boundsHalfExtents,
            vao = vao,
        )
    }

    fun uploadStatic(
        face: MeshFace,
        dynamicUsage: Boolean = false,
        isEs3: Boolean = true,
        scratchPool: NativeBufferPool? = null,
    ): GlesMeshBuffer? {
        if (scratchPool == null) {
            return packStatic(face, isEs3)?.let { uploadPacked(it, dynamicUsage = dynamicUsage, isEs3 = isEs3) }
        }
        val n = face.vertexCount
        if (n <= 0 || face.indices.isEmpty()) return null
        val useUint = isEs3 && n > 65535
        val vertBytes = n * STATIC_STRIDE
        val idxBytes = face.indices.size * if (useUint) 4 else 2
        val vertBuf = scratchPool.acquire(vertBytes)
        val idxBuf = scratchPool.acquire(idxBytes)
        return try {
            val (center, half) = packStaticVerticesInto(face, vertBuf)
            fillIndexBuffer(face, useUint, idxBuf)
            val usage = if (dynamicUsage) GLES20.GL_DYNAMIC_DRAW else GLES20.GL_STATIC_DRAW
            val vbo = createBuffer(GLES20.GL_ARRAY_BUFFER, vertBuf, usage)
            if (vbo == 0) return null
            val ibo = createBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, idxBuf, GLES20.GL_STATIC_DRAW)
            if (ibo == 0) {
                GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
                return null
            }
            val vao = if (isEs3) createVao(vbo, ibo, isRigged = false) else 0
            GlesMeshBuffer(
                vbo = vbo,
                ibo = ibo,
                indexCount = face.indices.size,
                indexType = if (useUint) GLES20.GL_UNSIGNED_INT else GLES20.GL_UNSIGNED_SHORT,
                vertexCount = n,
                faceIndex = face.faceIndex,
                isRigged = false,
                boundsCenter = center,
                boundsHalfExtents = half,
                vao = vao,
            )
        } finally {
            scratchPool.release(idxBuf)
            scratchPool.release(vertBuf)
        }
    }

    fun uploadRigged(
        face: MeshFace,
        maxBoneIndex: Int,
        isEs3: Boolean = true,
        scratchPool: NativeBufferPool? = null,
    ): GlesMeshBuffer? {
        if (scratchPool == null) {
            return packRigged(face, maxBoneIndex, isEs3)?.let { uploadPacked(it, dynamicUsage = false, isEs3 = isEs3) }
        }
        val n = face.vertexCount
        if (n <= 0 || face.indices.isEmpty()) return null
        val useUint = isEs3 && n > 65535
        val vertBytes = n * RIGGED_STRIDE
        val idxBytes = face.indices.size * if (useUint) 4 else 2
        val vertBuf = scratchPool.acquire(vertBytes)
        val idxBuf = scratchPool.acquire(idxBytes)
        return try {
            val (center, half) = fillRiggedVertices(face, maxBoneIndex, vertBuf)
            fillIndexBuffer(face, useUint, idxBuf)
            val vbo = createBuffer(GLES20.GL_ARRAY_BUFFER, vertBuf, GLES20.GL_STATIC_DRAW)
            if (vbo == 0) return null
            val ibo = createBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, idxBuf, GLES20.GL_STATIC_DRAW)
            if (ibo == 0) {
                GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
                return null
            }
            val vao = if (isEs3) createVao(vbo, ibo, isRigged = true) else 0
            GlesMeshBuffer(
                vbo = vbo,
                ibo = ibo,
                indexCount = face.indices.size,
                indexType = if (useUint) GLES20.GL_UNSIGNED_INT else GLES20.GL_UNSIGNED_SHORT,
                vertexCount = n,
                faceIndex = face.faceIndex,
                isRigged = true,
                boundsCenter = center,
                boundsHalfExtents = half,
                vao = vao,
            )
        } finally {
            scratchPool.release(idxBuf)
            scratchPool.release(vertBuf)
        }
    }

    /** Re-upload CPU-skinned or flex vertex positions/normals into an existing static VBO in place using a pooled staging slab. */
    fun updateStaticVertices(
        buffer: GlesMeshBuffer,
        face: MeshFace,
        scratchPool: NativeBufferPool? = defaultScratchPool,
    ): Boolean {
        if (buffer.isRigged || face.vertexCount != buffer.vertexCount || face.vertexCount <= 0) return false
        val pool = scratchPool ?: defaultScratchPool
        return pool.withScratch(face.vertexCount * STATIC_STRIDE) { vertBuf ->
            val (center, half) = packStaticVerticesInto(face, vertBuf)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer.vbo)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, vertBuf.remaining(), vertBuf)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            buffer.boundsCenter = center
            buffer.boundsHalfExtents = half
            true
        }
    }

    /** Bind [buffer]'s VAO (ES 3.0) or VBO/IBO (ES 2.0 fallback) and issue `glDrawElements`. */
    fun drawMesh(program: GlesProgram, buffer: GlesMeshBuffer) {
        if (buffer.vao != 0) {
            GLES30.glBindVertexArray(buffer.vao)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, buffer.indexCount, buffer.indexType, 0)
            GLES30.glBindVertexArray(0)
            return
        }

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer.vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, buffer.ibo)

        val stride = if (buffer.isRigged) RIGGED_STRIDE else STATIC_STRIDE
        val locPos = program.attrib("aPosition")
        val locNrm = program.attrib("aNormal")
        val locUv = program.attrib("aUv")
        val locJoints = if (buffer.isRigged) program.attrib("aJoints") else -1
        val locWeights = if (buffer.isRigged) program.attrib("aWeights") else -1

        if (locPos >= 0) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, stride, 0)
        }
        if (locNrm >= 0) {
            GLES20.glEnableVertexAttribArray(locNrm)
            GLES20.glVertexAttribPointer(locNrm, 3, GLES20.GL_FLOAT, false, stride, 12)
        }
        if (locUv >= 0) {
            GLES20.glEnableVertexAttribArray(locUv)
            GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, stride, 24)
        }
        if (locJoints >= 0) {
            GLES20.glEnableVertexAttribArray(locJoints)
            GLES20.glVertexAttribPointer(locJoints, 4, GLES20.GL_FLOAT, false, stride, 32)
        }
        if (locWeights >= 0) {
            GLES20.glEnableVertexAttribArray(locWeights)
            GLES20.glVertexAttribPointer(locWeights, 4, GLES20.GL_FLOAT, false, stride, 48)
        }

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, buffer.indexCount, buffer.indexType, 0)

        if (locWeights >= 0) GLES20.glDisableVertexAttribArray(locWeights)
        if (locJoints >= 0) GLES20.glDisableVertexAttribArray(locJoints)
        if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
        if (locNrm >= 0) GLES20.glDisableVertexAttribArray(locNrm)
        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun createVao(vbo: Int, ibo: Int, isRigged: Boolean): Int {
        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        val vao = vaos[0]
        if (vao == 0) return 0
        val stride = if (isRigged) RIGGED_STRIDE else STATIC_STRIDE
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)

        GLES20.glEnableVertexAttribArray(GlesShaderCatalog.ATTR_POSITION)
        GLES20.glVertexAttribPointer(GlesShaderCatalog.ATTR_POSITION, 3, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(GlesShaderCatalog.ATTR_NORMAL)
        GLES20.glVertexAttribPointer(GlesShaderCatalog.ATTR_NORMAL, 3, GLES20.GL_FLOAT, false, stride, 12)
        GLES20.glEnableVertexAttribArray(GlesShaderCatalog.ATTR_UV)
        GLES20.glVertexAttribPointer(GlesShaderCatalog.ATTR_UV, 2, GLES20.GL_FLOAT, false, stride, 24)
        if (isRigged) {
            GLES20.glEnableVertexAttribArray(GlesShaderCatalog.ATTR_JOINTS)
            GLES20.glVertexAttribPointer(GlesShaderCatalog.ATTR_JOINTS, 4, GLES20.GL_FLOAT, false, stride, 32)
            GLES20.glEnableVertexAttribArray(GlesShaderCatalog.ATTR_WEIGHTS)
            GLES20.glVertexAttribPointer(GlesShaderCatalog.ATTR_WEIGHTS, 4, GLES20.GL_FLOAT, false, stride, 48)
        }

        // Unbind VAO BEFORE unbinding GL_ELEMENT_ARRAY_BUFFER so the VAO retains the IBO attachment.
        GLES30.glBindVertexArray(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        return vao
    }

    internal fun packStaticVerticesInto(face: MeshFace, out: ByteBuffer): Pair<Vec3, Vec3> {
        val n = face.vertexCount
        out.clear()
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val px = face.positions[i * 3]
            val py = face.positions[i * 3 + 1]
            val pz = face.positions[i * 3 + 2]
            val nx = face.normals.getOrElse(i * 3) { 0f }
            val ny = face.normals.getOrElse(i * 3 + 1) { 0f }
            val nz = face.normals.getOrElse(i * 3 + 2) { 1f }
            val u = face.uvs.getOrElse(i * 2) { 0f }
            val v = face.uvs.getOrElse(i * 2 + 1) { 0f }
            out.putFloat(px).putFloat(py).putFloat(pz)
            out.putFloat(nx).putFloat(ny).putFloat(nz)
            out.putFloat(u).putFloat(v)
            if (px < minX) minX = px; if (py < minY) minY = py; if (pz < minZ) minZ = pz
            if (px > maxX) maxX = px; if (py > maxY) maxY = py; if (pz > maxZ) maxZ = pz
        }
        out.flip()
        val center = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val half = Vec3(
            ((maxX - minX) * 0.5f).coerceAtLeast(1e-4f),
            ((maxY - minY) * 0.5f).coerceAtLeast(1e-4f),
            ((maxZ - minZ) * 0.5f).coerceAtLeast(1e-4f),
        )
        return center to half
    }

    private fun packStaticVertices(face: MeshFace): Triple<ByteBuffer, Vec3, Vec3> {
        val n = face.vertexCount
        val data = ByteBuffer.allocateDirect(n * STATIC_STRIDE).order(ByteOrder.nativeOrder())
        val (center, half) = packStaticVerticesInto(face, data)
        return Triple(data, center, half)
    }

    private fun fillRiggedVertices(face: MeshFace, maxBoneIndex: Int, data: ByteBuffer): Pair<Vec3, Vec3> {
        val n = face.vertexCount
        val joints = face.skinJoints
        val weights = face.skinWeights
        val clampMax = maxBoneIndex.coerceAtLeast(0)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val px = face.positions[i * 3]
            val py = face.positions[i * 3 + 1]
            val pz = face.positions[i * 3 + 2]
            val nx = face.normals.getOrElse(i * 3) { 0f }
            val ny = face.normals.getOrElse(i * 3 + 1) { 0f }
            val nz = face.normals.getOrElse(i * 3 + 2) { 1f }
            val u = face.uvs.getOrElse(i * 2) { 0f }
            val v = face.uvs.getOrElse(i * 2 + 1) { 0f }

            val base = i * 4
            val j0 = (joints?.getOrNull(base) ?: 0).coerceIn(0, clampMax).toFloat()
            val j1 = (joints?.getOrNull(base + 1) ?: 0).coerceIn(0, clampMax).toFloat()
            val j2 = (joints?.getOrNull(base + 2) ?: 0).coerceIn(0, clampMax).toFloat()
            val j3 = (joints?.getOrNull(base + 3) ?: 0).coerceIn(0, clampMax).toFloat()

            var w0 = (weights?.getOrNull(base) ?: 0f).coerceAtLeast(0f)
            var w1 = (weights?.getOrNull(base + 1) ?: 0f).coerceAtLeast(0f)
            var w2 = (weights?.getOrNull(base + 2) ?: 0f).coerceAtLeast(0f)
            var w3 = (weights?.getOrNull(base + 3) ?: 0f).coerceAtLeast(0f)
            val sum = w0 + w1 + w2 + w3
            if (sum > 1e-5f) {
                val inv = 1f / sum
                w0 *= inv; w1 *= inv; w2 *= inv; w3 *= inv
            } else {
                w0 = 1f; w1 = 0f; w2 = 0f; w3 = 0f
            }

            data.putFloat(px).putFloat(py).putFloat(pz)
            data.putFloat(nx).putFloat(ny).putFloat(nz)
            data.putFloat(u).putFloat(v)
            data.putFloat(j0).putFloat(j1).putFloat(j2).putFloat(j3)
            data.putFloat(w0).putFloat(w1).putFloat(w2).putFloat(w3)

            if (px < minX) minX = px; if (py < minY) minY = py; if (pz < minZ) minZ = pz
            if (px > maxX) maxX = px; if (py > maxY) maxY = py; if (pz > maxZ) maxZ = pz
        }
        data.flip()
        val center = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val half = Vec3(
            ((maxX - minX) * 0.5f + 0.5f).coerceAtLeast(1.0f),
            ((maxY - minY) * 0.5f + 0.5f).coerceAtLeast(1.0f),
            ((maxZ - minZ) * 0.5f + 1.2f).coerceAtLeast(1.2f),
        )
        return center to half
    }

    private fun fillIndexBuffer(face: MeshFace, useUint: Boolean, buf: ByteBuffer) {
        if (useUint) {
            for (idx in face.indices) buf.putInt(idx)
        } else {
            for (idx in face.indices) buf.putShort(idx.coerceIn(0, 65535).toShort())
        }
        buf.flip()
    }

    private fun packIndexBuffer(face: MeshFace, isEs3: Boolean): Pair<ByteBuffer, Boolean> {
        val useUint = isEs3 && face.vertexCount > 65535
        val buf = ByteBuffer.allocateDirect(face.indices.size * if (useUint) 4 else 2).order(ByteOrder.nativeOrder())
        fillIndexBuffer(face, useUint, buf)
        return buf to useUint
    }

    private fun createBuffer(target: Int, data: ByteBuffer, usage: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        val handle = ids[0]
        if (handle == 0) return 0
        GLES20.glBindBuffer(target, handle)
        GLES20.glBufferData(target, data.remaining(), data, usage)
        GLES20.glBindBuffer(target, 0)
        return handle
    }
}
