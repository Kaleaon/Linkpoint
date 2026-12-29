package app.linkpoint.core.scene

import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.classifyDeviceTier
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http

/**
 * Startup-resolved device tier governing non-texture asset streaming concurrency, mesh decode
 * parallelism, HTTP payload size caps, inflated mesh block limits, and sculpt JPEG 2000 source
 * pixel caps.
 *
 * Mirrors [app.linkpoint.core.image.TextureMemoryTier] so constrained 2-4 GiB Android devices
 * bound transient heap spikes during dense region entry and LOD transitions while standard and
 * high-end devices preserve full loading throughput.
 */
enum class AssetStreamingTier(
    val meshMaxDecodeConcurrent: Int,
    val meshMaxPriorityDecodeConcurrent: Int,
    val meshMaxConcurrent: Int,
    val meshMaxPriorityConcurrent: Int,
    val meshMaxResponseBytes: Int,
    val meshMaxInflatedBytes: Int,
    val sculptMaxConcurrent: Int,
    val sculptMaxPriorityConcurrent: Int,
    val sculptMaxResponseBytes: Int,
    val sculptMaxSourcePixels: Long,
    val materialMaxConcurrent: Int,
    val materialMaxPriorityConcurrent: Int,
    val materialMaxResponseBytes: Int,
    val legacyMaterialMaxConcurrent: Int,
    val legacyMaterialMaxBatchSize: Int,
    val legacyMaterialMaxResponseBytes: Int,
    val animMaxConcurrent: Int,
    val animMaxPriorityConcurrent: Int,
    val animMaxResponseBytes: Int,
    val soundMaxConcurrent: Int,
    val soundMaxBytesPerSound: Int,
) {
    /**
     * Memory-constrained Android devices (`isLowRamDevice`, total system RAM <= 4 GiB, or low app
     * memory class): caps mesh decodes to 1 normal + 1 priority permit, bounds mesh HTTP/disk
     * reads to 2 normal + 1 priority (3 total), caps mesh/sculpt responses and inflated blocks at
     * 16 MiB, enforces the 4 MP J2K sculpt limit, and scales material/animation/sound fetchers.
     */
    CONSTRAINED(
        meshMaxDecodeConcurrent = 1,
        meshMaxPriorityDecodeConcurrent = 1,
        meshMaxConcurrent = 2,
        meshMaxPriorityConcurrent = 1,
        meshMaxResponseBytes = 16 * 1024 * 1024,
        meshMaxInflatedBytes = LlMesh.CONSTRAINED_MAX_INFLATED_BYTES,
        sculptMaxConcurrent = 1,
        sculptMaxPriorityConcurrent = 1,
        sculptMaxResponseBytes = 16 * 1024 * 1024,
        sculptMaxSourcePixels = J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS,
        materialMaxConcurrent = 2,
        materialMaxPriorityConcurrent = 1,
        materialMaxResponseBytes = 8 * 1024 * 1024,
        legacyMaterialMaxConcurrent = 1,
        legacyMaterialMaxBatchSize = 32,
        legacyMaterialMaxResponseBytes = 512 * 1024,
        animMaxConcurrent = 2,
        animMaxPriorityConcurrent = 1,
        animMaxResponseBytes = 4 * 1024 * 1024,
        soundMaxConcurrent = 2,
        soundMaxBytesPerSound = 2 * 1024 * 1024,
    ),

    /**
     * Standard and high-RAM devices: preserves all full-throughput defaults across mesh, sculpt,
     * material, legacy material, animation, and sound fetchers.
     */
    STANDARD(
        meshMaxDecodeConcurrent = MeshFetcher.DEFAULT_MAX_DECODE_CONCURRENT,
        meshMaxPriorityDecodeConcurrent = MeshFetcher.DEFAULT_MAX_PRIORITY_DECODE_CONCURRENT,
        meshMaxConcurrent = MeshFetcher.DEFAULT_MAX_CONCURRENT,
        meshMaxPriorityConcurrent = MeshFetcher.DEFAULT_MAX_PRIORITY_CONCURRENT,
        meshMaxResponseBytes = MeshFetcher.MAX_MESH_RESPONSE_BYTES,
        meshMaxInflatedBytes = LlMesh.DEFAULT_MAX_INFLATED_BYTES,
        sculptMaxConcurrent = SculptFetcher.DEFAULT_MAX_CONCURRENT,
        sculptMaxPriorityConcurrent = SculptFetcher.DEFAULT_MAX_PRIORITY_CONCURRENT,
        sculptMaxResponseBytes = SculptFetcher.DEFAULT_MAX_RESPONSE_BYTES,
        sculptMaxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
        materialMaxConcurrent = MaterialFetcher.DEFAULT_MAX_CONCURRENT,
        materialMaxPriorityConcurrent = MaterialFetcher.DEFAULT_MAX_PRIORITY_CONCURRENT,
        materialMaxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES,
        legacyMaterialMaxConcurrent = LegacyMaterialFetcher.DEFAULT_MAX_CONCURRENT,
        legacyMaterialMaxBatchSize = LegacyMaterialFetcher.DEFAULT_MAX_BATCH_SIZE,
        legacyMaterialMaxResponseBytes = Caps.MAX_CAPABILITY_RESPONSE_BYTES,
        animMaxConcurrent = AnimFetcher.DEFAULT_MAX_CONCURRENT,
        animMaxPriorityConcurrent = AnimFetcher.DEFAULT_MAX_PRIORITY_CONCURRENT,
        animMaxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES,
        soundMaxConcurrent = SoundFetcher.DEFAULT_MAX_CONCURRENT,
        soundMaxBytesPerSound = SoundFetcher.DEFAULT_MAX_BYTES_PER_SOUND,
    ),
    ;

    companion object {
        /** Devices at or below 4 GiB total system RAM are classified as [CONSTRAINED]. */
        const val CONSTRAINED_MAX_TOTAL_RAM_BYTES: Long = DeviceTierThresholds.CONSTRAINED_MAX_RAM_BYTES

        /** Devices with an Android app memory class at or below 192 MiB are classified as [CONSTRAINED]. */
        const val CONSTRAINED_MAX_MEMORY_CLASS_MB: Int = DeviceTierThresholds.CONSTRAINED_MAX_MEMORY_CLASS_MB

        /**
         * Derives the non-texture asset streaming tier directly from the startup-resolved
         * [DeviceTier]. [DeviceTier.CONSTRAINED] maps to [CONSTRAINED]; [DeviceTier.STANDARD] and
         * [DeviceTier.HIGH_END] map to [STANDARD].
         */
        fun fromDeviceTier(tier: DeviceTier): AssetStreamingTier = when (tier) {
            DeviceTier.CONSTRAINED -> CONSTRAINED
            DeviceTier.STANDARD, DeviceTier.HIGH_END -> STANDARD
        }

        /**
         * Pure-Kotlin classification of Android `ActivityManager` memory signals into
         * [CONSTRAINED] or [STANDARD] by delegating to [classifyDeviceTier].
         */
        fun classify(
            isLowRamDevice: Boolean,
            totalRamBytes: Long,
            memoryClassMb: Int,
        ): AssetStreamingTier = fromDeviceTier(
            classifyDeviceTier(
                DeviceHardwareProfile(
                    isLowRamDevice = isLowRamDevice,
                    totalRamBytes = totalRamBytes,
                    memoryClassMb = memoryClassMb,
                ),
            ),
        )
    }
}
