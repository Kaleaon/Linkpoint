package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.TextureColorSpace
import com.google.android.filament.Engine
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Pure-Kotlin cache coordinator for legacy Second Life `FaceAppearance.bumpiness` normal maps.
 *
 * Separates live retirement (LRU eviction and cache flushes, which notify [onBeforeLiveDestroy]
 * before routing through [retireLive] for deferred GPU destruction) from renderer teardown
 * ([destroy], which skips live material callbacks and invokes [destroyImmediately] directly).
 */
internal class LegacyBumpCacheCore<T : Any>(
    private val maxLuminanceEntries: Int = FilamentLegacyBumpCache.MAX_LUMINANCE_ENTRIES,
    private val lookupDiffuse: (UUID) -> TextureData?,
    private val uploadNormal: (TextureData) -> T,
    private val onBeforeLiveDestroy: (T) -> Unit = {},
    private val retireLive: (T) -> Unit,
    private val destroyImmediately: (T) -> Unit,
) {
    private data class LuminanceKey(val diffuseId: UUID, val bumpiness: Int)

    private val procedural = HashMap<Int, T>()
    private val luminanceLru = LinkedHashMap<LuminanceKey, T>(maxLuminanceEntries + 1, 0.75f, true)

    val proceduralCount: Int get() = procedural.size
    val luminanceCount: Int get() = luminanceLru.size

    fun getOrCreate(bumpiness: Int, diffuseTextureId: UUID?): T? {
        val masked = LegacySurfaceMaterial.normalizedBumpiness(bumpiness)
        if (LegacySurfaceMaterial.isProceduralBump(masked)) {
            procedural[masked]?.let { return it }
            val data = LegacySurfaceMaterial.generateProceduralBumpNormalMap(masked) ?: return null
            val uploaded = uploadNormal(data)
            procedural[masked] = uploaded
            return uploaded
        }
        if (LegacySurfaceMaterial.isLuminanceBump(masked) && diffuseTextureId != null) {
            val key = LuminanceKey(diffuseTextureId, masked)
            luminanceLru[key]?.let { return it }
            val diffuseData = lookupDiffuse(diffuseTextureId) ?: return null
            val normalData = LegacySurfaceMaterial.generateLuminanceBumpNormalMap(
                diffuse = diffuseData,
                invert = masked == LegacySurfaceMaterial.BUMP_DARKNESS,
            ) ?: return null
            val uploaded = uploadNormal(normalData)
            luminanceLru[key] = uploaded
            evictOverflow()
            return uploaded
        }
        return null
    }

    /** Clears diffuse-derived luminance normal maps (e.g. on texture cache flush), keeping shared presets. */
    fun clearLuminanceCache() {
        for (tex in luminanceLru.values) {
            retireLiveTexture(tex)
        }
        luminanceLru.clear()
    }

    /** Destroys all procedural and luminance-derived bump textures (renderer teardown). */
    fun destroy() {
        for (tex in luminanceLru.values) {
            destroyImmediately(tex)
        }
        luminanceLru.clear()
        for (tex in procedural.values) {
            destroyImmediately(tex)
        }
        procedural.clear()
    }

    private fun evictOverflow() {
        while (luminanceLru.size > maxLuminanceEntries) {
            val iterator = luminanceLru.entries.iterator()
            val eldest = iterator.next()
            val value = eldest.value
            iterator.remove()
            retireLiveTexture(value)
        }
    }

    private fun retireLiveTexture(tex: T) {
        onBeforeLiveDestroy(tex)
        retireLive(tex)
    }
}

/**
 * Per-renderer cache of Filament tangent-space normal maps for legacy Second Life
 * `FaceAppearance.bumpiness` presets (`1..17`):
 * - Presets `3..17` (Woodgrain..Weave) are generated lazily once per renderer lifecycle as small
 *   tileable 64x64 RGBA8 textures (<= 240 KB total across all 15 presets).
 * - Presets `1` (`BRIGHTNESS`) and `2` (`DARKNESS`) are derived asynchronously on background
 *   decode workers via [GpuTextures] / `TextureFetcher` at `<= 128 px` and uploaded as `RG8`
 *   top-down normal mip chains managed by `SharedTextureCacheCoordinator`.
 *
 * Procedural textures live in linear space (`RGBA8`) and are destroyed immediately via
 * [textureDestroyer] on [destroy] without invoking live material callbacks. Luminance-derived
 * textures are owned, LRU-evicted, and deferred-destroyed by [gpuTextures].
 */
internal class FilamentLegacyBumpCache(
    private val engine: Engine,
    private val gpuTextures: GpuTextures,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
) {
    internal data class Entry(
        val texture: Texture,
        val isRg8: Boolean,
    )

    private val procedural = HashMap<Int, Entry>()

    fun getOrCreate(
        bumpiness: Int,
        diffuseTextureId: UUID?,
        priorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
        distanceSq: Float = 0f,
    ): Entry? {
        val masked = LegacySurfaceMaterial.normalizedBumpiness(bumpiness)
        if (LegacySurfaceMaterial.isProceduralBump(masked)) {
            procedural[masked]?.let { return it }
            val data = LegacySurfaceMaterial.generateProceduralBumpNormalMap(masked) ?: return null
            val uploaded = Entry(texture = uploadRgba8Normal(data), isRg8 = false)
            procedural[masked] = uploaded
            return uploaded
        }
        val usage = LegacySurfaceMaterial.luminanceBumpUsage(masked)
        if (usage != null && diffuseTextureId != null) {
            val gpuTex = gpuTextures.get(
                id = diffuseTextureId,
                highPriority = false,
                targetMaxDimension = LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
                usage = usage,
            )
            if (gpuTex == null) {
                gpuTextures.enqueuePriority(
                    id = diffuseTextureId,
                    priorityTier = priorityTier,
                    distanceSq = distanceSq,
                    targetMaxDimension = LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM,
                    highPriority = false,
                    colorSpace = TextureColorSpace.LINEAR,
                    allowCompactRgb565 = false,
                    usage = usage,
                )
                return null
            }
            return Entry(
                texture = gpuTex.texture,
                isRg8 = gpuTex.pixelFormat == TexturePixelFormat.RG8,
            )
        }
        return null
    }

    /**
     * Retained for cache-flush call sites; luminance-derived normal maps are now owned and
     * flushed directly by [GpuTextures.flushCachedTextures], while procedural presets stay warm.
     */
    fun clearLuminanceCache() {
        // Luminance-derived textures live in gpuTextures and are evicted by gpuTextures.flushCachedTextures().
    }

    /** Destroys all procedural bump textures immediately (renderer teardown). */
    fun destroy() {
        for (entry in procedural.values) {
            destroyImmediately(entry.texture)
        }
        procedural.clear()
    }

    private fun uploadRgba8Normal(data: TextureData): Texture {
        val w = data.width
        val h = data.height
        val src = data.levels[0]
        // Filament samples textures top-down; flip bottom-up rows when data.isTopDown == false.
        val raw = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val buf =
            if (data.isTopDown) {
                raw.put(src, 0, w * h * 4)
            } else {
                val rowBytes = w * 4
                var cursor = raw
                for (y in h - 1 downTo 0) {
                    cursor = cursor.put(src, y * rowBytes, rowBytes)
                }
                cursor
            }
        val _ = buf.flip()
        val tex = Texture.Builder()
            .width(w)
            .height(h)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .build(engine)
        tex.uploadImage(engine, 0, buf, Texture.Format.RGBA, Texture.Type.UBYTE)
        return tex
    }

    private fun destroyImmediately(tex: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.destroyImmediately(tex)
        } else {
            try {
                engine.destroyTexture(tex)
            } catch (_: Throwable) {
                // Ignore teardown errors when destroying textures directly.
            }
        }
    }

    companion object {
        internal const val MAX_LUMINANCE_ENTRIES: Int = 32
    }
}
