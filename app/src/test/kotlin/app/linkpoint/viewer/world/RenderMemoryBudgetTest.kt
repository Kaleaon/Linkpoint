package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.world.shared.DeviceMemoryProfile
import app.linkpoint.viewer.world.shared.RenderMemoryBudget
import app.linkpoint.viewer.world.shared.SharedGeometryKey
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RenderMemoryBudgetTest {
    private class FakeFace(
        val id: Int,
        val bytes: Long,
    ) {
        var destroyed: Boolean = false
    }

    private class FakeMaterial(val id: Int)

    private val gib = 1024L * 1024L * 1024L
    private val mib = 1024L * 1024L

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate source file $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    // ---- 1. Monotonic scaling and physical RAM ceilings ----------------------------------------

    @Test
    fun `MemoryBudgetProfile scales VRAM-dependent caps monotonically across 64 to 1024 MiB`() {
        val steps = listOf(64, 96, 128, 192, 256, 320, 512, 768, 1024)
        val highEndProfiles = steps.map {
            MemoryBudgetProfile.forDevice(
                maxHeapBytes = 1024L * mib,
                totalDeviceRamBytes = 8L * gib,
                vramBudgetMb = it,
            )
        }

        for (i in 1 until highEndProfiles.size) {
            val prev = highEndProfiles[i - 1]
            val curr = highEndProfiles[i]
            assertTrue("gpuTextureBudgetBytes must increase", curr.gpuTextureBudgetBytes >= prev.gpuTextureBudgetBytes)
            assertTrue("sharedTexturePoolBytes must increase", curr.sharedTexturePoolBytes >= prev.sharedTexturePoolBytes)
            assertTrue("sharedGeometryPoolBytes must increase", curr.sharedGeometryPoolBytes >= prev.sharedGeometryPoolBytes)
            assertTrue("sharedRiggedGeometryPoolBytes must increase", curr.sharedRiggedGeometryPoolBytes >= prev.sharedRiggedGeometryPoolBytes)
        }

        val constrainedProfiles = steps.map {
            MemoryBudgetProfile.forDevice(
                maxHeapBytes = 192L * mib,
                totalDeviceRamBytes = 4L * gib,
                vramBudgetMb = it,
            )
        }
        val maxAllowed192 = (192L * mib * 55L) / 100L
        for (i in constrainedProfiles.indices) {
            val profile = constrainedProfiles[i]
            assertTrue("Constrained 192 MiB heap must stay <= 55%", profile.totalJvmHeapCacheBytes <= maxAllowed192)
            if (i > 0) {
                val prev = constrainedProfiles[i - 1]
                assertTrue("sharedTexturePoolBytes must not decrease", profile.sharedTexturePoolBytes >= prev.sharedTexturePoolBytes)
                assertTrue("sharedGeometryPoolBytes must not decrease", profile.sharedGeometryPoolBytes >= prev.sharedGeometryPoolBytes)
            }
        }
        val constrainedLow = constrainedProfiles.first()
        val high512 = highEndProfiles[steps.indexOf(512)]
        assertTrue("Constrained CPU texture pool must drop below 32 MiB floor", constrainedLow.sharedTexturePoolBytes < 32L * mib)
        assertTrue("Constrained CPU geometry pool must drop below 32 MiB floor", constrainedLow.sharedGeometryPoolBytes < 32L * mib)
        assertTrue("Constrained rigged geometry pool must drop below 24 MiB", constrainedLow.sharedRiggedGeometryPoolBytes < 24L * mib)
        assertTrue("Constrained GPU mesh bytes must be strictly smaller than high-end", constrainedLow.gpuMeshCacheBytes < high512.gpuMeshCacheBytes)
        assertTrue("Constrained GPU rigged mesh bytes must be strictly smaller than high-end", constrainedLow.gpuRiggedMeshCacheBytes < high512.gpuRiggedMeshCacheBytes)
        assertTrue("Constrained unlit materials must be strictly smaller than high-end", constrainedLow.maxUnlitMaterials < high512.maxUnlitMaterials)
        assertTrue("Constrained native staging must be strictly smaller than high-end", constrainedLow.textureStagingPoolBytes < high512.textureStagingPoolBytes)
        assertTrue("Constrained raw mesh cache must be strictly smaller than high-end", constrainedLow.meshRawCacheBytes < high512.meshRawCacheBytes)
    }

    @Test
    fun `physical RAM ceilings cap 2GB 3GB 4GB devices despite largeHeap while 8GB allows full Ultra`() {
        val largeHeapBytes = 512L * mib
        val profile2GbLowRam = DeviceMemoryProfile(2L * gib, isLowRamDevice = true, maxJavaHeapBytes = largeHeapBytes)
        val profile2Gb = DeviceMemoryProfile(2L * gib, isLowRamDevice = false, maxJavaHeapBytes = largeHeapBytes)
        val profile3Gb = DeviceMemoryProfile(3L * gib, isLowRamDevice = false, maxJavaHeapBytes = largeHeapBytes)
        val profile4Gb = DeviceMemoryProfile(4L * gib, isLowRamDevice = false, maxJavaHeapBytes = largeHeapBytes)
        val profile6Gb = DeviceMemoryProfile(6L * gib, isLowRamDevice = false, maxJavaHeapBytes = largeHeapBytes)
        val profile8Gb = DeviceMemoryProfile(8L * gib, isLowRamDevice = false, maxJavaHeapBytes = largeHeapBytes)

        assertEquals(96, RenderMemoryBudget.effectiveVramBudgetMb(512, profile2GbLowRam))
        assertEquals(128, RenderMemoryBudget.effectiveVramBudgetMb(512, profile2Gb))
        assertEquals(192, RenderMemoryBudget.effectiveVramBudgetMb(512, profile3Gb))
        assertEquals(256, RenderMemoryBudget.effectiveVramBudgetMb(512, profile4Gb))
        assertEquals(512, RenderMemoryBudget.effectiveVramBudgetMb(1024, profile6Gb))
        assertEquals(512, RenderMemoryBudget.effectiveVramBudgetMb(512, profile8Gb))
        assertEquals(1024, RenderMemoryBudget.effectiveVramBudgetMb(1024, profile8Gb))
    }

    @Test
    fun `both effectiveVramBudgetMb entry points return identical MiB limits for every physical RAM tier`() {
        val tiers = listOf(
            Triple(2L * gib, true, 96),
            Triple(2L * gib, false, 128),
            Triple(3L * gib, false, 192),
            Triple(4L * gib, false, 256),
            Triple(4L * gib, true, 128),
            Triple(6L * gib, false, 512),
            Triple(8L * gib, false, 1024),
        )
        for (heapBytes in listOf(192L * mib, 256L * mib, 512L * mib, 1024L * mib)) {
            for ((ramBytes, isLowRam, expectedLargeHeapCeiling) in tiers) {
                val deviceProfile = DeviceMemoryProfile(
                    totalPhysicalRamBytes = ramBytes,
                    isLowRamDevice = isLowRam,
                    maxJavaHeapBytes = heapBytes,
                )
                for (requestedMb in listOf(64, 128, 256, 512, 768, 1024)) {
                    val fromRenderBudget = RenderMemoryBudget.effectiveVramBudgetMb(requestedMb, deviceProfile)
                    val fromSharedPool4Arg = effectiveVramBudgetMb(
                        requestedMb = requestedMb,
                        maxHeapBytes = heapBytes,
                        totalMemBytes = ramBytes,
                        isLowRamDevice = isLowRam,
                    )
                    val fromSharedPoolProfile = effectiveVramBudgetMb(requestedMb, deviceProfile)
                    assertEquals(
                        "4-arg effectiveVramBudgetMb must match RenderMemoryBudget for ram=${ramBytes / gib}GiB lowRam=$isLowRam heap=${heapBytes / mib}MiB req=$requestedMb",
                        fromRenderBudget,
                        fromSharedPool4Arg,
                    )
                    assertEquals(fromRenderBudget, fromSharedPoolProfile)
                    if (heapBytes >= 512L * mib && requestedMb == 1024) {
                        assertEquals(expectedLargeHeapCeiling, fromRenderBudget)
                    }
                }
            }
        }
    }

    @Test
    fun `Materials clampCacheCaps never raises CONSTRAINED material caches above RenderTierPolicy 640 slots`() {
        val highEndBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 1024L * mib,
            totalDeviceRamBytes = 8L * gib,
            vramBudgetMb = 1024,
            isLowRamDevice = false,
        )
        val clampedConstrained = Materials.clampCacheCaps(
            deviceTier = DeviceTier.CONSTRAINED,
            maxUnlit = highEndBudget.maxUnlitMaterials,
            maxLit = highEndBudget.maxLitMaterials,
            maxLitMasked = highEndBudget.maxLitMaskedMaterials,
            maxLitBlend = highEndBudget.maxLitBlendMaterials,
        )
        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_UNLIT_INSTANCES, clampedConstrained.maxUnlit)
        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_LIT_INSTANCES, clampedConstrained.maxLit)
        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_LIT_MASKED_INSTANCES, clampedConstrained.maxLitMasked)
        assertEquals(0, clampedConstrained.maxLitBlend)
        assertEquals(RenderTierPolicy.CONSTRAINED_MAX_LIT_BLEND_INSTANCES, clampedConstrained.maxLitBlend)
        assertEquals(640, clampedConstrained.total)

        val clampedStandard = Materials.clampCacheCaps(
            deviceTier = DeviceTier.STANDARD,
            maxUnlit = highEndBudget.maxUnlitMaterials,
            maxLit = highEndBudget.maxLitMaterials,
            maxLitMasked = highEndBudget.maxLitMaskedMaterials,
            maxLitBlend = highEndBudget.maxLitBlendMaterials,
        )
        assertEquals(RenderTierPolicy.STANDARD_MAX_UNLIT_INSTANCES, clampedStandard.maxUnlit)
        assertEquals(RenderTierPolicy.STANDARD_MAX_LIT_INSTANCES, clampedStandard.maxLit)
        assertEquals(RenderTierPolicy.STANDARD_MAX_LIT_MASKED_INSTANCES, clampedStandard.maxLitMasked)
        assertEquals(RenderTierPolicy.STANDARD_MAX_LIT_BLEND_INSTANCES, clampedStandard.maxLitBlend)
        assertEquals(1536, clampedStandard.total)
    }

    @Test
    fun `High 512 MiB and Ultra 1024 MiB on 8 GB profile preserve or exceed all prior default capacities`() {
        for (requestedMb in listOf(GraphicsPreset.HIGH.vramBudgetMb, GraphicsPreset.HIGH_ULTRA.vramBudgetMb, GraphicsPreset.ULTRA.vramBudgetMb)) {
            val budget = MemoryBudgetProfile.forDevice(
                maxHeapBytes = 1024L * mib,
                totalDeviceRamBytes = 8L * gib,
                vramBudgetMb = requestedMb,
                isLowRamDevice = false,
            )
            assertTrue(budget.gpuPrimCacheEntries >= BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_ENTRIES)
            assertTrue(budget.gpuPrimCacheBytes >= BoundedGpuGeometryCache.DEFAULT_MAX_PRIM_BYTES)
            assertTrue(budget.gpuFoliageCacheEntries >= BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_ENTRIES)
            assertTrue(budget.gpuFoliageCacheBytes >= BoundedGpuGeometryCache.DEFAULT_MAX_FOLIAGE_BYTES)
            assertTrue(budget.gpuMeshCacheEntries >= BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES)
            assertTrue(budget.gpuMeshCacheBytes >= BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES)
            assertTrue(budget.gpuRiggedMeshCacheEntries >= BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES)
            assertTrue(budget.gpuRiggedMeshCacheBytes >= BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES)
            assertTrue(budget.gpuSculptCacheEntries >= BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_ENTRIES)
            assertTrue(budget.gpuSculptCacheBytes >= BoundedGpuGeometryCache.DEFAULT_MAX_SCULPT_BYTES)
            assertTrue(budget.maxUnlitMaterials >= Materials.DEFAULT_MAX_UNLIT_INSTANCES)
            assertTrue(budget.maxLitMaterials >= Materials.DEFAULT_MAX_LIT_INSTANCES)
            assertTrue(budget.maxLitMaskedMaterials >= Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES)
            assertTrue(budget.maxLitBlendMaterials >= Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES)
            assertTrue(budget.sharedTexturePoolBytes >= SharedRenderResourcePool.DEFAULT_MAX_TEXTURE_POOL_BYTES)
            assertTrue(budget.sharedGeometryPoolBytes >= SharedRenderResourcePool.DEFAULT_MAX_GEOMETRY_POOL_BYTES)
            assertTrue(budget.sharedRiggedGeometryPoolBytes >= SharedRenderResourcePool.DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES)
            assertTrue(budget.textureStagingPoolBytes >= 12L * mib)
            assertTrue(budget.geometryScratchPoolBytes >= 8L * mib)
            assertTrue(budget.meshRawCacheBytes >= MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES)
            assertTrue(budget.meshDecodedCacheEntries >= MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES)
            assertTrue(budget.meshDecodedCacheBytes >= MeshFetcher.DEFAULT_MAX_DECODED_MESH_CACHE_BYTES)
            assertTrue(budget.materialCacheBytes >= MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES)
            assertTrue(budget.sculptCacheBytes >= SculptFetcher.DEFAULT_MAX_SCULPT_CACHE_BYTES)
        }
    }

    @Test
    fun `constrained heaps enforce 55 percent cumulative JVM cache ceiling across 2GB 3GB 4GB profiles`() {
        val cases = listOf(
            Triple(2L * gib, 128L * mib, 64),
            Triple(3L * gib, 192L * mib, 76),
            Triple(4L * gib, 256L * mib, 102),
        )
        for ((ramBytes, heapBytes, expectedEffVramMb) in cases) {
            val deviceProfile = DeviceMemoryProfile(
                totalPhysicalRamBytes = ramBytes,
                isLowRamDevice = ramBytes <= 2L * gib,
                maxJavaHeapBytes = heapBytes,
            )
            val maxAllowedJvmBytes = (heapBytes * 55L) / 100L
            for (requestedMb in listOf(256, 512)) {
                val effectiveMb = RenderMemoryBudget.effectiveVramBudgetMb(requestedMb, deviceProfile)
                val profile = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = heapBytes,
                    totalDeviceRamBytes = ramBytes,
                    vramBudgetMb = requestedMb,
                    isLowRamDevice = deviceProfile.isLowRamDevice,
                )

                assertEquals(expectedEffVramMb, effectiveMb)
                assertTrue(
                    "Cumulative 15 JVM heap caches (${profile.totalJvmHeapCacheBytes / mib} MiB) must stay <= 55% " +
                        "(${maxAllowedJvmBytes / mib} MiB) on ${ramBytes / gib}GB / ${heapBytes / mib}MiB heap (requested $requestedMb MiB)",
                    profile.totalJvmHeapCacheBytes <= maxAllowedJvmBytes,
                )
            }
        }
    }

    // ---- 2. Runtime resize behavior on bounded caches & NativeBufferPool -----------------------

    @Test
    fun `BoundedGpuGeometryCache resize evicts excess inactive entries while preserving active faces`() {
        val cache = BoundedGpuGeometryCache<String, FakeFace>(
            maxEntries = 10,
            maxEstimatedBytes = 10_000L,
            estimateFaceBytes = { it.bytes },
        )
        val f1 = FakeFace(1, 1000L)
        val f2 = FakeFace(2, 1000L)
        val f3 = FakeFace(3, 1000L)
        val f4 = FakeFace(4, 1000L)
        cache.put("k1", listOf(f1))
        cache.put("k2", listOf(f2))
        cache.put("k3", listOf(f3))
        cache.put("k4", listOf(f4))

        // f1 is active even though it is the oldest entry; resize to 2 entries / 2000 bytes.
        val active = setOf(f1)
        cache.resize(newMaxEntries = 2, newMaxEstimatedBytes = 2_000L, activeFaces = active)

        assertEquals(2, cache.maxEntries)
        assertEquals(2_000L, cache.maxEstimatedBytes)
        assertNotNull("active face entry k1 must remain cached", cache["k1"])
        assertNull("inactive oldest entry k2 must be evicted", cache["k2"])
        assertNull("inactive entry k3 must be evicted", cache["k3"])
        assertNotNull("newest entry k4 must remain cached", cache["k4"])
        assertEquals(2, cache.pendingRetirementCount)

        val destroyedCount = cache.sweepPending(active) { it.destroyed = true }
        assertEquals(2, destroyedCount)
        assertFalse(f1.destroyed)
        assertTrue(f2.destroyed)
        assertTrue(f3.destroyed)
        assertFalse(f4.destroyed)
    }

    @Test
    fun `BoundedMaterialCache resize updates maxEntries and retires excess oldest entries immediately`() {
        val retired = ArrayList<FakeMaterial>()
        val cache = BoundedMaterialCache<String, FakeMaterial>(maxEntries = 6) { _, mi ->
            retired += mi
        }
        val mats = (1..5).map { FakeMaterial(it) }
        mats.forEach { cache.getOrPut("m${it.id}") { it } }
        assertEquals(5, cache.size)

        cache.resize(2)

        assertEquals(2, cache.maxEntries)
        assertEquals(2, cache.size)
        assertEquals(listOf(1, 2, 3), retired.map { it.id })
        assertNull(cache["m1"])
        assertNull(cache["m2"])
        assertNull(cache["m3"])
        assertNotNull(cache["m4"])
        assertNotNull(cache["m5"])

        // Resizing to 0 (e.g., downgrade to CONSTRAINED) evicts all retained entries.
        cache.resize(0)
        assertEquals(0, cache.maxEntries)
        assertEquals(0, cache.size)
        assertEquals(listOf(1, 2, 3, 4, 5), retired.map { it.id })
    }

    @Test
    fun `BoundedMaterialCache with maxEntries 0 retains no entries and re-enables caching on resize`() {
        val retired = ArrayList<FakeMaterial>()
        val cache = BoundedMaterialCache<String, FakeMaterial>(maxEntries = 0) { _, mi ->
            retired += mi
        }
        assertEquals(0, cache.maxEntries)
        val created = cache.getOrPut("m1") { FakeMaterial(1) }
        assertEquals(1, created.id)
        assertEquals(0, cache.size)
        assertNull(cache["m1"])
        assertEquals(listOf(1), retired.map { it.id })

        cache.resize(2)
        assertEquals(2, cache.maxEntries)
        val cached = cache.getOrPut("m2") { FakeMaterial(2) }
        assertEquals(1, cache.size)
        assertEquals(cached, cache["m2"])
    }

    @Test
    fun `NativeBufferPool resize evicts oversized and excess retained slabs immediately`() {
        val pool = NativeBufferPool(
            minSlabBytes = 4 * 1024,
            maxRetainedSlabBytes = 256 * 1024,
            maxTotalRetainedBytes = 512L * 1024L,
        )
        val slab64a = pool.acquire(64 * 1024)
        val slab64b = pool.acquire(64 * 1024)
        val slab256 = pool.acquire(256 * 1024)
        pool.release(slab64a)
        pool.release(slab64b)
        pool.release(slab256)
        assertEquals(384L * 1024L, pool.pooledBytes)

        // Resize to 128 KiB total / 64 KiB max slab: 256 KiB slab must be evicted immediately.
        pool.resize(newMaxTotalRetainedBytes = 128L * 1024L, newMaxRetainedSlabBytes = 64 * 1024)
        assertEquals(128L * 1024L, pool.maxTotalRetainedBytes)
        assertEquals(64 * 1024, pool.maxRetainedSlabBytes)
        assertEquals(128L * 1024L, pool.pooledBytes)
        assertEquals(2, pool.pooledCount)

        // Resize further to 64 KiB total: one 64 KiB slab must be evicted.
        pool.resize(newMaxTotalRetainedBytes = 64L * 1024L)
        assertEquals(64L * 1024L, pool.pooledBytes)
        assertEquals(1, pool.pooledCount)
    }

    @Test
    fun `SharedRenderResourcePool applyBudgetProfile shrinks CPU pools rigged pool and native staging immediately`() {
        val pool = SharedRenderResourcePool()
        val highBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 1024L * mib,
            totalDeviceRamBytes = 8L * gib,
            vramBudgetMb = 512,
            isLowRamDevice = false,
        )
        pool.applyBudgetProfile(highBudget)

        // Populate rigged geometry entries totaling ~7.5 MiB and native staging slabs totaling 4 MiB.
        val largePositions = FloatArray(128 * 1024) { 1f } // 512 KiB
        val largeNormals = FloatArray(128 * 1024) { 0f } // 512 KiB
        val largeUvs = FloatArray(64 * 1024) { 0f } // 256 KiB
        val largeIndices = IntArray(64 * 1024) { 0 } // 256 KiB
        val face = MeshFace(
            faceIndex = 0,
            positions = largePositions,
            normals = largeNormals,
            uvs = largeUvs,
            indices = largeIndices,
        ) // ~1.5 MiB
        for (i in 0 until 5) {
            pool.putGeometry(
                SharedGeometryKey.RiggedMesh(UUID(1L, i.toLong()), "high_lod", 64),
                listOf(face),
            )
        }
        val slab = pool.textureStagingPool.acquire(4 * 1024 * 1024)
        pool.textureStagingPool.release(slab)
        assertEquals(4L * mib, pool.textureStagingPool.pooledBytes)
        assertTrue(pool.geometryPoolBytes > 4L * mib)

        val lowBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 192L * mib,
            totalDeviceRamBytes = 2L * gib,
            vramBudgetMb = 64,
            isLowRamDevice = false,
        )
        pool.applyBudgetProfile(lowBudget)

        assertEquals(lowBudget.sharedTexturePoolBytes, pool.maxTexturePoolBytes)
        assertEquals(lowBudget.sharedGeometryPoolBytes, pool.maxGeometryPoolBytes)
        assertEquals(lowBudget.sharedRiggedGeometryPoolBytes, pool.maxRiggedGeometryPoolBytes)
        assertEquals(lowBudget.textureStagingSlabBytes, pool.textureStagingPool.maxRetainedSlabBytes)
        assertEquals(lowBudget.geometryScratchSlabBytes, pool.geometryScratchPool.maxRetainedSlabBytes)
        assertTrue(
            "rigged geometry pool bytes (${pool.geometryPoolBytes}) must be <= ${lowBudget.sharedRiggedGeometryPoolBytes}",
            pool.geometryPoolBytes <= lowBudget.sharedRiggedGeometryPoolBytes,
        )
        assertTrue(
            "texture staging pool bytes (${pool.textureStagingPool.pooledBytes}) must be <= ${lowBudget.textureStagingPoolBytes}",
            pool.textureStagingPool.pooledBytes <= lowBudget.textureStagingPoolBytes,
        )
        pool.shutdown()
    }

    // ---- 3. Cross-thread UI -> render-thread budget pipeline & source wiring -------------------

    @Test
    fun `PendingBudgetSignal transfers UI-thread budget update safely to next render frame for Filament and GLES`() {
        val signal = PendingBudgetSignal()
        val primCache = BoundedGpuGeometryCache<String, FakeFace>(384, 8L * mib) { it.bytes }
        val retiredMaterials = ArrayList<FakeMaterial>()
        val materialCache = BoundedMaterialCache<String, FakeMaterial>(512) { _, mi -> retiredMaterials += mi }
        val sharedPool = SharedRenderResourcePool()

        val activeFace = FakeFace(0, 512L * 1024L)
        val inactiveFaces = (1..80).map { FakeFace(it, 64L * 1024L) }
        primCache.put("active", listOf(activeFace))
        inactiveFaces.forEach { primCache.put("inactive_${it.id}", listOf(it)) }
        (1..220).forEach { materialCache.getOrPut("mat_$it") { FakeMaterial(it) } }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dummyHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val nextTexHandle = AtomicInteger(1)
            val evictedTexCount = AtomicInteger(0)
            val backend = object : TextureCacheBackend<Int> {
                override fun isPreviewMip(texture: Int): Boolean = false
                override fun targetMaxDimension(texture: Int): Int = 64
                override fun supportsFormat(format: TexturePixelFormat): Boolean = true
                override fun isValid(texture: Int): Boolean = texture > 0
                override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): Int = nextTexHandle.getAndIncrement()
                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): Int = nextTexHandle.getAndIncrement()
                override fun uploadMediaSubRect(texture: Int, frame: app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame) = Unit
                override fun destroyPromotedPreview(id: UUID, oldTexture: Int, replacement: Int) = Unit
                override fun destroyReplacedMedia(id: UUID, oldTexture: Int, replacement: Int) = Unit
                override fun destroyPrunedMedia(id: UUID, oldTexture: Int) = Unit
                override fun destroyEvictedTexture(id: UUID, oldTexture: Int) {
                    evictedTexCount.incrementAndGet()
                }
                override fun destroyOnTeardown(texture: Int) = Unit
            }
            val texCoordinator = SharedTextureCacheCoordinator(fetcher, sharedPool, backend, maxUploadsPerFrame = 8)
            val sample = TextureData(
                width = 64,
                height = 64,
                hasAlpha = true,
                levels = listOf(ByteArray(64 * 64 * 4)),
            )
            texCoordinator.budgetBytes = 512L * mib
            for (i in 0 until 4) {
                val id = UUID(99L, i.toLong())
                sharedPool.putTexture(id, sample)
                texCoordinator.beginFrameBudget()
                assertNotNull(texCoordinator.get(id))
            }

            // Simulate UI thread calling setVramBudgetMb(64) on a 3 GiB / 192 MiB heap device.
            val uiLatch = CountDownLatch(1)
            Thread {
                val budget = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = 192L * mib,
                    totalDeviceRamBytes = 3L * gib,
                    vramBudgetMb = 64,
                    isLowRamDevice = false,
                )
                signal.request(budget)
                sharedPool.applyBudgetProfile(budget)
                uiLatch.countDown()
            }.start()
            assertTrue(uiLatch.await(5, TimeUnit.SECONDS))

            // Before render frame drains, GPU caches must not have been mutated off-thread.
            assertTrue(signal.isPending)
            assertEquals(81, primCache.size)
            assertEquals(220, materialCache.size)

            // Next render frame consumes pendingBudget on the owning render/GL thread.
            val consumed = signal.consume()
            assertNotNull(consumed)
            assertFalse(signal.isPending)
            texCoordinator.beginFrameBudget()
            texCoordinator.applyBudgetBytes(consumed!!.gpuTextureBudgetBytes)
            materialCache.resize(consumed.maxUnlitMaterials)
            val activeFaces = setOf(activeFace)
            primCache.resize(consumed.gpuPrimCacheEntries, consumed.gpuPrimCacheBytes, activeFaces)
            val swept = primCache.sweepPending(activeFaces) { it.destroyed = true }

            assertEquals(consumed.gpuTextureBudgetBytes, texCoordinator.budgetBytes)
            assertEquals(consumed.maxUnlitMaterials, materialCache.size)
            assertEquals(220 - consumed.maxUnlitMaterials, retiredMaterials.size)
            assertTrue("inactive prim faces must be swept on render thread", swept > 0)
            assertFalse("active face must remain alive", activeFace.destroyed)
            assertTrue(primCache.size <= consumed.gpuPrimCacheEntries)
            assertTrue(primCache.totalEstimatedBytes <= consumed.gpuPrimCacheBytes)
        } finally {
            sharedPool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `WorldRenderer GlesWorldRenderer Materials and ViewerHost wire unified RenderMemoryBudget hooks`() {
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val materials = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        val gpuTextures = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/GpuTextures.kt")
        val glesTextures = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesTextureCache.kt")
        val probe = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt")
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        assertTrue("RenderBackendProbe detects physical RAM", probe.contains("fun detectDeviceMemoryProfile(context: Context)"))
        assertTrue("RenderBackendProbe reads MemoryInfo.totalMem", probe.contains("memInfo.totalMem"))
        assertTrue("RenderBackendProbe reads isLowRamDevice", probe.contains("isLowRamDevice"))

        assertTrue("WorldRenderer uses PendingBudgetSignal", worldRenderer.contains("private val pendingBudget = PendingBudgetSignal()"))
        assertTrue("WorldRenderer drains pending budget on render thread", worldRenderer.contains("drainPendingBudget()"))
        assertTrue("WorldRenderer applies GPU texture budget on render thread", worldRenderer.contains("gpuTextures.applyBudgetBytes(budget.gpuTextureBudgetBytes)"))
        assertTrue("WorldRenderer resizes Filament materials on render thread", worldRenderer.contains("materials.resizeCaches("))

        assertTrue("GlesWorldRenderer uses PendingBudgetSignal", glesRenderer.contains("private val pendingBudget = PendingBudgetSignal()"))
        assertTrue("GlesWorldRenderer drains pending budget on GL thread", glesRenderer.contains("drainPendingBudget()"))
        assertTrue("GlesWorldRenderer applies GL texture budget on GL thread", glesRenderer.contains("textures?.applyBudgetBytes(budget.gpuTextureBudgetBytes)"))

        assertTrue("Materials exposes resizeCaches", materials.contains("fun resizeCaches("))
        assertTrue("GpuTextures exposes applyBudgetBytes", gpuTextures.contains("fun applyBudgetBytes(newBudgetBytes: Long)"))
        assertTrue("GlesTextureCache exposes applyBudgetBytes", glesTextures.contains("fun applyBudgetBytes(newBudgetBytes: Long)"))

        assertTrue("ViewerHost updates MeshFetcher limits", host.contains("meshes.updateCacheLimits("))
        assertTrue("ViewerHost updates MaterialFetcher limits", host.contains("materials.updateCacheLimits("))
        assertTrue("ViewerHost updates SculptFetcher limits", host.contains("sculpts.updateCacheLimits("))
    }
}
