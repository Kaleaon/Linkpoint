package app.linkpoint.viewer

import android.content.ContextWrapper
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.viewer.audio.AndroidSoundBackend
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.world.BoundedGpuGeometryCache
import app.linkpoint.viewer.world.Materials
import app.linkpoint.viewer.world.NativeBufferPool
import app.linkpoint.viewer.world.shared.DeviceMemoryProfile
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.effectiveVramBudgetMb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class MemoryBudgetProfileTest {

    private companion object {
        const val MIB: Long = 1024L * 1024L
        const val GIB: Long = 1024L * 1024L * 1024L
    }

    private data class ConstrainedDeviceCase(
        val ramBytes: Long,
        val isLowRam: Boolean,
        val label: String,
        val expectedEffectiveHeap: Long,
    )

    @Test
    fun `constrained 192 MiB and 256 MiB heaps keep cumulative JVM heap caches at or below 55 percent`() {
        for (heapMb in listOf(128L, 192L, 256L)) {
            val heapBytes = heapMb * MIB
            val maxAllowed = (heapBytes * 55L) / 100L
            for (ramGb in listOf(2L, 4L, 8L)) {
                for (vramMb in listOf(64, 128, 256, 512, 1024)) {
                    val profile = MemoryBudgetProfile.forDevice(
                        maxHeapBytes = heapBytes,
                        totalDeviceRamBytes = ramGb * GIB,
                        vramBudgetMb = vramMb,
                    )
                    assertTrue(
                        "Total JVM heap cache bytes (${profile.totalJvmHeapCacheBytes / MIB} MiB) must be <= 55% " +
                            "(${maxAllowed / MIB} MiB) on a $heapMb MiB heap / $ramGb GiB RAM / $vramMb MiB VRAM",
                        profile.totalJvmHeapCacheBytes <= maxAllowed,
                    )
                    assertTrue(
                        "AnimFetcher, LegacyMaterialFetcher, and BackgroundAssetCacheEngine must scale down on $heapMb MiB heap",
                        profile.animCacheBytes < AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES &&
                            profile.legacyMaterialCacheEntries < LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES &&
                            profile.backgroundPendingWriteBytes in 1L until BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES,
                    )
                    assertTrue(
                        "Mesh decoded entry cap must scale down on $heapMb MiB heap",
                        profile.meshDecodedCacheEntries < MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES,
                    )
                    assertTrue(
                        "Filament material pools must scale down on $heapMb MiB heap",
                        profile.maxUnlitMaterials < Materials.DEFAULT_MAX_UNLIT_INSTANCES &&
                            profile.maxLitMaterials < Materials.DEFAULT_MAX_LIT_INSTANCES &&
                            profile.maxLitMaskedMaterials < Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES &&
                            profile.maxLitBlendMaterials < Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES,
                    )
                    assertTrue(
                        "Shared geometry pool must lower its 32 MiB floor on sub-256 MiB heaps",
                        if (heapMb < 256L) profile.sharedGeometryPoolBytes < 32L * MIB else true,
                    )
                    assertTrue(
                        "Shared rigged geometry pool must stay <= shared geometry pool",
                        profile.sharedRiggedGeometryPoolBytes <= profile.sharedGeometryPoolBytes,
                    )
                    assertTrue(
                        "Native staging pools and slabs must scale down on $heapMb MiB heap",
                        profile.textureStagingPoolBytes < SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES &&
                            profile.geometryScratchPoolBytes < SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES &&
                            profile.textureStagingSlabBytes.toLong() <= profile.textureStagingPoolBytes &&
                            profile.geometryScratchSlabBytes.toLong() <= profile.geometryScratchPoolBytes,
                    )
                    assertTrue(
                        "GPU geometry caches must scale down on $heapMb MiB heap",
                        profile.gpuPrimCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES &&
                            profile.gpuFoliageCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES &&
                            profile.gpuMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES &&
                            profile.gpuRiggedMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES &&
                            profile.gpuSculptCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES,
                    )
                }
            }
        }
    }

    @Test
    fun `high-end 512 MiB and 1024 MiB heaps preserve exact legacy default ceilings on non-constrained RAM`() {
        for (heapMb in listOf(512L, 1024L)) {
            val heapBytes = heapMb * MIB
            for (ramGb in listOf(0L, 8L)) {
                val ramBytes = ramGb * GIB
                val profile = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = heapBytes,
                    totalDeviceRamBytes = ramBytes,
                    vramBudgetMb = 256,
                )
                assertEquals(TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES, profile.textureDecodedCacheBytes)
                assertEquals(TextureFetcher.DEFAULT_MAX_MIP_CACHE_BYTES, profile.textureMipCacheBytes)
                assertEquals(TextureFetcher.DEFAULT_MAX_STAGED_RAW_BYTES, profile.textureStagedRawBytes)
                assertEquals(MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES, profile.meshRawCacheBytes)
                assertEquals(MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES, profile.meshDecodedCacheBytes)
                assertEquals(MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES, profile.meshDecodedCacheEntries)
                assertEquals(MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES, profile.materialCacheBytes)
                assertEquals(SculptFetcher.DEFAULT_MAX_SCULPT_CACHE_BYTES, profile.sculptCacheBytes)
                assertEquals(AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES, profile.animCacheBytes)
                assertEquals(LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES, profile.legacyMaterialCacheEntries)
                assertEquals(BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES, profile.backgroundPendingWriteBytes)
                assertEquals(SoundFetcher.DEFAULT_MAX_CACHE_BYTES, profile.soundRawCacheBytes)
                assertEquals(AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES, profile.soundPcmCacheBytes)
                assertEquals(StreamingCacheController.DEFAULT_MEMORY_CACHE_BYTES, profile.coilMemoryCacheBytes)
                assertEquals(LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES, profile.localTextureCacheBytes)
                assertEquals(SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES, profile.textureStagingPoolBytes)
                assertEquals(SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_SLAB_BYTES, profile.textureStagingSlabBytes)
                assertEquals(SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES, profile.geometryScratchPoolBytes)
                assertEquals(SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_SLAB_BYTES, profile.geometryScratchSlabBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES, profile.gpuPrimCacheBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES, profile.gpuPrimCacheEntries)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES, profile.gpuFoliageCacheBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES, profile.gpuFoliageCacheEntries)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES, profile.gpuMeshCacheBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES, profile.gpuMeshCacheEntries)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES, profile.gpuRiggedMeshCacheBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES, profile.gpuRiggedMeshCacheEntries)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES, profile.gpuSculptCacheBytes)
                assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES, profile.gpuSculptCacheEntries)
                assertEquals(Materials.DEFAULT_MAX_UNLIT_INSTANCES, profile.maxUnlitMaterials)
                assertEquals(Materials.DEFAULT_MAX_LIT_INSTANCES, profile.maxLitMaterials)
                assertEquals(Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES, profile.maxLitMaskedMaterials)
                assertEquals(Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES, profile.maxLitBlendMaterials)

                val expectedEffVramMb = effectiveVramBudgetMb(256, heapBytes, totalMemBytes = ramBytes).toLong()
                val expectedSharedGeom = (expectedEffVramMb / 3L).coerceIn(32L, 192L) * MIB
                val expectedSharedRigged = minOf(
                    expectedSharedGeom,
                    ((expectedEffVramMb * 24L) / 256L).coerceIn(6L, 48L) * MIB,
                )
                assertEquals(expectedEffVramMb * MIB, profile.gpuTextureBudgetBytes)
                assertEquals((expectedEffVramMb / 2L).coerceIn(32L, 256L) * MIB, profile.sharedTexturePoolBytes)
                assertEquals(expectedSharedGeom, profile.sharedGeometryPoolBytes)
                assertEquals(expectedSharedRigged, profile.sharedRiggedGeometryPoolBytes)
                if (expectedEffVramMb == 256L) {
                    assertEquals(SharedRenderResourcePool.DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES, profile.sharedRiggedGeometryPoolBytes)
                }
            }
        }
    }

    @Test
    fun `constrained 2-4 GiB and low-RAM devices with 512 MiB largeHeap scale below legacy defaults`() {
        val largeHeapBytes = 512L * MIB
        val deviceCases = listOf(
            ConstrainedDeviceCase(
                ramBytes = 2L * GIB,
                isLowRam = true,
                label = "2 GiB low-RAM",
                expectedEffectiveHeap = 128L * MIB,
            ),
            ConstrainedDeviceCase(
                ramBytes = 2L * GIB,
                isLowRam = false,
                label = "2 GiB",
                expectedEffectiveHeap = 192L * MIB,
            ),
            ConstrainedDeviceCase(
                ramBytes = 3L * GIB,
                isLowRam = false,
                label = "3 GiB",
                expectedEffectiveHeap = 256L * MIB,
            ),
            ConstrainedDeviceCase(
                ramBytes = 4L * GIB,
                isLowRam = false,
                label = "4 GiB",
                expectedEffectiveHeap = 384L * MIB,
            ),
            ConstrainedDeviceCase(
                ramBytes = 8L * GIB,
                isLowRam = true,
                label = "8 GiB low-RAM",
                expectedEffectiveHeap = 192L * MIB,
            ),
        )
        for ((ramBytes, isLowRam, label, expectedEffectiveHeap) in deviceCases) {
            assertEquals(
                "$label physicalRamHeapCeilingBytes",
                expectedEffectiveHeap,
                MemoryBudgetProfile.physicalRamHeapCeilingBytes(ramBytes, isLowRam),
            )
            val maxAllowedJvmBytes = (expectedEffectiveHeap * 55L) / 100L
            for (vramMb in listOf(64, 128, 256, 512, 1024)) {
                val profile = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = largeHeapBytes,
                    totalDeviceRamBytes = ramBytes,
                    vramBudgetMb = vramMb,
                    isLowRamDevice = isLowRam,
                )
                val expectedEffVramMb = effectiveVramBudgetMb(
                    requestedMb = vramMb,
                    maxHeapBytes = largeHeapBytes,
                    totalMemBytes = ramBytes,
                    isLowRamDevice = isLowRam,
                ).toLong()
                val maxEffRiggedProportionBytes = ((expectedEffVramMb * 24L) / 256L).coerceIn(6L, 48L) * MIB

                assertTrue(
                    "$label ($vramMb MiB VRAM) total JVM cache (${profile.totalJvmHeapCacheBytes / MIB} MiB) " +
                        "must stay <= 55% of effective heap (${maxAllowedJvmBytes / MIB} MiB)",
                    profile.totalJvmHeapCacheBytes <= maxAllowedJvmBytes,
                )
                // All 15 JVM caches scale below legacy defaults.
                assertTrue("$label textureDecoded must scale down", profile.textureDecodedCacheBytes < TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES)
                assertTrue("$label textureMip must scale down", profile.textureMipCacheBytes < TextureFetcher.DEFAULT_MAX_MIP_CACHE_BYTES)
                assertTrue("$label textureStagedRaw must scale down", profile.textureStagedRawBytes < TextureFetcher.DEFAULT_MAX_STAGED_RAW_BYTES)
                assertTrue("$label meshRaw must scale down", profile.meshRawCacheBytes < MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES)
                assertTrue("$label meshDecoded must scale down", profile.meshDecodedCacheBytes < MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES)
                assertTrue("$label meshDecodedEntries must scale down", profile.meshDecodedCacheEntries < MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES)
                assertTrue("$label material must scale down", profile.materialCacheBytes < MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES)
                assertTrue("$label sculpt must scale down", profile.sculptCacheBytes < SculptFetcher.DEFAULT_MAX_SCULPT_CACHE_BYTES)
                assertTrue("$label anim must scale down", profile.animCacheBytes < AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES)
                assertTrue(
                    "$label legacyMaterialEntries must scale down",
                    profile.legacyMaterialCacheEntries < LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES,
                )
                assertTrue(
                    "$label backgroundPendingWrite must scale down",
                    profile.backgroundPendingWriteBytes < BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES,
                )
                assertTrue("$label soundRaw must scale down", profile.soundRawCacheBytes < SoundFetcher.DEFAULT_MAX_CACHE_BYTES)
                assertTrue("$label soundPcm must scale down", profile.soundPcmCacheBytes < AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES)
                assertTrue("$label coilMemory must scale down", profile.coilMemoryCacheBytes < StreamingCacheController.DEFAULT_MEMORY_CACHE_BYTES)
                assertTrue(
                    "$label localTextureCacheBytes must stay <= constrained 4 MiB cap",
                    profile.localTextureCacheBytes <= LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES,
                )
                assertTrue(
                    "$label sharedTexturePool must scale down",
                    profile.sharedTexturePoolBytes < SharedRenderResourcePool.DEFAULT_MAX_TEXTURE_POOL_BYTES,
                )
                assertTrue(
                    "$label sharedGeometryPool must scale down",
                    profile.sharedGeometryPoolBytes < SharedRenderResourcePool.DEFAULT_MAX_GEOMETRY_POOL_BYTES,
                )
                assertTrue(
                    "$label sharedRiggedGeometryPool must scale down",
                    profile.sharedRiggedGeometryPoolBytes < SharedRenderResourcePool.DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES,
                )
                assertTrue(
                    "$label sharedRiggedGeometryPool must stay <= sharedGeometryPool",
                    profile.sharedRiggedGeometryPoolBytes <= profile.sharedGeometryPoolBytes,
                )
                assertTrue(
                    "$label sharedRiggedGeometryPool (${profile.sharedRiggedGeometryPoolBytes / MIB} MiB) " +
                        "must not exceed effective VRAM proportion (${maxEffRiggedProportionBytes / MIB} MiB) at $vramMb MiB VRAM",
                    profile.sharedRiggedGeometryPoolBytes <= maxEffRiggedProportionBytes,
                )
                // Native staging pools scale down.
                assertTrue(
                    "$label textureStagingPool must scale down",
                    profile.textureStagingPoolBytes < SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES,
                )
                assertTrue(
                    "$label geometryScratchPool must scale down",
                    profile.geometryScratchPoolBytes < SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES,
                )
                // GPU geometry caches and entry counts scale down.
                assertTrue("$label gpuPrimBytes must scale down", profile.gpuPrimCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES)
                assertTrue("$label gpuPrimEntries must scale down", profile.gpuPrimCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES)
                assertTrue(
                    "$label gpuFoliageBytes must scale down",
                    profile.gpuFoliageCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES,
                )
                assertTrue(
                    "$label gpuFoliageEntries must scale down",
                    profile.gpuFoliageCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES,
                )
                assertTrue("$label gpuMeshBytes must scale down", profile.gpuMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES)
                assertTrue("$label gpuMeshEntries must scale down", profile.gpuMeshCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES)
                assertTrue(
                    "$label gpuRiggedMeshBytes must scale down",
                    profile.gpuRiggedMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES,
                )
                assertTrue(
                    "$label gpuRiggedMeshEntries must scale down",
                    profile.gpuRiggedMeshCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES,
                )
                assertTrue("$label gpuSculptBytes must scale down", profile.gpuSculptCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES)
                assertTrue(
                    "$label gpuSculptEntries must scale down",
                    profile.gpuSculptCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES,
                )
                // Filament material pools scale down.
                assertTrue("$label maxUnlitMaterials must scale down", profile.maxUnlitMaterials < Materials.DEFAULT_MAX_UNLIT_INSTANCES)
                assertTrue("$label maxLitMaterials must scale down", profile.maxLitMaterials < Materials.DEFAULT_MAX_LIT_INSTANCES)
                assertTrue(
                    "$label maxLitMaskedMaterials must scale down",
                    profile.maxLitMaskedMaterials < Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES,
                )
                assertTrue("$label maxLitBlendMaterials must scale down", profile.maxLitBlendMaterials < Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES)
            }
        }
    }

    @Test
    fun `physicalRamHeapCeilingBytes enforces unknown-RAM and high-RAM boundary ceilings`() {
        assertEquals(
            "Unknown RAM with isLowRamDevice=true must cap at 192 MiB",
            192L * MIB,
            MemoryBudgetProfile.physicalRamHeapCeilingBytes(
                totalDeviceRamBytes = 0L,
                isLowRamDevice = true,
            ),
        )
        assertEquals(
            "Unknown RAM with isLowRamDevice=false must preserve HIGH_END_HEAP_THRESHOLD_BYTES",
            MemoryBudgetProfile.HIGH_END_HEAP_THRESHOLD_BYTES,
            MemoryBudgetProfile.physicalRamHeapCeilingBytes(
                totalDeviceRamBytes = 0L,
                isLowRamDevice = false,
            ),
        )
        assertEquals(
            "6 GiB physical RAM must use intermediate 448 MiB ceiling",
            MemoryBudgetProfile.MID_TIER_6GB_HEAP_CEILING_BYTES,
            MemoryBudgetProfile.physicalRamHeapCeilingBytes(
                totalDeviceRamBytes = 6L * GIB,
                isLowRamDevice = false,
            ),
        )
        assertEquals(
            "High-end RAM above 6 GiB must preserve 512 MiB ceiling",
            512L * MIB,
            MemoryBudgetProfile.physicalRamHeapCeilingBytes(
                totalDeviceRamBytes = 8L * GIB,
                isLowRamDevice = false,
            ),
        )
    }

    @Test
    fun `6 GiB physical RAM uses intermediate scaled JVM and GPU tier between 4 GiB and 8 GiB`() {
        val largeHeapBytes = 512L * MIB
        val profile4Gb = MemoryBudgetProfile.forDevice(
            maxHeapBytes = largeHeapBytes,
            totalDeviceRamBytes = 4L * GIB,
            vramBudgetMb = 512,
        )
        val profile6Gb = MemoryBudgetProfile.forDevice(
            maxHeapBytes = largeHeapBytes,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 512,
        )
        val profile8Gb = MemoryBudgetProfile.forDevice(
            maxHeapBytes = largeHeapBytes,
            totalDeviceRamBytes = 8L * GIB,
            vramBudgetMb = 512,
        )

        val maxAllowed6GbJvmBytes = (MemoryBudgetProfile.MID_TIER_6GB_HEAP_CEILING_BYTES * 55L) / 100L
        assertTrue(
            "6 GiB total JVM cache (${profile6Gb.totalJvmHeapCacheBytes / MIB} MiB) must stay <= 55% of 448 MiB (${maxAllowed6GbJvmBytes / MIB} MiB)",
            profile6Gb.totalJvmHeapCacheBytes <= maxAllowed6GbJvmBytes,
        )
        assertTrue(
            "6 GiB total JVM cache must sit strictly between 4 GiB and 8 GiB",
            profile4Gb.totalJvmHeapCacheBytes < profile6Gb.totalJvmHeapCacheBytes &&
                profile6Gb.totalJvmHeapCacheBytes < profile8Gb.totalJvmHeapCacheBytes,
        )
        assertTrue(
            "6 GiB GPU geometry cache must sit strictly between 4 GiB and 8 GiB",
            profile4Gb.totalGpuGeometryCacheBytes < profile6Gb.totalGpuGeometryCacheBytes &&
                profile6Gb.totalGpuGeometryCacheBytes < profile8Gb.totalGpuGeometryCacheBytes,
        )
        assertEquals(512L * MIB, profile6Gb.gpuTextureBudgetBytes)

        // Requesting 1024 MiB VRAM on 6 GiB must clamp to the 512 MiB intermediate cap.
        val profile6GbUltraReq = MemoryBudgetProfile.forDevice(
            maxHeapBytes = largeHeapBytes,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 1024,
        )
        assertEquals(512L * MIB, profile6GbUltraReq.gpuTextureBudgetBytes)
    }

    @Test
    fun `low-RAM flag scales down 512 MiB largeHeap even when totalDeviceRamBytes is unknown`() {
        val largeHeapBytes = 512L * MIB
        for (vramMb in listOf(64, 128, 256, 512, 1024)) {
            val profile = MemoryBudgetProfile.forDevice(
                maxHeapBytes = largeHeapBytes,
                totalDeviceRamBytes = 0L,
                vramBudgetMb = vramMb,
                isLowRamDevice = true,
            )
            val expectedEffVramMb = effectiveVramBudgetMb(
                requestedMb = vramMb,
                maxHeapBytes = largeHeapBytes,
                totalMemBytes = 0L,
                isLowRamDevice = true,
            ).toLong()
            assertTrue(
                "Unknown-RAM low-RAM device must scale textureDecoded below legacy default",
                profile.textureDecodedCacheBytes < TextureFetcher.DEFAULT_MAX_DECODED_CACHE_BYTES,
            )
            assertTrue(
                "Unknown-RAM low-RAM device must scale textureStagingPool below legacy default",
                profile.textureStagingPoolBytes < SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES,
            )
            assertTrue(
                "Unknown-RAM low-RAM device must scale gpuMeshCacheBytes below legacy default",
                profile.gpuMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES,
            )
            assertTrue(
                "Unknown-RAM low-RAM device must scale maxLitMaterials below legacy default",
                profile.maxLitMaterials < Materials.DEFAULT_MAX_LIT_INSTANCES,
            )
            assertTrue(
                "Unknown-RAM low-RAM device must clamp gpuTextureBudgetBytes via deviceRamRatio",
                profile.gpuTextureBudgetBytes <= (expectedEffVramMb * MIB) / 2L,
            )
        }
    }

    @Test
    fun `high-end sharedRiggedGeometryPoolBytes derives from effVramMb at 512 and 1024 MiB VRAM`() {
        val heapBytes = 512L * MIB
        for (vramMb in listOf(512, 1024)) {
            val profile = MemoryBudgetProfile.forDevice(
                maxHeapBytes = heapBytes,
                totalDeviceRamBytes = 0L,
                vramBudgetMb = vramMb,
                isLowRamDevice = false,
            )
            val expectedEffVramMb = effectiveVramBudgetMb(
                requestedMb = vramMb,
                maxHeapBytes = heapBytes,
                totalMemBytes = 0L,
                isLowRamDevice = false,
            ).toLong()
            val expectedRigged = minOf(
                profile.sharedGeometryPoolBytes,
                ((expectedEffVramMb * 24L) / 256L).coerceIn(6L, 48L) * MIB,
            )
            assertEquals(expectedRigged, profile.sharedRiggedGeometryPoolBytes)
            assertTrue(profile.sharedRiggedGeometryPoolBytes <= profile.sharedGeometryPoolBytes)
            assertTrue(
                "sharedRiggedGeometryPoolBytes must use effVramMb ($expectedEffVramMb) instead of unclamped $vramMb",
                profile.sharedRiggedGeometryPoolBytes < 48L * MIB,
            )
        }
    }

    @Test
    fun `SharedRenderResourcePool applyBudgetProfile resizes retained bytes and max slab bytes on constrained devices`() {
        val pool = SharedRenderResourcePool()
        try {
            val constrainedProfile = MemoryBudgetProfile.forDevice(
                maxHeapBytes = 192L * MIB,
                totalDeviceRamBytes = 2L * GIB,
                vramBudgetMb = 256,
            )
            pool.applyBudgetProfile(constrainedProfile)
            assertEquals(constrainedProfile.sharedTexturePoolBytes, pool.maxTexturePoolBytes)
            assertEquals(constrainedProfile.sharedGeometryPoolBytes, pool.maxGeometryPoolBytes)
            assertEquals(constrainedProfile.sharedRiggedGeometryPoolBytes, pool.maxRiggedGeometryPoolBytes)
            assertEquals(constrainedProfile.textureStagingPoolBytes, pool.textureStagingPool.maxTotalRetainedBytes)
            assertEquals(constrainedProfile.textureStagingSlabBytes, pool.textureStagingPool.maxRetainedSlabBytes)
            assertEquals(constrainedProfile.geometryScratchPoolBytes, pool.geometryScratchPool.maxTotalRetainedBytes)
            assertEquals(constrainedProfile.geometryScratchSlabBytes, pool.geometryScratchPool.maxRetainedSlabBytes)

            // Updating via DeviceMemoryProfile on a 4 GiB / 192 MiB heap device must never raise limits above MemoryBudgetProfile.
            val device4Gb192Heap = DeviceMemoryProfile(
                totalPhysicalRamBytes = 4L * GIB,
                isLowRamDevice = false,
                maxJavaHeapBytes = 192L * MIB,
            )
            for (vramMb in listOf(64, 128, 256, 512, 1024)) {
                val expected = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = device4Gb192Heap.maxJavaHeapBytes,
                    totalDeviceRamBytes = device4Gb192Heap.totalPhysicalRamBytes,
                    vramBudgetMb = vramMb,
                    isLowRamDevice = device4Gb192Heap.isLowRamDevice,
                )
                pool.updateVramBudgetMb(vramMb, device4Gb192Heap)
                assertEquals(expected.sharedTexturePoolBytes, pool.maxTexturePoolBytes)
                assertEquals(expected.sharedGeometryPoolBytes, pool.maxGeometryPoolBytes)
                assertEquals(expected.sharedRiggedGeometryPoolBytes, pool.maxRiggedGeometryPoolBytes)
            }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `SharedRenderResourcePool updateVramBudgetMb scales texture, geometry, rigged, and staging pools together`() {
        val pool = SharedRenderResourcePool()
        try {
            // High-end 1024 MiB heap: changing VRAM budget scales all three heap pools together.
            pool.updateVramBudgetMb(vramBudgetMb = 128, maxHeapBytes = 1024L * MIB)
            val tex128 = pool.maxTexturePoolBytes
            val geom128 = pool.maxGeometryPoolBytes
            val rigged128 = pool.maxRiggedGeometryPoolBytes

            pool.updateVramBudgetMb(vramBudgetMb = 256, maxHeapBytes = 1024L * MIB)
            val tex256 = pool.maxTexturePoolBytes
            val geom256 = pool.maxGeometryPoolBytes
            val rigged256 = pool.maxRiggedGeometryPoolBytes

            pool.updateVramBudgetMb(vramBudgetMb = 512, maxHeapBytes = 1024L * MIB)
            val tex512 = pool.maxTexturePoolBytes
            val geom512 = pool.maxGeometryPoolBytes
            val rigged512 = pool.maxRiggedGeometryPoolBytes

            assertTrue("maxTexturePoolBytes must scale up with VRAM budget", tex128 < tex256 && tex256 < tex512)
            assertTrue("maxGeometryPoolBytes must scale up with VRAM budget", geom128 < geom256 && geom256 < geom512)
            assertTrue(
                "maxRiggedGeometryPoolBytes must scale up with VRAM budget",
                rigged128 < rigged256 && rigged256 < rigged512,
            )
            assertEquals(SharedRenderResourcePool.DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES, rigged256)

            // Constrained 192 MiB heap: lowers the 32 MiB geometry floor and scales staging pools.
            pool.updateVramBudgetMb(vramBudgetMb = 256, maxHeapBytes = 192L * MIB, totalDeviceRamBytes = 2L * GIB)
            assertTrue("Geometry pool floor must be below 32 MiB on 192 MiB heap", pool.maxGeometryPoolBytes < 32L * MIB)
            assertTrue("Rigged pool must scale down on 192 MiB heap", pool.maxRiggedGeometryPoolBytes < 12L * MIB)
            assertTrue(
                "textureStagingPool must scale below 12 MiB on 192 MiB heap",
                pool.textureStagingPool.maxTotalRetainedBytes < SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES,
            )
            assertTrue(
                "geometryScratchPool must scale below 8 MiB on 192 MiB heap",
                pool.geometryScratchPool.maxTotalRetainedBytes < SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES,
            )
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `StreamingCacheController configures Coil memoryCache maxSizeBytes from profile`() {
        val tempRoot = Files.createTempDirectory("linkpoint-coil-budget-test").toFile()
        val profile = MemoryBudgetProfile.forDevice(maxHeapBytes = 192L * MIB, vramBudgetMb = 256)
        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = tempRoot,
            initialStreamingLimitBytes = 16L * MIB,
            initialDownloadsLimitBytes = 12L * MIB,
            initialMemoryCacheBytes = profile.coilMemoryCacheBytes,
        )
        try {
            val loader = controller.buildImageLoaderForTesting(ContextWrapper(null))
            val memoryCache = loader.memoryCache
            assertNotNull("Coil ImageLoader must have an explicit MemoryCache configured", memoryCache)
            assertEquals(profile.coilMemoryCacheBytes, memoryCache!!.maxSize)
        } finally {
            controller.release()
            val _ = tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `192 MiB profile bounds BoundedGpuGeometryCache, GPU texture coordinator, and NativeBufferPool`() {
        val profile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 192L * MIB,
            totalDeviceRamBytes = 2L * GIB,
            vramBudgetMb = 256,
        )

        // 1. BoundedGpuGeometryCache enforces scaled byte & entry limits.
        val meshCache = BoundedGpuGeometryCache<Int, Long>(
            maxEntries = profile.gpuMeshCacheEntries,
            maxEstimatedBytes = profile.gpuMeshCacheBytes,
            estimateFaceBytes = { it },
        )
        val faceSize = 1L * MIB
        for (i in 0 until 20) {
            meshCache.put(i, listOf(faceSize))
        }
        assertTrue(
            "BoundedGpuGeometryCache bytes (${meshCache.totalEstimatedBytes}) must stay <= ${profile.gpuMeshCacheBytes}",
            meshCache.totalEstimatedBytes <= profile.gpuMeshCacheBytes,
        )
        assertTrue(
            "BoundedGpuGeometryCache entries (${meshCache.size}) must stay <= ${profile.gpuMeshCacheEntries}",
            meshCache.size <= profile.gpuMeshCacheEntries,
        )

        // 2. NativeBufferPool enforces scaled retained byte ceiling.
        val nativePool = NativeBufferPool(
            minSlabBytes = 4 * 1024,
            maxRetainedSlabBytes = 4 * 1024 * 1024,
            maxTotalRetainedBytes = profile.textureStagingPoolBytes,
        )
        val slabs = List(8) { nativePool.acquire(1024 * 1024) }
        for (slab in slabs) nativePool.release(slab)
        assertTrue(
            "NativeBufferPool retained bytes (${nativePool.pooledBytes}) must stay <= ${profile.textureStagingPoolBytes}",
            nativePool.pooledBytes <= profile.textureStagingPoolBytes,
        )

        // 3. SharedTextureCacheCoordinator (used by GpuTextures & GlesTextureCache) applies scaled initialBudgetBytes.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dummyHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val fetcher = TextureFetcher(
                http = dummyHttp,
                scope = scope,
                capability = { null },
                maxDecodedCacheBytes = profile.textureDecodedCacheBytes,
                maxMipCacheBytes = profile.textureMipCacheBytes,
                maxStagedRawBytes = profile.textureStagedRawBytes,
            )
            val fakeBackend = object : TextureCacheBackend<String> {
                override fun isPreviewMip(texture: String): Boolean = false
                override fun targetMaxDimension(texture: String): Int = 512
                override fun supportsFormat(format: TexturePixelFormat): Boolean = true
                override fun estimateBytes(data: TextureData): Long = 1024L
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): String = id.toString()
                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): String = "media"
                override fun uploadMediaSubRect(texture: String, frame: MediaFrame) = Unit
                override fun destroyPromotedPreview(id: UUID, oldTexture: String, replacement: String) = Unit
                override fun destroyReplacedMedia(id: UUID, oldTexture: String, replacement: String) = Unit
                override fun destroyPrunedMedia(id: UUID, oldTexture: String) = Unit
                override fun destroyEvictedTexture(id: UUID, oldTexture: String) = Unit
                override fun destroyOnTeardown(texture: String) = Unit
            }
            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = null,
                backend = fakeBackend,
                maxUploadsPerFrame = 4,
                initialBudgetBytes = profile.gpuTextureBudgetBytes,
            )
            assertEquals(profile.gpuTextureBudgetBytes, coordinator.budgetBytes)
            assertTrue(
                "192 MiB profile GPU texture budget must be well below 256 MiB",
                coordinator.budgetBytes <= 76L * MIB,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `deviceTier CONSTRAINED scales down caches above 4 GiB RAM while STANDARD preserves legacy defaults`() {
        val constrained = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 8L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        val standard6Gb = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.STANDARD,
        )
        val constrained6Gb = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        val standard = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 8L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.STANDARD,
        )
        val highEnd = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 8L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.HIGH_END,
        )

        assertEquals(DeviceTier.CONSTRAINED, constrained.deviceTier)
        assertEquals(DeviceTier.STANDARD, standard.deviceTier)
        assertEquals(DeviceTier.HIGH_END, highEnd.deviceTier)
        assertTrue(
            "CONSTRAINED 6 GiB must scale strictly below STANDARD 6 GiB",
            constrained6Gb.totalJvmHeapCacheBytes < standard6Gb.totalJvmHeapCacheBytes &&
                constrained6Gb.totalGpuGeometryCacheBytes < standard6Gb.totalGpuGeometryCacheBytes,
        )

        // STANDARD and HIGH_END preserve exact 76 MiB GPU geometry ceiling and legacy defaults.
        assertEquals(76L * MIB, standard.totalGpuGeometryCacheBytes)
        assertEquals(76L * MIB, highEnd.totalGpuGeometryCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES, standard.gpuPrimCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES, standard.gpuFoliageCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES, standard.gpuMeshCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES, standard.gpuRiggedMeshCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES, standard.gpuSculptCacheBytes)
        assertEquals(SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES, standard.textureStagingPoolBytes)
        assertEquals(SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES, standard.geometryScratchPoolBytes)
        assertEquals(MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES, standard.meshDecodedCacheBytes)

        // CONSTRAINED on 6 GiB RAM scales down GPU geometry caches below 76 MiB, native staging pools, and JVM caches.
        assertTrue(
            "CONSTRAINED 6 GiB profile must reduce totalGpuGeometryCacheBytes below 76 MiB (was ${constrained.totalGpuGeometryCacheBytes / MIB} MiB)",
            constrained.totalGpuGeometryCacheBytes < 76L * MIB,
        )
        assertTrue(constrained.gpuPrimCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES)
        assertTrue(constrained.gpuFoliageCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES)
        assertTrue(constrained.gpuMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES)
        assertTrue(constrained.gpuRiggedMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES)
        assertTrue(constrained.gpuSculptCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES)
        assertTrue(constrained.gpuPrimCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES)
        assertTrue(constrained.gpuFoliageCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES)
        assertTrue(constrained.gpuMeshCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES)
        assertTrue(constrained.gpuRiggedMeshCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES)
        assertTrue(constrained.gpuSculptCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES)
        assertTrue(constrained.textureStagingPoolBytes < SharedRenderResourcePool.DEFAULT_TEXTURE_STAGING_POOL_BYTES)
        assertTrue(constrained.geometryScratchPoolBytes < SharedRenderResourcePool.DEFAULT_GEOMETRY_SCRATCH_POOL_BYTES)
        assertTrue(constrained.meshDecodedCacheBytes < MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES)
        assertTrue(constrained.meshDecodedCacheEntries < MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES)
        assertTrue(constrained.animCacheBytes < AnimFetcher.DEFAULT_MAX_ANIM_CACHE_BYTES)
        assertTrue(constrained.legacyMaterialCacheEntries < LegacyMaterialFetcher.DEFAULT_MAX_CACHE_ENTRIES)
        assertTrue(constrained.soundRawCacheBytes < SoundFetcher.DEFAULT_MAX_CACHE_BYTES)
        assertTrue(constrained.localTextureCacheBytes <= LocalTextureRegistry.CONSTRAINED_MAX_TOTAL_BYTES)
        assertEquals(LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES, standard.localTextureCacheBytes)
        assertEquals(LocalTextureRegistry.DEFAULT_MAX_TOTAL_BYTES, highEnd.localTextureCacheBytes)
    }

    @Test
    fun `ViewerHost trimMemory wires StreamingCacheController clearMemoryCache and SoundController trimMemory`() {
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val trimIdx = host.indexOf("fun trimMemory(aggressive: Boolean)")
        assertTrue("ViewerHost must define trimMemory(aggressive: Boolean)", trimIdx >= 0)
        val trimBody = host.substring(trimIdx, (trimIdx + 700).coerceAtMost(host.length))
        assertTrue(
            "ViewerHost.trimMemory must clear Coil memory cache via streamingCache.clearMemoryCache()",
            trimBody.contains("streamingCache.clearMemoryCache()"),
        )
        assertTrue(
            "ViewerHost.trimMemory must trim audio PCM cache via soundController.trimMemory(aggressive)",
            trimBody.contains("soundController.trimMemory(aggressive)"),
        )
    }

    private fun readAppSource(relativePath: String): String {
        val direct = File(relativePath)
        if (direct.exists()) return direct.readText()
        val fromRoot = File("app/$relativePath")
        if (fromRoot.exists()) return fromRoot.readText()
        error("Could not locate $relativePath")
    }
}
