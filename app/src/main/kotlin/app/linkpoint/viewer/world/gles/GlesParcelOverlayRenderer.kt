package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.parcel.ParcelOverlayGeometry
import app.linkpoint.core.parcel.ParcelOverlayGrid
import app.linkpoint.core.parcel.ParcelOverlayLayer
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cached OpenGL ES renderer for 3D terrain-draped parcel property lines, land ownership tints,
 * and 40m vertical ban-line fences.
 *
 * Rebuilds CPU geometry and re-uploads VBO/IBO buffers only when the parcel overlay version,
 * terrain heightmap version, toggle flags, or quantized avatar cell (for proximity/collision ban
 * lines) changes — never per rendered frame.
 */
internal class GlesParcelOverlayRenderer {

    private data class CacheKey(
        val overlayVersion: Int,
        val terrainVersion: Int,
        val showPropertyLines: Boolean,
        val showLandOwners: Boolean,
        val banLineMode: BanLineMode,
        val avatarCellX: Int,
        val avatarCellY: Int,
    )

    private class UploadedLayer(
        val vbo: Int,
        val ibo: Int,
        val indexCount: Int,
    )

    private var cachedKey: CacheKey? = null
    private val uploadedLayers = ArrayList<UploadedLayer>()

    fun syncAndDraw(
        program: GlesProgram?,
        viewProj: FloatArray,
        whiteTextureId: Int,
        overlay: ParcelOverlayGrid,
        heightmap: Heightmap,
        showPropertyLines: Boolean,
        showLandOwners: Boolean,
        banLineMode: BanLineMode,
        avatarPos: Vec3?,
        linearOutput: Boolean,
    ) {
        if (program == null) return
        if (!showPropertyLines && !showLandOwners && banLineMode == BanLineMode.HIDE) {
            if (uploadedLayers.isNotEmpty() || cachedKey != null) {
                clearGpuLayers()
                cachedKey = null
            }
            return
        }

        val trackAvatarCell = banLineMode != BanLineMode.HIDE && avatarPos != null && overlay.hasAnyRestrictedCells
        val cellX = if (trackAvatarCell) {
            ParcelOverlayGeometry.quantizeAvatarCoord(avatarPos.x, banLineMode)
        } else {
            -1
        }
        val cellY = if (trackAvatarCell) {
            ParcelOverlayGeometry.quantizeAvatarCoord(avatarPos.y, banLineMode)
        } else {
            -1
        }
        val nextKey = CacheKey(
            overlayVersion = overlay.version,
            terrainVersion = heightmap.version,
            showPropertyLines = showPropertyLines,
            showLandOwners = showLandOwners,
            banLineMode = banLineMode,
            avatarCellX = cellX,
            avatarCellY = cellY,
        )
        if (nextKey != cachedKey) {
            rebuildGpuLayers(overlay, heightmap, showPropertyLines, showLandOwners, banLineMode, avatarPos)
            cachedKey = nextKey
        }

        if (uploadedLayers.isEmpty()) return

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        program.use()
        if (!program.usesFrameUbo) {
            val vpLoc = program.uniform("uViewProj")
            if (vpLoc >= 0) GLES20.glUniformMatrix4fv(vpLoc, 1, false, viewProj, 0)
            val bloomLoc = program.uniform("uBloomStrength")
            if (bloomLoc >= 0) GLES20.glUniform1f(bloomLoc, 0f)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, whiteTextureId)
        GLES20.glUniform1i(program.uniform("uTex"), 0)
        val flipLoc = program.uniform("uTexFlipY")
        if (flipLoc >= 0) GLES20.glUniform1f(flipLoc, 0f)
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)

        val locPos = program.attrib("aPosition")
        val locCol = program.attrib("aColor")
        val locUv = program.attrib("aUv")
        val locParams = program.attrib("aParticleParams")
        if (locPos >= 0) GLES20.glEnableVertexAttribArray(locPos)
        if (locCol >= 0) GLES20.glEnableVertexAttribArray(locCol)
        if (locUv >= 0) GLES20.glEnableVertexAttribArray(locUv)
        if (locParams >= 0) {
            GLES20.glDisableVertexAttribArray(locParams)
            GLES20.glVertexAttrib2f(locParams, 0f, 1f)
        }

        for (layer in uploadedLayers) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, layer.vbo)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, layer.ibo)
            if (locPos >= 0) GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 0)
            if (locCol >= 0) GLES20.glVertexAttribPointer(locCol, 4, GLES20.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 12)
            if (locUv >= 0) GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 28)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, layer.indexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        }

        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
        if (locCol >= 0) GLES20.glDisableVertexAttribArray(locCol)
        if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun rebuildGpuLayers(
        overlay: ParcelOverlayGrid,
        heightmap: Heightmap,
        showPropertyLines: Boolean,
        showLandOwners: Boolean,
        banLineMode: BanLineMode,
        avatarPos: Vec3?,
    ) {
        clearGpuLayers()
        val meshSet = ParcelOverlayGeometry.build(
            snapshot = overlay.snapshot(),
            heightmap = heightmap,
            showPropertyLines = showPropertyLines,
            showLandOwners = showLandOwners,
            banLineMode = banLineMode,
            avatarPos = avatarPos,
        )
        for (layer in meshSet.allLayers()) {
            uploadLayer(layer)?.let { uploadedLayers.add(it) }
        }
    }

    private fun uploadLayer(layer: ParcelOverlayLayer): UploadedLayer? {
        val face = layer.face
        val vertCount = face.vertexCount
        val idxCount = face.indices.size
        if (vertCount <= 0 || idxCount <= 0 || vertCount > 65535) return null

        val r = layer.color[0]
        val g = layer.color[1]
        val b = layer.color[2]
        val a = layer.color[3]

        val vBuf = ByteBuffer.allocateDirect(vertCount * VERTEX_STRIDE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        for (i in 0 until vertCount) {
            val p = i * 3
            val t = i * 2
            val _ = vBuf.put(face.positions[p])
            val _ = vBuf.put(face.positions[p + 1])
            val _ = vBuf.put(face.positions[p + 2])
            val _ = vBuf.put(r)
            val _ = vBuf.put(g)
            val _ = vBuf.put(b)
            val _ = vBuf.put(a)
            val _ = vBuf.put(face.uvs[t])
            val _ = vBuf.put(face.uvs[t + 1])
        }
        vBuf.position(0)

        val iBuf = ByteBuffer.allocateDirect(idxCount * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        for (i in 0 until idxCount) {
            val _ = iBuf.put(face.indices[i].toShort())
        }
        iBuf.position(0)

        val handles = IntArray(2)
        GLES20.glGenBuffers(2, handles, 0)
        val vbo = handles[0]
        val ibo = handles[1]
        if (vbo == 0 || ibo == 0) {
            GLES20.glDeleteBuffers(2, handles, 0)
            return null
        }

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertCount * VERTEX_STRIDE_BYTES, vBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idxCount * 2, iBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)

        return UploadedLayer(vbo = vbo, ibo = ibo, indexCount = idxCount)
    }

    private fun clearGpuLayers() {
        if (uploadedLayers.isEmpty()) return
        val handles = IntArray(uploadedLayers.size * 2)
        for (i in uploadedLayers.indices) {
            handles[i * 2] = uploadedLayers[i].vbo
            handles[i * 2 + 1] = uploadedLayers[i].ibo
        }
        GLES20.glDeleteBuffers(handles.size, handles, 0)
        uploadedLayers.clear()
    }

    fun destroy() {
        clearGpuLayers()
        cachedKey = null
    }

    fun resetAfterContextLoss() {
        uploadedLayers.clear()
        cachedKey = null
    }

    private companion object {
        // 3 pos + 4 color + 2 uv = 9 floats = 36 bytes (matches GlesShaderProgramId.PARTICLE).
        const val VERTEX_STRIDE_BYTES = 9 * 4
    }
}
