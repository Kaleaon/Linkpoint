package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.KeyedTextureLruTracker
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.TextureUploadBudget
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Color space in which a GPU texture is uploaded and sampled. */
enum class TextureColorSpace {
    /** Hardware-decoded sRGB color texture (lit base-color, emissive, spot-projector). */
    SRGB,

    /** Linear data or unlit color texture (normal, metallic-roughness, unlit prim/HUD/particles). */
    LINEAR,
}

/** Composite residency key allowing the same texture UUID to coexist in both [TextureColorSpace.SRGB] and [TextureColorSpace.LINEAR]. */
data class TextureCacheKey(
    val id: UUID,
    val colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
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

    fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): T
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
) {
    private val textures = HashMap<TextureCacheKey, T>()
    private val residentFullKeys = ConcurrentHashMap.newKeySet<TextureCacheKey>()
    private val residentFullIds = ConcurrentHashMap.newKeySet<UUID>()

    /** Per-UUID requested color space + RGB565 eligibility hints for queued priority uploads. */
    private val queuedHints = HashMap<UUID, LinkedHashMap<TextureColorSpace, Boolean>>()
    private val lru = KeyedTextureLruTracker<TextureCacheKey>()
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
    var budgetBytes: Long = TextureEviction.DEFAULT_BUDGET_BYTES

    private val mediaTextures = HashMap<UUID, T>()
    private val mediaSizes = HashMap<UUID, Pair<Int, Int>>()
    private val mediaBytes = HashMap<UUID, Long>()
    private val mediaLastUsed = HashMap<UUID, Long>()
    private var mediaBytesUsed = 0L

    val textureBytesUsed: Long get() = lru.bytesUsed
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

    fun enqueuePriorityLocal(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int,
        highPriority: Boolean,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
    ) {
        val map = queuedHints.getOrPut(id) { LinkedHashMap(2) }
        val prev = map[colorSpace]
        // Never relax a false (data-map) restriction if any slot requested non-quantized linear.
        map[colorSpace] = if (prev == null) allowCompactRgb565 else (prev && allowCompactRgb565)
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
                    val hints = queuedHints[req.id]?.entries?.toList()
                        ?: listOf(java.util.AbstractMap.SimpleImmutableEntry(TextureColorSpace.LINEAR, true))
                    var anyUploaded = false
                    for ((cs, allowRgb565) in hints) {
                        val key = TextureCacheKey(req.id, cs)
                        val prev = textures[key]
                        val res = get(
                            id = req.id,
                            highPriority = req.highPriority,
                            targetMaxDimension = req.targetMaxDimension,
                            colorSpace = cs,
                            allowCompactRgb565 = allowRgb565,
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
        return uploadedIds
    }

    fun warmReadyPrefetches(maxItems: Int = maxPreloadUploadsPerFrame): Int {
        if (maxItems <= 0) return 0
        val streamer = sharedPool?.textureStreamer ?: return 0
        return streamer.drainReadyForGpu(
            maxItems = maxItems,
            maxPriorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
            shouldContinue = { uploadBudget.canPreload(0L, nowNanos = clockNs()) },
            consumer = { req, entry ->
                val _ = tryUploadSharedEntry(req, entry)
                uploadBudget.canPreload(0L, nowNanos = clockNs())
            },
        )
    }

    private fun shouldPromote(existing: T, candidate: TextureData): Boolean {
        if (!backend.isPreviewMip(existing)) return false
        return !candidate.isPreviewMip || candidate.targetMaxDimension > backend.targetMaxDimension(existing)
    }

    private fun purgeIncompatible(id: UUID) {
        val _ = sharedPool?.removeTexture(id)
        fetcher.release(id)
    }

    private fun requestCompatibleDecode(
        id: UUID,
        highPriority: Boolean,
        targetMaxDimension: Int,
    ): Boolean = when {
        highPriority -> fetcher.requestAvatarProgressive(id)
        targetMaxDimension < fetcher.maxDimension -> fetcher.requestForDistance(id, targetMaxDimension, highPriority = false)
        else -> fetcher.request(id, highPriority = false)
    }

    private fun purgeIncompatibleAndReRequest(
        id: UUID,
        highPriority: Boolean,
        targetMaxDimension: Int,
    ) {
        purgeIncompatible(id)
        val _ = requestCompatibleDecode(id, highPriority, targetMaxDimension)
    }

    private fun tryUploadSharedEntry(req: PriorityTextureLoadQueue.Request, entry: SharedTextureEntry): Boolean {
        val id = req.id
        if (mediaTextures.containsKey(id)) return false
        val isPrefetchTier = req.priorityTier >= PriorityTextureLoadQueue.TIER_PREVIEW_MIP
        val hints = queuedHints[id]?.entries?.toList()
            ?: listOf(java.util.AbstractMap.SimpleImmutableEntry(TextureColorSpace.LINEAR, true))
        var anyUploaded = false
        for ((colorSpace, allowCompactRgb565) in hints) {
            val key = TextureCacheKey(id, colorSpace)
            val existing = textures[key]
            if (existing != null) {
                lru.recordTouch(key)
                if (!backend.isPreviewMip(existing)) continue
                if (!backend.supportsFormat(entry.data.pixelFormat)) {
                    purgeIncompatibleAndReRequest(id, highPriority = req.highPriority, targetMaxDimension = req.targetMaxDimension)
                    return anyUploaded
                }
                if (!shouldPromote(existing, entry.data)) continue
                val upgraded = promoteFromPreview(key, existing, entry.data, entry, allowCompactRgb565)
                if (upgraded === existing && uploadBudget.deferredThisFrame) {
                    sharedPool?.textureStreamer?.requeueReadyForGpu(req)
                    return anyUploaded
                }
                if (upgraded !== existing) anyUploaded = true
                continue
            }
            if (!backend.supportsFormat(entry.data.pixelFormat)) {
                purgeIncompatibleAndReRequest(id, highPriority = req.highPriority, targetMaxDimension = req.targetMaxDimension)
                return anyUploaded
            }
            val b = backend.estimateBytes(entry.data, colorSpace, allowCompactRgb565)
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
            val uploaded = backend.upload(id, entry.data, entry, colorSpace, allowCompactRgb565)
            if (!backend.isValid(uploaded)) continue
            uploadBudget.recordUpload(b)
            evictFor(b)
            recordResident(key, uploaded, b, markUsedThisFrame = true)
            anyUploaded = true
        }
        if (!uploadBudget.deferredThisFrame) {
            pruneCompletedHints(id)
        }
        return anyUploaded
    }

    fun peekResident(id: UUID, colorSpace: TextureColorSpace = TextureColorSpace.LINEAR): T? = mediaTextures[id] ?: textures[TextureCacheKey(id, colorSpace)]

    /** Inspect any resident variant of [id] (media, SRGB, or LINEAR) without triggering a fetch. */
    fun peekAnyResident(id: UUID): T? = mediaTextures[id]
        ?: textures[TextureCacheKey(id, TextureColorSpace.SRGB)]
        ?: textures[TextureCacheKey(id, TextureColorSpace.LINEAR)]

    fun isResidentFull(id: UUID): Boolean = residentFullIds.contains(id)

    fun isResidentFull(id: UUID, colorSpace: TextureColorSpace): Boolean = mediaTextures.containsKey(id) || residentFullKeys.contains(TextureCacheKey(id, colorSpace))

    internal val queuedHintCount: Int get() = queuedHints.size

    internal fun hasQueuedHints(id: UUID): Boolean = queuedHints.containsKey(id)

    internal fun markResidentFullForTest(id: UUID, resident: Boolean) {
        val key = TextureCacheKey(id, TextureColorSpace.LINEAR)
        if (resident) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(id)
        } else {
            val _ = residentFullKeys.remove(TextureCacheKey(id, TextureColorSpace.LINEAR))
            val _ = residentFullKeys.remove(TextureCacheKey(id, TextureColorSpace.SRGB))
            val _ = residentFullIds.remove(id)
        }
    }

    fun warmPreviewMip(
        id: UUID,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
    ): Boolean {
        val key = TextureCacheKey(id, colorSpace)
        if (mediaTextures.containsKey(id) || textures.containsKey(key)) return false
        val pooled = sharedPool?.peekTexture(id)
        val mip = pooled?.data ?: fetcher.peekMip(id) ?: return false
        if (!backend.supportsFormat(mip.pixelFormat)) {
            purgeIncompatible(id)
            if (mip.isPreviewMip) {
                val _ = fetcher.requestMip(id, mip.targetMaxDimension)
            } else {
                val _ = requestCompatibleDecode(id, highPriority = false, targetMaxDimension = mip.targetMaxDimension)
            }
            return false
        }
        val b = backend.estimateBytes(mip, colorSpace, allowCompactRgb565)
        if (!uploadBudget.canPreload(b, nowNanos = clockNs())) return false
        val uploaded = backend.upload(id, mip, pooled, colorSpace, allowCompactRgb565)
        if (!backend.isValid(uploaded)) return false
        uploadBudget.recordUpload(b)
        evictFor(b)
        recordResident(key, uploaded, b, markUsedThisFrame = false)
        if (pooled == null) {
            if (sharedPool != null && sharedPool.isBackendSwapPinned) {
                val _ = sharedPool.putTexture(id, mip)
            }
            if (mip.isPreviewMip) fetcher.releaseMip(id) else fetcher.release(id)
        }
        return true
    }

    fun get(
        id: UUID,
        highPriority: Boolean = false,
        targetMaxDimension: Int = fetcher.maxDimension,
        colorSpace: TextureColorSpace = TextureColorSpace.LINEAR,
        allowCompactRgb565: Boolean = true,
    ): T? {
        mediaTextures[id]?.let {
            mediaLastUsed[id] = clockMs()
            return it
        }
        val key = TextureCacheKey(id, colorSpace)
        val existing = textures[key]
        if (existing != null) {
            lru.recordTouch(key)
            if (!backend.isPreviewMip(existing)) return existing
            var current = existing
            val pooled = sharedPool?.peekTexture(id)
            if (pooled != null) {
                if (!backend.supportsFormat(pooled.data.pixelFormat)) {
                    purgeIncompatible(id)
                } else if (shouldPromote(current, pooled.data)) {
                    current = promoteFromPreview(key, current, pooled.data, pooled, allowCompactRgb565)
                    if (!backend.isPreviewMip(current)) return current
                }
            }
            val needsHigherTarget =
                highPriority ||
                    targetMaxDimension > backend.targetMaxDimension(current) ||
                    targetMaxDimension >= fetcher.maxDimension
            if (needsHigherTarget) {
                if (targetMaxDimension < fetcher.maxDimension && !highPriority) {
                    val _ = fetcher.requestForDistance(id, targetMaxDimension, highPriority = false)
                } else {
                    val _ = fetcher.request(id, highPriority = highPriority)
                }
            }
            val candidate = fetcher.peek(id)
            if (candidate != null) {
                if (!backend.supportsFormat(candidate.pixelFormat)) {
                    purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = targetMaxDimension)
                    return current
                }
                if (shouldPromote(current, candidate)) {
                    val entry = if (sharedPool?.isBackendSwapPinned == true) sharedPool.putTexture(id, candidate) else null
                    val upgraded = promoteFromPreview(key, current, candidate, entry, allowCompactRgb565)
                    if (upgraded !== current) {
                        if (candidate.isPreviewMip) fetcher.releaseMip(id) else fetcher.release(id)
                    }
                    return upgraded
                }
            }
            return current
        }

        val pooled = sharedPool?.getTexture(id)
        if (pooled != null) {
            val data = pooled.data
            if (!backend.supportsFormat(data.pixelFormat)) {
                purgeIncompatible(id)
            } else {
                if (data.isPreviewMip) {
                    val needsHigherTarget =
                        highPriority ||
                            targetMaxDimension > data.targetMaxDimension ||
                            targetMaxDimension >= fetcher.maxDimension
                    if (needsHigherTarget) {
                        val _ = requestCompatibleDecode(id, highPriority, targetMaxDimension)
                    }
                    val fullData = fetcher.peek(id)
                    if (fullData != null) {
                        if (!backend.supportsFormat(fullData.pixelFormat)) {
                            purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = targetMaxDimension)
                        } else if (!fullData.isPreviewMip || fullData.targetMaxDimension > data.targetMaxDimension) {
                            val fullBytes = backend.estimateBytes(fullData, colorSpace, allowCompactRgb565)
                            if (!uploadBudget.canUpload(fullBytes, nowNanos = clockNs())) {
                                uploadBudget.markDeferred()
                                return null
                            }
                            val uploadedFull = backend.upload(id, fullData, null, colorSpace, allowCompactRgb565)
                            if (backend.isValid(uploadedFull)) {
                                uploadBudget.recordUpload(fullBytes)
                                evictFor(fullBytes)
                                if (sharedPool.isBackendSwapPinned) {
                                    val _ = sharedPool.putTexture(id, fullData)
                                }
                                recordResident(key, uploadedFull, fullBytes, markUsedThisFrame = true)
                                if (fullData.isPreviewMip) fetcher.releaseMip(id) else fetcher.release(id)
                                return uploadedFull
                            }
                        }
                    }
                }
                val b = backend.estimateBytes(data, colorSpace, allowCompactRgb565)
                if (!uploadBudget.canUpload(b, nowNanos = clockNs())) {
                    uploadBudget.markDeferred()
                    return null
                }
                val uploaded = backend.upload(id, data, pooled, colorSpace, allowCompactRgb565)
                if (!backend.isValid(uploaded)) return null
                uploadBudget.recordUpload(b)
                evictFor(b)
                recordResident(key, uploaded, b, markUsedThisFrame = true)
                return uploaded
            }
        }

        val queued = requestCompatibleDecode(id, highPriority, targetMaxDimension)
        if (!queued) return null
        val data = fetcher.peek(id) ?: fetcher.peekMip(id) ?: return null
        if (!backend.supportsFormat(data.pixelFormat)) {
            purgeIncompatibleAndReRequest(id, highPriority = highPriority, targetMaxDimension = targetMaxDimension)
            return null
        }
        val b = backend.estimateBytes(data, colorSpace, allowCompactRgb565)
        if (!uploadBudget.canUpload(b, nowNanos = clockNs())) {
            uploadBudget.markDeferred()
            return null
        }
        val uploaded = backend.upload(id, data, null, colorSpace, allowCompactRgb565)
        if (!backend.isValid(uploaded)) return null
        uploadBudget.recordUpload(b)
        evictFor(b)
        if (sharedPool?.isBackendSwapPinned == true) {
            val _ = sharedPool.putTexture(id, data)
        }
        recordResident(key, uploaded, b, markUsedThisFrame = true)
        if (data.isPreviewMip) fetcher.releaseMip(id) else fetcher.release(id)
        return uploaded
    }

    private fun recordResident(key: TextureCacheKey, uploaded: T, byteSize: Long, markUsedThisFrame: Boolean) {
        textures[key] = uploaded
        if (!backend.isPreviewMip(uploaded)) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(key.id)
        }
        lru.recordInsert(key, byteSize, markUsedThisFrame = markUsedThisFrame)
    }

    private fun promoteFromPreview(
        key: TextureCacheKey,
        existing: T,
        fullData: TextureData,
        entry: SharedTextureEntry?,
        allowCompactRgb565: Boolean,
    ): T {
        if (!backend.supportsFormat(fullData.pixelFormat)) {
            purgeIncompatibleAndReRequest(key.id, highPriority = false, targetMaxDimension = fullData.targetMaxDimension)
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
        val oldBytes = lru.bytesOf(key)
        evictFor((newBytes - oldBytes).coerceAtLeast(0L))
        backend.destroyPromotedPreview(key.id, existing, upgraded)
        textures[key] = upgraded
        if (!backend.isPreviewMip(upgraded)) {
            val _ = residentFullKeys.add(key)
            val _ = residentFullIds.add(key.id)
        }
        lru.recordResize(key, newBytes)
        upgradedOnGpuCount++
        return upgraded
    }

    fun failed(id: UUID): Boolean = fetcher.failure(id) != null

    fun updateMediaFrame(id: UUID, frameData: MediaFrame, backgroundColorArgb: Int, clearFirst: Boolean): Boolean {
        if (!frameData.isValid) return false
        val size = mediaSizes[id]
        val existing = mediaTextures[id]
        if (existing == null || size == null || size.first != frameData.textureWidth || size.second != frameData.textureHeight || clearFirst) {
            val replacement = backend.createMediaTexture(frameData.textureWidth, frameData.textureHeight, backgroundColorArgb)
            if (!backend.isValid(replacement)) return false
            existing?.let { backend.destroyReplacedMedia(id, it, replacement) }
            mediaBytesUsed -= mediaBytes.remove(id) ?: 0L
            mediaTextures[id] = replacement
            val _ = residentFullIds.add(id)
            mediaSizes[id] = frameData.textureWidth to frameData.textureHeight
            val mem = frameData.textureWidth.toLong() * frameData.textureHeight * 4L
            mediaBytes[id] = mem
            mediaBytesUsed += mem
        }
        val tex = mediaTextures[id] ?: return false
        backend.uploadMediaSubRect(tex, frameData)
        mediaLastUsed[id] = clockMs()
        return true
    }

    fun pruneMediaTextures(
        nowMs: Long,
        forceAll: Boolean = false,
    ) {
        val stale = if (forceAll) {
            mediaTextures.keys.toList()
        } else {
            mediaLastUsed.filter { nowMs - it.value > ObjectMediaPlayback.MAX_INACTIVE_MS }.keys
        }
        for (id in stale) {
            mediaTextures.remove(id)?.let { backend.destroyPrunedMedia(id, it) }
            if (!hasAnyFullNonMediaResident(id)) {
                val _ = residentFullIds.remove(id)
            }
            mediaBytesUsed -= mediaBytes.remove(id) ?: 0L
            val _ = mediaSizes.remove(id)
            val _ = mediaLastUsed.remove(id)
        }
    }

    /**
     * Reclaim GPU texture memory according to [tier]:
     * - [MemoryTrimTier.MODERATE]: evict down to 75% of [budgetBytes]
     * - [MemoryTrimTier.NORMAL]: evict down to 50% of [budgetBytes]
     * - [MemoryTrimTier.AGGRESSIVE]: evict down to 0 bytes (preserving active-frame entries only
     *   when [protectActiveFrame] is true)
     *
     * Always invokes [TextureCacheBackend.destroyEvictedTexture] for every evicted texture and
     * prunes stale media textures.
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
        lru.evictToBudget(targetBytes, allowEvictUsedThisFrame = allowEvictUsedThisFrame) { victim ->
            textures.remove(victim)?.let { backend.destroyEvictedTexture(victim.id, it) }
            val _ = residentFullKeys.remove(victim)
            if (!mediaTextures.containsKey(victim.id) && !hasAnyFullNonMediaResident(victim.id)) {
                val _ = residentFullIds.remove(victim.id)
            }
            if (!hasAnyNonMediaResident(victim.id)) {
                val _ = queuedHints.remove(victim.id)
            }
        }
        pruneMediaTextures(
            nowMs = clockMs(),
            forceAll = tier == MemoryTrimTier.AGGRESSIVE && !protectActiveFrame,
        )
    }

    private fun hasAnyFullNonMediaResident(id: UUID): Boolean = residentFullKeys.contains(TextureCacheKey(id, TextureColorSpace.SRGB)) ||
        residentFullKeys.contains(TextureCacheKey(id, TextureColorSpace.LINEAR))

    private fun hasAnyNonMediaResident(id: UUID): Boolean = textures.containsKey(TextureCacheKey(id, TextureColorSpace.SRGB)) ||
        textures.containsKey(TextureCacheKey(id, TextureColorSpace.LINEAR))

    private fun pruneCompletedHints(id: UUID) {
        val hintMap = queuedHints[id] ?: return
        if (hintMap.keys.all { cs -> isResidentFull(id, cs) }) {
            val _ = queuedHints.remove(id)
        }
    }

    private fun evictFor(incomingBytes: Long) {
        lru.evictFor(incomingBytes, budgetBytes) { victim ->
            textures.remove(victim)?.let { backend.destroyEvictedTexture(victim.id, it) }
            val _ = residentFullKeys.remove(victim)
            if (!mediaTextures.containsKey(victim.id) && !hasAnyFullNonMediaResident(victim.id)) {
                val _ = residentFullIds.remove(victim.id)
            }
            if (!hasAnyNonMediaResident(victim.id)) {
                val _ = queuedHints.remove(victim.id)
            }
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
        mediaSizes.clear()
        mediaBytes.clear()
        mediaLastUsed.clear()
        mediaBytesUsed = 0L
    }

    companion object {
        const val DEFAULT_MAX_PRELOAD_UPLOADS_PER_FRAME = 4
        const val DEFAULT_MAX_UPLOAD_BYTES_PER_FRAME = 4L * 1024L * 1024L
    }
}
