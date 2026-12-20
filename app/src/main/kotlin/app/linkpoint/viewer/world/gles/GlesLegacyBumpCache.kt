package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Per-renderer OpenGL ES cache of tangent-space normal maps for legacy Second Life
 * `FaceAppearance.bumpiness` presets (`1..17`):
 * - Presets `3..17` (Woodgrain..Weave) are generated lazily once per GL context lifecycle as small
 *   tileable 64x64 `GL_RGBA` textures (<= 240 KB total across all 15 presets).
 * - Presets `1` (`BRIGHTNESS`) and `2` (`DARKNESS`) are derived asynchronously on background
 *   decode workers via [GlesTextureCache] / `TextureFetcher` at `<= 128 px` and uploaded as
 *   top-down normal mip chains managed by `SharedTextureCacheCoordinator`.
 */
internal class GlesLegacyBumpCache(
    private val uploadNormalTexture: (TextureData) -> Entry? = ::uploadRgba8NormalGl,
    private val deleteGlTextures: (IntArray) -> Unit = ::deleteGlTexturesDefault,
) {
    internal data class Entry(
        val glId: Int,
        val isTopDown: Boolean,
    )

    private val procedural = HashMap<Int, Entry>()

    /**
     * Invoked immediately before a cached procedural GL texture handle is deleted on [destroy] so
     * callers holding cached GL texture IDs can clear stale normal-map bindings before deletion.
     * Luminance-derived normal maps are owned by [GlesTextureCache] and scrubbed via
     * [GlesTextureCache.onBeforeDestroyTexture].
     */
    var onBeforeDestroyTexture: ((oldGlId: Int) -> Unit)? = null

    fun getOrCreate(
        bumpiness: Int,
        diffuseTextureId: UUID?,
        textures: GlesTextureCache? = null,
        priorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
        distanceSq: Float = 0f,
    ): Entry? {
        val masked = LegacySurfaceMaterial.normalizedBumpiness(bumpiness)
        if (LegacySurfaceMaterial.isProceduralBump(masked)) {
            procedural[masked]?.let { return it }
            val data = LegacySurfaceMaterial.generateProceduralBumpNormalMap(masked) ?: return null
            val uploaded = uploadNormalTexture(data) ?: return null
            procedural[masked] = uploaded
            return uploaded
        }
        val usage = LegacySurfaceMaterial.luminanceBumpUsage(masked)
        if (usage != null && diffuseTextureId != null && textures != null) {
            val glesTex = textures.get(
                id = diffuseTextureId,
                highPriority = false,
                targetMaxDimension = LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM,
                allowCompactRgb565 = false,
                usage = usage,
            )
            if (glesTex == null) {
                textures.enqueuePriority(
                    id = diffuseTextureId,
                    priorityTier = priorityTier,
                    distanceSq = distanceSq,
                    targetMaxDimension = LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM,
                    highPriority = false,
                    allowCompactRgb565 = false,
                    usage = usage,
                )
                return null
            }
            return Entry(glId = glesTex.glId, isTopDown = glesTex.isTopDown)
        }
        return null
    }

    /**
     * Retained for cache-flush / trim / region-change call sites; luminance-derived normal maps
     * are owned and evicted directly by [GlesTextureCache] (which scrubs handles via
     * [GlesTextureCache.onBeforeDestroyTexture]), while procedural presets (`3..17`) stay warm.
     *
     * @return `false` because this cache holds no luminance-derived GL textures directly.
     */
    fun clearLuminanceCache(): Boolean = false

    /** Deletes all procedural GL textures on renderer teardown / context loss. */
    fun destroy() {
        if (procedural.isEmpty()) return
        val ids = IntArray(procedural.size)
        var idx = 0
        for (entry in procedural.values) {
            ids[idx++] = entry.glId
        }
        procedural.clear()
        for (oldGlId in ids) {
            if (oldGlId != 0) {
                onBeforeDestroyTexture?.invoke(oldGlId)
            }
        }
        deleteGlTextures(ids)
    }

    /** Clears procedural map without GL calls after an EGL context loss. */
    fun resetAfterContextLoss() {
        procedural.clear()
    }

    companion object {
        private fun deleteGlTexturesDefault(ids: IntArray) {
            if (ids.isNotEmpty()) {
                GLES20.glDeleteTextures(ids.size, ids, 0)
            }
        }

        private fun uploadRgba8NormalGl(data: TextureData): Entry? {
            val w = data.width
            val h = data.height
            val src = data.levels.firstOrNull() ?: return null
            if (src.size < w * h * 4) return null
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val id = ids[0]
            if (id == 0) return null
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            val _ = buf.put(src, 0, w * h * 4)
            val _ = buf.flip()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                w,
                h,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            return Entry(glId = id, isTopDown = data.isTopDown)
        }
    }
}
