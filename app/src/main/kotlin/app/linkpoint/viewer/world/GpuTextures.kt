package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.SharedTextureStreamer
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
import app.linkpoint.viewer.world.shared.defaultTextureUsage
import com.google.android.filament.Engine
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executor

/** The uploaded texture plus its decoded width (the spot-projector pass needs the width for `PROJECTOR_LOD` = log2(width) — design §6, E-3 material pass, session 246; the fetcher releases decoded pixels after upload, so the width is remembered here). */
class GpuTexture(
    val texture: Texture,
    val hasAlpha: Boolean,
    val width: Int,
    val isFullyTransparent: Boolean = false,
    val isPreviewMip: Boolean = false,
    val targetMaxDimension: Int = width,
    val pixelFormat: TexturePixelFormat = TexturePixelFormat.RGBA8,
    val requiresShaderSrgbDecode: Boolean = false,
    val height: Int = width,
)

/**
 * Turns fetched, decoded textures into Filament textures (with their mip chains) on first use.
 *
 * GPU memory is bounded (design §6, session 231): every uploaded texture is accounted by its
 * exact mip-chain bytes ([TextureEviction.gpuBytes]) and, on upload, least-recently-used
 * textures not used this frame are evicted until the projected total is within
 * [TextureEviction.DEFAULT_BUDGET_BYTES]. Without this the map below grew without bound —
 * the android-kotlin stress run's unbounded GPU texture memory. A texture used this frame is
 * never evicted; a single texture larger than the whole budget is still admitted.
 *
 * Media textures (design §6, Phase 5 playback) live apart: their ids are viewer-local
 * (`LLMediaEntry::getMediaID`), never asset ids, so the fetcher can never resolve them —
 * before this registry a media face sat in "still downloading" forever. A media texture is
 * registered on the first frame, filled with the background colour (the viewer's
 * `updateMediaImage` clear), and updated dirty-rect by dirty-rect; it is pruned after
 * 30 s idle (the viewer's `MAX_INACTIVE_TIME`). Media textures are not LRU-evicted with
 * the asset textures — the impl registry bounds them instead — and they carry no mip
 * chain (levels = 1, like the viewer's per-update recreated texture).
 */
class GpuTextures(
    private val engine: Engine,
    private val fetcher: TextureFetcher,
    private val sharedPool: SharedRenderResourcePool? = null,
    blockCompressor: TextureBlockCompressor? = NativeTextureCompressor.takeIf { it.isAvailable },
    initialBudgetBytes: Long = TextureEviction.DEFAULT_BUDGET_BYTES,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    maxTextureSize: Int = ObjectMediaPlayback.MAX_TEXTURE_SIZE,
    allowGpuMipmapGeneration: Boolean = true,
) {
    /** Hardware media texture ceiling (px). */
    val maxTextureSize: Int = maxTextureSize.coerceAtLeast(1)

    /** Active tier media texture dimension cap (px), updated via [updateDeviceTier]. */
    @Volatile
    var maxMediaTextureDimension: Int = RenderTierPolicy.forTier(deviceTier).maxMediaTextureDimension
        private set

    val effectiveMediaMaxDimension: Int
        get() = minOf(maxMediaTextureDimension.coerceAtLeast(1), maxTextureSize)

    /** Update the active [DeviceTier] media texture ceiling on the render thread. */
    fun updateDeviceTier(tier: DeviceTier) {
        val previousCap = effectiveMediaMaxDimension
        maxMediaTextureDimension = RenderTierPolicy.forTier(tier).maxMediaTextureDimension
        if (effectiveMediaMaxDimension < previousCap) {
            coordinator.evictOversizedMediaTextures()
        }
    }

    /** Hardware-supported compressed texture target pair probed once from Filament at startup. */
    val compressionProfile: TextureCompressionProfile = probeCompressionProfile(engine)

    /** Hardware support flags probed once at startup via `Texture.isTextureFormatSupported`. */
    val supportsSrgb8A8: Boolean = probeFormatSupport(engine, Texture.InternalFormat.SRGB8_A8)
    val supportsRgb565: Boolean = probeFormatSupport(engine, Texture.InternalFormat.RGB565)
    val supportsSrgb8A8Mipmaps: Boolean = resolveGpuMipmapSupport(
        allowGpuMipmapGeneration = allowGpuMipmapGeneration,
        formatMipmappable = probeFormatMipmappable(engine, Texture.InternalFormat.SRGB8_A8),
    )
    val supportsRgb565Mipmaps: Boolean = resolveGpuMipmapSupport(
        allowGpuMipmapGeneration = allowGpuMipmapGeneration,
        formatMipmappable = probeFormatMipmappable(engine, Texture.InternalFormat.RGB565),
    )
    val supportsRgba8Mipmaps: Boolean = resolveGpuMipmapSupport(
        allowGpuMipmapGeneration = allowGpuMipmapGeneration,
        formatMipmappable = probeFormatMipmappable(engine, Texture.InternalFormat.RGBA8),
    )
    private val supportsSrgbAstc4x4: Boolean = probeFormatSupport(engine, Texture.InternalFormat.SRGB8_ALPHA8_ASTC_4x4)
    private val supportsSrgbEtc2Rgba8: Boolean = probeFormatSupport(engine, Texture.InternalFormat.ETC2_EAC_SRGBA8)
    private val supportsSrgbEtc2Rgb8: Boolean = probeFormatSupport(engine, Texture.InternalFormat.ETC2_SRGB8)

    /** Driven per-frame by [AdaptiveFrameGovernor.BudgetSnapshot.preferCompactOpaqueRgb565]. */
    internal var preferCompactOpaqueRgb565: Boolean = false
        private set

    init {
        if (compressionProfile.isEnabled && blockCompressor != null) {
            fetcher.configureCompression(compressionProfile, blockCompressor)
        }
    }

    private val uploadStagingPool =
        sharedPool?.textureStagingPool ?: NativeBufferPool(
            minSlabBytes = 4 * 1024,
            maxRetainedSlabBytes = 4 * 1024 * 1024,
            maxTotalRetainedBytes = 12L * 1024L * 1024L,
        )

    /**
     * Invoked immediately before [engine.destroyTexture] is called for a live texture (preview-mip
     * promotion, LRU eviction, or media texture replacement/pruning). Consumers MUST rebind any
     * `MaterialInstance` sampler currently referencing `oldTexture` to `replacement` (or a safe
     * placeholder texture) before this callback returns so Filament's `FMaterialInstance::commit()`
     * never encounters a destroyed texture handle.
     */
    var onBeforeDestroyTexture: ((textureId: UUID, oldTexture: Texture, replacement: Texture?, replacementRequiresShaderSrgbDecode: Boolean) -> Unit)? = null

    private fun isUncompressedFormatMipmappable(format: Texture.InternalFormat): Boolean = when (format) {
        Texture.InternalFormat.SRGB8_A8 -> supportsSrgb8A8Mipmaps
        Texture.InternalFormat.RGB565 -> supportsRgb565Mipmaps
        Texture.InternalFormat.RGBA8 -> supportsRgba8Mipmaps
        else -> false
    }

    private fun isCompressedSrgbSupported(format: TexturePixelFormat): Boolean = when (format) {
        TexturePixelFormat.ASTC_4X4 -> supportsSrgbAstc4x4
        TexturePixelFormat.ETC2_EAC_RGBA8 -> supportsSrgbEtc2Rgba8
        TexturePixelFormat.ETC2_RGB8 -> supportsSrgbEtc2Rgb8
        TexturePixelFormat.RGBA8 -> supportsSrgb8A8
        TexturePixelFormat.RG8 -> false
    }

    private val backend = object : TextureCacheBackend<GpuTexture> {
        override fun isPreviewMip(texture: GpuTexture): Boolean = texture.isPreviewMip
        override fun targetMaxDimension(texture: GpuTexture): Int = texture.targetMaxDimension
        override fun supportsFormat(format: TexturePixelFormat): Boolean = supportsFormat(compressionProfile, format)
        override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)

        override fun estimateBytes(
            data: TextureData,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): Long = estimateGpuBytes(
            data = data,
            useCompactRgb565 = shouldUseCompactRgb565(
                data = data,
                colorSpace = colorSpace,
                preferCompactOpaqueRgb565 = preferCompactOpaqueRgb565,
                allowCompactRgb565 = allowCompactRgb565,
                supportsRgb565 = supportsRgb565,
            ),
        )

        override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): GpuTexture = uploadTexture(id, data, entry, TextureColorSpace.LINEAR, allowCompactRgb565 = true)

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
            colorSpace: TextureColorSpace,
            allowCompactRgb565: Boolean,
        ): GpuTexture = uploadTexture(id, data, entry, colorSpace, allowCompactRgb565)

        override fun maxMediaDimension(): Int = effectiveMediaMaxDimension

        override fun supportsSrgbMedia(): Boolean = supportsSrgb8A8

        override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): GpuTexture = createFilamentMediaTexture(width, height, backgroundColorArgb, TextureColorSpace.LINEAR)

        override fun createMediaTexture(
            width: Int,
            height: Int,
            backgroundColorArgb: Int,
            colorSpace: TextureColorSpace,
        ): GpuTexture = createFilamentMediaTexture(width, height, backgroundColorArgb, colorSpace)

        override fun resolveMediaTextureView(
            texture: GpuTexture,
            colorSpace: TextureColorSpace,
        ): GpuTexture = GpuTextures.resolveMediaTextureView(texture = texture, colorSpace = colorSpace)

        override fun estimateMediaBytes(texture: GpuTexture, requestedWidth: Int, requestedHeight: Int): Long = texture.width.toLong() * texture.height.toLong() * 4L

        override fun mediaTextureExceedsCap(texture: GpuTexture): Boolean {
            val cap = effectiveMediaMaxDimension
            return texture.width > cap || texture.height > cap
        }

        override fun uploadMediaSubRect(texture: GpuTexture, frame: MediaFrame) {
            if (!mediaSubRectFitsTexture(texture.width, texture.height, frame)) {
                return
            }
            val descriptor = createMediaSubRectPixelBufferDescriptor(frame, uploadStagingPool)
            try {
                texture.texture.setImage(
                    engine,
                    0,
                    frame.dirtyX,
                    frame.dirtyY,
                    frame.dirtyWidth,
                    frame.dirtyHeight,
                    descriptor,
                )
            } catch (err: Throwable) {
                uploadStagingPool.release(descriptor.storage as? ByteBuffer)
                throw err
            }
        }

        override fun destroyPromotedPreview(id: UUID, oldTexture: GpuTexture, replacement: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, replacement.texture, replacement.requiresShaderSrgbDecode)
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(oldTexture.texture)
            } else {
                engine.destroyTexture(oldTexture.texture)
            }
        }

        override fun destroyReplacedMedia(id: UUID, oldTexture: GpuTexture, replacement: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, replacement.texture, replacement.requiresShaderSrgbDecode)
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(oldTexture.texture)
            } else {
                engine.destroyTexture(oldTexture.texture)
            }
        }

        override fun destroyPrunedMedia(id: UUID, oldTexture: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, null, false)
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(oldTexture.texture)
            } else {
                engine.destroyTexture(oldTexture.texture)
            }
        }

        override fun destroyEvictedTexture(id: UUID, oldTexture: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, null, false)
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(oldTexture.texture)
            } else {
                engine.destroyTexture(oldTexture.texture)
            }
        }

        override fun destroyOnTeardown(texture: GpuTexture) {
            if (textureDestroyer != null) {
                textureDestroyer.destroyImmediately(texture.texture)
            } else {
                engine.destroyTexture(texture.texture)
            }
        }
    }

    private val coordinator = SharedTextureCacheCoordinator(
        fetcher = fetcher,
        sharedPool = sharedPool,
        backend = backend,
        maxUploadsPerFrame = MAX_UPLOADS_PER_FRAME,
        maxPreloadUploadsPerFrame = MAX_PRELOAD_UPLOADS_PER_FRAME,
        maxUploadBytesPerFrame = MAX_UPLOAD_BYTES_PER_FRAME,
        initialBudgetBytes = initialBudgetBytes,
    )

    /** True when at least one already-decoded texture was deferred by the per-frame count/byte budget. */
    val uploadsDeferredThisFrame: Boolean
        get() = coordinator.uploadsDeferredThisFrame

    /** Configurable GPU texture VRAM cap in bytes (updated live from Settings -> VRAM Budget). */
    var budgetBytes: Long
        get() = coordinator.budgetBytes
        set(value) {
            coordinator.budgetBytes = value
        }

    /** Update GPU texture budget and immediately evict non-active textures on the Filament render thread. */
    fun applyBudgetBytes(newBudgetBytes: Long) {
        coordinator.applyBudgetBytes(newBudgetBytes)
    }

    /** Enforce the current [budgetBytes] by immediately evicting non-active textures on the Filament render thread. */
    fun enforceBudget() {
        coordinator.enforceBudget()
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

    /** Exact GPU bytes currently held (sum of the uploaded mip chains). */
    val textureBytesUsed: Long get() = coordinator.textureBytesUsed

    /** Exact GPU bytes currently held by media textures (no mip chains). */
    val mediaTextureBytesUsed: Long get() = coordinator.mediaTextureBytesUsed

    internal val localUploadStagingPoolPooledBytes: Long
        get() = if (sharedPool == null) uploadStagingPool.pooledBytes else 0L

    /** Evict GPU textures according to [tier] via [SharedTextureCacheCoordinator.trimMemory]. */
    fun trimMemory(
        tier: MemoryTrimTier,
        protectActiveFrame: Boolean = true,
    ) {
        coordinator.trimMemory(tier, protectActiveFrame = protectActiveFrame)
        if (tier.isAggressive && sharedPool == null) {
            uploadStagingPool.clear()
        }
    }

    /** Total textures promoted in-place from a predictive preview mipmap to full resolution on the GPU. */
    val upgradedOnGpuCount: Int get() = coordinator.upgradedOnGpuCount

    /** Called once per frame so a burst of arrivals does not stall one frame. */
    fun beginFrame(budget: AdaptiveFrameGovernor.BudgetSnapshot? = null) {
        preferCompactOpaqueRgb565 = budget?.preferCompactOpaqueRgb565 ?: false
        coordinator.beginFrameBudget(budget)
        sharedPool?.pumpAsyncStreams(fetcher)
    }

    /** Enqueue a needed texture into the deduplicated distance/priority load queue and async streamer. */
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

    /** Drain highest-priority ready textures within this frame's count, byte, and ns time budget. */
    fun drainPriorityQueue(maxItems: Int = MAX_UPLOADS_PER_FRAME): Int = drainPriorityQueueAndCollectUploaded(maxItems).size

    /**
     * Drain decoded visible textures from the shared async stream queue and local load queue into
     * GPU memory before issuing draw calls, returning all newly uploaded/promoted texture IDs.
     */
    fun drainPriorityQueueAndCollectUploaded(
        maxItems: Int = MAX_UPLOADS_PER_FRAME,
        maxPriorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_DISTANT,
    ): Set<UUID> = coordinator.drainPriorityQueueAndCollectUploaded(maxItems, maxPriorityTier)

    /** Record a predictive preload color-space hint on the render thread without enqueueing foreground work. */
    fun recordPrefetchHint(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.SRGB,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ) = coordinator.recordHint(id, colorSpace, allowCompactRgb565, usage)

    /** Warm already-decoded predictive preview mipmaps onto the GPU strictly within spare preload budget. */
    fun warmReadyPrefetches(
        maxItems: Int = MAX_PRELOAD_UPLOADS_PER_FRAME,
        defaultColorSpace: TextureColorSpace = TextureColorSpace.SRGB,
    ): Int = coordinator.warmReadyPrefetches(maxItems, defaultColorSpace)

    /** Inspect an already-uploaded GPU texture in [colorSpace] and [usage] without triggering a fetch or upload. */
    fun peekResident(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): GpuTexture? = coordinator.peekResident(id, colorSpace, usage, allowCompactRgb565)

    /** Inspect any already-uploaded GPU texture variant (media, SRGB, LINEAR, or TANGENT_NORMAL) without triggering a fetch. */
    fun peekAnyResident(id: UUID): GpuTexture? = coordinator.peekAnyResident(id)

    /** True when this texture is already resident on the GPU at full resolution (not a preview mip). Thread-safe. */
    fun isResidentFull(id: UUID): Boolean = coordinator.isResidentFull(id)

    /** True when this texture is resident at full resolution in [colorSpace] and [usage]. Thread-safe. */
    fun isResidentFull(
        id: UUID,
        colorSpace: TextureColorSpace,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): Boolean = coordinator.isResidentFull(id, colorSpace, usage, allowCompactRgb565)

    /** Test helper for concurrent [isResidentFull] verification on JVM without a native Filament Engine. */
    internal fun markResidentFullForTest(
        id: UUID,
        resident: Boolean,
    ) = coordinator.markResidentFullForTest(id, resident)

    /** Record a predictive prefetch usage hint so ready prefetches warm in the matching color space. */
    fun recordPrefetchHint(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ) = coordinator.recordPrefetchHint(id, usageHint)

    /**
     * Proactively upload an already-decoded predictive preview mipmap onto the GPU when spare
     * per-frame count & byte upload budget remains, so the texture is ready before viewport entry.
     */
    fun warmPreviewMip(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.SRGB,
        allowCompactRgb565: Boolean = true,
    ): Boolean = coordinator.warmPreviewMip(id, colorSpace, allowCompactRgb565)

    /**
     * Proactively upload an already-decoded predictive preview mipmap using its propagated
     * [PredictiveTextureUsageHint] so color and data maps warm in their target color space.
     */
    fun warmPreviewMip(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ): Boolean = coordinator.warmPreviewMip(id, usageHint)

    /**
     * The uploaded texture, or null while downloading/decoding or failed.
     *
     * When a predictive low-res preview mipmap is available (either pre-uploaded or decoded in
     * [TextureFetcher]), returns it immediately while triggering/completing full-resolution
     * promotion in place so avatars and world objects never flash gray before sharpening.
     */
    fun get(
        id: UUID,
        highPriority: Boolean = false,
        targetMaxDimension: Int = fetcher.maxDimension,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ): GpuTexture? = coordinator.get(id, highPriority, targetMaxDimension, colorSpace, allowCompactRgb565, usage)

    fun failed(id: UUID): Boolean = coordinator.failed(id)

    /** Refresh the LRU timestamp of any resident variant of [id] when unbound from a surface. */
    fun touch(id: UUID) {
        coordinator.touch(id)
    }

    /**
     * Return a resident media texture for [id] without triggering asset fetches or priority
     * queueing when no media frame has arrived yet or after a media texture was evicted.
     */
    fun getResidentMedia(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): GpuTexture? = coordinator.getResidentMedia(id, colorSpace)

    /**
     * Upload one decoded media frame into its texture (design §6, Phase 5
     * playback; the viewer's `doMediaTexUpdate`, `llviewermedia.cpp:3107`).
     * The texture is (re)created — filled with [backgroundColorArgb], the
     * viewer's `updateMediaImage` clear — when there is none yet, when the
     * frame's size changed, or when [clearFirst] is set (plugin change);
     * otherwise only the frame's dirty rect is uploaded, via Filament's
     * sub-rect `setImage`. Returns false when the frame is invalid. Unlike
     * the viewer, the trunk does NOT recreate the GL texture on every update
     * (the viewer does so only to dodge a Windows/Nvidia GL blocking quirk).
     * The dirty rect's V orientation is passed through unchanged — whether
     * dirtyY counts from the top is not pinned at cf58687 and a device run
     * must confirm which edge is up.
     */
    fun updateMediaFrame(
        id: UUID,
        frame: MediaFrame,
        backgroundColorArgb: Int,
        clearFirst: Boolean,
    ): Boolean = coordinator.updateMediaFrame(id, frame, backgroundColorArgb, clearFirst)

    private fun createFilamentMediaTexture(
        width: Int,
        height: Int,
        backgroundColorArgb: Int,
        colorSpace: TextureColorSpace,
    ): GpuTexture {
        val (safeW, safeH) = clampMediaTextureDimensions(
            width = width,
            height = height,
            tierMaxDimension = maxMediaTextureDimension,
            hardwareMaxTextureSize = maxTextureSize,
        )
        val internalFormat = resolveMediaInternalFormat(
            colorSpace = colorSpace,
            supportsSrgb8A8 = supportsSrgb8A8,
        )
        val requiresShaderSrgbDecode = requiresShaderSrgbDecode(colorSpace, internalFormat)
        val t =
            Texture
                .Builder()
                .width(safeW)
                .height(safeH)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(internalFormat)
                .build(engine)
        val descriptor = createMediaClearPixelBufferDescriptor(safeW, safeH, backgroundColorArgb, uploadStagingPool)
        try {
            t.setImage(engine, 0, descriptor)
        } catch (err: Throwable) {
            uploadStagingPool.release(descriptor.storage as? ByteBuffer)
            throw err
        }
        return GpuTexture(
            texture = t,
            hasAlpha = true,
            width = safeW,
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
            height = safeH,
        )
    }

    /** Drop media textures idle longer than [ObjectMediaPlayback.MAX_INACTIVE_MS] (the viewer's 30 s rule). */
    fun pruneMediaTextures(nowMs: Long) = coordinator.pruneMediaTextures(nowMs)

    /** Force-evict all resident media textures on the render thread (e.g. explicit cache clear or grid switch). */
    fun clearMediaTextures() = coordinator.pruneMediaTextures(nowMs = 0L, forceAll = true)

    /** Flush all cached asset textures on the render thread while preserving active media textures. */
    fun flushCachedTextures() = coordinator.flushCachedTextures()

    /** Evict all resident GPU variants of [id] on the Filament render thread. */
    fun evictTexture(id: UUID): Boolean = coordinator.evictTexture(id)

    /** Evict all resident GPU allocations for synthetic Local Texture UUIDs on the render thread. */
    fun evictLocalTextures(): Int = coordinator.evictLocalTextures()

    private fun uploadTexture(
        id: UUID,
        d: TextureData,
        @Suppress("UNUSED_PARAMETER") entry: SharedTextureEntry?,
        colorSpace: TextureColorSpace,
        allowCompactRgb565: Boolean,
    ): GpuTexture {
        val compressedType = filamentCompressedType(d.pixelFormat, colorSpace, ::isCompressedSrgbSupported)
        var requiresShaderSrgbDecode = false
        val t =
            if (compressedType != null && d.levels.isNotEmpty()) {
                val levels = d.levels.size.coerceAtLeast(1)
                val internalFormat = filamentInternalFormat(d.pixelFormat, colorSpace, ::isCompressedSrgbSupported)
                requiresShaderSrgbDecode = requiresShaderSrgbDecode(colorSpace, internalFormat)
                val tex =
                    Texture
                        .Builder()
                        .width(d.width)
                        .height(d.height)
                        .levels(levels)
                        .sampler(Texture.Sampler.SAMPLER_2D)
                        .format(internalFormat)
                        .usage(Texture.Usage.DEFAULT)
                        .build(engine)
                // Compressed levels are pre-generated top-down on background decode workers.
                // Upload every mip level directly and skip generateMipmaps (unsupported on compressed formats).
                for (level in 0 until levels) {
                    val descriptor = createCompressedLevelDescriptor(d.levels[level], compressedType, uploadStagingPool)
                    try {
                        tex.setImage(engine, level, descriptor)
                    } catch (err: Throwable) {
                        uploadStagingPool.release(descriptor.storage as? ByteBuffer)
                        throw err
                    }
                }
                tex
            } else if ((d.pixelFormat == TexturePixelFormat.RG8 || (d.usage.isTangentNormalMap && d.isTopDown)) && d.levels.isNotEmpty()) {
                val levels = d.levels.size.coerceAtLeast(1)
                val isRg8 = d.pixelFormat == TexturePixelFormat.RG8
                val internalFormat = if (isRg8) Texture.InternalFormat.RG8 else Texture.InternalFormat.RGBA8
                val pixelFormat = if (isRg8) Texture.Format.RG else Texture.Format.RGBA
                val tex =
                    Texture
                        .Builder()
                        .width(d.width)
                        .height(d.height)
                        .levels(levels)
                        .sampler(Texture.Sampler.SAMPLER_2D)
                        .format(internalFormat)
                        .usage(Texture.Usage.DEFAULT)
                        .build(engine)
                // Pre-renormalized top-down normal mip chain (RG8 for opaque normals, RGBA8 for
                // alpha-bearing legacy specular glossiness normals). Upload every mip level directly
                // and skip generateMipmaps so hardware box filtering never corrupts unit-length normals.
                for (level in 0 until levels) {
                    val descriptor = createRawUncompressedLevelDescriptor(d.levels[level], pixelFormat, uploadStagingPool)
                    try {
                        tex.setImage(engine, level, descriptor)
                    } catch (err: Throwable) {
                        uploadStagingPool.release(descriptor.storage as? ByteBuffer)
                        throw err
                    }
                }
                tex
            } else {
                val requestedLevels = maxOf(d.levels.size, d.expectedGpuMipLevels()).coerceAtLeast(1)
                val useRgb565 = shouldUseCompactRgb565(
                    data = d,
                    colorSpace = colorSpace,
                    preferCompactOpaqueRgb565 = preferCompactOpaqueRgb565,
                    allowCompactRgb565 = allowCompactRgb565,
                    supportsRgb565 = supportsRgb565,
                )
                val internalFormat = resolveUncompressedInternalFormat(
                    colorSpace = colorSpace,
                    useCompactRgb565 = useRgb565,
                    supportsSrgb8A8 = supportsSrgb8A8,
                )
                requiresShaderSrgbDecode = requiresShaderSrgbDecode(colorSpace, internalFormat)
                val mipPlan = resolveUncompressedMipPlan(
                    requestedLevels = requestedLevels,
                    formatMipmappable = isUncompressedFormatMipmappable(internalFormat),
                )
                val tex =
                    Texture
                        .Builder()
                        .width(d.width)
                        .height(d.height)
                        .levels(mipPlan.levels)
                        .sampler(Texture.Sampler.SAMPLER_2D)
                        .format(internalFormat)
                        .usage(Texture.Usage.DEFAULT or mipPlan.usage)
                        .build(engine)
                // Upload level 0 top-row-first (TextureOps stores rows bottom-up for legacy GL, while
                // Filament shaders compile with flipUV:true and expect top-row-first Texture.setImage data).
                // Borrow a direct staging slab from textureStagingPool and return it strictly inside
                // Filament's PixelBufferDescriptor completion callback once the render thread finishes reading.
                // Generate mipmaps on the GPU only when Texture.isTextureFormatMipmappable confirms
                // hardware blit/filter support (required on Vulkan to avoid black uninitialized mips);
                // when internalFormat is SRGB8_A8, hardware mipmap generation filters in linear space.
                val descriptor = if (useRgb565) {
                    createTopDownRgb565PixelBufferDescriptor(d, uploadStagingPool)
                } else {
                    createTopDownPixelBufferDescriptor(d, uploadStagingPool)
                }
                try {
                    tex.setImage(engine, 0, descriptor)
                } catch (err: Throwable) {
                    uploadStagingPool.release(descriptor.storage as? ByteBuffer)
                    throw err
                }
                if (mipPlan.generateGpuMipmaps) tex.generateMipmaps(engine)
                tex
            }
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return buildUploadedGpuTexture(
            texture = t,
            data = d,
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
        )
    }

    fun destroy() {
        coordinator.destroy()
        if (sharedPool == null) uploadStagingPool.clear()
    }

    companion object {
        private const val MAX_UPLOADS_PER_FRAME = 8
        private const val MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        private const val MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L

        private val DIRECT_CALLBACK_EXECUTOR = Executor { runnable -> runnable.run() }

        /** Safe runtime Filament format support query (returns false on JVM tests without native engine). */
        internal fun probeFormatSupport(engine: Engine, format: Texture.InternalFormat): Boolean = runCatching { Texture.isTextureFormatSupported(engine, format) }.getOrDefault(false)

        /**
         * Safe runtime Filament mipmappability query (returns false on JVM tests without native engine).
         * On Vulkan, `Texture.generateMipmaps(engine)` requires `BLIT_SRC | BLIT_DST | SAMPLED_IMAGE_FILTER_LINEAR`
         * format support, which `isTextureFormatSupported` alone does not guarantee.
         */
        internal fun probeFormatMipmappable(engine: Engine, format: Texture.InternalFormat): Boolean = runCatching { Texture.isTextureFormatMipmappable(engine, format) }.getOrDefault(false)

        /**
         * Combine the backend-level [allowGpuMipmapGeneration] policy with Filament's per-format
         * [formatMipmappable] probe. Software OpenGL ES renderers pass `allowGpuMipmapGeneration = false`
         * so uncompressed 2D and 2D-array textures clamp to `levels = 1` without invoking
         * `Texture.generateMipmaps(engine)`.
         */
        internal fun resolveGpuMipmapSupport(
            allowGpuMipmapGeneration: Boolean,
            formatMipmappable: Boolean,
        ): Boolean = allowGpuMipmapGeneration && formatMipmappable

        /** Resolved mip level count, immutable `Texture.Usage` mask, and GPU mipmap-generation flag. */
        internal data class UncompressedMipPlan(
            val levels: Int,
            val usage: Int,
            val generateGpuMipmaps: Boolean,
        )

        /**
         * Resolve the safe mipmap allocation and usage plan for an uncompressed 2D texture.
         *
         * When [requestedLevels] > 1 and [formatMipmappable] is true, allocates the full mip chain
         * with `Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE` and schedules GPU mipmap
         * generation. When the GPU/Vulkan driver reports the format as non-mipmappable, clamps
         * `levels` to `1` and omits `GEN_MIPMAPPABLE` / `generateMipmaps` so `LINEAR_MIPMAP_LINEAR`
         * samplers always read the uploaded level-0 image instead of uninitialized black mip levels.
         */
        internal fun resolveUncompressedMipPlan(
            requestedLevels: Int,
            formatMipmappable: Boolean,
        ): UncompressedMipPlan = if (requestedLevels > 1 && formatMipmappable) {
            UncompressedMipPlan(
                levels = requestedLevels,
                usage = Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE,
                generateGpuMipmaps = true,
            )
        } else {
            UncompressedMipPlan(
                levels = 1,
                usage = Texture.Usage.DEFAULT,
                generateGpuMipmaps = false,
            )
        }

        /**
         * Whether an uncompressed texture is eligible for adaptive 16-bit `RGB565` compaction
         * (2 bytes/pixel, half `RGBA8` VRAM). Both [TextureColorSpace.LINEAR] and
         * [TextureColorSpace.SRGB] opaque uploads are eligible; when an sRGB upload compacts to
         * `RGB565`, [GpuTexture.requiresShaderSrgbDecode] is set so Filament lit shaders apply
         * `srgbToLinear` in-shader (`uUseTexture = 2f` / `uUseEmissiveMap = 2f`). Normal maps,
         * metallic-roughness maps, projector textures, and terrain detail textures pass
         * [allowCompactRgb565] = false so 5-6-5 quantization never corrupts shading data or
         * untouched shaders.
         */
        internal fun shouldUseCompactRgb565(
            data: TextureData,
            @Suppress("UNUSED_PARAMETER") colorSpace: TextureColorSpace,
            preferCompactOpaqueRgb565: Boolean,
            allowCompactRgb565: Boolean,
            supportsRgb565: Boolean,
        ): Boolean = preferCompactOpaqueRgb565 &&
            allowCompactRgb565 &&
            supportsRgb565 &&
            !data.hasAlpha &&
            !data.isPreviewMip &&
            !data.isFullyTransparent &&
            !data.pixelFormat.isCompressed &&
            data.pixelFormat == TexturePixelFormat.RGBA8 &&
            !data.usage.isTangentNormalMap &&
            data.levels.isNotEmpty() &&
            data.width > 0 &&
            data.height > 0 &&
            data.levels[0].size == data.width * data.height * 4

        /**
         * Resolve the Filament uncompressed [Texture.InternalFormat] for an upload:
         * 1. `RGB565` when adaptive compaction is active and eligible (both linear and sRGB
         *    uploads; sRGB uploads set [GpuTexture.requiresShaderSrgbDecode] for shader decode).
         * 2. `SRGB8_A8` when [colorSpace] is [TextureColorSpace.SRGB] and supported by the GPU.
         * 3. `RGBA8` fallback.
         */
        internal fun resolveUncompressedInternalFormat(
            colorSpace: TextureColorSpace,
            useCompactRgb565: Boolean,
            supportsSrgb8A8: Boolean,
        ): Texture.InternalFormat = when {
            useCompactRgb565 -> Texture.InternalFormat.RGB565
            colorSpace == TextureColorSpace.SRGB && supportsSrgb8A8 -> Texture.InternalFormat.SRGB8_A8
            else -> Texture.InternalFormat.RGBA8
        }

        /**
         * Resolve the Filament [Texture.InternalFormat] for a media texture:
         * `SRGB8_A8` when [colorSpace] is [TextureColorSpace.SRGB] and supported by the GPU,
         * otherwise `RGBA8`. Media textures never compact to `RGB565`.
         */
        internal fun resolveMediaInternalFormat(
            colorSpace: TextureColorSpace,
            supportsSrgb8A8: Boolean,
        ): Texture.InternalFormat = resolveUncompressedInternalFormat(
            colorSpace = colorSpace,
            useCompactRgb565 = false,
            supportsSrgb8A8 = supportsSrgb8A8,
        )

        /**
         * Returns true when an upload requested in [TextureColorSpace.SRGB] resolved to a linear
         * Filament [Texture.InternalFormat] (such as fallback `RGBA8`, compacted `RGB565`, or
         * linear compressed ASTC/ETC2) and therefore requires in-shader `srgbToLinear` decoding.
         * Hardware sRGB formats (`SRGB8_A8`, `SRGB8_ALPHA8_ASTC_4x4`, `ETC2_EAC_SRGBA8`,
         * `ETC2_SRGB8`) and all [TextureColorSpace.LINEAR] uploads return false.
         */
        internal fun requiresShaderSrgbDecode(
            colorSpace: TextureColorSpace,
            internalFormat: Texture.InternalFormat,
        ): Boolean {
            if (colorSpace != TextureColorSpace.SRGB) return false
            return when (internalFormat) {
                Texture.InternalFormat.SRGB8_A8,
                Texture.InternalFormat.SRGB8_ALPHA8_ASTC_4x4,
                Texture.InternalFormat.ETC2_EAC_SRGBA8,
                Texture.InternalFormat.ETC2_SRGB8,
                -> false

                else -> true
            }
        }

        /**
         * Construct a [GpuTexture] from an uploaded Filament [Texture] and its decoded [TextureData],
         * preserving exact non-square [TextureData.width] and [TextureData.height].
         */
        internal fun buildUploadedGpuTexture(
            texture: Texture,
            data: TextureData,
            requiresShaderSrgbDecode: Boolean,
        ): GpuTexture = GpuTexture(
            texture = texture,
            hasAlpha = data.hasAlpha,
            width = data.width,
            isFullyTransparent = data.isFullyTransparent,
            isPreviewMip = data.isPreviewMip,
            targetMaxDimension = data.targetMaxDimension,
            pixelFormat = data.pixelFormat,
            requiresShaderSrgbDecode = requiresShaderSrgbDecode,
            height = data.height,
        )

        /**
         * Return a [GpuTexture] view for [colorSpace] when a single linear fallback `RGBA8` media
         * texture is shared across lookups on GPUs without `SRGB8_A8` support.
         */
        internal fun resolveMediaTextureView(
            texture: GpuTexture,
            colorSpace: TextureColorSpace,
        ): GpuTexture = if (colorSpace == TextureColorSpace.LINEAR && texture.requiresShaderSrgbDecode) {
            GpuTexture(
                texture = texture.texture,
                hasAlpha = texture.hasAlpha,
                width = texture.width,
                isFullyTransparent = texture.isFullyTransparent,
                isPreviewMip = texture.isPreviewMip,
                targetMaxDimension = texture.targetMaxDimension,
                pixelFormat = texture.pixelFormat,
                requiresShaderSrgbDecode = false,
                height = texture.height,
            )
        } else {
            texture
        }

        /** Exact GPU byte accounting for an uploaded texture (half of RGBA8 when compacted to RGB565). */
        internal fun estimateGpuBytes(
            data: TextureData,
            useCompactRgb565: Boolean,
        ): Long = if (useCompactRgb565) {
            TextureEviction.gpuBytesRgb565(data)
        } else {
            TextureEviction.gpuBytes(data)
        }

        /**
         * Select the highest-priority supported hardware compressed texture pair:
         * 1. `RGBA_ASTC_4x4` for both opaque and alpha textures (1.0 B/px, 4x VRAM savings).
         * 2. `ETC2_RGB8` (0.5 B/px) for opaque + `ETC2_EAC_RGBA8` (1.0 B/px) for alpha textures.
         * 3. `RGBA8` uncompressed fallback.
         */
        internal fun selectCompressionProfile(
            isSupported: (Texture.InternalFormat) -> Boolean,
        ): TextureCompressionProfile {
            if (isSupported(Texture.InternalFormat.RGBA_ASTC_4x4)) {
                return TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                )
            }
            val hasEtc2Rgba = isSupported(Texture.InternalFormat.ETC2_EAC_RGBA8)
            val hasEtc2Rgb = isSupported(Texture.InternalFormat.ETC2_RGB8)
            val opaque = when {
                hasEtc2Rgb -> TexturePixelFormat.ETC2_RGB8
                hasEtc2Rgba -> TexturePixelFormat.ETC2_EAC_RGBA8
                else -> TexturePixelFormat.RGBA8
            }
            val alpha = if (hasEtc2Rgba) TexturePixelFormat.ETC2_EAC_RGBA8 else TexturePixelFormat.RGBA8
            return TextureCompressionProfile(opaqueFormat = opaque, alphaFormat = alpha)
        }

        /** Probe Filament's supported compressed texture formats once at startup (safe on JVM tests). */
        internal fun probeCompressionProfile(engine: Engine): TextureCompressionProfile = selectCompressionProfile { format ->
            probeFormatSupport(engine, format)
        }

        internal fun supportsFormat(
            profile: TextureCompressionProfile,
            format: TexturePixelFormat,
        ): Boolean = format == TexturePixelFormat.RGBA8 ||
            format == TexturePixelFormat.RG8 ||
            format == profile.opaqueFormat ||
            format == profile.alphaFormat

        internal fun filamentInternalFormat(
            format: TexturePixelFormat,
            colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
            isSrgbSupported: (TexturePixelFormat) -> Boolean = { true },
        ): Texture.InternalFormat {
            val useSrgb = colorSpace == TextureColorSpace.SRGB && isSrgbSupported(format)
            return when (format) {
                TexturePixelFormat.ASTC_4X4 ->
                    if (useSrgb) Texture.InternalFormat.SRGB8_ALPHA8_ASTC_4x4 else Texture.InternalFormat.RGBA_ASTC_4x4

                TexturePixelFormat.ETC2_EAC_RGBA8 ->
                    if (useSrgb) Texture.InternalFormat.ETC2_EAC_SRGBA8 else Texture.InternalFormat.ETC2_EAC_RGBA8

                TexturePixelFormat.ETC2_RGB8 ->
                    if (useSrgb) Texture.InternalFormat.ETC2_SRGB8 else Texture.InternalFormat.ETC2_RGB8

                TexturePixelFormat.RGBA8 ->
                    if (useSrgb) Texture.InternalFormat.SRGB8_A8 else Texture.InternalFormat.RGBA8

                TexturePixelFormat.RG8 -> Texture.InternalFormat.RG8
            }
        }

        internal fun filamentCompressedType(
            format: TexturePixelFormat,
            colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
            isSrgbSupported: (TexturePixelFormat) -> Boolean = { true },
        ): Texture.CompressedType? {
            val useSrgb = colorSpace == TextureColorSpace.SRGB && isSrgbSupported(format)
            return when (format) {
                TexturePixelFormat.ASTC_4X4 ->
                    if (useSrgb) Texture.CompressedType.SRGB8_ALPHA8_ASTC_4x4 else Texture.CompressedType.RGBA_ASTC_4x4

                TexturePixelFormat.ETC2_EAC_RGBA8 ->
                    if (useSrgb) Texture.CompressedType.ETC2_EAC_SRGBA8 else Texture.CompressedType.ETC2_EAC_RGBA8

                TexturePixelFormat.ETC2_RGB8 ->
                    if (useSrgb) Texture.CompressedType.ETC2_SRGB8 else Texture.CompressedType.ETC2_RGB8

                TexturePixelFormat.RGBA8,
                TexturePixelFormat.RG8,
                -> null
            }
        }

        /**
         * Build a Filament `PixelBufferDescriptor` backed by a direct staging slab containing one
         * pre-generated uncompressed mip level (e.g. top-down `RG8` or `RGBA8` tangent-space normals).
         * The slab is recycled strictly inside the completion callback.
         */
        internal fun createRawUncompressedLevelDescriptor(
            levelBytes: ByteArray,
            format: Texture.Format,
            stagingPool: NativeBufferPool,
        ) = run {
            val buf = stagingPool.acquire(levelBytes.size)
            val _ = buf.put(levelBytes)
            val _ = buf.flip()
            pixelBufferDescriptor(
                buffer = buf,
                format = format,
                type = Texture.Type.UBYTE,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }

        /**
         * Build a Filament `PixelBufferDescriptor` backed by a direct staging slab containing one
         * pre-compressed mip level. The slab is recycled strictly inside the completion callback.
         */
        internal fun createCompressedLevelDescriptor(
            levelBytes: ByteArray,
            compressedType: Texture.CompressedType,
            stagingPool: NativeBufferPool,
        ) = run {
            val buf = stagingPool.acquire(levelBytes.size)
            val _ = buf.put(levelBytes)
            val _ = buf.flip()
            compressedPixelBufferDescriptor(
                buffer = buf,
                compressedType = compressedType,
                compressedSizeInBytes = levelBytes.size,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }

        /**
         * Build a Filament `PixelBufferDescriptor` backed by a direct top-down RGBA8 slab
         * borrowed from [stagingPool]. The slab is recycled strictly inside the descriptor's
         * completion callback once Filament's render thread finishes uploading level 0.
         */
        internal fun createTopDownPixelBufferDescriptor(
            d: TextureData,
            stagingPool: NativeBufferPool,
        ) = run {
            val buf = SharedTextureStreamer.createFilamentTopDownLevel0Buffer(d, stagingPool)
            pixelBufferDescriptor(
                buffer = buf,
                format = Texture.Format.RGBA,
                type = Texture.Type.UBYTE,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }

        /**
         * Build a Filament `PixelBufferDescriptor` backed by a direct top-down RGB565 slab
         * (`Texture.Format.RGB`, `Texture.Type.USHORT_565`) borrowed from [stagingPool].
         * The slab is recycled strictly inside the descriptor's completion callback.
         */
        internal fun createTopDownRgb565PixelBufferDescriptor(
            d: TextureData,
            stagingPool: NativeBufferPool,
        ) = run {
            val buf = SharedTextureStreamer.createFilamentTopDownRgb565Level0Buffer(d, stagingPool)
            pixelBufferDescriptor(
                buffer = buf,
                format = Texture.Format.RGB,
                type = Texture.Type.USHORT_565,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }

        /**
         * Clamp requested media texture dimensions to the active [RenderTierPolicy] ceiling and
         * hardware texture limit.
         */
        internal fun clampMediaTextureDimensions(
            width: Int,
            height: Int,
            tierMaxDimension: Int,
            hardwareMaxTextureSize: Int = ObjectMediaPlayback.MAX_TEXTURE_SIZE,
        ): Pair<Int, Int> {
            val cap = minOf(tierMaxDimension.coerceAtLeast(1), hardwareMaxTextureSize.coerceAtLeast(1))
            return width.coerceIn(1, cap) to height.coerceIn(1, cap)
        }

        /**
         * Validate that [frame]'s dirty rectangle fits inside a Filament texture of dimensions
         * [textureWidth] x [textureHeight] and that [frame.rgba] contains at least
         * `dirtyWidth * dirtyHeight * 4` bytes.
         */
        internal fun mediaSubRectFitsTexture(
            textureWidth: Int,
            textureHeight: Int,
            frame: MediaFrame,
        ): Boolean = SharedTextureCacheCoordinator.mediaSubRectFitsTexture(textureWidth, textureHeight, frame)

        /**
         * Build a Filament `PixelBufferDescriptor` for initializing a media texture with
         * [backgroundColorArgb] using a direct staging slab borrowed from [stagingPool].
         */
        internal fun createMediaClearPixelBufferDescriptor(
            width: Int,
            height: Int,
            backgroundColorArgb: Int,
            stagingPool: NativeBufferPool,
        ) = run {
            val totalBytes = width * height * 4
            val buf = stagingPool.acquire(totalBytes)
            val r = ((backgroundColorArgb shr 16) and 0xFF).toByte()
            val g = ((backgroundColorArgb shr 8) and 0xFF).toByte()
            val b = (backgroundColorArgb and 0xFF).toByte()
            val a = ((backgroundColorArgb ushr 24) and 0xFF).toByte()
            val pixelCount = width * height
            for (i in 0 until pixelCount) {
                val _ = buf.put(r)
                val _ = buf.put(g)
                val _ = buf.put(b)
                val _ = buf.put(a)
            }
            val _ = buf.flip()
            pixelBufferDescriptor(
                buffer = buf,
                format = Texture.Format.RGBA,
                type = Texture.Type.UBYTE,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }

        /**
         * Build a Filament `PixelBufferDescriptor` for uploading one media dirty-rect [frame]
         * using a direct staging slab borrowed from [stagingPool].
         */
        internal fun createMediaSubRectPixelBufferDescriptor(
            frame: MediaFrame,
            stagingPool: NativeBufferPool,
        ) = run {
            val buf = stagingPool.acquire(frame.rgba.size)
            val _ = buf.put(frame.rgba)
            val _ = buf.flip()
            pixelBufferDescriptor(
                buffer = buf,
                format = Texture.Format.RGBA,
                type = Texture.Type.UBYTE,
                callbackExecutor = DIRECT_CALLBACK_EXECUTOR,
                callback = Runnable { stagingPool.release(buf) },
            )
        }
    }
}
