package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import android.opengl.GLES30
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.PredictiveTextureUsageHint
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
)

/** Pure-JVM upload plan for a compressed GLES 2D texture mip chain. */
internal data class GlesCompressedUploadPlan(
    val levelsToUpload: Int,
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
): Boolean = textureWidth > 0 &&
    textureHeight > 0 &&
    frame.dirtyX >= 0 &&
    frame.dirtyY >= 0 &&
    frame.dirtyWidth > 0 &&
    frame.dirtyHeight > 0 &&
    frame.dirtyX.toLong() + frame.dirtyWidth.toLong() <= textureWidth.toLong() &&
    frame.dirtyY.toLong() + frame.dirtyHeight.toLong() <= textureHeight.toLong() &&
    frame.rgba.size.toLong() >= frame.dirtyWidth.toLong() * frame.dirtyHeight.toLong() * 4L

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
) {
    val maxTextureSize: Int =
        if (maxTextureSize > 0) {
            maxTextureSize.coerceAtLeast(TextureFetcher.MIN_PRELOAD_MIP_DIM)
        } else {
            DEFAULT_MAX_TEXTURE_SIZE
        }
    private val uploadPool = sharedPool?.textureStagingPool ?: NativeBufferPool(maxTotalRetainedBytes = 8L * 1024L * 1024L)
    private var preferCompactOpaqueRgb565: Boolean = false
    private val topDownGlIds = HashSet<Int>()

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
            !supportsFormat(compressionProfile, it.pixelFormat) ||
                maxOf(it.width, it.height) > this.maxTextureSize ||
                (effectiveCap < prevCap && (maxOf(it.width, it.height) > effectiveCap || it.targetMaxDimension > effectiveCap))
        }
    }

    internal fun supportsFormat(format: TexturePixelFormat): Boolean = supportsFormat(compressionProfile, format)

    internal fun isTopDownGlId(glId: Int): Boolean = glId != 0 && glId in topDownGlIds

    private val backend = object : TextureCacheBackend<GlesTexture> {
        override fun isPreviewMip(texture: GlesTexture): Boolean = texture.isPreviewMip
        override fun targetMaxDimension(texture: GlesTexture): Int = texture.targetMaxDimension
        override fun supportsFormat(format: TexturePixelFormat): Boolean = supportsFormat(compressionProfile, format)
        override fun isValid(texture: GlesTexture): Boolean = texture.glId != 0
        override fun estimateBytes(data: TextureData): Long = estimatedGlBytes(data)
        override fun estimateBytes(
            data: TextureData,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): Long = estimatedGlBytes(data, allowCompactRgb565)

        override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): GlesTexture = uploadOverride?.invoke(id, data) ?: uploadTexture(id, data, allowCompactRgb565 = true)

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): GlesTexture = uploadOverride?.invoke(id, data) ?: uploadTexture(id, data, allowCompactRgb565)
        override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): GlesTexture = createGlMediaTexture(width, height, backgroundColorArgb)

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
        forceLinearColorSpace = true,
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
        sharedPool?.pumpAsyncStreams(fetcher)
    }

    /** Flush all cached asset textures on the GL thread while preserving active media textures. */
    fun flushCachedTextures() = coordinator.flushCachedTextures()

    fun canAcceptForegroundUpload(): Boolean = coordinator.canAcceptForegroundUpload()

    fun enqueuePriority(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int = fetcher.maxDimension,
        highPriority: Boolean = priorityTier <= PriorityTextureLoadQueue.TIER_OTHER_AVATAR_OR_HUD,
        allowCompactRgb565: Boolean = true,
    ) {
        coordinator.enqueuePriorityLocal(
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            allowCompactRgb565 = allowCompactRgb565,
        )
        sharedPool?.requestTextureAsync(
            fetcher = fetcher,
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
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

    /** Record a predictive preload hint on the GL render thread (GLES always samples in LINEAR). */
    fun recordPrefetchHint(
        id: UUID,
        @Suppress("UNUSED_PARAMETER") colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
    ) = coordinator.recordHint(id, TextureColorSpace.LINEAR, allowCompactRgb565)

    /** Warm already-decoded predictive preview mipmaps onto GL strictly within spare preload budget. */
    fun warmReadyPrefetches(maxItems: Int = MAX_PRELOAD_UPLOADS_PER_FRAME): Int = coordinator.warmReadyPrefetches(maxItems, TextureColorSpace.LINEAR)

    fun peekResident(id: UUID): GlesTexture? = coordinator.peekResident(id)

    /** True when this texture is already resident on GL at full resolution (not a preview mip). Thread-safe. */
    fun isResidentFull(id: UUID): Boolean = coordinator.isResidentFull(id)

    /** Test helper for concurrent [isResidentFull] verification on JVM without an active GLES context. */
    internal fun markResidentFullForTest(
        id: UUID,
        resident: Boolean,
    ) = coordinator.markResidentFullForTest(id, resident)

    /** Record a predictive prefetch hint (normalized to [TextureColorSpace.LINEAR] on OpenGL ES). */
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
        allowCompactRgb565: Boolean = true,
    ): GlesTexture? = coordinator.get(
        id = id,
        highPriority = highPriority,
        targetMaxDimension = targetMaxDimension,
        allowCompactRgb565 = allowCompactRgb565,
    )

    private fun shouldUseCompactRgb565(
        d: TextureData,
        allowCompactRgb565: Boolean = true,
    ): Boolean = preferCompactOpaqueRgb565 && allowCompactRgb565 && !d.hasAlpha && !d.isPreviewMip && !d.isFullyTransparent &&
        !d.pixelFormat.isCompressed && d.levels.isNotEmpty() &&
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
     * Return a resident media texture for [id] without triggering asset fetches or priority
     * queueing when no media frame has arrived yet. Refreshes media last-used timestamp on hit.
     */
    fun getResidentMedia(id: UUID): GlesTexture? = if (peekResident(id) != null) {
        get(id, highPriority = false)
    } else {
        null
    }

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
        val safeW = width.coerceIn(1, maxTextureSize)
        val safeH = height.coerceIn(1, maxTextureSize)
        val override = createMediaTextureIdOverride
        val texId = if (override != null) {
            override(safeW, safeH, backgroundColorArgb)
        } else {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val generated = ids[0]
            if (generated != 0) {
                val r = ((backgroundColorArgb shr 16) and 0xFF).toByte()
                val g = ((backgroundColorArgb shr 8) and 0xFF).toByte()
                val b = (backgroundColorArgb and 0xFF).toByte()
                val a = ((backgroundColorArgb ushr 24) and 0xFF).toByte()
                val pixels = ByteArray(safeW * safeH * 4)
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
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, generated)
                    try {
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, safeW, safeH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    } finally {
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                    }
                }
            }
            generated
        }
        if (texId == 0) return GlesTexture(0, true, safeW, safeH)
        val _ = topDownGlIds.add(texId)
        return GlesTexture(texId, hasAlpha = true, width = safeW, height = safeH, isTopDown = true)
    }

    private fun uploadTexture(
        id: UUID,
        d: TextureData,
        allowCompactRgb565: Boolean = true,
    ): GlesTexture {
        if (d.width <= 0 || d.height <= 0 || d.levels.isEmpty()) {
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        if (d.pixelFormat.isCompressed) {
            return uploadCompressedTexture(id, d)
        }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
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
        val payload = if (useRgb565) TextureOps.packRgb565(base, uploadW * uploadH) else base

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
                    uploadW,
                    uploadH,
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
            width = uploadW,
            height = uploadH,
            isFullyTransparent = d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = minOf(d.targetMaxDimension, maxTextureSize),
            isTopDown = false,
        )
    }

    private fun uploadCompressedTexture(
        id: UUID,
        d: TextureData,
    ): GlesTexture {
        if (!supportsFormat(compressionProfile, d.pixelFormat)) {
            return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        }
        val glFormat = GlesTextureCompressionPolicy.glCompressedInternalFormat(d.pixelFormat)
            ?: return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
        val plan = planCompressedUpload(d.width, d.height, d.levels.size, isEs3)
        for (level in 0 until plan.levelsToUpload) {
            if (d.levels[level].isEmpty()) {
                return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)
            }
        }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return GlesTexture(0, d.hasAlpha, d.width, d.height, d.isFullyTransparent, d.isPreviewMip)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        try {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, plan.wrapMode)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, plan.wrapMode)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                if (plan.useMipmapFilter) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR,
            )
            if (isEs3 && plan.maxLevelToSet != null) {
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, plan.maxLevelToSet)
            }
            var mipW = d.width
            var mipH = d.height
            for (level in 0 until plan.levelsToUpload) {
                val levelBytes = d.levels[level]
                uploadPool.withScratch(levelBytes.size) { buf ->
                    buf.put(levelBytes).flip()
                    GLES20.glCompressedTexImage2D(
                        GLES20.GL_TEXTURE_2D,
                        level,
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
        } finally {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        val _ = topDownGlIds.add(texId)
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
            targetMaxDimension = minOf(d.targetMaxDimension, maxTextureSize),
            isTopDown = true,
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
            val override = deleteOverride
            if (override != null) {
                override(glId)
            } else {
                GLES20.glDeleteTextures(1, intArrayOf(glId), 0)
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
        if (sharedPool == null) uploadPool.clear()
    }

    companion object {
        private const val DEFAULT_MAX_TEXTURE_SIZE = 2048
        private const val MAX_UPLOADS_PER_FRAME = 6
        private const val MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        private const val MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L
        internal const val GL_REPEAT_ENUM: Int = 0x2901
        internal const val GL_CLAMP_TO_EDGE_ENUM: Int = 0x812F

        internal fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0

        internal fun supportsFormat(
            profile: TextureCompressionProfile,
            format: TexturePixelFormat,
        ): Boolean = format == TexturePixelFormat.RGBA8 ||
            format == profile.opaqueFormat ||
            format == profile.alphaFormat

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
         * - On ES 2.0 with NPOT dimensions, enforce `GL_CLAMP_TO_EDGE` and non-mipmapped single-level upload.
         * - On ES 2.0 with partial mip chains, fall back to level 0 with `GL_LINEAR` (ES 2.0 lacks `GL_TEXTURE_MAX_LEVEL`).
         * - On ES 3.0 with partial mip chains, upload all available levels and set `GL_TEXTURE_MAX_LEVEL = levels - 1`.
         */
        internal fun planCompressedUpload(
            width: Int,
            height: Int,
            availableLevels: Int,
            isEs3: Boolean,
        ): GlesCompressedUploadPlan {
            val safeLevels = availableLevels.coerceAtLeast(1)
            val pot = isPowerOfTwo(width) && isPowerOfTwo(height)
            val expectedFull = fullMipLevelCount(width, height)
            val wrapMode = if (isEs3 || pot) GL_REPEAT_ENUM else GL_CLAMP_TO_EDGE_ENUM
            if (!isEs3) {
                val canMipmap = pot && safeLevels >= expectedFull && safeLevels > 1
                val levelsToUpload = if (canMipmap) safeLevels else 1
                return GlesCompressedUploadPlan(
                    levelsToUpload = levelsToUpload,
                    wrapMode = wrapMode,
                    useMipmapFilter = canMipmap,
                    maxLevelToSet = null,
                )
            }
            val useMipmap = safeLevels > 1
            val maxLevel = if (safeLevels < expectedFull) safeLevels - 1 else null
            return GlesCompressedUploadPlan(
                levelsToUpload = safeLevels,
                wrapMode = wrapMode,
                useMipmapFilter = useMipmap,
                maxLevelToSet = maxLevel,
            )
        }
    }
}
