package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import android.opengl.GLES30
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.NativeBufferPool
import app.linkpoint.viewer.world.NativeTextureCompressor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
import app.linkpoint.viewer.world.shared.defaultTextureUsage
import java.nio.ByteBuffer
import java.util.UUID

/** Uploaded OpenGL ES 2D texture handle and metadata. */
internal class GlesTexture(
    val glId: Int,
    val hasAlpha: Boolean,
    val width: Int,
    val height: Int,
    val isFullyTransparent: Boolean = false,
    val isPreviewMip: Boolean = false,
    val targetMaxDimension: Int = maxOf(width, height),
    val isTopDown: Boolean = false,
    val isSrgb: Boolean = false,
    val isAnisotropicEligible: Boolean = false,
)

/** Pure-JVM upload plan for a compressed GLES 2D texture mip chain. */
internal data class GlesCompressedUploadPlan(
    val startLevel: Int,
    val levelsToUpload: Int,
    val uploadWidth: Int,
    val uploadHeight: Int,
    val wrapMode: Int,
    val useMipmapFilter: Boolean,
    val maxLevelToSet: Int?,
)

/** Pure-JVM upload plan for a pre-renormalized tangent-space normal mip chain (RG8 or RGBA8). */
internal data class GlesNormalMipUploadPlan(
    val startLevel: Int,
    val levelsToUpload: Int,
    val uploadWidth: Int,
    val uploadHeight: Int,
    val isRg8: Boolean,
    val bytesPerPixel: Int,
    val wrapMode: Int,
    val useMipmapFilter: Boolean,
    val maxLevelToSet: Int?,
)

/** Result of clamping a decoded RGBA8 texture to the active `GL_MAX_TEXTURE_SIZE` ceiling. */
internal data class GlesClampedUpload(
    val rgba: ByteArray,
    val width: Int,
    val height: Int,
)

/**
 * Ensures RGBA8 pixel data passed to `GLES20.glTexImage2D` never exceeds [maxTextureSize] on either
 * axis. Reuses an existing lower mip level when present, or iteratively 2x2 box-downsamples level 0.
 */
internal fun clampTextureForUpload(
    data: TextureData,
    maxTextureSize: Int,
): GlesClampedUpload {
    val safeLimit = maxTextureSize.coerceAtLeast(1)
    if (data.width <= safeLimit && data.height <= safeLimit) {
        return GlesClampedUpload(data.levels[0], data.width, data.height)
    }
    var w = data.width
    var h = data.height
    for (levelIndex in 1 until data.levels.size) {
        w = maxOf(1, w / 2)
        h = maxOf(1, h / 2)
        if (w <= safeLimit && h <= safeLimit && data.levels[levelIndex].size == w * h * 4) {
            return GlesClampedUpload(data.levels[levelIndex], w, h)
        }
    }
    var cur = data.levels[0]
    w = data.width
    h = data.height
    while (w > safeLimit || h > safeLimit) {
        val nw = maxOf(1, w / 2)
        val nh = maxOf(1, h / 2)
        val next = ByteArray(nw * nh * 4)
        for (y in 0 until nh) {
            val sy0 = (y * 2).coerceAtMost(h - 1)
            val sy1 = (sy0 + 1).coerceAtMost(h - 1)
            for (x in 0 until nw) {
                val sx0 = (x * 2).coerceAtMost(w - 1)
                val sx1 = (sx0 + 1).coerceAtMost(w - 1)
                val p00 = (sy0 * w + sx0) * 4
                val p10 = (sy0 * w + sx1) * 4
                val p01 = (sy1 * w + sx0) * 4
                val p11 = (sy1 * w + sx1) * 4
                val dst = (y * nw + x) * 4
                for (c in 0..3) {
                    val sum = (cur[p00 + c].toInt() and 0xFF) +
                        (cur[p10 + c].toInt() and 0xFF) +
                        (cur[p01 + c].toInt() and 0xFF) +
                        (cur[p11 + c].toInt() and 0xFF)
                    next[dst + c] = (sum ushr 2).toByte()
                }
            }
        }
        cur = next
        w = nw
        h = nh
    }
    return GlesClampedUpload(cur, w, h)
}

/**
 * Validate that [frame]'s dirty rectangle fits inside a GL texture of dimensions
 * [textureWidth] x [textureHeight] (which may be clamped to `GL_MAX_TEXTURE_SIZE`) and that
 * [frame.rgba] contains at least `dirtyWidth * dirtyHeight * 4` bytes.
 */
internal fun mediaSubRectFitsTexture(
    textureWidth: Int,
    textureHeight: Int,
    frame: MediaFrame,
): Boolean = SharedTextureCacheCoordinator.mediaSubRectFitsTexture(textureWidth, textureHeight, frame)

/**
 * Populate [buf] directly with [width] x [height] RGBA8 pixels of [backgroundColorArgb] and flip
 * it for GL upload, avoiding an intermediate JVM heap `ByteArray`.
 */
internal fun fillMediaClearBuffer(
    buf: ByteBuffer,
    width: Int,
    height: Int,
    backgroundColorArgb: Int,
) = fillRgbaClearBuffer(buf, width, height, backgroundColorArgb)

/**
 * Fill [buf] directly with [width] x [height] RGBA8 pixels of [backgroundColorArgb] and flip it
 * for `glTexImage2D`, avoiding any intermediate JVM heap `ByteArray` allocation.
 */
internal fun fillRgbaClearBuffer(
    buf: ByteBuffer,
    width: Int,
    height: Int,
    backgroundColorArgb: Int,
) {
    val r = ((backgroundColorArgb shr 16) and 0xFF).toByte()
    val g = ((backgroundColorArgb shr 8) and 0xFF).toByte()
    val b = (backgroundColorArgb and 0xFF).toByte()
    val a = ((backgroundColorArgb ushr 24) and 0xFF).toByte()
    val pixelCount = width.coerceAtLeast(0) * height.coerceAtLeast(0)
    for (i in 0 until pixelCount) {
        val _ = buf.put(r)
        val _ = buf.put(g)
        val _ = buf.put(b)
        val _ = buf.put(a)
    }
    val _ = buf.flip()
}

/** Low-level OpenGL ES texture calls, injectable for pure-JVM upload failure testing. */
internal interface GlesTextureGlOps {
    fun glGenTexture(): Int
    fun glDeleteTexture(glId: Int)
    fun glActiveTexture(texture: Int)
    fun glBindTexture(target: Int, texture: Int)
    fun glTexParameteri(target: Int, pname: Int, param: Int)
    fun glTexParameterf(target: Int, pname: Int, param: Float) = Unit
    fun glPixelStorei(pname: Int, param: Int)
    fun glTexImage2D(
        target: Int,
        level: Int,
        internalFormat: Int,
        width: Int,
        height: Int,
        border: Int,
        format: Int,
        type: Int,
        pixels: ByteBuffer,
    )
    fun glCompressedTexImage2D(
        target: Int,
        level: Int,
        internalFormat: Int,
        width: Int,
        height: Int,
        border: Int,
        imageSize: Int,
        data: ByteBuffer,
    )
    fun glGenerateMipmap(target: Int)
    fun glGetError(): Int
}

internal object DefaultGlesTextureGlOps : GlesTextureGlOps {
    override fun glGenTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        return ids[0]
    }

    override fun glDeleteTexture(glId: Int) {
        GLES20.glDeleteTextures(1, intArrayOf(glId), 0)
    }

    override fun glActiveTexture(texture: Int) {
        GLES20.glActiveTexture(texture)
    }

    override fun glBindTexture(target: Int, texture: Int) {
        GLES20.glBindTexture(target, texture)
    }

    override fun glTexParameteri(target: Int, pname: Int, param: Int) {
        GLES20.glTexParameteri(target, pname, param)
    }

    override fun glTexParameterf(target: Int, pname: Int, param: Float) {
        GLES20.glTexParameterf(target, pname, param)
    }

    override fun glPixelStorei(pname: Int, param: Int) {
        GLES20.glPixelStorei(pname, param)
    }

    override fun glTexImage2D(
        target: Int,
        level: Int,
        internalFormat: Int,
        width: Int,
        height: Int,
        border: Int,
        format: Int,
        type: Int,
        pixels: ByteBuffer,
    ) {
        GLES20.glTexImage2D(target, level, internalFormat, width, height, border, format, type, pixels)
    }

    override fun glCompressedTexImage2D(
        target: Int,
        level: Int,
        internalFormat: Int,
        width: Int,
        height: Int,
        border: Int,
        imageSize: Int,
        data: ByteBuffer,
    ) {
        GLES20.glCompressedTexImage2D(target, level, internalFormat, width, height, border, imageSize, data)
    }

    override fun glGenerateMipmap(target: Int) {
        GLES20.glGenerateMipmap(target)
    }

    override fun glGetError(): Int = GLES20.glGetError()
}

/**
 * VRAM-bounded LRU OpenGL ES texture cache mirroring [app.linkpoint.viewer.world.GpuTextures].
 *
 * Supports hardware block-compressed ASTC 4x4 and ETC2 mip chains (shared with Filament via
 * [SharedRenderResourcePool]), predictive preview mipmaps (with in-place full-resolution promotion),
 * dynamic media textures (dirty-rect sub-uploads via `glTexSubImage2D`), and ES 2.0 NPOT texture
 * parameter safety (`GL_CLAMP_TO_EDGE` + non-mipmapped filtering when required).
 */
internal class GlesTextureCache(
    private val fetcher: TextureFetcher,
    private val isEs3: Boolean,
    private val sharedPool: SharedRenderResourcePool? = null,
    maxTextureSize: Int = DEFAULT_MAX_TEXTURE_SIZE,
    val compressionProfile: TextureCompressionProfile = TextureCompressionProfile.UNCOMPRESSED,
    blockCompressor: TextureBlockCompressor? = NativeTextureCompressor.takeIf { it.isAvailable },
    private val uploadOverride: ((UUID, TextureData) -> GlesTexture)? = null,
    private val deleteOverride: ((Int) -> Unit)? = null,
    private val clockNs: () -> Long = System::nanoTime,
    private val createMediaTextureIdOverride: ((width: Int, height: Int, backgroundColorArgb: Int) -> Int)? = null,
    private val uploadMediaSubRectOverride: ((GlesTexture, MediaFrame) -> Unit)? = null,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    val maxTextureAnisotropy: Float = GlesAnisotropyPolicy.DEFAULT_MAX_ANISOTROPY,
    private val uploadWithColorSpaceOverride: ((UUID, TextureData, TextureColorSpace, Boolean) -> GlesTexture)? = null,
    private val applyAnisotropyOverride: ((glId: Int, level: Float) -> Unit)? = null,
    private val glOps: GlesTextureGlOps = DefaultGlesTextureGlOps,
) {
    val maxTextureSize: Int =
        if (maxTextureSize > 0) {
            maxTextureSize.coerceAtLeast(TextureFetcher.MIN_PRELOAD_MIP_DIM)
        } else {
            DEFAULT_MAX_TEXTURE_SIZE
        }

    /** Active tier media texture dimension cap (px), updated via [updateDeviceTier]. */
    @Volatile
    var maxMediaTextureDimension: Int = RenderTierPolicy.forTier(deviceTier).maxMediaTextureDimension
        private set

    val effectiveMediaMaxDimension: Int
        get() = minOf(maxMediaTextureDimension.coerceAtLeast(1), maxTextureSize)

    /** Update the active [DeviceTier] media texture ceiling on the GL render thread. */
    fun updateDeviceTier(tier: DeviceTier) {
        val previousCap = effectiveMediaMaxDimension
        maxMediaTextureDimension = RenderTierPolicy.forTier(tier).maxMediaTextureDimension
        if (effectiveMediaMaxDimension < previousCap) {
            coordinator.evictOversizedMediaTextures()
        }
    }
    private val uploadPool = sharedPool?.textureStagingPool ?: NativeBufferPool(maxTotalRetainedBytes = 8L * 1024L * 1024L)
    private var preferCompactOpaqueRgb565: Boolean = false
    private val topDownGlIds = HashSet<Int>()
    private val srgbGlIds = HashSet<Int>()
    private val anisotropicEligibleGlIds = HashSet<Int>()

    /** Whether the active GLES context supports `GL_EXT_texture_filter_anisotropic` (> 1.0x). */
    val supportsAnisotropy: Boolean
        get() = maxTextureAnisotropy.isFinite() && maxTextureAnisotropy > GlesAnisotropyPolicy.DEFAULT_MAX_ANISOTROPY

    /** Active hardware anisotropic filtering level applied to repeating mipmapped textures (`>= 1.0f`). */
    var currentAnisotropy: Float = GlesAnisotropyPolicy.DEFAULT_MAX_ANISOTROPY
        private set

    /**
     * Update hardware anisotropic filtering on all resident repeating mipmapped textures when the
     * effective clamped level changes (matching Filament `Materials.setAnisotropy`), without
     * reloading textures or recreating the GL context.
     *
     * Returns `true` when the active anisotropy level changed.
     */
    fun setAnisotropy(requestedLevel: Float): Boolean {
        val clamped = GlesAnisotropyPolicy.clampAnisotropy(requestedLevel, maxTextureAnisotropy)
        if (clamped == currentAnisotropy) return false
        currentAnisotropy = clamped
        if (!supportsAnisotropy || anisotropicEligibleGlIds.isEmpty()) return true
        val override = applyAnisotropyOverride
        if (override != null) {
            for (glId in anisotropicEligibleGlIds) {
                override(glId, clamped)
            }
            return true
        }
        glOps.glActiveTexture(GLES20.GL_TEXTURE0)
        try {
            for (glId in anisotropicEligibleGlIds) {
                glOps.glBindTexture(GLES20.GL_TEXTURE_2D, glId)
                glOps.glTexParameterf(
                    GLES20.GL_TEXTURE_2D,
                    GlesAnisotropyPolicy.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    clamped,
                )
            }
        } finally {
            glOps.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        return true
    }

    /**
     * Invoked immediately before [deleteGlTexture] is called for a live GL texture (preview-mip
     * promotion, LRU eviction, or media texture replacement/pruning) so passes holding cached
     * GL texture IDs can rebind or clear them before deletion.
     */
    var onBeforeDestroyTexture: ((textureId: UUID, oldGlId: Int, replacementGlId: Int?) -> Unit)? = null

    init {
        val prevCap = fetcher.maxDimension
        fetcher.updateHardwareMaxDimension(this.maxTextureSize)
        if (compressionProfile.isEnabled && blockCompressor != null) {
            fetcher.configureCompression(compressionProfile, blockCompressor)
        } else {
            fetcher.configureCompression(TextureCompressionProfile.UNCOMPRESSED, null)
        }
        val effectiveCap = fetcher.maxDimension
        val _ = sharedPool?.purgeTexturesWhere {
            !supportsFormat(compressionProfile, it.pixelFormat, isEs3 = isEs3) ||
                maxOf(it.width, it.height) > this.maxTextureSize ||
                (effectiveCap < prevCap && (maxOf(it.width, it.height) > effectiveCap || it.targetMaxDimension > effectiveCap))
        }
    }

    internal fun supportsFormat(format: TexturePixelFormat): Boolean = supportsFormat(compressionProfile, format, isEs3 = isEs3)

    internal fun isTopDownGlId(glId: Int): Boolean = glId != 0 && glId in topDownGlIds

    internal fun isSrgbGlId(glId: Int): Boolean = glId != 0 && glId in srgbGlIds

    private fun trackUploadedTextureMetadata(uploaded: GlesTexture) {
        if (uploaded.glId == 0) return
        if (uploaded.isTopDown) {
            val _ = topDownGlIds.add(uploaded.glId)
        }
        if (uploaded.isSrgb) {
            val _ = srgbGlIds.add(uploaded.glId)
        }
        if (uploaded.isAnisotropicEligible) {
            val _ = anisotropicEligibleGlIds.add(uploaded.glId)
        }
    }

    private val backend = object : TextureCacheBackend<GlesTexture> {
        override fun isPreviewMip(texture: GlesTexture): Boolean = texture.isPreviewMip
        override fun targetMaxDimension(texture: GlesTexture): Int = texture.targetMaxDimension
        override fun supportsFormat(format: TexturePixelFormat): Boolean = supportsFormat(compressionProfile, format, isEs3 = isEs3)
        override fun isValid(texture: GlesTexture): Boolean = texture.glId != 0
        override fun estimateBytes(data: TextureData): Long = estimatedGlBytes(data)
        override fun estimateBytes(
            data: TextureData,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): Long = estimatedGlBytes(data, allowCompactRgb565)

        override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): GlesTexture {
            val uploaded = uploadWithColorSpaceOverride?.invoke(id, data, TextureColorSpace.LINEAR, true)
                ?: uploadOverride?.invoke(id, data)
                ?: uploadTexture(id, data, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = true)
            trackUploadedTextureMetadata(uploaded)
            return uploaded
        }

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): GlesTexture {
            val uploaded = uploadWithColorSpaceOverride?.invoke(id, data, colorSpace, allowCompactRgb565)
                ?: uploadOverride?.invoke(id, data)
                ?: uploadTexture(id, data, colorSpace = colorSpace, allowCompactRgb565 = allowCompactRgb565)
            trackUploadedTextureMetadata(uploaded)
            return uploaded
        }

        override fun maxMediaDimension(): Int = effectiveMediaMaxDimension
        override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): GlesTexture = createGlMediaTexture(width, height, backgroundColorArgb)

        override fun estimateMediaBytes(texture: GlesTexture, requestedWidth: Int, requestedHeight: Int): Long = texture.width.toLong() * texture.height.toLong() * 4L

        override fun mediaTextureExceedsCap(texture: GlesTexture): Boolean {
            val cap = effectiveMediaMaxDimension
            return texture.width > cap || texture.height > cap
        }

        override fun uploadMediaSubRect(texture: GlesTexture, frame: MediaFrame) {
            if (texture.glId == 0 || !mediaSubRectFitsTexture(texture.width, texture.height, frame)) {
                return
            }
            val subRectOverride = uploadMediaSubRectOverride
            if (subRectOverride != null) {
                subRectOverride(texture, frame)
                return
            }
            uploadPool.withScratch(frame.rgba.size) { buf ->
                buf.put(frame.rgba).flip()
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture.glId)
                try {
                    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                    GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, frame.dirtyX, frame.dirtyY, frame.dirtyWidth, frame.dirtyHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                } finally {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                }
            }
        }

        override fun destroyPromotedPreview(id: UUID, oldTexture: GlesTexture, replacement: GlesTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.glId, replacement.glId.takeIf { it != 0 })
            deleteGlTexture(oldTexture.glId)
        }

        override fun destroyReplacedMedia(id: UUID, oldTexture: GlesTexture, replacement: GlesTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.glId, replacement.glId.takeIf { it != 0 })
            deleteGlTexture(oldTexture.glId)
        }

        override fun destroyPrunedMedia(id: UUID, oldTexture: GlesTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.glId, null)
            deleteGlTexture(oldTexture.glId)
        }

        override fun destroyEvictedTexture(id: UUID, oldTexture: GlesTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.glId, null)
            deleteGlTexture(oldTexture.glId)
        }

        override fun destroyOnTeardown(texture: GlesTexture) = deleteGlTexture(texture.glId)
    }

    private val coordinator = SharedTextureCacheCoordinator(
        fetcher = fetcher,
        sharedPool = sharedPool,
        backend = backend,
        maxUploadsPerFrame = MAX_UPLOADS_PER_FRAME,
        maxPreloadUploadsPerFrame = MAX_PRELOAD_UPLOADS_PER_FRAME,
        maxUploadBytesPerFrame = MAX_UPLOAD_BYTES_PER_FRAME,
        clockNs = clockNs,
        forceLinearColorSpace = !isEs3,
    )
    val uploadsDeferredThisFrame: Boolean
        get() = coordinator.uploadsDeferredThisFrame

    var budgetBytes: Long
        get() = coordinator.budgetBytes
        set(value) {
            coordinator.budgetBytes = value
        }

    /**
     * Lazy on-demand collector of texture UUIDs currently bound to active scene surfaces.
     * Invoked only when an upload exceeds [budgetBytes] or during a foreground [trimMemory] pass.
     */
    var collectActiveTextureIds: (() -> Set<UUID>)?
        get() = coordinator.collectActiveTextureIds
        set(value) {
            coordinator.collectActiveTextureIds = value
        }

    /** Update GPU texture budget and immediately evict non-active textures on the GL render thread. */
    fun applyBudgetBytes(newBudgetBytes: Long) {
        coordinator.applyBudgetBytes(newBudgetBytes)
    }

    /** Enforce the current [budgetBytes] by immediately evicting non-active textures on the GL render thread. */
    fun enforceBudget() {
        coordinator.enforceBudget()
    }

    var whiteTextureId: Int = 0
        private set
    var transparentTextureId: Int = 0
        private set

    val textureBytesUsed: Long get() = coordinator.textureBytesUsed
    val mediaTextureBytesUsed: Long get() = coordinator.mediaTextureBytesUsed
    val previewMipCount: Int get() = coordinator.previewMipCount
    val upgradedOnGpuCount: Int get() = coordinator.upgradedOnGpuCount

    internal val localUploadPoolPooledBytes: Long
        get() = if (sharedPool == null) uploadPool.pooledBytes else 0L

    fun trimMemory(
        tier: MemoryTrimTier,
        protectActiveFrame: Boolean = true,
    ) {
        coordinator.trimMemory(tier, protectActiveFrame = protectActiveFrame)
        if (tier.isAggressive && sharedPool == null) {
            uploadPool.clear()
        }
    }

    fun initFallbacks() {
        if (whiteTextureId == 0) {
            whiteTextureId = createSolidTexture(255, 255, 255, 255)
        }
        if (transparentTextureId == 0) {
            transparentTextureId = createSolidTexture(0, 0, 0, 0)
        }
    }

    fun beginFrame(budget: AdaptiveFrameGovernor.BudgetSnapshot? = null) {
        preferCompactOpaqueRgb565 = budget?.preferCompactOpaqueRgb565 ?: false
        coordinator.beginFrameBudget(budget)
        sharedPool?.pumpAsyncStreams(fetcher)
    }

    /** Flush all cached asset textures on the GL thread while preserving active media textures. */
    fun flushCachedTextures() = coordinator.flushCachedTextures()

    /** Evict all resident GPU variants of [id] on the GL thread. */
    fun evictTexture(id: UUID): Boolean = coordinator.evictTexture(id)

    /** Evict all resident GPU allocations for synthetic Local Texture UUIDs on the GL thread. */
    fun evictLocalTextures(): Int = coordinator.evictLocalTextures()

    fun canAcceptForegroundUpload(): Boolean = coordinator.canAcceptForegroundUpload()

    fun enqueuePriority(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int = fetcher.maxDimension,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ) {
        coordinator.enqueuePriorityLocal(
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            colorSpace = colorSpace,
            allowCompactRgb565 = allowCompactRgb565,
            usage = usage,
        )
        sharedPool?.requestTextureAsync(
            fetcher = fetcher,
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            enqueueGpuUploadIfPooled = false,
            usage = usage,
        )
    }

    fun drainPriorityQueue(maxItems: Int = MAX_UPLOADS_PER_FRAME): Int = drainPriorityQueueAndCollectUploaded(maxItems).size

    /**
     * Drain ready decoded visible textures from the shared async streamer and local priority queue
     * into GL textures before issuing draw calls, returning newly uploaded/upgraded UUIDs.
     */
    fun drainPriorityQueueAndCollectUploaded(
        maxItems: Int = MAX_UPLOADS_PER_FRAME,
        maxPriorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_DISTANT,
    ): Set<UUID> = coordinator.drainPriorityQueueAndCollectUploaded(maxItems, maxPriorityTier)

    /** Record a predictive preload hint on the GL render thread (normalized to LINEAR on ES 2.0). */
    fun recordPrefetchHint(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ) = coordinator.recordHint(id, colorSpace, allowCompactRgb565, usage)

    /** Warm already-decoded predictive preview mipmaps onto GL strictly within spare preload budget. */
    fun warmReadyPrefetches(
        maxItems: Int = MAX_PRELOAD_UPLOADS_PER_FRAME,
        defaultColorSpace: TextureColorSpace = if (isEs3) TextureColorSpace.SRGB else TextureColorSpace.LINEAR,
    ): Int = coordinator.warmReadyPrefetches(maxItems, defaultColorSpace)

    fun peekResident(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): GlesTexture? = coordinator.peekResident(id, colorSpace, usage, allowCompactRgb565)

    /** True when this texture is already resident on GL at full resolution (not a preview mip). Thread-safe. */
    fun isResidentFull(id: UUID): Boolean = coordinator.isResidentFull(id)

    fun isResidentFull(
        id: UUID,
        colorSpace: TextureColorSpace,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): Boolean = coordinator.isResidentFull(id, colorSpace, usage, allowCompactRgb565)

    /** Test helper for concurrent [isResidentFull] verification on JVM without an active GLES context. */
    internal fun markResidentFullForTest(
        id: UUID,
        resident: Boolean,
    ) = coordinator.markResidentFullForTest(id, resident)

    /** Record a predictive prefetch hint (normalized to [TextureColorSpace.LINEAR] on OpenGL ES 2.0). */
    fun recordPrefetchHint(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ) = coordinator.recordPrefetchHint(id, usageHint)

    fun warmPreviewMip(id: UUID): Boolean = coordinator.warmPreviewMip(id)

    fun warmPreviewMip(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ): Boolean = coordinator.warmPreviewMip(id, usageHint)

    fun get(
        id: UUID,
        highPriority: Boolean = false,
        targetMaxDimension: Int = fetcher.maxDimension,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ): GlesTexture? = coordinator.get(
        id = id,
        highPriority = highPriority,
        targetMaxDimension = targetMaxDimension,
        colorSpace = colorSpace,
        allowCompactRgb565 = allowCompactRgb565,
        usage = usage,
    )

    private fun shouldUseCompactRgb565(
        d: TextureData,
        allowCompactRgb565: Boolean = true,
    ): Boolean = preferCompactOpaqueRgb565 && allowCompactRgb565 && !d.hasAlpha && !d.isPreviewMip && !d.isFullyTransparent &&
        d.pixelFormat == TexturePixelFormat.RGBA8 && !d.usage.isTangentNormalMap &&
        d.levels.isNotEmpty() &&
        d.width > 0 && d.height > 0 && d.levels[0].size == d.width * d.height * 4

    internal fun estimatedGlBytes(
        d: TextureData,
        allowCompactRgb565: Boolean = true,
    ): Long = if (shouldUseCompactRgb565(d, allowCompactRgb565)) {
        TextureEviction.gpuBytesRgb565(d)
    } else {
        TextureEviction.gpuBytes(d)
    }

    fun failed(id: UUID): Boolean = coordinator.failed(id)

    /**
     * Refresh the LRU position of [id] to the current frame when a surface unbinds it or leaves
     * the scene so newly unbound textures age out in least-recently-unbound order.
     */
    fun touch(id: UUID) {
        coordinator.touch(id)
    }

    /**
     * Return a resident media texture for [id] in [colorSpace] without triggering asset fetches or
     * priority queueing when no media frame has arrived yet. Refreshes media last-used timestamp
     * and LRU recency on hit.
     */
    fun getResidentMedia(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): GlesTexture? = coordinator.getResidentMedia(id, colorSpace)

    fun updateMediaFrame(
        id: UUID,
        frameData: MediaFrame,
        backgroundColorArgb: Int,
        clearFirst: Boolean,
    ): Boolean = coordinator.updateMediaFrame(id, frameData, backgroundColorArgb, clearFirst)

    fun pruneMediaTextures(nowMs: Long) = coordinator.pruneMediaTextures(nowMs)

    /** Force-evict all resident media textures on the GL thread (e.g. explicit cache clear or grid switch). */
    fun clearMediaTextures() = coordinator.pruneMediaTextures(nowMs = 0L, forceAll = true)

    private fun drainGlErrors() {
        var drained = 0
        while (drained < MAX_GL_ERROR_DRAIN_COUNT && glOps.glGetError() != GLES20.GL_NO_ERROR) {
            drained++
        }
    }

    private inline fun runCheckedTextureUpload(
        texId: Int,
        restoreUnpackAlignment: Boolean = false,
        block: () -> Unit,
    ): Int {
        glOps.glActiveTexture(GLES20.GL_TEXTURE0)
        glOps.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        return try {
            drainGlErrors()
            block()
            glOps.glGetError()
        } finally {
            if (restoreUnpackAlignment) {
                glOps.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            }
            glOps.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
    }

    private fun createGlMediaTexture(
        width: Int,
        height: Int,
        backgroundColorArgb: Int,
    ): GlesTexture {
        val cap = effectiveMediaMaxDimension
        val safeW = width.coerceIn(1, cap)
        val safeH = height.coerceIn(1, cap)
        val override = createMediaTextureIdOverride
        val texId = if (override != null) {
            override(safeW, safeH, backgroundColorArgb)
        } else {
            val generated = glOps.glGenTexture()
            if (generated != 0) {
                val totalBytes = safeW * safeH * 4
                val uploadError = uploadPool.withScratch(totalBytes) { buf ->
                    fillRgbaClearBuffer(buf, safeW, safeH, backgroundColorArgb)
                    runCheckedTextureUpload(generated) {
                        glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                        glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                        glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                        glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                        glOps.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                        glOps.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, safeW, safeH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    }
                }
                if (uploadError != GLES20.GL_NO_ERROR) {
                    deleteGlTexture(generated)
                    0
                } else {
                    generated
                }
            } else {
                0
            }
        }
        if (texId == 0) return GlesTexture(0, true, safeW, safeH)
        val _ = topDownGlIds.add(texId)
        return GlesTexture(texId, hasAlpha = true, width = safeW, height = safeH, isTopDown = true)
    }

    private fun uploadTexture(
        id: UUID,
        d: TextureData,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
    ): GlesTexture {
        if (d.width <= 0 || d.height <= 0 || d.levels.isEmpty()) {
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        if (d.pixelFormat.isCompressed) {
            return uploadCompressedTexture(id, d, colorSpace)
        }
        if (d.pixelFormat == TexturePixelFormat.RG8 || (d.usage.isTangentNormalMap && d.isTopDown)) {
            return uploadNormalMipChainTexture(id, d)
        }
        val texId = glOps.glGenTexture()
        if (texId == 0) return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)

        // TextureOps stores rows bottom-up for legacy GL, matching OpenGL ES's bottom-left (0,0) UV origin.
        val clamped = clampTextureForUpload(d, maxTextureSize)
        val uploadW = clamped.width
        val uploadH = clamped.height
        val base = clamped.rgba
        val pot = isPowerOfTwo(uploadW) && isPowerOfTwo(uploadH)
        val canMipmap = (isEs3 || pot) && uploadW > 1 && uploadH > 1
        val wrapMode = if (isEs3 || pot) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        val useRgb565 = shouldUseCompactRgb565(d, allowCompactRgb565) && base.size == uploadW * uploadH * 4
        val useHardwareSrgb = isEs3 && colorSpace == TextureColorSpace.SRGB && !useRgb565
        val internalFormat = when {
            useRgb565 -> GLES20.GL_RGB
            useHardwareSrgb -> GLES30.GL_SRGB8_ALPHA8
            else -> GLES20.GL_RGBA
        }
        val anisotropicEligible = canMipmap && wrapMode == GLES20.GL_REPEAT
        val payload = if (useRgb565) TextureOps.packRgb565(base, uploadW * uploadH) else base

        val uploadError = uploadPool.withScratch(payload.size) { buf ->
            val _ = buf.put(payload).flip()
            runCheckedTextureUpload(texId, restoreUnpackAlignment = useRgb565) {
                glOps.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, if (useRgb565) 2 else 1)
                glOps.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    internalFormat,
                    uploadW,
                    uploadH,
                    0,
                    if (useRgb565) GLES20.GL_RGB else GLES20.GL_RGBA,
                    if (useRgb565) GLES20.GL_UNSIGNED_SHORT_5_6_5 else GLES20.GL_UNSIGNED_BYTE,
                    buf,
                )
                glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrapMode)
                glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrapMode)
                glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                if (canMipmap) {
                    glOps.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
                    glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
                } else {
                    glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                }
                if (anisotropicEligible && supportsAnisotropy) {
                    glOps.glTexParameterf(
                        GLES20.GL_TEXTURE_2D,
                        GlesAnisotropyPolicy.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                        currentAnisotropy,
                    )
                }
            }
        }
        if (uploadError != GLES20.GL_NO_ERROR) {
            deleteGlTexture(texId)
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return GlesTexture(
            glId = texId,
            hasAlpha = d.hasAlpha,
            width = uploadW,
            height = uploadH,
            isFullyTransparent = d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = minOf(d.targetMaxDimension, maxTextureSize),
            isTopDown = false,
            isSrgb = useHardwareSrgb,
            isAnisotropicEligible = anisotropicEligible,
        )
    }

    private fun uploadNormalMipChainTexture(
        id: UUID,
        d: TextureData,
    ): GlesTexture {
        val plan = planNormalMipChainUpload(
            data = d,
            maxTextureSize = maxTextureSize,
            isEs3 = isEs3,
        ) ?: return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        val texId = glOps.glGenTexture()
        if (texId == 0) return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)

        val internalFormat = when {
            plan.isRg8 -> GLES30.GL_RG8
            isEs3 -> GLES30.GL_RGBA8
            else -> GLES20.GL_RGBA
        }
        val pixelFormat = if (plan.isRg8) GLES30.GL_RG else GLES20.GL_RGBA
        val anisotropicEligible = plan.useMipmapFilter && plan.wrapMode == GL_REPEAT_ENUM

        val uploadError = runCheckedTextureUpload(texId) {
            // Pre-renormalized top-down normal mip chain (RG8 for opaque normals, RGBA8 for
            // alpha-bearing legacy specular glossiness normals). Upload every mip level directly
            // without glGenerateMipmap so hardware box filtering never corrupts unit-length normals.
            glOps.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, plan.wrapMode)
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, plan.wrapMode)
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            glOps.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                if (plan.useMipmapFilter) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR,
            )
            if (anisotropicEligible && supportsAnisotropy) {
                glOps.glTexParameterf(
                    GLES20.GL_TEXTURE_2D,
                    GlesAnisotropyPolicy.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    currentAnisotropy,
                )
            }
            if (isEs3 && plan.maxLevelToSet != null) {
                glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, plan.maxLevelToSet)
            }
            var mipW = plan.uploadWidth
            var mipH = plan.uploadHeight
            for (dstLevel in 0 until plan.levelsToUpload) {
                val levelBytes = d.levels[plan.startLevel + dstLevel]
                uploadPool.withScratch(levelBytes.size) { buf ->
                    val _ = buf.put(levelBytes).flip()
                    glOps.glTexImage2D(
                        GLES20.GL_TEXTURE_2D,
                        dstLevel,
                        internalFormat,
                        mipW,
                        mipH,
                        0,
                        pixelFormat,
                        GLES20.GL_UNSIGNED_BYTE,
                        buf,
                    )
                }
                mipW = (mipW / 2).coerceAtLeast(1)
                mipH = (mipH / 2).coerceAtLeast(1)
            }
        }
        if (uploadError != GLES20.GL_NO_ERROR) {
            deleteGlTexture(texId)
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        if (d.isTopDown) {
            val _ = topDownGlIds.add(texId)
        }
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return GlesTexture(
            glId = texId,
            hasAlpha = d.hasAlpha,
            width = plan.uploadWidth,
            height = plan.uploadHeight,
            isFullyTransparent = d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = minOf(d.targetMaxDimension, maxTextureSize),
            isTopDown = d.isTopDown,
            isSrgb = false,
            isAnisotropicEligible = anisotropicEligible,
        )
    }

    private fun uploadCompressedTexture(
        id: UUID,
        d: TextureData,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): GlesTexture {
        if (!supportsFormat(compressionProfile, d.pixelFormat, isEs3 = isEs3)) {
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        val useHardwareSrgb = isEs3 && colorSpace == TextureColorSpace.SRGB
        val glFormat = GlesTextureCompressionPolicy.glCompressedInternalFormat(
            format = d.pixelFormat,
            colorSpace = colorSpace,
            isEs3 = isEs3,
        )
            ?: return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        val plan = planCompressedUpload(d.width, d.height, d.levels.size, isEs3, maxTextureSize)
            ?: return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        for (dstLevel in 0 until plan.levelsToUpload) {
            if (d.levels[plan.startLevel + dstLevel].isEmpty()) {
                return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
            }
        }
        val texId = glOps.glGenTexture()
        if (texId == 0) return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)

        val anisotropicEligible = plan.useMipmapFilter && plan.wrapMode == GL_REPEAT_ENUM
        val uploadError = runCheckedTextureUpload(texId) {
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, plan.wrapMode)
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, plan.wrapMode)
            glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            glOps.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                if (plan.useMipmapFilter) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR,
            )
            if (anisotropicEligible && supportsAnisotropy) {
                glOps.glTexParameterf(
                    GLES20.GL_TEXTURE_2D,
                    GlesAnisotropyPolicy.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    currentAnisotropy,
                )
            }
            if (isEs3 && plan.maxLevelToSet != null) {
                glOps.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, plan.maxLevelToSet)
            }
            var mipW = plan.uploadWidth
            var mipH = plan.uploadHeight
            for (dstLevel in 0 until plan.levelsToUpload) {
                val levelBytes = d.levels[plan.startLevel + dstLevel]
                uploadPool.withScratch(levelBytes.size) { buf ->
                    val _ = buf.put(levelBytes).flip()
                    glOps.glCompressedTexImage2D(
                        GLES20.GL_TEXTURE_2D,
                        dstLevel,
                        glFormat,
                        mipW,
                        mipH,
                        0,
                        levelBytes.size,
                        buf,
                    )
                }
                mipW = (mipW / 2).coerceAtLeast(1)
                mipH = (mipH / 2).coerceAtLeast(1)
            }
        }
        if (uploadError != GLES20.GL_NO_ERROR) {
            deleteGlTexture(texId)
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        val _ = topDownGlIds.add(texId)
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return GlesTexture(
            glId = texId,
            hasAlpha = d.hasAlpha,
            width = plan.uploadWidth,
            height = plan.uploadHeight,
            isFullyTransparent = d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = minOf(d.targetMaxDimension, maxTextureSize),
            isTopDown = true,
            isSrgb = useHardwareSrgb,
            isAnisotropicEligible = anisotropicEligible,
        )
    }

    private fun createSolidTexture(
        r: Int,
        g: Int,
        b: Int,
        a: Int,
    ): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return 0
        uploadPool.withScratch(4) { buf ->
            buf
                .put(r.toByte())
                .put(g.toByte())
                .put(b.toByte())
                .put(a.toByte())
                .flip()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            try {
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            } finally {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            }
        }
        return texId
    }

    private fun deleteGlTexture(glId: Int) {
        if (glId != 0) {
            val _ = topDownGlIds.remove(glId)
            val _ = srgbGlIds.remove(glId)
            val _ = anisotropicEligibleGlIds.remove(glId)
            val override = deleteOverride
            if (override != null) {
                override(glId)
            } else {
                glOps.glDeleteTexture(glId)
            }
        }
    }

    fun destroy() {
        coordinator.destroy()
        deleteGlTexture(whiteTextureId)
        whiteTextureId = 0
        deleteGlTexture(transparentTextureId)
        transparentTextureId = 0
        topDownGlIds.clear()
        srgbGlIds.clear()
        anisotropicEligibleGlIds.clear()
        if (sharedPool == null) uploadPool.clear()
    }

    companion object {
        private const val DEFAULT_MAX_TEXTURE_SIZE = 2048
        private const val MAX_UPLOADS_PER_FRAME = 6
        private const val MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        private const val MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L
        private const val MAX_GL_ERROR_DRAIN_COUNT = 8
        internal const val GL_REPEAT_ENUM: Int = 0x2901
        internal const val GL_CLAMP_TO_EDGE_ENUM: Int = 0x812F

        internal fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0

        internal fun supportsFormat(
            profile: TextureCompressionProfile,
            format: TexturePixelFormat,
            isEs3: Boolean = false,
        ): Boolean = format == TexturePixelFormat.RGBA8 ||
            (isEs3 && format == TexturePixelFormat.RG8) ||
            format == profile.opaqueFormat ||
            format == profile.alphaFormat

        /**
         * Plan direct upload of a pre-renormalized tangent-space normal mip chain (`RG8` or `RGBA8`).
         * Returns `null` if [data] uses `RG8` on an OpenGL ES 2.0 context or has malformed mip buffers.
         */
        internal fun planNormalMipChainUpload(
            data: TextureData,
            maxTextureSize: Int,
            isEs3: Boolean,
        ): GlesNormalMipUploadPlan? {
            if (data.width <= 0 || data.height <= 0 || data.levels.isEmpty()) return null
            val isRg8 = data.pixelFormat == TexturePixelFormat.RG8
            if (isRg8 && !isEs3) return null
            if (!isRg8 && data.pixelFormat != TexturePixelFormat.RGBA8) return null
            val bytesPerPixel = if (isRg8) 2 else 4
            val safeLimit = maxTextureSize.coerceAtLeast(1)

            var startLevel = 0
            var uploadW = data.width
            var uploadH = data.height
            while ((uploadW > safeLimit || uploadH > safeLimit) && startLevel + 1 < data.levels.size) {
                uploadW = (uploadW / 2).coerceAtLeast(1)
                uploadH = (uploadH / 2).coerceAtLeast(1)
                startLevel++
            }
            if (uploadW > safeLimit || uploadH > safeLimit) return null

            val availableLevels = data.levels.size - startLevel
            if (availableLevels <= 0) return null
            val pot = isPowerOfTwo(uploadW) && isPowerOfTwo(uploadH)
            val expectedFull = fullMipLevelCount(uploadW, uploadH)
            val wrapMode = if (isEs3 || pot) GL_REPEAT_ENUM else GL_CLAMP_TO_EDGE_ENUM
            val levelsToUpload: Int
            val useMipmapFilter: Boolean
            val maxLevelToSet: Int?
            if (!isEs3) {
                val canMipmap = pot && availableLevels >= expectedFull && availableLevels > 1
                levelsToUpload = if (canMipmap) availableLevels else 1
                useMipmapFilter = canMipmap
                maxLevelToSet = null
            } else {
                levelsToUpload = availableLevels
                useMipmapFilter = levelsToUpload > 1
                maxLevelToSet = if (levelsToUpload < expectedFull) levelsToUpload - 1 else null
            }

            var mipW = uploadW
            var mipH = uploadH
            for (dstLevel in 0 until levelsToUpload) {
                val expectedBytes = mipW.toLong() * mipH.toLong() * bytesPerPixel.toLong()
                if (data.levels[startLevel + dstLevel].size.toLong() != expectedBytes) return null
                mipW = (mipW / 2).coerceAtLeast(1)
                mipH = (mipH / 2).coerceAtLeast(1)
            }
            return GlesNormalMipUploadPlan(
                startLevel = startLevel,
                levelsToUpload = levelsToUpload,
                uploadWidth = uploadW,
                uploadHeight = uploadH,
                isRg8 = isRg8,
                bytesPerPixel = bytesPerPixel,
                wrapMode = wrapMode,
                useMipmapFilter = useMipmapFilter,
                maxLevelToSet = maxLevelToSet,
            )
        }

        internal fun fullMipLevelCount(width: Int, height: Int): Int {
            var levels = 1
            var w = width.coerceAtLeast(1)
            var h = height.coerceAtLeast(1)
            while (w > 1 || h > 1) {
                w = (w / 2).coerceAtLeast(1)
                h = (h / 2).coerceAtLeast(1)
                levels++
            }
            return levels
        }

        /**
         * Plan GLES compressed texture upload parameters:
         * - Skips oversized top mip levels exceeding [maxTextureSize] and returns `null` if no available mip fits.
         * - On ES 2.0 with NPOT dimensions, enforce `GL_CLAMP_TO_EDGE` and non-mipmapped single-level upload.
         * - On ES 2.0 with partial mip chains, fall back to level 0 with `GL_LINEAR` (ES 2.0 lacks `GL_TEXTURE_MAX_LEVEL`).
         * - On ES 3.0 with partial mip chains, upload all available levels and set `GL_TEXTURE_MAX_LEVEL = levels - 1`.
         */
        internal fun planCompressedUpload(
            width: Int,
            height: Int,
            availableLevels: Int,
            isEs3: Boolean,
            maxTextureSize: Int = DEFAULT_MAX_TEXTURE_SIZE,
        ): GlesCompressedUploadPlan? {
            if (width <= 0 || height <= 0 || availableLevels <= 0) return null
            val safeLimit = maxTextureSize.coerceAtLeast(1)
            var startLevel = 0
            var uploadW = width
            var uploadH = height
            while ((uploadW > safeLimit || uploadH > safeLimit) && startLevel + 1 < availableLevels) {
                uploadW = (uploadW / 2).coerceAtLeast(1)
                uploadH = (uploadH / 2).coerceAtLeast(1)
                startLevel++
            }
            if (uploadW > safeLimit || uploadH > safeLimit) return null

            val remainingLevels = availableLevels - startLevel
            val pot = isPowerOfTwo(uploadW) && isPowerOfTwo(uploadH)
            val expectedFull = fullMipLevelCount(uploadW, uploadH)
            val wrapMode = if (isEs3 || pot) GL_REPEAT_ENUM else GL_CLAMP_TO_EDGE_ENUM
            if (!isEs3) {
                val canMipmap = pot && remainingLevels >= expectedFull && remainingLevels > 1
                val levelsToUpload = if (canMipmap) remainingLevels else 1
                return GlesCompressedUploadPlan(
                    startLevel = startLevel,
                    levelsToUpload = levelsToUpload,
                    uploadWidth = uploadW,
                    uploadHeight = uploadH,
                    wrapMode = wrapMode,
                    useMipmapFilter = canMipmap,
                    maxLevelToSet = null,
                )
            }
            val useMipmap = remainingLevels > 1
            val maxLevel = if (remainingLevels < expectedFull) remainingLevels - 1 else null
            return GlesCompressedUploadPlan(
                startLevel = startLevel,
                levelsToUpload = remainingLevels,
                uploadWidth = uploadW,
                uploadHeight = uploadH,
                wrapMode = wrapMode,
                useMipmapFilter = useMipmap,
                maxLevelToSet = maxLevel,
            )
        }
    }
}
