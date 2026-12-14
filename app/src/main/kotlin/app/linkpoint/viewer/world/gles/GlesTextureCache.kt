package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.NativeBufferPool
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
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
)

/**
 * VRAM-bounded LRU OpenGL ES texture cache mirroring [app.linkpoint.viewer.world.GpuTextures].
 *
 * Supports predictive preview mipmaps (with in-place full-resolution promotion), dynamic
 * media textures (dirty-rect sub-uploads via `glTexSubImage2D`), and ES 2.0 NPOT texture
 * parameter safety (`GL_CLAMP_TO_EDGE` + non-mipmapped filtering when required).
 */
internal class GlesTextureCache(
    private val fetcher: TextureFetcher,
    private val isEs3: Boolean,
    private val sharedPool: SharedRenderResourcePool? = null,
) {
    private val uploadPool = sharedPool?.textureStagingPool ?: NativeBufferPool(maxTotalRetainedBytes = 8L * 1024L * 1024L)
    private var preferCompactOpaqueRgb565: Boolean = false

    /**
     * Invoked immediately before [deleteGlTexture] is called for a live GL texture (preview-mip
     * promotion, LRU eviction, or media texture replacement/pruning) so passes holding cached
     * GL texture IDs can rebind or clear them before deletion.
     */
    var onBeforeDestroyTexture: ((textureId: UUID, oldGlId: Int, replacementGlId: Int?) -> Unit)? = null

    init {
        fetcher.configureCompression(TextureCompressionProfile.UNCOMPRESSED, null)
        val _ = sharedPool?.purgeTexturesWhere { it.pixelFormat != TexturePixelFormat.RGBA8 }
    }

    private val backend = object : TextureCacheBackend<GlesTexture> {
        override fun isPreviewMip(texture: GlesTexture): Boolean = texture.isPreviewMip
        override fun targetMaxDimension(texture: GlesTexture): Int = texture.targetMaxDimension
        override fun supportsFormat(format: TexturePixelFormat): Boolean = format == TexturePixelFormat.RGBA8
        override fun isValid(texture: GlesTexture): Boolean = texture.glId != 0
        override fun estimateBytes(data: TextureData): Long = estimatedGlBytes(data)
        override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): GlesTexture = uploadTexture(id, data)
        override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): GlesTexture = createGlMediaTexture(width, height, backgroundColorArgb)

        override fun uploadMediaSubRect(texture: GlesTexture, frame: MediaFrame) {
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
    )
    val uploadsDeferredThisFrame: Boolean
        get() = coordinator.uploadsDeferredThisFrame

    var budgetBytes: Long
        get() = coordinator.budgetBytes
        set(value) {
            coordinator.budgetBytes = value
        }

    var whiteTextureId: Int = 0
        private set
    var transparentTextureId: Int = 0
        private set

    val textureBytesUsed: Long get() = coordinator.textureBytesUsed
    val mediaTextureBytesUsed: Long get() = coordinator.mediaTextureBytesUsed
    val previewMipCount: Int get() = coordinator.previewMipCount
    val upgradedOnGpuCount: Int get() = coordinator.upgradedOnGpuCount

    fun trimMemory(
        tier: MemoryTrimTier,
        protectActiveFrame: Boolean = true,
    ) {
        coordinator.trimMemory(tier, protectActiveFrame = protectActiveFrame)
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
        sharedPool?.pumpAsyncStreams(fetcher, prepareTopDownSlab = false)
    }

    fun canAcceptForegroundUpload(): Boolean = coordinator.canAcceptForegroundUpload()

    fun enqueuePriority(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int = fetcher.maxDimension,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
    ) {
        coordinator.enqueuePriorityLocal(id, priorityTier, distanceSq, targetMaxDimension, highPriority)
        sharedPool?.requestTextureAsync(
            fetcher = fetcher,
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            prepareTopDownSlab = false,
            enqueueGpuUploadIfPooled = false,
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

    /** Warm already-decoded predictive preview mipmaps onto GL strictly within spare preload budget. */
    fun warmReadyPrefetches(maxItems: Int = MAX_PRELOAD_UPLOADS_PER_FRAME): Int = coordinator.warmReadyPrefetches(maxItems)

    fun peekResident(id: UUID): GlesTexture? = coordinator.peekResident(id)

    /** True when this texture is already resident on GL at full resolution (not a preview mip). Thread-safe. */
    fun isResidentFull(id: UUID): Boolean = coordinator.isResidentFull(id)

    /** Test helper for concurrent [isResidentFull] verification on JVM without an active GLES context. */
    internal fun markResidentFullForTest(
        id: UUID,
        resident: Boolean,
    ) = coordinator.markResidentFullForTest(id, resident)

    fun warmPreviewMip(id: UUID): Boolean = coordinator.warmPreviewMip(id)

    fun get(
        id: UUID,
        highPriority: Boolean = false,
        targetMaxDimension: Int = fetcher.maxDimension,
    ): GlesTexture? = coordinator.get(id, highPriority, targetMaxDimension)

    private fun shouldUseCompactRgb565(d: TextureData): Boolean = preferCompactOpaqueRgb565 && !d.hasAlpha && !d.isPreviewMip && !d.isFullyTransparent &&
        !d.pixelFormat.isCompressed && d.levels.isNotEmpty() &&
        d.width > 0 && d.height > 0 && d.levels[0].size == d.width * d.height * 4

    private fun estimatedGlBytes(d: TextureData): Long {
        val full = TextureEviction.gpuBytes(d)
        return if (shouldUseCompactRgb565(d)) (full / 2L).coerceAtLeast(1L) else full
    }

    fun failed(id: UUID): Boolean = coordinator.failed(id)

    fun updateMediaFrame(
        id: UUID,
        frameData: MediaFrame,
        backgroundColorArgb: Int,
        clearFirst: Boolean,
    ): Boolean = coordinator.updateMediaFrame(id, frameData, backgroundColorArgb, clearFirst)

    fun pruneMediaTextures(nowMs: Long) = coordinator.pruneMediaTextures(nowMs)

    private fun createGlMediaTexture(
        width: Int,
        height: Int,
        backgroundColorArgb: Int,
    ): GlesTexture {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return GlesTexture(0, true, width, height)
        val r = ((backgroundColorArgb shr 16) and 0xFF).toByte()
        val g = ((backgroundColorArgb shr 8) and 0xFF).toByte()
        val b = (backgroundColorArgb and 0xFF).toByte()
        val a = ((backgroundColorArgb ushr 24) and 0xFF).toByte()
        val pixels = ByteArray(width * height * 4)
        var i = 0
        while (i < pixels.size) {
            pixels[i] = r
            pixels[i + 1] = g
            pixels[i + 2] = b
            pixels[i + 3] = a
            i += 4
        }
        uploadPool.withScratch(pixels.size) { buf ->
            buf.put(pixels).flip()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            try {
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            } finally {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            }
        }
        return GlesTexture(texId, hasAlpha = true, width = width, height = height)
    }

    private fun uploadTexture(
        id: UUID,
        d: TextureData,
    ): GlesTexture {
        if (d.pixelFormat.isCompressed || d.levels.isEmpty()) {
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)

        // TextureOps stores rows bottom-up for legacy GL, matching OpenGL ES's bottom-left (0,0) UV origin.
        val base = d.levels[0]
        val pot = isPowerOfTwo(d.width) && isPowerOfTwo(d.height)
        val canMipmap = (isEs3 || pot) && d.width > 1 && d.height > 1
        val wrapMode = if (isEs3 || pot) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        val useRgb565 = shouldUseCompactRgb565(d)
        val payload = if (useRgb565) TextureOps.packRgb565(base, d.width * d.height) else base

        uploadPool.withScratch(payload.size) { buf ->
            buf.put(payload).flip()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            try {
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, if (useRgb565) 2 else 1)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    if (useRgb565) GLES20.GL_RGB else GLES20.GL_RGBA,
                    d.width,
                    d.height,
                    0,
                    if (useRgb565) GLES20.GL_RGB else GLES20.GL_RGBA,
                    if (useRgb565) GLES20.GL_UNSIGNED_SHORT_5_6_5 else GLES20.GL_UNSIGNED_BYTE,
                    buf,
                )
                if (useRgb565) {
                    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                }
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrapMode)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrapMode)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                if (canMipmap) {
                    GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
                } else {
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                }
            } finally {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            }
        }
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return GlesTexture(
            glId = texId,
            hasAlpha = d.hasAlpha,
            width = d.width,
            height = d.height,
            isFullyTransparent = d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = d.targetMaxDimension,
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
        if (glId != 0) GLES20.glDeleteTextures(1, intArrayOf(glId), 0)
    }

    fun destroy() {
        coordinator.destroy()
        deleteGlTexture(whiteTextureId)
        whiteTextureId = 0
        deleteGlTexture(transparentTextureId)
        transparentTextureId = 0
        if (sharedPool == null) uploadPool.clear()
    }

    private companion object {
        const val MAX_UPLOADS_PER_FRAME = 6
        const val MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        const val MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L
        fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0
    }
}
