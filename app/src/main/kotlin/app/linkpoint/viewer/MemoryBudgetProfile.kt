package app.linkpoint.viewer

import android.app.ActivityManager
import android.content.Context
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.viewer.audio.AndroidSoundBackend
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.world.BoundedGpuGeometryCache
import app.linkpoint.viewer.world.Materials
import app.linkpoint.viewer.world.shared.RenderMemoryBudget
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.effectiveVramBudgetMb

/**
 * Centralized startup and live-VRAM memory budget profile derived once from JVM heap limit
 * (`Runtime.getRuntime().maxMemory()`), total device RAM, and `prefs.vramBudgetMb`.
 *
 * Design invariants:
 * - On high-end devices (`maxHeapBytes >= 512 MiB`, non-low-RAM, and `totalDeviceRamBytes == 0L`
 *   or `> 6 GiB`), all fetchers, audio caches, Coil UI image cache, native staging pools, Filament
 *   material pools, and GPU geometry caches preserve their exact legacy default ceilings.
 * - On 6 GiB physical RAM devices (`> 4 GiB` and `<= 6656 MiB`, non-low-RAM), caches scale to an
 *   intermediate 448 MiB effective-heap tier between 4 GiB constrained and 8 GiB+ high-end tiers.
 * - On constrained heaps (`< 512 MiB`) or constrained physical RAM (`isLowRamDevice == true` or
 *   `totalDeviceRamBytes <= 4 GiB`, even when `android:largeHeap="true"` grants a 512 MiB heap),
 *   cumulative byte-capped JVM heap caches (all 15 caches including `AnimFetcher`,
 *   `LegacyMaterialFetcher`, and `BackgroundAssetCacheEngine`) are bounded to `<= 55%` of the
 *   effective heap ceiling (targeting 52%) and off-heap native/GPU pools scale down proportionally
 *   to keep unified RAM within LMK headroom.
 */
data class MemoryBudgetProfile(
    val maxHeapBytes: Long,
    val totalDeviceRamBytes: Long,
    val vramBudgetMb: Int,
    val isLowRamDevice: Boolean = false,
    // JVM heap asset fetcher caches
    val textureDecodedCacheBytes: Long,
    val textureMipCacheBytes: Long,
    val textureStagedRawBytes: Long,
    val meshRawCacheBytes: Long,
    val meshDecodedCacheBytes: Long,
    val meshDecodedCacheEntries: Int,
    val materialCacheBytes: Long,
    val sculptCacheBytes: Long,
    val animCacheBytes: Long,
    val legacyMaterialCacheEntries: Int,
    val backgroundPendingWriteBytes: Long,
    val soundRawCacheBytes: Long,
    // JVM heap audio PCM & UI image caches
    val soundPcmCacheBytes: Long,
    val coilMemoryCacheBytes: Long,
    val localTextureCacheBytes: Long = LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES,
    // JVM heap shared render resource pools
    val sharedTexturePoolBytes: Long,
    val sharedGeometryPoolBytes: Long,
    val sharedRiggedGeometryPoolBytes: Long,
    // Off-heap direct native staging/scratch pools
    val textureStagingPoolBytes: Long,
    val textureStagingSlabBytes: Int,
    val geometryScratchPoolBytes: Long,
    val geometryScratchSlabBytes: Int,
    // GPU / unified-RAM texture, material & geometry caches
    val gpuTextureBudgetBytes: Long,
    val gpuPrimCacheBytes: Long,
    val gpuPrimCacheEntries: Int,
    val gpuFoliageCacheBytes: Long,
    val gpuFoliageCacheEntries: Int,
    val gpuMeshCacheBytes: Long,
    val gpuMeshCacheEntries: Int,
    val gpuRiggedMeshCacheBytes: Long,
    val gpuRiggedMeshCacheEntries: Int,
    val gpuSculptCacheBytes: Long,
    val gpuSculptCacheEntries: Int,
    val maxUnlitMaterials: Int,
    val maxLitMaterials: Int,
    val maxLitMaskedMaterials: Int,
    val maxLitBlendMaterials: Int,
    val deviceTier: DeviceTier = DeviceTier.STANDARD,
) {
    /** Estimated JVM heap bytes retained by [legacyMaterialCacheEntries] in `LegacyMaterialFetcher`. */
    val legacyMaterialCacheBytes: Long
        get() = legacyMaterialCacheEntries.toLong() * ESTIMATED_LEGACY_MATERIAL_ENTRY_BYTES

    /**
     * Sum of all 16 independent JVM-heap-resident caches.
     *
     * Note: [sharedRiggedGeometryPoolBytes] is a sub-cap enforced within [sharedGeometryPoolBytes]
     * (`SharedRenderResourcePool.geometryLru`), so it is not double-counted.
     */
    val totalJvmHeapCacheBytes: Long
        get() = textureDecodedCacheBytes +
            textureMipCacheBytes +
            textureStagedRawBytes +
            meshRawCacheBytes +
            meshDecodedCacheBytes +
            materialCacheBytes +
            sculptCacheBytes +
            animCacheBytes +
            legacyMaterialCacheBytes +
            backgroundPendingWriteBytes +
            soundRawCacheBytes +
            soundPcmCacheBytes +
            coilMemoryCacheBytes +
            localTextureCacheBytes +
            sharedTexturePoolBytes +
            sharedGeometryPoolBytes

    /** Sum of off-heap native direct-buffer staging pools. */
    val totalNativeStagingPoolBytes: Long
        get() = textureStagingPoolBytes + geometryScratchPoolBytes

    /** Sum of GPU geometry caches (prim + foliage + mesh + rigged mesh + sculpt). */
    val totalGpuGeometryCacheBytes: Long
        get() = gpuPrimCacheBytes +
            gpuFoliageCacheBytes +
            gpuMeshCacheBytes +
            gpuRiggedMeshCacheBytes +
            gpuSculptCacheBytes

    companion object {
        private const val MIB: Long = 1024L * 1024L
        private const val GIB: Long = 1024L * 1024L * 1024L

        const val HIGH_END_HEAP_THRESHOLD_BYTES: Long = 512L * MIB
        const val MID_TIER_6GB_HEAP_CEILING_BYTES: Long = 448L * MIB
        const val CONSTRAINED_TIER_HEAP_CEILING_BYTES: Long = 384L * MIB
        const val DEFAULT_VRAM_BUDGET_MB: Int = 256
        const val DEFAULT_COIL_MEMORY_CACHE_BYTES: Long = StreamingCacheController.DEFAULT_MEMORY_CACHE_BYTES
        const val CONSTRAINED_HEAP_TARGET_PERCENT: Long = 52L
        const val ESTIMATED_LEGACY_MATERIAL_ENTRY_BYTES: Long = 512L
        private const val MIN_SUBSYSTEM_CACHE_BYTES: Long = 512L * 1024L

        /**
         * Physical-RAM-derived effective heap ceiling used in the constrained branch so
         * `android:largeHeap="true"` cannot inflate JVM caches, entry counts, native staging
         * pools, GPU geometry caches, or Filament material pools on 2-4 GiB and low-RAM devices.
         */
        internal fun physicalRamHeapCeilingBytes(
            totalDeviceRamBytes: Long,
            isLowRamDevice: Boolean = false,
        ): Long {
            val ramMb = (totalDeviceRamBytes / MIB).coerceAtLeast(0L)
            if (ramMb <= 0L) {
                return if (isLowRamDevice) 192L * MIB else HIGH_END_HEAP_THRESHOLD_BYTES
            }
            val tierCap = when {
                ramMb <= RenderMemoryBudget.RAM_CLASS_2GB_MAX_MB -> if (isLowRamDevice) 128L * MIB else 192L * MIB
                ramMb <= RenderMemoryBudget.RAM_CLASS_3GB_MAX_MB -> 256L * MIB
                ramMb <= RenderMemoryBudget.RAM_CLASS_4GB_MAX_MB -> 384L * MIB
                ramMb <= RenderMemoryBudget.RAM_CLASS_6GB_MAX_MB -> MID_TIER_6GB_HEAP_CEILING_BYTES
                else -> HIGH_END_HEAP_THRESHOLD_BYTES
            }
            return if (isLowRamDevice) minOf(tierCap, 192L * MIB) else tierCap
        }

        fun forAndroidContext(
            context: Context,
            vramBudgetMb: Int = DEFAULT_VRAM_BUDGET_MB,
            deviceTier: DeviceTier = DeviceTier.STANDARD,
        ): MemoryBudgetProfile {
            val maxHeap = Runtime.getRuntime().maxMemory()
            val (totalRam, isLowRam) = queryDeviceMemory(context)
            return forDevice(
                maxHeapBytes = maxHeap,
                totalDeviceRamBytes = totalRam,
                vramBudgetMb = vramBudgetMb,
                isLowRamDevice = isLowRam,
                deviceTier = deviceTier,
            )
        }

        fun forDevice(
            maxHeapBytes: Long,
            totalDeviceRamBytes: Long = 0L,
            vramBudgetMb: Int = DEFAULT_VRAM_BUDGET_MB,
            isLowRamDevice: Boolean = false,
            deviceTier: DeviceTier = DeviceTier.STANDARD,
        ): MemoryBudgetProfile {
            val safeHeapBytes = if (maxHeapBytes > 0L) maxHeapBytes else HIGH_END_HEAP_THRESHOLD_BYTES
            val safeTotalRamBytes = totalDeviceRamBytes.coerceAtLeast(0L)
            val clampedVramMb = vramBudgetMb.coerceIn(64, 1024)
            val effVramMb = effectiveVramBudgetMb(
                requestedMb = clampedVramMb,
                maxHeapBytes = safeHeapBytes,
                totalMemBytes = safeTotalRamBytes,
                isLowRamDevice = isLowRamDevice,
            ).toLong()

            val isConstrainedTier = deviceTier == DeviceTier.CONSTRAINED
            val isConstrainedPhysicalRam =
                isLowRamDevice || (safeTotalRamBytes in 1L..DeviceTierThresholds.CONSTRAINED_MAX_RAM_BYTES)
            val totalRamMb = safeTotalRamBytes / MIB
            val isMidTier6GbPhysicalRam = !isConstrainedPhysicalRam &&
                totalRamMb in (RenderMemoryBudget.RAM_CLASS_4GB_MAX_MB + 1L)..RenderMemoryBudget.RAM_CLASS_6GB_MAX_MB

            if (safeHeapBytes >= HIGH_END_HEAP_THRESHOLD_BYTES &&
                !isConstrainedPhysicalRam &&
                !isMidTier6GbPhysicalRam &&
                !isConstrainedTier
            ) {
                val sharedTexBytes = (effVramMb / 2L).coerceIn(32L, 256L) * MIB
                val sharedGeomBytes = (effVramMb / 3L).coerceIn(32L, 192L) * MIB
                val sharedRiggedBytes = minOf(
                    sharedGeomBytes,
                    ((effVramMb * 24L) / 256L).coerceIn(6L, 48L) * MIB,
                )
                return MemoryBudgetProfile(
                    maxHeapBytes = safeHeapBytes,
                    totalDeviceRamBytes = safeTotalRamBytes,
                    vramBudgetMb = clampedVramMb,
                    isLowRamDevice = isLowRamDevice,
                    textureDecodedCacheBytes = TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES,
                    textureMipCacheBytes = TextureFetcher.DEFAULT_MAX_MIP_CACHE_BYTES,
                    textureStagedRawBytes = TextureFetcher.DEFAULT_MAX_STAGED_RAW_BYTES,
                    meshRawCacheBytes = MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES,
                    meshDecodedCacheBytes = MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES,
                    meshDecodedCacheEntries = MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES,
                    materialCacheBytes = MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES,
                    sculptCacheBytes = SculptFetcher.DEFAULT_MAX_SCULPT_CACHE_BYTES,
                    animCacheBytes = AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES,
                    legacyMaterialCacheEntries = LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES,
                    backgroundPendingWriteBytes = BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES,
                    soundRawCacheBytes = SoundFetcher.DEFAULT_MAX_CACHE_BYTES,
                    soundPcmCacheBytes = AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES,
                    coilMemoryCacheBytes = DEFAULT_COIL_MEMORY_CACHE_BYTES,
                    localTextureCacheBytes = LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES,
                    sharedTexturePoolBytes = sharedTexBytes,
                    sharedGeometryPoolBytes = sharedGeomBytes,
                    sharedRiggedGeometryPoolBytes = sharedRiggedBytes,
                    textureStagingPoolBytes = SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES,
                    textureStagingSlabBytes = SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_SLAB_BYTES,
                    geometryScratchPoolBytes = SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES,
                    geometryScratchSlabBytes = SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_SLAB_BYTES,
                    gpuTextureBudgetBytes = effVramMb * MIB,
                    gpuPrimCacheBytes = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES,
                    gpuPrimCacheEntries = BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES,
                    gpuFoliageCacheBytes = BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES,
                    gpuFoliageCacheEntries = BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES,
                    gpuMeshCacheBytes = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES,
                    gpuMeshCacheEntries = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES,
                    gpuRiggedMeshCacheBytes = BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES,
                    gpuRiggedMeshCacheEntries = BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES,
                    gpuSculptCacheBytes = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES,
                    gpuSculptCacheEntries = BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES,
                    maxUnlitMaterials = Materials.DEFAULT_MAX_UNLIT_INSTANCES,
                    maxLitMaterials = Materials.DEFAULT_MAX_LIT_INSTANCES,
                    maxLitMaskedMaterials = Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES,
                    maxLitBlendMaterials = Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES,
                    deviceTier = deviceTier,
                )
            }

            // Constrained JVM heap (< 512 MiB), constrained physical RAM (<= 4 GiB / low-RAM),
            // or DeviceTier.CONSTRAINED (e.g. weak GPU on > 4 GiB RAM):
            // cap effective heap by physical RAM class and constrained-tier ceiling so largeHeap
            // and > 4 GiB RAM cannot inflate caches, and allocate 52% of effectiveHeapBytes
            // across all 15 JVM-heap caches so cumulative ceilings stay comfortably <= 55%.
            val physicalCeiling = physicalRamHeapCeilingBytes(
                totalDeviceRamBytes = safeTotalRamBytes,
                isLowRamDevice = isLowRamDevice,
            )
            val tierCeiling = if (isConstrainedTier) {
                CONSTRAINED_TIER_HEAP_CEILING_BYTES
            } else {
                HIGH_END_HEAP_THRESHOLD_BYTES
            }
            val effectiveHeapBytes = minOf(safeHeapBytes, physicalCeiling, tierCeiling)
            val targetHeapBytes = (effectiveHeapBytes * CONSTRAINED_HEAP_TARGET_PERCENT) / 100L
            fun heapShare(weightPercent: Long, legacyDefault: Long): Long = minOf((targetHeapBytes * weightPercent) / 100L, legacyDefault)
                .coerceAtLeast(MIN_SUBSYSTEM_CACHE_BYTES)

            val heapRatio = (effectiveHeapBytes.toDouble() / HIGH_END_HEAP_THRESHOLD_BYTES.toDouble()).coerceIn(0.25, 1.0)
            val baseDeviceRamRatio = if (safeTotalRamBytes > 0L) {
                (safeTotalRamBytes.toDouble() / (4.0 * GIB)).coerceIn(0.25, 1.0)
            } else {
                1.0
            }
            val deviceRamRatio = if (isLowRamDevice) {
                minOf(baseDeviceRamRatio, 0.5)
            } else {
                baseDeviceRamRatio
            }
            val unifiedScale = minOf(heapRatio, deviceRamRatio)

            val textureDecoded = heapShare(9L, TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES)
            val textureMip = heapShare(3L, TextureFetcher.DEFAULT_MAX_MIP_CACHE_BYTES)
            val textureStagedRaw = heapShare(3L, TextureFetcher.DEFAULT_MAX_STAGED_RAW_BYTES)
            val meshRaw = heapShare(5L, MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES)
            val meshDecoded = heapShare(10L, MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES)
            val meshDecodedEntries = (MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES * heapRatio)
                .toInt()
                .coerceIn(24, MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES)
            val material = heapShare(2L, MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES)
            val sculpt = heapShare(2L, SculptFetcher.DEFAULT_MAX_SCULPT_CACHE_BYTES)
            val anim = heapShare(4L, AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES)
            val legacyMaterialBudgetBytes = heapShare(
                1L,
                LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES.toLong() * ESTIMATED_LEGACY_MATERIAL_ENTRY_BYTES,
            )
            val legacyMaterialEntries = minOf(
                (LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES * heapRatio).toInt(),
                (legacyMaterialBudgetBytes / ESTIMATED_LEGACY_MATERIAL_ENTRY_BYTES).toInt(),
            ).coerceIn(64, LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES)
            val backgroundPendingWrite = heapShare(5L, BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES)
            val soundRaw = heapShare(7L, SoundFetcher.DEFAULT_MAX_CACHE_BYTES)
            val soundPcm = heapShare(7L, AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES)
            val coilMem = heapShare(7L, DEFAULT_COIL_MEMORY_CACHE_BYTES)
            val localTextureMaxCap = if (isConstrainedTier || isConstrainedPhysicalRam || safeHeapBytes < HIGH_END_HEAP_THRESHOLD_BYTES) {
                LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES
            } else {
                LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES
            }
            val localTextures = heapShare(3L, localTextureMaxCap)

            val vramScale = (effVramMb.toDouble() / DEFAULT_VRAM_BUDGET_MB.toDouble()).coerceIn(0.25, 1.0)
            val minSharedFloorBytes = if (effectiveHeapBytes < 256L * MIB) 8L * MIB else 16L * MIB
            val maxSharedTex = heapShare(17L, SharedRenderResourcePool.DEFAULT_MAX_TEXTURE_POOL_BYTES)
            val maxSharedGeom = heapShare(15L, SharedRenderResourcePool.DEFAULT_MAX_GEOMETRY_POOL_BYTES)
            val sharedTexBytes = minOf(
                maxSharedTex,
                maxOf(minOf(minSharedFloorBytes, maxSharedTex), (maxSharedTex.toDouble() * vramScale).toLong()),
            ).coerceAtLeast(MIN_SUBSYSTEM_CACHE_BYTES)
            val sharedGeomBytes = minOf(
                maxSharedGeom,
                maxOf(minOf(minSharedFloorBytes, maxSharedGeom), (maxSharedGeom.toDouble() * vramScale).toLong()),
            ).coerceAtLeast(MIN_SUBSYSTEM_CACHE_BYTES)
            val sharedRiggedBytes = ((sharedGeomBytes * 3L) / 8L).coerceIn(
                minOf(2L * MIB, sharedGeomBytes),
                sharedGeomBytes,
            )

            // Scale off-heap native staging pools, Filament material pools, and GPU unified-RAM
            // caches using both heap and physical RAM ratios so LMK stays away on 2-3 GiB devices.
            val textureStagingBytes = (SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES * unifiedScale)
                .toLong()
                .coerceIn(2L * MIB, SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES)
            val textureStagingSlabBytes = minOf(
                SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_SLAB_BYTES.toLong(),
                textureStagingBytes,
            ).toInt()
            val geometryScratchBytes = (SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES * unifiedScale)
                .toLong()
                .coerceIn(1L * MIB, SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES)
            val geometryScratchSlabBytes = minOf(
                SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_SLAB_BYTES.toLong(),
                geometryScratchBytes,
            ).toInt()

            val gpuTextureBytes = (effVramMb * MIB * deviceRamRatio)
                .toLong()
                .coerceIn(32L * MIB, effVramMb * MIB)
            val gpuPrimBytes = (BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES * unifiedScale)
                .toLong()
                .coerceIn(2L * MIB, BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES)
            val gpuFoliageBytes = (BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES * unifiedScale)
                .toLong()
                .coerceIn(1L * MIB, BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES)
            val gpuMeshBytes = (BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES * unifiedScale)
                .toLong()
                .coerceIn(8L * MIB, BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES)
            val gpuRiggedMeshBytes = (BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES * unifiedScale)
                .toLong()
                .coerceIn(4L * MIB, BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES)
            val gpuSculptBytes = (BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES * unifiedScale)
                .toLong()
                .coerceIn(2L * MIB, BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES)

            val gpuPrimEntries = (BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES * unifiedScale)
                .toInt()
                .coerceIn(64, BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES)
            val gpuFoliageEntries = (BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES * unifiedScale)
                .toInt()
                .coerceIn(48, BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES)
            val gpuMeshEntries = (BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES * unifiedScale)
                .toInt()
                .coerceIn(96, BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES)
            val gpuRiggedMeshEntries = (BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES * unifiedScale)
                .toInt()
                .coerceIn(48, BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES)
            val gpuSculptEntries = (BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES * unifiedScale)
                .toInt()
                .coerceIn(48, BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES)

            val maxUnlitMaterials = (Materials.DEFAULT_MAX_UNLIT_INSTANCES * unifiedScale)
                .toInt()
                .coerceIn(64, Materials.DEFAULT_MAX_UNLIT_INSTANCES)
            val maxLitMaterials = (Materials.DEFAULT_MAX_LIT_INSTANCES * unifiedScale)
                .toInt()
                .coerceIn(64, Materials.DEFAULT_MAX_LIT_INSTANCES)
            val maxLitMaskedMaterials = (Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES * unifiedScale)
                .toInt()
                .coerceIn(32, Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES)
            val maxLitBlendMaterials = (Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES * unifiedScale)
                .toInt()
                .coerceIn(32, Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES)

            return MemoryBudgetProfile(
                maxHeapBytes = safeHeapBytes,
                totalDeviceRamBytes = safeTotalRamBytes,
                vramBudgetMb = clampedVramMb,
                isLowRamDevice = isLowRamDevice,
                textureDecodedCacheBytes = textureDecoded,
                textureMipCacheBytes = textureMip,
                textureStagedRawBytes = textureStagedRaw,
                meshRawCacheBytes = meshRaw,
                meshDecodedCacheBytes = meshDecoded,
                meshDecodedCacheEntries = meshDecodedEntries,
                materialCacheBytes = material,
                sculptCacheBytes = sculpt,
                animCacheBytes = anim,
                legacyMaterialCacheEntries = legacyMaterialEntries,
                backgroundPendingWriteBytes = backgroundPendingWrite,
                soundRawCacheBytes = soundRaw,
                soundPcmCacheBytes = soundPcm,
                coilMemoryCacheBytes = coilMem,
                localTextureCacheBytes = localTextures,
                sharedTexturePoolBytes = sharedTexBytes,
                sharedGeometryPoolBytes = sharedGeomBytes,
                sharedRiggedGeometryPoolBytes = sharedRiggedBytes,
                textureStagingPoolBytes = textureStagingBytes,
                textureStagingSlabBytes = textureStagingSlabBytes,
                geometryScratchPoolBytes = geometryScratchBytes,
                geometryScratchSlabBytes = geometryScratchSlabBytes,
                gpuTextureBudgetBytes = gpuTextureBytes,
                gpuPrimCacheBytes = gpuPrimBytes,
                gpuPrimCacheEntries = gpuPrimEntries,
                gpuFoliageCacheBytes = gpuFoliageBytes,
                gpuFoliageCacheEntries = gpuFoliageEntries,
                gpuMeshCacheBytes = gpuMeshBytes,
                gpuMeshCacheEntries = gpuMeshEntries,
                gpuRiggedMeshCacheBytes = gpuRiggedMeshBytes,
                gpuRiggedMeshCacheEntries = gpuRiggedMeshEntries,
                gpuSculptCacheBytes = gpuSculptBytes,
                gpuSculptCacheEntries = gpuSculptEntries,
                maxUnlitMaterials = maxUnlitMaterials,
                maxLitMaterials = maxLitMaterials,
                maxLitMaskedMaterials = maxLitMaskedMaterials,
                maxLitBlendMaterials = maxLitBlendMaterials,
                deviceTier = deviceTier,
            )
        }

        private fun queryDeviceMemory(context: Context): Pair<Long, Boolean> = runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching (0L to false)
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem.coerceAtLeast(0L) to am.isLowRamDevice
        }.getOrDefault(0L to false)
    }
}
