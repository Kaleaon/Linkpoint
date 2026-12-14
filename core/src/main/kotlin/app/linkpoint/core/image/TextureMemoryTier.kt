package app.linkpoint.core.image

/**
 * Startup-resolved device memory tier governing texture decode resolution, RAM cache budgets,
 * download/decode concurrency, HTTP response size caps, and JPEG 2000 source pixel limits.
 *
 * The resolved tier stays fixed for the process lifetime so GPU texture caches and disk-cached
 * compressed textures do not invalidate mid-session.
 */
enum class TextureMemoryTier(
    val maxDimension: Int,
    val maxDecodedCacheBytes: Long,
    val maxMipCacheBytes: Long,
    val maxConcurrent: Int,
    val maxAvatarConcurrent: Int,
    val maxPreloadConcurrent: Int,
    val maxHttpConcurrent: Int,
    val maxResponseBytes: Int,
    val maxSourcePixels: Long,
) {
    /**
     * Memory-constrained Android devices (`isLowRamDevice`, total system RAM <= 4 GiB, or low app
     * memory class): caps texture decodes at 256×256 pixels (4× less transient RGBA8 buffer RAM
     * and GPU VRAM per texture) and scales cache, concurrency, HTTP, and J2K limits proportionally.
     */
    CONSTRAINED(
        maxDimension = 256,
        maxDecodedCacheBytes = 12L * 1024 * 1024,
        maxMipCacheBytes = 3L * 1024 * 1024,
        maxConcurrent = 2,
        maxAvatarConcurrent = 2,
        maxPreloadConcurrent = 1,
        maxHttpConcurrent = 5,
        maxResponseBytes = 16 * 1024 * 1024,
        maxSourcePixels = J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS,
    ),

    /**
     * Standard and high-RAM devices: preserves all full-resolution defaults (512×512 decode cap,
     * 24 MiB decoded cache, 6 MiB mip cache, 8 HTTP permits, 32 MiB HTTP response limit, and
     * 16-megapixel J2K source pixel limit).
     */
    STANDARD(
        maxDimension = TextureFetcher.DEFAULT_MAX_DIMENSION,
        maxDecodedCacheBytes = TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES,
        maxMipCacheBytes = TextureFetcher.DEFAULT_MAX_MIP_CACHE_BYTES,
        maxConcurrent = TextureFetcher.DEFAULT_MAX_CONCURRENT,
        maxAvatarConcurrent = TextureFetcher.DEFAULT_MAX_AVATAR_CONCURRENT,
        maxPreloadConcurrent = TextureFetcher.DEFAULT_MAX_PRELOAD_CONCURRENT,
        maxHttpConcurrent = TextureFetcher.DEFAULT_HTTP_CONCURRENCY,
        maxResponseBytes = TextureFetcher.MAX_TEXTURE_RESPONSE_BYTES,
        maxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
    ),
    ;

    companion object {
        /** Devices at or below 4 GiB total system RAM are classified as [CONSTRAINED]. */
        const val CONSTRAINED_MAX_TOTAL_RAM_BYTES: Long = 4L * 1024L * 1024L * 1024L

        /** Devices with an Android app memory class at or below 192 MiB are classified as [CONSTRAINED]. */
        const val CONSTRAINED_MAX_MEMORY_CLASS_MB: Int = 192

        /**
         * Pure-Kotlin classification of Android `ActivityManager` memory signals into
         * [CONSTRAINED] or [STANDARD].
         *
         * Non-positive [totalRamBytes] or [memoryClassMb] values are treated as unavailable
         * rather than constrained so missing telemetry does not silently downgrade capable devices.
         */
        fun classify(
            isLowRamDevice: Boolean,
            totalRamBytes: Long,
            memoryClassMb: Int,
        ): TextureMemoryTier {
            if (isLowRamDevice) return CONSTRAINED
            if (totalRamBytes in 1L..CONSTRAINED_MAX_TOTAL_RAM_BYTES) return CONSTRAINED
            if (memoryClassMb in 1..CONSTRAINED_MAX_MEMORY_CLASS_MB) return CONSTRAINED
            return STANDARD
        }
    }
}
