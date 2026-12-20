package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.KeyedTextureLruTracker
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.TextureUploadBudget
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Color space in which a GPU texture is uploaded and sampled. */
enum class TextureColorSpace {
    /** Hardware-decoded sRGB color texture (lit/unlit base-color, HUD, fullbright, emissive, particles, sky, spot-projector). */
    SRGB,

    /** Linear non-color data texture (normal, metallic-roughness, occlusion, cloud noise, heightmap). */
    LINEAR,
}

/** Default [TextureUsage] inferred from [TextureColorSpace] when no explicit usage is supplied. */
fun defaultTextureUsage(colorSpace: TextureColorSpace): TextureUsage = if (colorSpace == TextureColorSpace.SRGB) TextureUsage.SRGB_COLOR else TextureUsage.LINEAR_DATA

/** Composite residency key allowing the same texture UUID to coexist across color spaces, [TextureUsage] roles, and RGB565 compaction eligibility. */
data class TextureCacheKey(
    val id: UUID,
    val colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    val usage: TextureUsage = defaultTextureUsage(colorSpace),
    val allowCompactRgb565: Boolean = true,
)

/**
 * Backend-specific texture operations required by [SharedTextureCacheCoordinator].
 *
 * Runtime destruction is split into four explicit hooks so backends like Filament can notify
 * material bindings before destroying a live texture handle, while [destroyOnTeardown] handles
 * final cache shutdown after all material instances have already been destroyed.
 */
interface TextureCacheBackend<T : Any> {
    fun isPreviewMip(texture: T): Boolean
    fun targetMaxDimension(texture: T): Int
    fun supportsFormat(format: TexturePixelFormat): Boolean
    fun isValid(texture: T): Boolean = true
    fun estimateBytes(data: TextureData): Long
    fun estimateBytes(
        data: TextureData,
        colorSpace: TextureColorSpace,
        allowCompactRgb565: Boolean,
    ): Long = estimateBytes(data)

    fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): T
    fun upload(
        id: UUID,
        data: TextureData,
        entry: SharedTextureEntry?,
        colorSpace: TextureColorSpace,
        allowCompactRgb565: Boolean,
    ): T = upload(id, data, entry)

    fun maxMediaDimension(): Int = ObjectMediaPlayback.MAX_TEXTURE_SIZE

    fun supportsSrgbMedia(): Boolean = false
    fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): T
    fun createMediaTexture(
        width: Int,
        height: Int,
        backgroundColorArgb: Int,
        colorSpace: TextureColorSpace,
    ): T = createMediaTexture(width, height, backgroundColorArgb)

    fun resolveMediaTextureView(
        texture: T,
        colorSpace: TextureColorSpace,
    ): T = texture

    fun estimateMediaBytes(texture: T, requestedWidth: Int, requestedHeight: Int): Long = requestedWidth.toLong() * requestedHeight.toLong() * 4L
    fun mediaTextureExceedsCap(texture: T): Boolean = false
    fun uploadMediaSubRect(texture: T, frame: MediaFrame)
    fun destroyPromotedPreview(id: UUID, oldTexture: T, replacement: T)
    fun destroyReplacedMedia(id: UUID, oldTexture: T, replacement: T)
    fun destroyPrunedMedia(id: UUID, oldTexture: T)
    fun destroyEvictedTexture(id: UUID, oldTexture: T)
    fun destroyOnTeardown(texture: T)
}

/**
 * Composition-based coordinator owning backend-agnostic GPU texture streaming, per-frame upload
 * budgeting, predictive preview-mip promotion, media texture lifecycle tracking, and VRAM-bounded
 * LRU eviction for both Filament and OpenGL ES texture caches.
 */
class SharedTextureCacheCoordinator<T : Any>(
    private val fetcher: TextureFetcher,
    private val sharedPool: SharedRenderResourcePool?,
    private val backend: TextureCacheBackend<T>,
    private val maxUploadsPerFrame: Int,
    private val maxPreloadUploadsPerFrame: Int = DEFAULT_MAX_PRELOAD_UPLOADS_PER_FRAME,
    private val maxUploadBytesPerFrame: Long = DEFAULT_MAX_UPLOAD_BYTES_PER_FRAME,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val clockNs: () -> Long = System::nanoTime,
    private val maxUploadTimeBudgetNs: Long = TextureUploadBudget.DEFAULT_MAX_TIME_BUDGET_NS,
    private val forceLinearColorSpace: Boolean = false,
    initialBudgetBytes: Long = TextureEviction.DEFAULT_BUDGET_BYTES,
    var collectActiveTextureIds: (() -> Set<UUID>)? = null,
) {
    private val textures = HashMap<TextureCacheKey, T>()
    private val residentFullKeys = ConcurrentHashMap.newKeySet<TextureCacheKey>()
    private val residentFullIds = ConcurrentHashMap.newKeySet<UUID>()
    private val residentMediaKeys = ConcurrentHashMap.newKeySet<MediaTextureKey>()

    private data class TextureHintKey(
        val colorSpace: TextureColorSpace,
        val usage: TextureUsage,
        val allowCompactRgb565: Boolean = true,
    )

    private sealed interface LruEntryKey {
        val id: UUID

        data class Asset(val key: TextureCacheKey) : LruEntryKey {
            override val id: UUID get() = key.id
        }

        data class Media(override val id: UUID) : LruEntryKey
    }

    /** Per-UUID requested color space + usage + RGB565 eligibility hints for queued priority uploads. */
    private val queuedHints = HashMap<UUID, LinkedHashSet<TextureHintKey>>()
    private val lru = KeyedTextureLruTracker<LruEntryKey>()
    private val uploadBudget = TextureUploadBudget(
        maxUploadsPerFrame = maxUploadsPerFrame,
        maxPreloadUploadsPerFrame = maxPreloadUploadsPerFrame,
        maxBytesPerFrame = maxUploadBytesPerFrame,
        maxTimeBudgetNs = maxUploadTimeBudgetNs,
        nanoClock = clockNs,
    )
    private val loadQueue = PriorityTextureLoadQueue()

    val uploadsDeferredThisFrame: Boolean get() = uploadBudget.deferredThisFrame

    @Volatile
    var budgetBytes: Long = initialBudgetBytes.coerceAtLeast(1L)

    private data class MediaTextureKey(
        val id: UUID,
        val colorSpace: TextureColorSpace,
    )

    private val mediaTextures = HashMap<MediaTextureKey, T>()
    private val mediaSizes = HashMap<UUID, Pair<Int, Int>>()
    private val mediaBytes = HashMap<MediaTextureKey, Long>()
    private val mediaLastUsed = HashMap<UUID, Long>()
    private var mediaBytesUsed = 0L

    val textureBytesUsed: Long get() = (lru.bytesUsed - mediaBytesUsed).coerceAtLeast(0L)
    val mediaTextureBytesUsed: Long get() = mediaBytesUsed
    val previewMipCount: Int get() = textures.values.count { backend.isPreviewMip(it) }
    var upgradedOnGpuCount: Int = 0
        private set

    fun beginFrameBudget(budget: AdaptiveFrameGovernor.BudgetSnapshot? = null) {
        val nowNs = clockNs()
        if (budget != null) {
            uploadBudget.beginFrame(
                timeBudgetNs = budget.uploadTimeBudgetNs,
                maxUploads = budget.maxUploadsPerFrame,
                maxPreloadUploads = budget.maxPreloadUploadsPerFrame,
                maxBytes = budget.maxUploadBytesPerFrame,
                nowNanos = nowNs,
            )
        } else {
            uploadBudget.beginFrame(nowNanos = nowNs)
        }
        lru.beginFrame()
    }

    fun canAcceptForegroundUpload(): Boolean = !uploadBudget.deferredThisFrame &&
        (uploadBudget.uploadsThisFrame == 0 || uploadBudget.canUpload(0L, nowNanos = clockNs()))

    private fun normalizeColorSpace(colorSpace: TextureColorSpace): TextureColorSpace = if (forceLinearColorSpace) TextureColorSpace.LINEAR else colorSpace

    private fun normalizeMediaColorSpace(colorSpace: TextureColorSpace): TextureColorSpace = when {
        forceLinearColorSpace -> TextureColorSpace.LINEAR
        backend.supportsSrgbMedia() -> colorSpace
        else -> TextureColorSpace.SRGB
    }

    private fun activeMediaColorSpaces(): List<TextureColorSpace> = when {
        forceLinearColorSpace -> MEDIA_COLOR_SPACES_LINEAR_ONLY
        backend.supportsSrgbMedia() -> MEDIA_COLOR_SPACES_SRGB_AND_LINEAR
        else -> MEDIA_COLOR_SPACES_SRGB_ONLY
    }

    private fun hasAnyMediaResident(id: UUID): Boolean = mediaTextures.containsKey(MediaTextureKey(id, TextureColorSpace.SRGB)) ||
        mediaTextures.containsKey(MediaTextureKey(id, TextureColorSpace.LINEAR))

    private fun isUsageCompatible(data: TextureData, requestedUsage: TextureUsage): Boolean {
        if (data.usage == requestedUsage) return true
        if (requestedUsage.isTangentNormalMap || data.usage.isTangentNormalMap) return false
        return data.pixelFormat == TexturePixelFormat.RGBA8 && !data.isTopDown
    }

    /**
     * Record a render-thread color-space and RGB565 compaction hint for [id] without inserting it
     * into the foreground [loadQueue]. Never relaxes an existing `allowCompactRgb565 = false`
     * restriction for linear data maps.
     */
    fun recordHint(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ) {
        val resolvedCs = normalizeColorSpace(colorSpace)
        val set = queuedHints.getOrPut(id) { LinkedHashSet(2) }
        val nonCompactHint = TextureHintKey(resolvedCs, usage, allowCompactRgb565 = false)
        // Never relax a false (non-compact) restriction if any slot requested full precision;
        // a non-compact upload satisfies both non-compact and compact callers.
        if (allowCompactRgb565) {
            if (!set.contains(nonCompactHint)) {
                val _ = set.add(TextureHintKey(resolvedCs, usage, allowCompactRgb565 = true))
            }
        } else {
            val _ = set.remove(TextureHintKey(resolvedCs, usage, allowCompactRgb565 = true))
            val _ = set.add(nonCompactHint)
        }
    }

    /**
     * Record a backend-agnostic predictive prefetch usage hint into [queuedHints] so both
     * streamer-driven ([warmReadyPrefetches]) and fallback ([warmPreviewMip]) uploads target
     * the exact color space and RGB565 eligibility required by this backend.
     */
    fun recordPrefetchHint(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ) {
        if (forceLinearColorSpace) {
            recordHint(id, TextureColorSpace.LINEAR, usageHint.allowCompactRgb565)
            return
        }
        var recordedAny = false
        if (usageHint.wantsSrgb) {
            recordHint(id, TextureColorSpace.SRGB, allowCompactRgb565 = true)
            recordedAny = true
        }
        if (usageHint.wantsLinear) {
            recordHint(id, TextureColorSpace.LINEAR, allowCompactRgb565 = usageHint.allowCompactRgb565ForLinear)
            recordedAny = true
        }
        if (!recordedAny) {
            recordHint(id, TextureColorSpace.SRGB, allowCompactRgb565 = usageHint.allowCompactRgb565)
        }
    }

    fun enqueuePriorityLocal(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int,
        highPriority: Boolean,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ) {
        recordHint(id, colorSpace, allowCompactRgb565, usage)
        loadQueue.enqueue(id, priorityTier, distanceSq, targetMaxDimension, highPriority)
    }

    fun drainPriorityQueueAndCollectUploaded(
        maxItems: Int = maxUploadsPerFrame,
        maxPriorityTier: Int = PriorityTextureLoadQueue.TIER_WORLD_DISTANT,
    ): Set<UUID> {
        if (maxItems <= 0) return emptySet()
        val uploadedIds = HashSet<UUID>()
        val streamer = sharedPool?.textureStreamer
        var remaining = maxItems
        if (streamer != null) {
            streamer.drainReadyForGpu(
                maxItems = remaining,
                maxPriorityTier = maxPriorityTier,
                shouldContinue = { canAcceptForegroundUpload() },
                consumer = { req, entry ->
                    if (tryUploadSharedEntry(req, entry)) {
                        val _ = uploadedIds.add(req.id)
                        remaining = (remaining - 1).coerceAtLeast(0)
                    }
                    !uploadBudget.deferredThisFrame && remaining > 0
                },
            )
        }
        if (remaining > 0 && !uploadBudget.deferredThisFrame) {
            loadQueue.drainBudgeted(
                maxItems = remaining,
                maxPriorityTier = maxPriorityTier,
                shouldContinue = { canAcceptForegroundUpload() },
                consumer = { req ->
                    val hints = queuedHints[req.id]?.toList()
                        ?: listOf(
                            TextureHintKey(
                                TextureColorSpace.LINEAR,
                                TextureUsage.LINEAR_DATA,
                                allowCompactRgb565 = true,
                            ),
                        )
                    var anyUploaded = false
                    for (hintKey in hints) {
                        val prev = peekResident(req.id, hintKey.colorSpace, hintKey.usage, hintKey.allowCompactRgb565)
                        val res = get(
                            id = req.id,
                            highPriority = req.highPriority,
                            targetMaxDimension = req.targetMaxDimension,
                            colorSpace = hintKey.colorSpace,
                            allowCompactRgb565 = hintKey.allowCompactRgb565,
                            usage = hintKey.usage,
                        )
                        if (res != null && (prev == null || res !== prev)) {
                            anyUploaded = true
                        }
                        if (uploadBudget.deferredThisFrame) break
                    }
                    if (anyUploaded) {
                        val _ = uploadedIds.add(req.id)
                    }
                    if (!uploadBudget.deferredThisFrame) {
                        pruneCompletedHints(req.id)
                    }
                    !uploadBudget.deferredThisFrame
                },
            )
        }
        if (remaining > 0 && !uploadBudget.deferredThisFrame && queuedHints.isNotEmpty()) {
            val pendingHintIds = queuedHints.keys.toList()
            for (id in pendingHintIds) {
                if (remaining <= 0 || uploadBudget.deferredThisFrame || !canAcceptForegroundUpload()) break
                val hints = queuedHints[id]?.toList() ?: continue
                var anyUploaded = false
                for (hintKey in hints) {
                    if (isResidentFull(id, hintKey.colorSpace, hintKey.usage, hintKey.allowCompactRgb565)) continue
                    val readyData = fetcher.peek(id, hintKey.usage) ?: continue
                    val prev = peekResident(id, hintKey.colorSpace, hintKey.usage, hintKey.allowCompactRgb565)
                    val res = get(
                        id = id,
                        highPriority = false,
                        targetMaxDimension = readyData.targetMaxDimension,
                        colorSpace = hintKey.colorSpace,
                        allowCompactRgb565 = hintKey.allowCompactRgb565,
                        usage = hintKey.usage,
                    )
                    if (res != null && (prev == null || res !== prev)) {
                        anyUploaded = true
                        remaining = (remaining - 1).coerceAtLeast(0)
                    }
                    if (remaining <= 0 || uploadBudget.deferredThisFrame) break
                }
                if (anyUploaded) {
                    val _ = uploadedIds.add(id)
                }
                if (!uploadBudget.deferredThisFrame) {
                    pruneCompletedHints(id)
                }
            }
        }
        return uploadedIds
    }

    fun warmReadyPrefetches(
        maxItems: Int = maxPreloadUploadsPerFrame,
        defaultColorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): Int {
        if (maxItems <= 0) return 0
        val streamer = sharedPool?.textureStreamer ?: return 0
        return streamer.drainReadyForGpu(
            maxItems = maxItems,
            maxPriorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
            shouldContinue = { uploadBudget.canPreload(0L, nowNanos = clockNs()) },
            consumer = { req, entry ->
                val _ = tryUploadSharedEntry(req, entry, defaultColorSpace = defaultColorSpace)
                uploadBudget.canPreload(0L, nowNanos = clockNs())
            },
        )
    }

    private fun shouldPromote(existing: T, candidate: TextureData): Boolean {
        if (candidate.targetMaxDimension > fetcher.maxDimension) return false
        if (backend.isPreviewMip(existing)) {
            return !candidate.isPreviewMip || candidate.targetMaxDimension > backend.targetMaxDimension(existing)
        }
        return candidate.targetMaxDimension > backend.targetMaxDimension(existing)
    }

    private fun purgeIncompatible(id: UUID, usage: TextureUsage = TextureUsage.LINEAR_DATA) {
        val _ = sharedPool?.removeTexture(id)
        fetcher.release(id, usage)
    }

    private fun requestCompatibleDecode(
        id: UUID,
        highPriority: Boolean,
        targetMaxDimension: Int,
        usage: TextureUsage = TextureUsage.LINEAR_DATA,
    ): Boolean = when {
        highPriority -> fetcher.requestAvatarProgressive(id, usage = usage)
        targetMaxDimension < fetcher.maxDimension -> fetcher.requestForDistance(id, targetMaxDimension, highPriority = false, usage = usage)
        else -> fetcher.request(id, highPriority = false, usage = usage)
    }

    private fun purgeIncompatibleAndReRequest(
        id: UUID,
        highPriority: Boolean,
        targetMaxDimension: Int,
        usage: TextureUsage = TextureUsage.LINEAR_DATA,
    ) {
        purgeIncompatible(id, usage)
        val _ = requestCompatibleDecode(id, highPriority, targetMaxDimension, usage)
    }

    private fun tryUploadSharedEntry(
        req: PriorityTextureLoadQueue.Request,
        entry: SharedTextureEntry,
        defaultColorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): Boolean {
        val id = req.id
        if (hasAnyMediaResident(id)) {
            pruneCompletedHints(id)
            return false
        }
        val isPrefetchTier = req.priorityTier >= PriorityTextureLoadQueue.TIER_PREVIEW_MIP
        req.usageHint?.let { recordPrefetchHint(id, it) }
        val fallbackColorSpace = normalizeColorSpace(if (isPrefetchTier) defaultColorSpace else TextureColorSpace.LINEAR)
        val fallbackUsage = if (entry.data.usage.isTangentNormalMap) {
            entry.data.usage
        } else {
            defaultTextureUsage(fallbackColorSpace)
        }
        val hints = queuedHints[id]?.toList()
            ?: listOf(
                TextureHintKey(
                    fallbackColorSpace,
                    fallbackUsage,
                    allowCompactRgb565 = true,
                ),
            )
        var anyUploaded = false
        for (hintKey in hints) {
            if (!isUsageCompatible(entry.data, hintKey.usage)) continue
            val colorSpace = hintKey.colorSpace
            val nonCompactKey = TextureCacheKey(id, colorSpace, hintKey.usage, allowCompactRgb565 = false)
            val key = if (hintKey.allowCompactRgb565 && textures.containsKey(nonCompactKey)) {
                nonCompactKey
            } else {
                TextureCacheKey(id, colorSpace, hintKey.usage, hintKey.allowCompactRgb565)
            }
            val uploadAllowCompactRgb565 = key.allowCompactRgb565
            val existing = textures[key]
            if (existing != null) {
                if (!isPrefetchTier) {
                    lru.recordTouch(LruEntryKey.Asset(key))
                }
                if (!backend.isPreviewMip(existing) && !shouldPromote(existing, entry.data)) continue
                if (!backend.supportsFormat(entry.data.pixelFormat)) {
                    purgeIncompatibleAndReRequest(
                        id,
                        highPriority = req.highPriority,
                        targetMaxDimension = req.targetMaxDimension,
                        usage = hintKey.usage,
                    )
                    return anyUploaded
                }
                if (!shouldPromote(existing, entry.data)) continue
                val upgraded = promoteFromPreview(key, existing, entry.data, entry, uploadAllowCompactRgb565)
                if (upgraded === existing && uploadBudget.deferredThisFrame) {
                    sharedPool?.textureStreamer?.requeueReadyForGpu(req)
                    return anyUploaded
                }
                if (upgraded !== existing) anyUploaded = true
                continue
            }
            if (!backend.supportsFormat(entry.data.pixelFormat)) {
                purgeIncompatibleAndReRequest(
                    id,
                    highPriority = req.highPriority,
                    targetMaxDimension = req.targetMaxDimension,
                    usage = hintKey.usage,
                )
                return anyUploaded
            }
            val b = backend.estimateBytes(entry.data, colorSpace, uploadAllowCompactRgb565)
            val nowNs = clockNs()
            val allowed = if (isPrefetchTier) {
                uploadBudget.canPreload(b, nowNanos = nowNs)
            } else {
                uploadBudget.canUpload(b, nowNanos = nowNs)
            }
            if (!allowed) {
                if (!isPrefetchTier) uploadBudget.markDeferred()
                sharedPool?.textureStreamer?.requeueReadyForGpu(req)
                return anyUploaded
            }
            val uploaded = backend.upload(id, entry.data, entry, colorSpace, uploadAllowCompactRgb565)
            if (!backend.isValid(uploaded)) continue
            uploadBudget.recordUpload(b)
            evictFor(b)
            recordResident(key, uploaded, b, markUsedThisFrame = !isPrefetchTier)
            anyUploaded = true
        }
        if (!uploadBudget.deferredThisFrame) {
            pruneCompletedHints(id)
        }
        return anyUploaded
    }

    fun peekResident(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): T? {
        mediaTextures[MediaTextureKey(id, normalizeMediaColorSpace(colorSpace))]?.let {
            return backend.resolveMediaTextureView(it, colorSpace)
        }
        val resolvedCs = normalizeColorSpace(colorSpace)
        val nonCompact = textures[TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565 = false)]
        if (nonCompact != null || !allowCompactRgb565) return nonCompact
        return textures[TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565 = true)]
    }

    /** Inspect any resident variant of [id] (media, SRGB, LINEAR, or TANGENT_NORMAL) without triggering a fetch. */
    fun peekAnyResident(id: UUID): T? {
        mediaTextures[MediaTextureKey(id, TextureColorSpace.SRGB)]?.let { return it }
        mediaTextures[MediaTextureKey(id, TextureColorSpace.LINEAR)]?.let { return it }
        for (variant in ASSET_KEY_VARIANTS) {
            textures[TextureCacheKey(id, variant.colorSpace, variant.usage, variant.allowCompactRgb565)]?.let { return it }
        }
        return null
    }

    fun isResidentFull(id: UUID): Boolean = residentFullIds.contains(id)

    fun isResidentFull(
        id: UUID,
        colorSpace: TextureColorSpace,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
        allowCompactRgb565: Boolean = true,
    ): Boolean {
        if (residentMediaKeys.contains(MediaTextureKey(id, normalizeMediaColorSpace(colorSpace)))) return true
        val resolvedCs = normalizeColorSpace(colorSpace)
        if (residentFullKeys.contains(TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565 = false))) return true
        return allowCompactRgb565 && residentFullKeys.contains(TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565 = true))
    }

    internal val queuedHintCount: Int get() = queuedHints.size

    internal fun hasQueuedHints(id: UUID): Boolean = queuedHints.containsKey(id)

    internal fun markResidentFullForTest(id: UUID, resident: Boolean) {
        val key = TextureCacheKey(id, TextureColorSpace.LINEAR, TextureUsage.LINEAR_DATA, allowCompactRgb565 = true)
        if (resident) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(id)
        } else {
            for (variant in ASSET_KEY_VARIANTS) {
                val _ = residentFullKeys.remove(TextureCacheKey(id, variant.colorSpace, variant.usage, variant.allowCompactRgb565))
            }
            val _ = residentFullIds.remove(id)
        }
    }

    fun warmPreviewMip(
        id: UUID,
        usageHint: PredictiveTextureUsageHint,
    ): Boolean {
        recordPrefetchHint(id, usageHint)
        val targets = queuedHints[id]?.toList() ?: return false
        return warmPreviewMipTargets(id, targets)
    }

    fun warmPreviewMip(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ): Boolean {
        val resolvedCs = normalizeColorSpace(colorSpace)
        return warmPreviewMipTargets(
            id = id,
            targets = listOf(TextureHintKey(resolvedCs, usage, allowCompactRgb565)),
        )
    }

    private fun warmPreviewMipTargets(
        id: UUID,
        targets: List<TextureHintKey>,
    ): Boolean {
        if (hasAnyMediaResident(id)) {
            pruneCompletedHints(id)
            return false
        }
        val missingTargets = targets.filter { hintKey ->
            val resolvedCs = normalizeColorSpace(hintKey.colorSpace)
            val nonCompactKey = TextureCacheKey(id, resolvedCs, hintKey.usage, allowCompactRgb565 = false)
            if (hintKey.allowCompactRgb565) {
                !textures.containsKey(nonCompactKey) &&
                    !textures.containsKey(TextureCacheKey(id, resolvedCs, hintKey.usage, allowCompactRgb565 = true))
            } else {
                !textures.containsKey(nonCompactKey)
            }
        }
        if (missingTargets.isEmpty()) {
            pruneCompletedHints(id)
            return false
        }
        var anyWarmed = false
        for (hintKey in missingTargets) {
            val resolvedCs = normalizeColorSpace(hintKey.colorSpace)
            val usage = hintKey.usage
            val allowCompactRgb565 = hintKey.allowCompactRgb565
            val nonCompactKey = TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565 = false)
            if (textures.containsKey(nonCompactKey)) continue
            val key = TextureCacheKey(id, resolvedCs, usage, allowCompactRgb565)
            if (textures.containsKey(key)) continue
            val pooled = sharedPool?.peekTexture(id)?.takeIf { isUsageCompatible(it.data, usage) }
            val mip = pooled?.data ?: fetcher.peekMip(id, usage) ?: continue
            if (!backend.supportsFormat(mip.pixelFormat)) {
                purgeIncompatible(id, usage)
                if (mip.isPreviewMip) {
                    val _ = fetcher.requestMip(id, mip.targetMaxDimension, usage = usage)
                } else {
                    val _ = requestCompatibleDecode(id, highPriority = false, targetMaxDimension = mip.targetMaxDimension, usage = usage)
                }
                continue
            }
            val b = backend.estimateBytes(mip, resolvedCs, allowCompactRgb565)
            if (!uploadBudget.canPreload(b, nowNanos = clockNs())) break
            val uploaded = backend.upload(id, mip, pooled, resolvedCs, allowCompactRgb565)
            if (!backend.isValid(uploaded)) continue
            uploadBudget.recordUpload(b)
            evictFor(b)
            recordResident(key, uploaded, b, markUsedThisFrame = false)
            if (pooled == null) {
                if (sharedPool != null && sharedPool.isBackendSwapPinned) {
                    val _ = sharedPool.putTexture(id, mip)
                }
                if (mip.isPreviewMip) fetcher.releaseMip(id, usage) else fetcher.release(id, usage)
            }
            anyWarmed = true
        }
        pruneCompletedHints(id)
        return anyWarmed
    }

    fun get(
        id: UUID,
        highPriority: Boolean = false,
        targetMaxDimension: Int = fetcher.maxDimension,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
        usage: TextureUsage = defaultTextureUsage(colorSpace),
    ): T? {
        mediaTextures[MediaTextureKey(id, normalizeMediaColorSpace(colorSpace))]?.let {
            mediaLastUsed[id] = clockMs()
            lru.recordTouch(LruEntryKey.Media(id))
            return backend.resolveMediaTextureView(it, colorSpace)
        }
        val resolvedColorSpace = normalizeColorSpace(colorSpace)
        val nonCompactKey = TextureCacheKey(id, resolvedColorSpace, usage, allowCompactRgb565 = false)
        val requestedKey = TextureCacheKey(id, resolvedColorSpace, usage, allowCompactRgb565)
        val activeCap = fetcher.maxDimension
        val effectiveTarget = minOf(targetMaxDimension, activeCap)
        var existingKey = if (allowCompactRgb565 && textures.containsKey(nonCompactKey)) nonCompactKey else requestedKey
        var existing = textures[existingKey]
        if (existing != null && backend.targetMaxDimension(existing) > activeCap) {
            evictResident(existingKey)
            if (existingKey != requestedKey) {
                existingKey = requestedKey
                existing = textures[existingKey]
                if (existing != null && backend.targetMaxDimension(existing) > activeCap) {
                    evictResident(existingKey)
                    existing = null
                }
            } else {
                existing = null
            }
        }
        if (existing != null) {
            val residentTarget = backend.targetMaxDimension(existing)
            lru.recordTouch(LruEntryKey.Asset(existingKey))
            if (!backend.isPreviewMip(existing) && residentTarget >= effectiveTarget) return existing
            var current = existing
            val pooled = sharedPool?.peekTexture(id)?.takeIf { isUsageCompatible(it.data, usage) }
            if (pooled != null) {
                if (!backend.supportsFormat(pooled.data.pixelFormat)) {
                    purgeIncompatible(id, usage)
                } else if (shouldPromote(current, pooled.data)) {
                    current = promoteFromPreview(existingKey, current, pooled.data, pooled, existingKey.allowCompactRgb565)
                    if (!backend.isPreviewMip(current) && backend.targetMaxDimension(current) >= effectiveTarget) {
                        return current
                    }
                }
            }
            val needsHigherTarget =
                highPriority ||
                    effectiveTarget > backend.targetMaxDimension(current) ||
                    (backend.isPreviewMip(current) && effectiveTarget >= activeCap)
            if (needsHigherTarget) {
                if (effectiveTarget < activeCap && !highPriority) {
                    val _ = fetcher.requestForDistance(id, effectiveTarget, highPriority = false, usage = usage)
                } else {
                    val _ = fetcher.request(id, highPriority = highPriority, usage = usage)
                }
            }
            val candidate = fetcher.peek(id, usage)
            if (candidate != null) {
                if (!backend.supportsFormat(candidate.pixelFormat)) {
                    purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = effectiveTarget, usage = usage)
                    return current
                }
                if (shouldPromote(current, candidate)) {
                    val entry = if (sharedPool?.isBackendSwapPinned == true) sharedPool.putTexture(id, candidate) else null
                    val upgraded = promoteFromPreview(existingKey, current, candidate, entry, existingKey.allowCompactRgb565)
                    if (upgraded !== current) {
                        if (candidate.isPreviewMip) fetcher.releaseMip(id, usage) else fetcher.release(id, usage)
                    }
                    return upgraded
                }
            }
            return current
        }
        val key = requestedKey

        val pooled = sharedPool?.peekTexture(id)?.takeIf { isUsageCompatible(it.data, usage) }?.let { sharedPool.getTexture(id) }
        if (pooled != null && isUsageCompatible(pooled.data, usage)) {
            val data = pooled.data
            if (data.targetMaxDimension > activeCap) {
                val _ = sharedPool.removeTexture(id)
            } else if (!backend.supportsFormat(data.pixelFormat)) {
                purgeIncompatible(id, usage)
            } else {
                if (data.isPreviewMip) {
                    val needsHigherTarget =
                        highPriority ||
                            effectiveTarget > data.targetMaxDimension ||
                            effectiveTarget >= activeCap
                    if (needsHigherTarget) {
                        val _ = requestCompatibleDecode(id, highPriority, effectiveTarget, usage)
                    }
                    val fullData = fetcher.peek(id, usage)
                    if (fullData != null) {
                        if (!backend.supportsFormat(fullData.pixelFormat)) {
                            purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = effectiveTarget, usage = usage)
                        } else if (fullData.targetMaxDimension <= activeCap && (!fullData.isPreviewMip || fullData.targetMaxDimension > data.targetMaxDimension)) {
                            val fullBytes = backend.estimateBytes(fullData, resolvedColorSpace, allowCompactRgb565)
                            if (!uploadBudget.canUpload(fullBytes, nowNanos = clockNs())) {
                                uploadBudget.markDeferred()
                                return null
                            }
                            val uploadedFull = backend.upload(id, fullData, null, resolvedColorSpace, allowCompactRgb565)
                            if (backend.isValid(uploadedFull)) {
                                uploadBudget.recordUpload(fullBytes)
                                evictFor(fullBytes)
                                if (sharedPool.isBackendSwapPinned) {
                                    val _ = sharedPool.putTexture(id, fullData)
                                }
                                recordResident(key, uploadedFull, fullBytes, markUsedThisFrame = true)
                                if (fullData.isPreviewMip) fetcher.releaseMip(id, usage) else fetcher.release(id, usage)
                                return uploadedFull
                            }
                        }
                    }
                }
                val b = backend.estimateBytes(data, resolvedColorSpace, allowCompactRgb565)
                if (!uploadBudget.canUpload(b, nowNanos = clockNs())) {
                    uploadBudget.markDeferred()
                    return null
                }
                val uploaded = backend.upload(id, data, pooled, resolvedColorSpace, allowCompactRgb565)
                if (!backend.isValid(uploaded)) return null
                uploadBudget.recordUpload(b)
                evictFor(b)
                recordResident(key, uploaded, b, markUsedThisFrame = true)
                return uploaded
            }
        }

        val queued = requestCompatibleDecode(id, highPriority, effectiveTarget, usage)
        if (!queued) return null
        val data = fetcher.peek(id, usage) ?: fetcher.peekMip(id, usage) ?: return null
        if (data.targetMaxDimension > activeCap) return null
        if (!backend.supportsFormat(data.pixelFormat)) {
            purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = effectiveTarget, usage = usage)
            return null
        }
        val b = backend.estimateBytes(data, resolvedColorSpace, allowCompactRgb565)
        if (!uploadBudget.canUpload(b, nowNanos = clockNs())) {
            uploadBudget.markDeferred()
            return null
        }
        val uploaded = backend.upload(id, data, null, resolvedColorSpace, allowCompactRgb565)
        if (!backend.isValid(uploaded)) return null
        uploadBudget.recordUpload(b)
        evictFor(b)
        if (sharedPool?.isBackendSwapPinned == true) {
            val _ = sharedPool.putTexture(id, data)
        }
        recordResident(key, uploaded, b, markUsedThisFrame = true)
        if (data.isPreviewMip) fetcher.releaseMip(id, usage) else fetcher.release(id, usage)
        return uploaded
    }

    private fun evictResident(key: TextureCacheKey) {
        val removed = textures.remove(key) ?: return
        lru.remove(LruEntryKey.Asset(key))
        val _ = residentFullKeys.remove(key)
        if (!hasAnyMediaResident(key.id) && !hasAnyFullNonMediaResident(key.id)) {
            val _ = residentFullIds.remove(key.id)
        }
        if (!hasAnyNonMediaResident(key.id)) {
            val _ = queuedHints.remove(key.id)
        }
        backend.destroyEvictedTexture(key.id, removed)
    }

    private fun recordResident(key: TextureCacheKey, uploaded: T, byteSize: Long, markUsedThisFrame: Boolean) {
        textures[key] = uploaded
        if (!backend.isPreviewMip(uploaded)) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(key.id)
            pruneCompletedHints(key.id)
        }
        lru.recordInsert(LruEntryKey.Asset(key), byteSize, markUsedThisFrame = markUsedThisFrame)
    }

    private fun promoteFromPreview(
        key: TextureCacheKey,
        existing: T,
        fullData: TextureData,
        entry: SharedTextureEntry?,
        allowCompactRgb565: Boolean,
    ): T {
        if (!backend.supportsFormat(fullData.pixelFormat)) {
            purgeIncompatibleAndReRequest(key.id, highPriority = false, targetMaxDimension = fullData.targetMaxDimension, usage = key.usage)
            return existing
        }
        val newBytes = backend.estimateBytes(fullData, key.colorSpace, allowCompactRgb565)
        if (!uploadBudget.canUpload(newBytes, nowNanos = clockNs())) {
            uploadBudget.markDeferred()
            return existing
        }
        val upgraded = backend.upload(key.id, fullData, entry, key.colorSpace, allowCompactRgb565)
        if (!backend.isValid(upgraded)) return existing
        uploadBudget.recordUpload(newBytes)
        val lruKey = LruEntryKey.Asset(key)
        val oldBytes = lru.bytesOf(lruKey)
        evictFor((newBytes - oldBytes).coerceAtLeast(0L))
        backend.destroyPromotedPreview(key.id, existing, upgraded)
        textures[key] = upgraded
        if (!backend.isPreviewMip(upgraded)) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(key.id)
            pruneCompletedHints(key.id)
        } else {
            val _ = residentFullKeys.remove(key)
            if (!hasAnyMediaResident(key.id) && !hasAnyFullNonMediaResident(key.id)) {
                val _ = residentFullIds.remove(key.id)
            }
        }
        lru.recordResize(lruKey, newBytes)
        upgradedOnGpuCount++
        return upgraded
    }

    fun failed(id: UUID): Boolean = fetcher.failure(id) != null

    /**
     * Return a resident media texture for [id] and refresh its LRU recency and idle timestamp
     * without ever triggering network asset fetches or priority queueing on a miss.
     */
    fun getResidentMedia(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
    ): T? = mediaTextures[MediaTextureKey(id, normalizeMediaColorSpace(colorSpace))]?.let {
        mediaLastUsed[id] = clockMs()
        lru.recordTouch(LruEntryKey.Media(id))
        backend.resolveMediaTextureView(it, colorSpace)
    }

    /**
     * Refresh the LRU position of any resident color-space variant or media texture of [id] to the
     * current frame. Called when a surface unbinds a texture or leaves the scene so newly unbound
     * textures age out in true least-recently-unbound order.
     */
    fun touch(id: UUID) {
        for (variant in ASSET_KEY_VARIANTS) {
            lru.recordTouch(LruEntryKey.Asset(TextureCacheKey(id, variant.colorSpace, variant.usage, variant.allowCompactRgb565)))
        }
        if (hasAnyMediaResident(id)) {
            lru.recordTouch(LruEntryKey.Media(id))
        }
    }

    fun updateMediaFrame(id: UUID, frameData: MediaFrame, backgroundColorArgb: Int, clearFirst: Boolean): Boolean {
        if (!frameData.isValid) return false
        val maxDim = backend.maxMediaDimension().coerceIn(1, ObjectMediaPlayback.MAX_TEXTURE_SIZE)
        val targetW = frameData.textureWidth.coerceIn(1, maxDim)
        val targetH = frameData.textureHeight.coerceIn(1, maxDim)
        val targetColorSpaces = activeMediaColorSpaces()
        val size = mediaSizes[id]
        val mediaKey = LruEntryKey.Media(id)
        val hadExisting = hasAnyMediaResident(id)
        val needsRecreate =
            size == null ||
                size.first != targetW ||
                size.second != targetH ||
                clearFirst ||
                targetColorSpaces.any { cs ->
                    val existing = mediaTextures[MediaTextureKey(id, cs)]
                    existing == null || backend.mediaTextureExceedsCap(existing)
                }
        if (needsRecreate) {
            var oldTotalBytes = 0L
            for (cs in TextureColorSpace.entries) {
                oldTotalBytes += mediaBytes[MediaTextureKey(id, cs)] ?: 0L
            }
            val estimatedNewTotalBytes = targetW.toLong() * targetH.toLong() * 4L * targetColorSpaces.size
            if (hadExisting) {
                // Protect the entry being replaced from self-eviction during budget enforcement.
                lru.recordTouch(mediaKey)
            }
            evictFor((estimatedNewTotalBytes - oldTotalBytes).coerceAtLeast(0L), protectedMediaId = id)
            val created = ArrayList<Pair<MediaTextureKey, T>>(targetColorSpaces.size)
            try {
                for (cs in targetColorSpaces) {
                    val replacement = backend.createMediaTexture(
                        targetW,
                        targetH,
                        backgroundColorArgb,
                        cs,
                    )
                    if (!backend.isValid(replacement)) {
                        for ((_, sibling) in created) {
                            backend.destroyOnTeardown(sibling)
                        }
                        return false
                    }
                    created += MediaTextureKey(id, cs) to replacement
                }
            } catch (err: Throwable) {
                for ((_, sibling) in created) {
                    backend.destroyOnTeardown(sibling)
                }
                throw err
            }
            var newTotalBytes = 0L
            val variantBytes = LongArray(created.size)
            for (i in created.indices) {
                val bytes = backend.estimateMediaBytes(
                    created[i].second,
                    targetW,
                    targetH,
                ).coerceAtLeast(0L)
                variantBytes[i] = bytes
                newTotalBytes += bytes
            }
            if (newTotalBytes > estimatedNewTotalBytes) {
                evictFor(newTotalBytes - estimatedNewTotalBytes, protectedMediaId = id)
            }
            for (i in created.indices) {
                val (key, replacement) = created[i]
                val bytes = variantBytes[i]
                mediaTextures[key]?.let { existing ->
                    backend.destroyReplacedMedia(id, existing, replacement)
                }
                val prevBytes = mediaBytes.remove(key) ?: 0L
                mediaBytesUsed = (mediaBytesUsed - prevBytes + bytes).coerceAtLeast(0L)
                mediaTextures[key] = replacement
                val _ = residentMediaKeys.add(key)
                mediaBytes[key] = bytes
            }
            val _ = residentFullIds.add(id)
            mediaSizes[id] = targetW to targetH
            if (hadExisting) {
                lru.recordResize(mediaKey, newTotalBytes)
            } else {
                lru.recordInsert(mediaKey, newTotalBytes, markUsedThisFrame = true)
            }
        } else {
            lru.recordTouch(mediaKey)
            evictFor(0L, protectedMediaId = id)
        }
        for (cs in targetColorSpaces) {
            val tex = mediaTextures[MediaTextureKey(id, cs)] ?: return false
            backend.uploadMediaSubRect(tex, frameData)
        }
        mediaLastUsed[id] = clockMs()
        return true
    }

    fun pruneMediaTextures(
        nowMs: Long,
        forceAll: Boolean = false,
        protectedIds: Set<UUID>? = null,
    ) {
        val stale: Collection<UUID> = if (forceAll) {
            if (mediaTextures.isEmpty()) return
            val allIds = mediaTextures.keys.mapTo(LinkedHashSet()) { it.id }
            if (protectedIds.isNullOrEmpty()) {
                allIds
            } else {
                allIds.filter { it !in protectedIds }
            }
        } else {
            if (mediaLastUsed.isEmpty()) return
            var candidates: MutableList<UUID>? = null
            for ((id, lastUsedMs) in mediaLastUsed) {
                if ((protectedIds == null || id !in protectedIds) &&
                    nowMs - lastUsedMs > ObjectMediaPlayback.MAX_INACTIVE_MS
                ) {
                    if (candidates == null) candidates = ArrayList()
                    candidates += id
                }
            }
            candidates ?: return
        }
        val activeIds = if (!forceAll && protectedIds == null) collectActiveTextureIds?.invoke() else null
        for (id in stale) {
            if (activeIds != null && id in activeIds) {
                mediaLastUsed[id] = nowMs
                continue
            }
            evictMedia(id, removeFromLru = true)
        }
    }

    /**
     * Evict any resident media texture (regardless of active/visible status) whose dimensions
     * exceed the backend's current cap (`backend.mediaTextureExceedsCap`). Called when a runtime
     * device tier downgrade lowers the effective media texture dimension cap.
     */
    fun evictOversizedMediaTextures() {
        if (mediaTextures.isEmpty()) return
        var oversized: MutableSet<UUID>? = null
        for ((key, texture) in mediaTextures) {
            if (backend.mediaTextureExceedsCap(texture)) {
                if (oversized == null) oversized = LinkedHashSet()
                val _ = oversized.add(key.id)
            }
        }
        if (oversized == null) return
        for (id in oversized) {
            evictMedia(id, removeFromLru = true)
        }
    }

    private fun evictMedia(id: UUID, removeFromLru: Boolean) {
        if (removeFromLru) {
            lru.remove(LruEntryKey.Media(id))
        }
        for (cs in TextureColorSpace.entries) {
            val key = MediaTextureKey(id, cs)
            mediaTextures.remove(key)?.let { backend.destroyPrunedMedia(id, it) }
            val _ = residentMediaKeys.remove(key)
            mediaBytesUsed = (mediaBytesUsed - (mediaBytes.remove(key) ?: 0L)).coerceAtLeast(0L)
        }
        if (!hasAnyFullNonMediaResident(id)) {
            val _ = residentFullIds.remove(id)
        }
        val _ = mediaSizes.remove(id)
        val _ = mediaLastUsed.remove(id)
    }

    private fun handleLruEviction(victim: LruEntryKey) {
        when (victim) {
            is LruEntryKey.Asset -> {
                val key = victim.key
                textures.remove(key)?.let { backend.destroyEvictedTexture(key.id, it) }
                val _ = residentFullKeys.remove(key)
                if (!hasAnyMediaResident(key.id) && !hasAnyFullNonMediaResident(key.id)) {
                    val _ = residentFullIds.remove(key.id)
                }
                if (!hasAnyNonMediaResident(key.id)) {
                    val _ = queuedHints.remove(key.id)
                }
            }

            is LruEntryKey.Media -> {
                evictMedia(victim.id, removeFromLru = false)
            }
        }
    }

    /**
     * Reclaim GPU texture memory according to [tier]:
     * - [MemoryTrimTier.MODERATE]: evict down to 75% of [budgetBytes]
     * - [MemoryTrimTier.NORMAL]: evict down to 50% of [budgetBytes]
     * - [MemoryTrimTier.AGGRESSIVE]: evict down to 0 bytes (preserving active-frame entries and
     *   currently bound media textures in [collectActiveTextureIds] only when [protectActiveFrame]
     *   is true; all unbound media textures are pruned immediately regardless of
     *   [ObjectMediaPlayback.MAX_INACTIVE_MS])
     *
     * Evaluates combined world + media texture bytes against the trim target, always invokes
     * [TextureCacheBackend.destroyEvictedTexture] for evicted world textures and
     * [TextureCacheBackend.destroyPrunedMedia] for evicted or stale media textures.
     */
    fun trimMemory(
        tier: MemoryTrimTier,
        protectActiveFrame: Boolean = true,
    ) {
        val safeBudget = budgetBytes.coerceAtLeast(0L)
        val targetBytes = when (tier) {
            MemoryTrimTier.MODERATE -> (safeBudget / 4L) * 3L
            MemoryTrimTier.NORMAL -> safeBudget / 2L
            MemoryTrimTier.AGGRESSIVE -> 0L
        }
        val allowEvictUsedThisFrame = tier == MemoryTrimTier.AGGRESSIVE && !protectActiveFrame
        var activeIds: Set<UUID>? = null
        var activeIdsCollected = false
        fun resolveActiveIds(): Set<UUID>? {
            if (!activeIdsCollected) {
                activeIdsCollected = true
                if (protectActiveFrame && !allowEvictUsedThisFrame) {
                    activeIds = collectActiveTextureIds?.invoke()
                }
            }
            return activeIds
        }
        val nowMs = clockMs()
        if (tier == MemoryTrimTier.AGGRESSIVE) {
            if (mediaTextures.isNotEmpty()) {
                if (allowEvictUsedThisFrame) {
                    pruneMediaTextures(nowMs = nowMs, forceAll = true, protectedIds = null)
                } else {
                    val resolvedActiveIds = resolveActiveIds()
                    if (resolvedActiveIds != null) {
                        pruneMediaTextures(nowMs = nowMs, forceAll = true, protectedIds = resolvedActiveIds)
                    } else {
                        pruneMediaTextures(nowMs = nowMs, forceAll = false)
                    }
                }
            }
        } else {
            pruneMediaTextures(nowMs = nowMs, forceAll = false)
        }
        if (lru.bytesUsed > targetBytes) {
            val resolvedActiveIds = resolveActiveIds()
            val isProtected: ((LruEntryKey) -> Boolean)? =
                resolvedActiveIds?.takeIf { it.isNotEmpty() }?.let { ids -> { key -> key.id in ids } }
            lru.evictToBudget(
                targetBytes = targetBytes,
                allowEvictUsedThisFrame = allowEvictUsedThisFrame,
                isProtected = isProtected,
                onEvict = ::handleLruEviction,
            )
            if (tier != MemoryTrimTier.AGGRESSIVE && resolvedActiveIds != null && lru.bytesUsed > targetBytes) {
                evictMediaToBudget(
                    targetTotalBytes = targetBytes,
                    incomingBytes = 0L,
                    activeIds = resolvedActiveIds,
                )
            }
        }
    }

    private fun hasAnyFullNonMediaResident(id: UUID): Boolean {
        for (variant in ASSET_KEY_VARIANTS) {
            if (residentFullKeys.contains(TextureCacheKey(id, variant.colorSpace, variant.usage, variant.allowCompactRgb565))) {
                return true
            }
        }
        return false
    }

    /**
     * Update [budgetBytes] and immediately evict non-active resident GPU textures down to the new
     * budget without waiting for another texture upload. Must run on the owning render or GL thread.
     */
    fun applyBudgetBytes(newBudgetBytes: Long) {
        budgetBytes = newBudgetBytes.coerceAtLeast(0L)
        evictFor(0L)
    }

    /**
     * Enforce the current [budgetBytes] by immediately evicting non-active resident GPU textures.
     * Must run on the owning render or GL thread.
     */
    fun enforceBudget() {
        evictFor(0L)
    }

    private fun hasAnyNonMediaResident(id: UUID): Boolean {
        for (variant in ASSET_KEY_VARIANTS) {
            if (textures.containsKey(TextureCacheKey(id, variant.colorSpace, variant.usage, variant.allowCompactRgb565))) {
                return true
            }
        }
        return false
    }

    private fun pruneCompletedHints(id: UUID) {
        val hints = queuedHints[id] ?: return
        if (hints.all { hintKey -> isResidentFull(id, hintKey.colorSpace, hintKey.usage, hintKey.allowCompactRgb565) }) {
            val _ = queuedHints.remove(id)
        }
    }

    private fun evictFor(incomingBytes: Long, protectedMediaId: UUID? = null) {
        if (lru.bytesUsed + incomingBytes <= budgetBytes) return
        val activeIds = collectActiveTextureIds?.invoke()
        val isProtected: ((LruEntryKey) -> Boolean)? =
            if (activeIds.isNullOrEmpty() && protectedMediaId == null) {
                null
            } else {
                { key ->
                    (activeIds != null && key.id in activeIds) ||
                        (protectedMediaId != null && key is LruEntryKey.Media && key.id == protectedMediaId)
                }
            }
        lru.evictFor(incomingBytes, budgetBytes, isProtected = isProtected, onEvict = ::handleLruEviction)
        if (activeIds != null && lru.bytesUsed + incomingBytes > budgetBytes) {
            evictMediaToBudget(
                targetTotalBytes = budgetBytes,
                incomingBytes = incomingBytes,
                activeIds = activeIds,
                protectedMediaId = protectedMediaId,
            )
        }
    }

    private fun evictMediaToBudget(
        targetTotalBytes: Long,
        incomingBytes: Long,
        activeIds: Set<UUID>?,
        protectedMediaId: UUID? = null,
    ) {
        if (lru.bytesUsed + incomingBytes <= targetTotalBytes) return
        if (mediaTextures.isEmpty()) return
        val candidates = mediaTextures.keys
            .mapTo(LinkedHashSet()) { it.id }
            .asSequence()
            .filter { id -> id != protectedMediaId && (activeIds == null || id !in activeIds) }
            .sortedBy { id -> mediaLastUsed[id] ?: Long.MIN_VALUE }
            .toList()
        for (id in candidates) {
            if (lru.bytesUsed + incomingBytes <= targetTotalBytes) break
            evictMedia(id, removeFromLru = true)
        }
    }

    /**
     * Evict all resident GPU variants of [id] (across color spaces, usages, and RGB565 flags)
     * on the owning render or GL thread.
     */
    fun evictTexture(id: UUID): Boolean {
        val matchingKeys = textures.keys.filter { it.id == id }
        val _ = queuedHints.remove(id)
        if (matchingKeys.isEmpty()) return false
        for (key in matchingKeys) {
            evictResident(key)
        }
        return true
    }

    /**
     * Evict all resident GPU allocations belonging to synthetic Local Texture UUIDs
     * (called on disconnect, region change, or explicit local texture reset).
     */
    fun evictLocalTextures(): Int {
        val localKeys = textures.keys.filter { LocalTextureRegistry.isLocalTextureId(it.id) }
        val localHintIds = queuedHints.keys.filter { LocalTextureRegistry.isLocalTextureId(it) }
        for (id in localHintIds) {
            val _ = queuedHints.remove(id)
        }
        for (key in localKeys) {
            evictResident(key)
        }
        return localKeys.size
    }

    fun flushCachedTextures() {
        loadQueue.clear()
        queuedHints.clear()
        val evicted = textures.entries.toList()
        textures.clear()
        residentFullKeys.clear()
        val it = residentFullIds.iterator()
        while (it.hasNext()) {
            if (!hasAnyMediaResident(it.next())) {
                it.remove()
            }
        }
        for ((key, _) in evicted) {
            lru.remove(LruEntryKey.Asset(key))
        }
        for ((key, texture) in evicted) {
            backend.destroyEvictedTexture(key.id, texture)
        }
    }

    fun destroy() {
        loadQueue.clear()
        queuedHints.clear()
        for (t in textures.values) backend.destroyOnTeardown(t)
        textures.clear()
        residentFullKeys.clear()
        residentFullIds.clear()
        lru.clear()
        for (t in mediaTextures.values) backend.destroyOnTeardown(t)
        mediaTextures.clear()
        residentMediaKeys.clear()
        mediaSizes.clear()
        mediaBytes.clear()
        mediaLastUsed.clear()
        mediaBytesUsed = 0L
    }

    companion object {
        const val DEFAULT_MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        const val DEFAULT_MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L

        /**
         * Validate that [frame]'s dirty rectangle fits inside a GPU media texture of dimensions
         * [textureWidth] x [textureHeight] (which may be clamped to hardware or tier limits) and
         * that [frame.rgba] contains at least `dirtyWidth * dirtyHeight * 4` bytes.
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

        private val MEDIA_COLOR_SPACES_SRGB_AND_LINEAR = listOf(TextureColorSpace.SRGB, TextureColorSpace.LINEAR)
        private val MEDIA_COLOR_SPACES_SRGB_ONLY = listOf(TextureColorSpace.SRGB)
        private val MEDIA_COLOR_SPACES_LINEAR_ONLY = listOf(TextureColorSpace.LINEAR)

        private data class AssetKeyVariant(
            val colorSpace: TextureColorSpace,
            val usage: TextureUsage,
            val allowCompactRgb565: Boolean,
        )

        private val ASSET_KEY_VARIANTS = listOf(
            AssetKeyVariant(TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR, allowCompactRgb565 = true),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LINEAR_DATA, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LINEAR_DATA, allowCompactRgb565 = true),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = true),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, allowCompactRgb565 = true),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_DARKNESS, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_DARKNESS, allowCompactRgb565 = true),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.SRGB_COLOR, allowCompactRgb565 = false),
            AssetKeyVariant(TextureColorSpace.LINEAR, TextureUsage.SRGB_COLOR, allowCompactRgb565 = true),
        )
    }
}
