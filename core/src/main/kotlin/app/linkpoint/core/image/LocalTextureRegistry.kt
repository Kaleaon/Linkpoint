package app.linkpoint.core.image

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.TextureEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/** Tier-derived dimension, entry-count, and resident-byte limits for [LocalTextureRegistry]. */
data class LocalTextureBudget(
    val maxDimension: Int,
    val maxEntries: Int,
    val maxTotalBytes: Long,
)

/** Result of a [LocalTextureRegistry.trimMemory] or budget-tightening pass. */
data class LocalTextureTrimResult(
    val evictedTextureIds: List<UUID>,
    val faceRestores: List<LocalTextureFaceRestore>,
)

/**
 * Bounded, session-scoped client-only texture registered for zero-L$ prim face preview.
 *
 * [id] is a synthetic UUID from [LocalTextureRegistry]'s reserved private namespace
 * (`isLocalTextureId(id) == true`) and MUST NEVER be transmitted to a simulator in `ObjectImage`
 * or `ModifyMaterialParams`.
 */
class LocalTextureEntry(
    val id: UUID,
    val displayName: String,
    val width: Int,
    val height: Int,
    val hasAlpha: Boolean,
    val textureData: TextureData,
    val pngBytes: ByteArray = ByteArray(0),
    val createdAtMs: Long,
) {
    /** Approximate resident pixel memory across all mip levels in bytes. */
    val pixelBytes: Long = textureData.levels.sumOf { it.size.toLong() }

    /** Total resident JVM heap bytes retained by this entry (mip levels + any retained PNG bytes). */
    val residentBytes: Long = pixelBytes + pngBytes.size.toLong()
}

/** Identifies a single prim face bound to a local texture override. */
data class LocalTextureFaceBinding(
    val localId: Long,
    val faceIndex: Int,
    val localTextureId: UUID,
    val originalServerTextureId: UUID,
)

/** Describes a face whose texture should be restored to [originalServerTextureId] after removal. */
data class LocalTextureFaceRestore(
    val localId: Long,
    val faceIndex: Int,
    val originalServerTextureId: UUID,
)

/** Describes a face promoted from a local preview texture to a confirmed server asset UUID. */
data class LocalTextureFacePromotion(
    val localId: Long,
    val faceIndex: Int,
    val serverAssetId: UUID,
)

/**
 * Session-scoped registry of client-only Local Textures (Firestorm Local Texture parity).
 *
 * - Assigns synthetic UUIDs in a reserved client-only namespace so packet guards can reject them
 *   statelessly in O(1) even after disconnect or registry reset.
 * - Enforces tier-scoped power-of-two dimension caps (`<= maxDimension`, bounded by [MAX_DIMENSION])
 *   and bounded resident-memory budgets ([maxEntries] and [maxTotalBytes]), accounting for both
 *   mip-chain pixel bytes and any retained PNG bytes, evicting the oldest entries when limits are
 *   exceeded.
 * - Tracks per-prim-face bindings `(localId, faceIndex)` along with each face's original server
 *   texture UUID so simulator packets (`ObjectImage`) can always be sanitized and local previews
 *   can be cleanly reverted or promoted to a real server asset UUID upon confirmed upload.
 */
class LocalTextureRegistry(
    maxEntries: Int = DEFAULT_MAX_ENTRIES,
    maxTotalPixelBytes: Long = DEFAULT_MAX_TOTAL_PIXEL_BYTES,
    maxDimension: Int = MAX_DIMENSION,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onEvictedFaces: (List<LocalTextureFaceRestore>) -> Unit = {},
) {
    private val lock = Any()
    private val sequence = AtomicLong(1L)
    private val entries = LinkedHashMap<UUID, LocalTextureEntry>()
    private val faceBindings = LinkedHashMap<FaceKey, LocalTextureFaceBinding>()

    @Volatile
    private var _maxDimension: Int = maxDimension.coerceIn(1, MAX_DIMENSION)

    @Volatile
    private var _maxEntries: Int = maxEntries.coerceAtLeast(1)

    @Volatile
    private var _maxTotalBytes: Long = maxTotalPixelBytes.coerceAtLeast(1L)

    /** Active tier-scoped maximum width/height for registered local textures. */
    val maxDimension: Int get() = _maxDimension

    /** Active tier-scoped maximum number of retained local texture entries. */
    val maxEntries: Int get() = _maxEntries

    /** Active tier-scoped maximum resident bytes (mip levels + any retained PNG bytes). */
    val maxTotalBytes: Long get() = _maxTotalBytes

    private val _entriesFlow = MutableStateFlow<List<LocalTextureEntry>>(emptyList())

    /** Observable list of active session-scoped local textures (newest last). */
    val activeEntries: StateFlow<List<LocalTextureEntry>> = _entriesFlow.asStateFlow()

    private val _bindingsFlow = MutableStateFlow<List<LocalTextureFaceBinding>>(emptyList())

    /** Observable list of active prim-face local texture bindings. */
    val activeBindings: StateFlow<List<LocalTextureFaceBinding>> = _bindingsFlow.asStateFlow()

    private data class FaceKey(
        val localId: Long,
        val faceIndex: Int,
    )

    /** Total mip-chain pixel bytes currently held by registered local textures. */
    val totalPixelBytes: Long
        get() = synchronized(lock) { entries.values.sumOf { it.pixelBytes } }

    /** Total resident JVM heap bytes (mip levels + any retained PNG bytes) currently held. */
    val totalResidentBytes: Long
        get() = synchronized(lock) { entries.values.sumOf { it.residentBytes } }

    /** Number of registered local textures in the current session. */
    val size: Int
        get() = synchronized(lock) { entries.size }

    /**
     * Reconfigure active dimension, entry-count, and resident-byte budgets (e.g. when runtime
     * GPU probing reclassifies [DeviceTier]). Evicts oldest entries that exceed the new caps and
     * notifies [onEvictedFaces] for any affected prim faces.
     */
    fun updateBudget(
        maxDimension: Int = _maxDimension,
        maxEntries: Int = _maxEntries,
        maxTotalBytes: Long = _maxTotalBytes,
    ): LocalTextureTrimResult {
        val clampedDim = maxDimension.coerceIn(1, MAX_DIMENSION)
        val clampedEntries = maxEntries.coerceAtLeast(1)
        val clampedBytes = maxTotalBytes.coerceAtLeast(1L)
        val result = synchronized(lock) {
            _maxDimension = clampedDim
            _maxEntries = clampedEntries
            _maxTotalBytes = clampedBytes
            evictToLimitsLocked(
                targetMaxEntries = clampedEntries,
                targetMaxBytes = clampedBytes,
                protectedId = null,
            )
        }
        if (result.faceRestores.isNotEmpty()) {
            onEvictedFaces(result.faceRestores)
        }
        return result
    }

    /**
     * Release local texture memory under OS memory pressure.
     *
     * - When [aggressive] is `false`, halves the active entry-count and resident-byte ceilings
     *   and evicts oldest entries until resident usage fits within the halved budget.
     * - When [aggressive] is `true`, clears all local textures and face bindings.
     *
     * Returns all evicted synthetic UUIDs (for GPU eviction) and affected prim faces (for local
     * restoration without sending simulator packets).
     */
    fun trimMemory(aggressive: Boolean): LocalTextureTrimResult = synchronized(lock) {
        if (entries.isEmpty() && faceBindings.isEmpty()) {
            return@synchronized LocalTextureTrimResult(emptyList(), emptyList())
        }
        if (aggressive) {
            val evictedIds = entries.keys.toList()
            val restores = faceBindings.values.map { binding ->
                LocalTextureFaceRestore(
                    localId = binding.localId,
                    faceIndex = binding.faceIndex,
                    originalServerTextureId = binding.originalServerTextureId,
                )
            }
            entries.clear()
            faceBindings.clear()
            publishLocked()
            LocalTextureTrimResult(evictedTextureIds = evictedIds, faceRestores = restores)
        } else {
            val targetEntries = (_maxEntries / 2).coerceAtLeast(1)
            val targetBytes = (_maxTotalBytes / 2L).coerceAtLeast(1L)
            evictToLimitsLocked(
                targetMaxEntries = targetEntries,
                targetMaxBytes = targetBytes,
                protectedId = null,
            )
        }
    }

    /**
     * Register a bounded power-of-two RGBA8 bottom-up local texture and return its synthetic entry
     * along with any evicted synthetic UUIDs that callers should evict from GPU texture caches.
     *
     * Inputs larger than the active tier's [maxDimension] are automatically box-downsampled to fit
     * [maxDimension] before mip-chain generation.
     */
    fun register(
        displayName: String,
        width: Int,
        height: Int,
        rgbaBottomUp: ByteArray,
        hasAlpha: Boolean,
        pngBytes: ByteArray = ByteArray(0),
    ): Pair<LocalTextureEntry, List<UUID>> {
        require(width in 1..MAX_DIMENSION && isPowerOfTwo(width)) {
            "Local texture width must be a power of two in 1..$MAX_DIMENSION (got $width)"
        }
        require(height in 1..MAX_DIMENSION && isPowerOfTwo(height)) {
            "Local texture height must be a power of two in 1..$MAX_DIMENSION (got $height)"
        }
        val expectedBytes = width.toLong() * height.toLong() * 4L
        require(rgbaBottomUp.size.toLong() == expectedBytes) {
            "Expected $expectedBytes RGBA8 bytes for ${width}x$height, got ${rgbaBottomUp.size}"
        }
        val activeMaxDim = _maxDimension
        val capped = if (width > activeMaxDim || height > activeMaxDim) {
            TextureOps.downsampleToMaxDimension(
                img = J2kImage(width = width, height = height, components = 4, data = rgbaBottomUp),
                targetMaxDimension = activeMaxDim,
                usage = TextureUsage.SRGB_COLOR,
            )
        } else {
            null
        }
        val finalWidth = capped?.width ?: width
        val finalHeight = capped?.height ?: height
        val finalRgba = capped?.data ?: rgbaBottomUp
        val cleanName = displayName.trim().ifBlank { "Local Texture" }.take(63)
        val levels = TextureOps.mipChain(finalRgba, finalWidth, finalHeight)
        val textureData = TextureData(
            width = finalWidth,
            height = finalHeight,
            hasAlpha = hasAlpha,
            levels = levels,
            isFullyTransparent = false,
            isPreviewMip = false,
            targetMaxDimension = max(finalWidth, finalHeight),
            pixelFormat = TexturePixelFormat.RGBA8,
            usage = TextureUsage.SRGB_COLOR,
            isTopDown = false,
        )
        val syntheticId = nextSyntheticUuid()
        val entry = LocalTextureEntry(
            id = syntheticId,
            displayName = cleanName,
            width = finalWidth,
            height = finalHeight,
            hasAlpha = hasAlpha,
            textureData = textureData,
            pngBytes = if (pngBytes.isEmpty()) ByteArray(0) else pngBytes.copyOf(),
            createdAtMs = clockMs(),
        )
        val trimResult = synchronized(lock) {
            entries[syntheticId] = entry
            val result = evictToLimitsLocked(
                targetMaxEntries = _maxEntries,
                targetMaxBytes = _maxTotalBytes,
                protectedId = syntheticId,
            )
            // Always publish because the new entry was added even if nothing was evicted.
            if (result.evictedTextureIds.isEmpty()) {
                publishLocked()
            }
            result
        }
        if (trimResult.faceRestores.isNotEmpty()) {
            onEvictedFaces(trimResult.faceRestores)
        }
        return entry to trimResult.evictedTextureIds
    }

    private fun evictToLimitsLocked(
        targetMaxEntries: Int,
        targetMaxBytes: Long,
        protectedId: UUID?,
    ): LocalTextureTrimResult {
        val evictedIds = ArrayList<UUID>()
        val restores = ArrayList<LocalTextureFaceRestore>()
        var bytes = entries.values.sumOf { it.residentBytes }
        val iterator = entries.entries.iterator()
        while (iterator.hasNext() && (entries.size > targetMaxEntries || bytes > targetMaxBytes)) {
            val oldest = iterator.next()
            if (oldest.key == protectedId) break
            iterator.remove()
            bytes -= oldest.value.residentBytes
            val _ = evictedIds.add(oldest.key)
            val bindIter = faceBindings.entries.iterator()
            while (bindIter.hasNext()) {
                val binding = bindIter.next().value
                if (binding.localTextureId == oldest.key) {
                    val _ = restores.add(
                        LocalTextureFaceRestore(
                            localId = binding.localId,
                            faceIndex = binding.faceIndex,
                            originalServerTextureId = binding.originalServerTextureId,
                        ),
                    )
                    bindIter.remove()
                }
            }
        }
        if (evictedIds.isNotEmpty()) {
            publishLocked()
        }
        return LocalTextureTrimResult(evictedTextureIds = evictedIds, faceRestores = restores)
    }

    /** Look up a registered [LocalTextureEntry] by its synthetic [id]. */
    fun get(id: UUID): LocalTextureEntry? = synchronized(lock) { entries[id] }

    /** Resolve decoded GPU-ready [TextureData] for [id], or `null` if not a registered local texture. */
    fun resolveTextureData(id: UUID): TextureData? {
        if (!isLocalTextureId(id)) return null
        return synchronized(lock) { entries[id]?.textureData }
    }

    /**
     * Record a client-only binding of [localTextureId] onto `(localId, faceIndex)`.
     *
     * Preserves the earliest non-synthetic [originalServerTextureId] for that face so repeated
     * local-texture swaps still know which real server UUID to restore or emit in sanitized packets.
     */
    fun bindFace(
        localId: Long,
        faceIndex: Int,
        localTextureId: UUID,
        originalServerTextureId: UUID,
    ): Boolean {
        require(isLocalTextureId(localTextureId)) {
            "Expected synthetic local texture UUID, got $localTextureId"
        }
        val safeOriginal = if (isLocalTextureId(originalServerTextureId)) {
            Llsd.NIL_UUID
        } else {
            originalServerTextureId
        }
        synchronized(lock) {
            if (!entries.containsKey(localTextureId)) return false
            val key = FaceKey(localId, faceIndex)
            val preservedOriginal = faceBindings[key]?.originalServerTextureId ?: safeOriginal
            faceBindings[key] = LocalTextureFaceBinding(
                localId = localId,
                faceIndex = faceIndex,
                localTextureId = localTextureId,
                originalServerTextureId = preservedOriginal,
            )
            publishLocked()
            return true
        }
    }

    /** Unbind a single prim face and return its original server texture UUID if it was bound. */
    fun unbindFace(localId: Long, faceIndex: Int): UUID? = synchronized(lock) {
        val removed = faceBindings.remove(FaceKey(localId, faceIndex))
        if (removed != null) publishLocked()
        removed?.originalServerTextureId
    }

    /** Return the active binding for `(localId, faceIndex)`, if any. */
    fun bindingForFace(localId: Long, faceIndex: Int): LocalTextureFaceBinding? = synchronized(lock) {
        faceBindings[FaceKey(localId, faceIndex)]
    }

    /** Return all active bindings targeting [localTextureId]. */
    fun bindingsForTexture(localTextureId: UUID): List<LocalTextureFaceBinding> = synchronized(lock) {
        faceBindings.values.filter { it.localTextureId == localTextureId }
    }

    /** Return the original server texture UUID for `(localId, faceIndex)` if currently overridden. */
    fun originalServerTextureId(localId: Long, faceIndex: Int): UUID? = synchronized(lock) {
        faceBindings[FaceKey(localId, faceIndex)]?.originalServerTextureId
    }

    /**
     * Remove a registered local texture and unbind all prim faces referencing it.
     * Returns the list of faces whose original server texture should be restored locally.
     */
    fun removeTexture(localTextureId: UUID): List<LocalTextureFaceRestore> = synchronized(lock) {
        val _ = entries.remove(localTextureId)
        val restores = ArrayList<LocalTextureFaceRestore>()
        val it = faceBindings.entries.iterator()
        while (it.hasNext()) {
            val binding = it.next().value
            if (binding.localTextureId == localTextureId) {
                val _ = restores.add(
                    LocalTextureFaceRestore(
                        localId = binding.localId,
                        faceIndex = binding.faceIndex,
                        originalServerTextureId = binding.originalServerTextureId,
                    ),
                )
                it.remove()
            }
        }
        publishLocked()
        restores
    }

    /**
     * Promote [localTextureId] to a confirmed [serverAssetId] after grid upload succeeds.
     * Removes the local texture entry and all its bindings, returning every bound face so the
     * caller can apply [serverAssetId] to the simulator via `ObjectImage`.
     */
    fun promoteTexture(
        localTextureId: UUID,
        serverAssetId: UUID,
    ): List<LocalTextureFacePromotion> {
        require(!isLocalTextureId(serverAssetId)) {
            "Server asset UUID cannot be a synthetic local texture UUID ($serverAssetId)"
        }
        return synchronized(lock) {
            val _ = entries.remove(localTextureId)
            val promotions = ArrayList<LocalTextureFacePromotion>()
            val it = faceBindings.entries.iterator()
            while (it.hasNext()) {
                val binding = it.next().value
                if (binding.localTextureId == localTextureId) {
                    val _ = promotions.add(
                        LocalTextureFacePromotion(
                            localId = binding.localId,
                            faceIndex = binding.faceIndex,
                            serverAssetId = serverAssetId,
                        ),
                    )
                    it.remove()
                }
            }
            publishLocked()
            promotions
        }
    }

    /**
     * Sanitize a [TextureEntry] before sending an `ObjectImage` packet to the simulator so that
     * NO synthetic local texture UUID can ever be transmitted over the network.
     *
     * Any face (or default) carrying a synthetic local UUID is replaced with its recorded original
     * server UUID (or [Llsd.NIL_UUID] if none was recorded).
     */
    fun sanitizeForSimulator(
        localId: Long,
        textureEntry: TextureEntry,
    ): TextureEntry = synchronized(lock) {
        val sanitizedDefault = if (isLocalTextureId(textureEntry.default.textureId)) {
            val fallback = faceBindings[FaceKey(localId, -1)]?.originalServerTextureId
                ?: faceBindings[FaceKey(localId, 0)]?.originalServerTextureId
                ?: Llsd.NIL_UUID
            textureEntry.default.copy(textureId = fallback)
        } else {
            textureEntry.default
        }
        val explicitKeys = textureEntry.explicitFaces
        var changed = sanitizedDefault !== textureEntry.default
        val sanitizedFaces = HashMap<Int, FaceAppearance>(explicitKeys.size)
        for (faceIdx in explicitKeys) {
            val face = textureEntry.face(faceIdx)
            if (isLocalTextureId(face.textureId)) {
                val fallback = faceBindings[FaceKey(localId, faceIdx)]?.originalServerTextureId
                    ?: faceBindings[FaceKey(localId, -1)]?.originalServerTextureId
                    ?: sanitizedDefault.textureId
                sanitizedFaces[faceIdx] = face.copy(textureId = fallback)
                changed = true
            } else {
                sanitizedFaces[faceIdx] = face
            }
        }
        if (!changed) {
            textureEntry
        } else {
            TextureEntry(default = sanitizedDefault, faces = sanitizedFaces)
        }
    }

    /**
     * Clear all session-scoped local textures and face bindings (called on disconnect, logout,
     * or region change). Returns all cleared synthetic UUIDs so renderers can evict GPU memory.
     */
    fun clear(): Set<UUID> = synchronized(lock) {
        val cleared = entries.keys.toSet()
        entries.clear()
        faceBindings.clear()
        publishLocked()
        cleared
    }

    private fun nextSyntheticUuid(): UUID {
        val seq = sequence.getAndIncrement()
        val msb = LOCAL_UUID_PREFIX_MSB or (seq and 0x0FFFL)
        val lsb = LOCAL_UUID_VARIANT_LSB or ((clockMs() and 0x3FFF_FFFF_FFFFL) shl 16) or (seq and 0xFFFFL)
        return UUID(msb, lsb)
    }

    private fun publishLocked() {
        _entriesFlow.value = entries.values.toList()
        _bindingsFlow.value = faceBindings.values.toList()
    }

    companion object {
        const val MAX_DIMENSION: Int = 1024
        const val DEFAULT_MAX_ENTRIES: Int = 16
        const val DEFAULT_MAX_TOTAL_PIXEL_BYTES: Long = 32L * 1024L * 1024L
        const val DEFAULT_MAX_TOTAL_BYTES: Long = DEFAULT_MAX_TOTAL_PIXEL_BYTES
        const val CONSTRAINED_MAX_ENTRIES: Int = 8
        const val CONSTRAINED_MAX_TOTAL_BYTES: Long = 4L * 1024L * 1024L

        /**
         * Derive tier-scoped dimension, entry-count, and resident-byte limits from [deviceTier]
         * and [TextureMemoryTier].
         *
         * - [DeviceTier.CONSTRAINED]: 256 px max dimension, 8 entries, 4 MiB total resident cap.
         * - [DeviceTier.STANDARD] / [DeviceTier.HIGH_END]: 1024 px max dimension, 16 entries,
         *   32 MiB total resident cap.
         */
        fun budgetForTier(deviceTier: DeviceTier): LocalTextureBudget {
            val memoryTier = TextureMemoryTier.fromDeviceTier(deviceTier)
            return when (deviceTier) {
                DeviceTier.CONSTRAINED -> LocalTextureBudget(
                    maxDimension = memoryTier.maxDimension.coerceIn(1, MAX_DIMENSION),
                    maxEntries = CONSTRAINED_MAX_ENTRIES,
                    maxTotalBytes = CONSTRAINED_MAX_TOTAL_BYTES,
                )

                DeviceTier.STANDARD, DeviceTier.HIGH_END -> LocalTextureBudget(
                    maxDimension = memoryTier.maxAllowedDimension.coerceIn(1, MAX_DIMENSION),
                    maxEntries = DEFAULT_MAX_ENTRIES,
                    maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES,
                )
            }
        }

        /** Create a [LocalTextureRegistry] configured with [budgetForTier] for [deviceTier]. */
        fun forDeviceTier(
            deviceTier: DeviceTier,
            clockMs: () -> Long = System::currentTimeMillis,
            onEvictedFaces: (List<LocalTextureFaceRestore>) -> Unit = {},
        ): LocalTextureRegistry {
            val budget = budgetForTier(deviceTier)
            return LocalTextureRegistry(
                maxEntries = budget.maxEntries,
                maxTotalPixelBytes = budget.maxTotalBytes,
                maxDimension = budget.maxDimension,
                clockMs = clockMs,
                onEvictedFaces = onEvictedFaces,
            )
        }

        /**
         * Reserved 52-bit prefix (`4c504c54-4c54-4...` = ASCII `"LPLT-LT"` + UUID v4 nibble).
         * Any UUID matching this mask is strictly client-only and must never leave the device.
         */
        private const val LOCAL_UUID_PREFIX_MASK: Long = -0x1000L // 0xFFFF_FFFF_FFFF_F000L
        private const val LOCAL_UUID_PREFIX_MSB: Long = 0x4C50_4C54_4C54_4000L
        private const val LOCAL_UUID_VARIANT_LSB: Long = Long.MIN_VALUE // RFC 4122 variant 10xx

        private val LOCAL_UUID_REGEX = Regex(
            pattern = "4c504c54-4c54-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
            option = RegexOption.IGNORE_CASE,
        )

        /** O(1) stateless check whether [uuid] belongs to the synthetic local texture namespace. */
        fun isLocalTextureId(uuid: UUID): Boolean = (uuid.mostSignificantBits and LOCAL_UUID_PREFIX_MASK) == LOCAL_UUID_PREFIX_MSB &&
            (uuid.leastSignificantBits ushr 62) == 2L

        /** True when [text] (such as a `gltf_json` override document) embeds a synthetic local UUID. */
        fun containsSyntheticUuid(text: String): Boolean = LOCAL_UUID_REGEX.containsMatchIn(text)

        /** True when [textureEntry] contains any synthetic local texture UUID on any face or default. */
        fun containsSyntheticUuid(textureEntry: TextureEntry): Boolean {
            if (isLocalTextureId(textureEntry.default.textureId)) return true
            return textureEntry.explicitFaces.any { isLocalTextureId(textureEntry.face(it).textureId) }
        }

        /** True when [value] is a positive power of two. */
        fun isPowerOfTwo(value: Int): Boolean = value > 0 && (value and (value - 1)) == 0
    }
}
