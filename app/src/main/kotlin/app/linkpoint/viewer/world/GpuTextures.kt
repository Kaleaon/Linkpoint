package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.SharedTextureStreamer
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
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
) {
    /** Hardware-supported compressed texture target pair probed once from Filament at startup. */
    val compressionProfile: TextureCompressionProfile = probeCompressionProfile(engine)

    /** Hardware support flags probed once at startup via `Texture.isTextureFormatSupported`. */
    val supportsSrgb8A8: Boolean = probeFormatSupport(engine, Texture.InternalFormat.SRGB8_A8)
    val supportsRgb565: Boolean = probeFormatSupport(engine, Texture.InternalFormat.RGB565)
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
    var onBeforeDestroyTexture: ((textureId: UUID, oldTexture: Texture, replacement: Texture?) -> Unit)? = null

    private fun isCompressedSrgbSupported(format: TexturePixelFormat): Boolean = when (format) {
        TexturePixelFormat.ASTC_4X4 -> supportsSrgbAstc4x4
        TexturePixelFormat.ETC2_EAC_RGBA8 -> supportsSrgbEtc2Rgba8
        TexturePixelFormat.ETC2_RGB8 -> supportsSrgbEtc2Rgb8
        TexturePixelFormat.RGBA8 -> supportsSrgb8A8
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

        override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): GpuTexture = createFilamentMediaTexture(width, height, backgroundColorArgb)

        override fun uploadMediaSubRect(texture: GpuTexture, frame: MediaFrame) {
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
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, replacement.texture)
            engine.destroyTexture(oldTexture.texture)
        }

        override fun destroyReplacedMedia(id: UUID, oldTexture: GpuTexture, replacement: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, replacement.texture)
            engine.destroyTexture(oldTexture.texture)
        }

        override fun destroyPrunedMedia(id: UUID, oldTexture: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, null)
            engine.destroyTexture(oldTexture.texture)
        }

        override fun destroyEvictedTexture(id: UUID, oldTexture: GpuTexture) {
            onBeforeDestroyTexture?.invoke(id, oldTexture.texture, null)
            engine.destroyTexture(oldTexture.texture)
        }

        override fun destroyOnTeardown(texture: GpuTexture) {
            engine.destroyTexture(texture.texture)
        }
    }

    private val coordinator = SharedTextureCacheCoordinator(
        fetcher = fetcher,
        sharedPool = sharedPool,
        backend = backend,
        maxUploadsPerFrame = MAX_UPLOADS_PER_FRAME,
        maxPreloadUploadsPerFrame = MAX_PRELOAD_UPLOADS_PER_FRAME,
        maxUploadBytesPerFrame = MAX_UPLOAD_BYTES_PER_FRAME,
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

    /** Exact GPU bytes currently held (sum of the uploaded mip chains). */
    val textureBytesUsed: Long get() = coordinator.textureBytesUsed

    /** Exact GPU bytes currently held by media textures (no mip chains). */
    val mediaTextureBytesUsed: Long get() = coordinator.mediaTextureBytesUsed

    /** Evict GPU textures according to [tier] via [SharedTextureCacheCoordinator.trimMemory]. */
    fun trimMemory(
        tier: MemoryTrimTier,
        protectActiveFrame: Boolean = true,
    ) {
        coordinator.trimMemory(tier, protectActiveFrame = protectActiveFrame)
    }

    /** Total textures promoted in-place from a predictive preview mipmap to full resolution on the GPU. */
    val upgradedOnGpuCount: Int get() = coordinator.upgradedOnGpuCount

    /** Called once per frame so a burst of arrivals does not stall one frame. */
    fun beginFrame(budget: AdaptiveFrameGovernor.BudgetSnapshot? = null) {
        preferCompactOpaqueRgb565 = budget?.preferCompactOpaqueRgb565 ?: false
        coordinator.beginFrameBudget(budget)
        sharedPool?.pumpAsyncStreams(fetcher, prepareTopDownSlab = true)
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
    ) {
        coordinator.enqueuePriorityLocal(
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            colorSpace = colorSpace,
            allowCompactRgb565 = allowCompactRgb565,
        )
        sharedPool?.requestTextureAsync(
            fetcher = fetcher,
            id = id,
            priorityTier = priorityTier,
            distanceSq = distanceSq,
            targetMaxDimension = targetMaxDimension,
            highPriority = highPriority,
            prepareTopDownSlab = true,
            enqueueGpuUploadIfPooled = false,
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

    /** Warm already-decoded predictive preview mipmaps onto the GPU strictly within spare preload budget. */
    fun warmReadyPrefetches(maxItems: Int = MAX_PRELOAD_UPLOADS_PER_FRAME): Int = coordinator.warmReadyPrefetches(maxItems)

    /** Inspect an already-uploaded GPU texture in [colorSpace] without triggering a fetch or upload. */
    fun peekResident(id: UUID, colorSpace: TextureColorSpace = TextureColorSpace.LINEAR): GpuTexture? = coordinator.peekResident(id, colorSpace)

    /** Inspect any already-uploaded GPU texture variant (media, SRGB, or LINEAR) without triggering a fetch. */
    fun peekAnyResident(id: UUID): GpuTexture? = coordinator.peekAnyResident(id)

    /** True when this texture is already resident on the GPU at full resolution (not a preview mip). Thread-safe. */
    fun isResidentFull(id: UUID): Boolean = coordinator.isResidentFull(id)

    /** True when this texture is resident at full resolution in [colorSpace]. Thread-safe. */
    fun isResidentFull(id: UUID, colorSpace: TextureColorSpace): Boolean = coordinator.isResidentFull(id, colorSpace)

    /** Test helper for concurrent [isResidentFull] verification on JVM without a native Filament Engine. */
    internal fun markResidentFullForTest(
        id: UUID,
        resident: Boolean,
    ) = coordinator.markResidentFullForTest(id, resident)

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
    ): GpuTexture? = coordinator.get(id, highPriority, targetMaxDimension, colorSpace, allowCompactRgb565)

    fun failed(id: UUID): Boolean = coordinator.failed(id)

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
    ): GpuTexture {
        val t =
            Texture
                .Builder()
                .width(width)
                .height(height)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.RGBA8)
                .build(engine)
        val descriptor = createMediaClearPixelBufferDescriptor(width, height, backgroundColorArgb, uploadStagingPool)
        try {
            t.setImage(engine, 0, descriptor)
        } catch (err: Throwable) {
            uploadStagingPool.release(descriptor.storage as? ByteBuffer)
            throw err
        }
        return GpuTexture(t, true, width)
    }

    /** Drop media textures idle longer than [ObjectMediaPlayback.MAX_INACTIVE_MS] (the viewer's 30 s rule). */
    fun pruneMediaTextures(nowMs: Long) = coordinator.pruneMediaTextures(nowMs)

    private fun uploadTexture(
        id: UUID,
        d: TextureData,
        @Suppress("UNUSED_PARAMETER") entry: SharedTextureEntry?,
        colorSpace: TextureColorSpace,
        allowCompactRgb565: Boolean,
    ): GpuTexture {
        val compressedType = filamentCompressedType(d.pixelFormat, colorSpace, ::isCompressedSrgbSupported)
        val t =
            if (compressedType != null && d.levels.isNotEmpty()) {
                val levels = d.levels.size.coerceAtLeast(1)
                val internalFormat = filamentInternalFormat(d.pixelFormat, colorSpace, ::isCompressedSrgbSupported)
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
            } else {
                val levels = maxOf(d.levels.size, d.expectedGpuMipLevels()).coerceAtLeast(1)
                val usage =
                    if (levels > 1) {
                        Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE
                    } else {
                        Texture.Usage.DEFAULT
                    }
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
                val tex =
                    Texture
                        .Builder()
                        .width(d.width)
                        .height(d.height)
                        .levels(levels)
                        .sampler(Texture.Sampler.SAMPLER_2D)
                        .format(internalFormat)
                        .usage(usage)
                        .build(engine)
                // Upload level 0 top-row-first (TextureOps stores rows bottom-up for legacy GL, while
                // Filament shaders compile with flipUV:true and expect top-row-first Texture.setImage data).
                // Borrow a direct staging slab from textureStagingPool and return it strictly inside
                // Filament's PixelBufferDescriptor completion callback once the render thread finishes reading.
                // Generate mipmaps on the GPU (Filament 1.53.4 JNI native buffer overflow avoidance);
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
                if (levels > 1) tex.generateMipmaps(engine)
                tex
            }
        if (!d.isPreviewMip) {
            sharedPool?.consumeAfterGpuUpload(id)
        }
        return GpuTexture(
            t,
            d.hasAlpha,
            d.width,
            d.isFullyTransparent,
            isPreviewMip = d.isPreviewMip,
            targetMaxDimension = d.targetMaxDimension,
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
         * Whether an uncompressed texture is eligible for adaptive 16-bit `RGB565` compaction
         * (2 bytes/pixel, half `RGBA8` VRAM). Only [TextureColorSpace.LINEAR] uploads are eligible:
         * [TextureColorSpace.SRGB] textures never compact to linear `RGB565` because hardware sRGB
         * decoding and linear-space mipmap filtering require `SRGB8_A8` (and Filament lit PBR
         * shaders do not software-linearize texture samples). Normal and metallic-roughness data
         * maps pass [allowCompactRgb565] = false so 5-6-5 quantization never corrupts shading data.
         */
        internal fun shouldUseCompactRgb565(
            data: TextureData,
            colorSpace: TextureColorSpace,
            preferCompactOpaqueRgb565: Boolean,
            allowCompactRgb565: Boolean,
            supportsRgb565: Boolean,
        ): Boolean = colorSpace == TextureColorSpace.LINEAR &&
            preferCompactOpaqueRgb565 &&
            allowCompactRgb565 &&
            supportsRgb565 &&
            !data.hasAlpha &&
            !data.isPreviewMip &&
            !data.isFullyTransparent &&
            !data.pixelFormat.isCompressed &&
            data.levels.isNotEmpty() &&
            data.width > 0 &&
            data.height > 0 &&
            data.levels[0].size == data.width * data.height * 4

        /**
         * Resolve the Filament uncompressed [Texture.InternalFormat] for an upload:
         * 1. `SRGB8_A8` when [colorSpace] is [TextureColorSpace.SRGB] and supported by the GPU
         *    (sRGB uploads never compact to linear `RGB565`).
         * 2. `RGB565` when adaptive compaction is active and eligible for linear uploads.
         * 3. `RGBA8` fallback.
         */
        internal fun resolveUncompressedInternalFormat(
            colorSpace: TextureColorSpace,
            useCompactRgb565: Boolean,
            supportsSrgb8A8: Boolean,
        ): Texture.InternalFormat = when {
            colorSpace == TextureColorSpace.SRGB && supportsSrgb8A8 -> Texture.InternalFormat.SRGB8_A8
            useCompactRgb565 -> Texture.InternalFormat.RGB565
            else -> Texture.InternalFormat.RGBA8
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

                TexturePixelFormat.RGBA8 -> null
            }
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
