package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.MemoryBudgetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTierGeometryCacheResizeTest {

    private companion object {
        const val MIB: Long = 1024L * 1024L
        const val GIB: Long = 1024L * 1024L * 1024L
    }

    private class FakeGpuGeometry(val estimatedBytes: Long) {
        var destroyed: Boolean = false
    }

    @Test
    fun `drainPendingDeviceTier flow shrinks all five GPU geometry caches while preserving active entries`() {
        val standardBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.STANDARD,
        )
        assertEquals(76L * MIB, standardBudget.totalGpuGeometryCacheBytes)

        val primCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuPrimCacheEntries,
            maxEstimatedBytes = standardBudget.gpuPrimCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val foliageCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuFoliageCacheEntries,
            maxEstimatedBytes = standardBudget.gpuFoliageCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val meshCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuMeshCacheEntries,
            maxEstimatedBytes = standardBudget.gpuMeshCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val riggedMeshCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuRiggedMeshCacheEntries,
            maxEstimatedBytes = standardBudget.gpuRiggedMeshCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val sculptCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuSculptCacheEntries,
            maxEstimatedBytes = standardBudget.gpuSculptCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )

        val activePrim = FakeGpuGeometry(256L * 1024L)
        val activeFoliage = FakeGpuGeometry(128L * 1024L)
        val activeMesh = FakeGpuGeometry(512L * 1024L)
        val activeRigged = FakeGpuGeometry(512L * 1024L)
        val activeSculpt = FakeGpuGeometry(256L * 1024L)
        val idlePrims = ArrayList<FakeGpuGeometry>()
        val idleFoliage = ArrayList<FakeGpuGeometry>()
        val idleMeshes = ArrayList<FakeGpuGeometry>()
        val idleRigged = ArrayList<FakeGpuGeometry>()
        val idleSculpts = ArrayList<FakeGpuGeometry>()

        // Populate all five caches near their STANDARD ceilings, with key 0 holding the active entries.
        primCache.put(0, listOf(activePrim))
        foliageCache.put(0, listOf(activeFoliage))
        meshCache.put(0, listOf(activeMesh))
        riggedMeshCache.put(0, listOf(activeRigged))
        sculptCache.put(0, listOf(activeSculpt))
        for (i in 1..30) {
            val p = FakeGpuGeometry(256L * 1024L)
            val f = FakeGpuGeometry(128L * 1024L)
            val m = FakeGpuGeometry(1024L * 1024L)
            val r = FakeGpuGeometry(768L * 1024L)
            val s = FakeGpuGeometry(256L * 1024L)
            idlePrims += p
            idleFoliage += f
            idleMeshes += m
            idleRigged += r
            idleSculpts += s
            primCache.put(i, listOf(p))
            foliageCache.put(i, listOf(f))
            meshCache.put(i, listOf(m))
            riggedMeshCache.put(i, listOf(r))
            sculptCache.put(i, listOf(s))
        }

        // Simulate PendingDeviceTierSignal delivery on the render/GL thread.
        val pendingTier = PendingDeviceTierSignal()
        pendingTier.request(DeviceTier.CONSTRAINED)
        val nextTier = pendingTier.consume()
        assertNotNull(nextTier)
        assertEquals(DeviceTier.CONSTRAINED, nextTier)

        val activeSet = setOf(activePrim, activeFoliage, activeMesh, activeRigged, activeSculpt)
        val constrainedBudget = recomputeMemoryBudgetForDeviceTier(standardBudget, nextTier!!)
        assertEquals(DeviceTier.CONSTRAINED, constrainedBudget.deviceTier)
        assertTrue(constrainedBudget.totalGpuGeometryCacheBytes < 76L * MIB)

        resizeAndSweepGpuGeometryCaches(
            budget = constrainedBudget,
            primCache = primCache,
            foliageCache = foliageCache,
            meshCache = meshCache,
            riggedMeshCache = riggedMeshCache,
            sculptCache = sculptCache,
            activeEntries = activeSet,
        ) { it.destroyed = true }

        // Entry and byte ceilings match the constrained budget across all five caches.
        assertEquals(constrainedBudget.gpuPrimCacheEntries, primCache.maxEntries)
        assertEquals(constrainedBudget.gpuPrimCacheBytes, primCache.maxEstimatedBytes)
        assertEquals(constrainedBudget.gpuFoliageCacheEntries, foliageCache.maxEntries)
        assertEquals(constrainedBudget.gpuFoliageCacheBytes, foliageCache.maxEstimatedBytes)
        assertEquals(constrainedBudget.gpuMeshCacheEntries, meshCache.maxEntries)
        assertEquals(constrainedBudget.gpuMeshCacheBytes, meshCache.maxEstimatedBytes)
        assertEquals(constrainedBudget.gpuRiggedMeshCacheEntries, riggedMeshCache.maxEntries)
        assertEquals(constrainedBudget.gpuRiggedMeshCacheBytes, riggedMeshCache.maxEstimatedBytes)
        assertEquals(constrainedBudget.gpuSculptCacheEntries, sculptCache.maxEntries)
        assertEquals(constrainedBudget.gpuSculptCacheBytes, sculptCache.maxEstimatedBytes)

        assertTrue(primCache.totalEstimatedBytes <= constrainedBudget.gpuPrimCacheBytes)
        assertTrue(foliageCache.totalEstimatedBytes <= constrainedBudget.gpuFoliageCacheBytes)
        assertTrue(meshCache.totalEstimatedBytes <= constrainedBudget.gpuMeshCacheBytes)
        assertTrue(riggedMeshCache.totalEstimatedBytes <= constrainedBudget.gpuRiggedMeshCacheBytes)
        assertTrue(sculptCache.totalEstimatedBytes <= constrainedBudget.gpuSculptCacheBytes)

        // Idle entries beyond the constrained ceiling must be swept, while active entries stay alive.
        assertTrue("Idle prim entries must be destroyed on shrink", idlePrims.any { it.destroyed })
        assertTrue("Idle foliage entries must be destroyed on shrink", idleFoliage.any { it.destroyed })
        assertTrue("Idle mesh entries must be destroyed on shrink", idleMeshes.any { it.destroyed })
        assertTrue("Idle rigged mesh entries must be destroyed on shrink", idleRigged.any { it.destroyed })
        assertTrue("Idle sculpt entries must be destroyed on shrink", idleSculpts.any { it.destroyed })

        assertFalse("Active prim geometry must remain alive", activePrim.destroyed)
        assertFalse("Active foliage geometry must remain alive", activeFoliage.destroyed)
        assertFalse("Active mesh geometry must remain alive", activeMesh.destroyed)
        assertFalse("Active rigged mesh geometry must remain alive", activeRigged.destroyed)
        assertFalse("Active sculpt geometry must remain alive", activeSculpt.destroyed)
    }

    @Test
    fun `foliageCache exceeding downgraded ceiling with only active entries defers destruction until sweepPending`() {
        val standardBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            vramBudgetMb = 256,
            deviceTier = DeviceTier.STANDARD,
        )
        val constrainedBudget = recomputeMemoryBudgetForDeviceTier(standardBudget, DeviceTier.CONSTRAINED)

        val primCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuPrimCacheEntries,
            maxEstimatedBytes = standardBudget.gpuPrimCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val foliageCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuFoliageCacheEntries,
            maxEstimatedBytes = standardBudget.gpuFoliageCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val meshCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuMeshCacheEntries,
            maxEstimatedBytes = standardBudget.gpuMeshCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val riggedMeshCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuRiggedMeshCacheEntries,
            maxEstimatedBytes = standardBudget.gpuRiggedMeshCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )
        val sculptCache = BoundedGpuGeometryCache<Int, FakeGpuGeometry>(
            maxEntries = standardBudget.gpuSculptCacheEntries,
            maxEstimatedBytes = standardBudget.gpuSculptCacheBytes,
            estimateFaceBytes = FakeGpuGeometry::estimatedBytes,
        )

        // Fill foliageCache near STANDARD (4 MiB) using only active entries (exceeds CONSTRAINED 3 MiB).
        val activeFoliage = (0 until 4).map { idx ->
            FakeGpuGeometry(1024L * 1024L).also { foliageCache.put(idx, listOf(it)) }
        }
        assertEquals(4L * MIB, foliageCache.totalEstimatedBytes)

        resizeAndSweepGpuGeometryCaches(
            budget = constrainedBudget,
            primCache = primCache,
            foliageCache = foliageCache,
            meshCache = meshCache,
            riggedMeshCache = riggedMeshCache,
            sculptCache = sculptCache,
            activeEntries = activeFoliage.toSet(),
        ) { it.destroyed = true }

        assertEquals(constrainedBudget.gpuFoliageCacheBytes, foliageCache.maxEstimatedBytes)
        assertEquals(4L * MIB, foliageCache.totalEstimatedBytes)
        assertTrue("Active foliage entries must stay alive while still drawn", activeFoliage.none { it.destroyed })

        // Once those foliage entries leave the active set, resize + sweep evicts and destroys the excess.
        resizeAndSweepGpuGeometryCaches(
            budget = constrainedBudget,
            primCache = primCache,
            foliageCache = foliageCache,
            meshCache = meshCache,
            riggedMeshCache = riggedMeshCache,
            sculptCache = sculptCache,
            activeEntries = emptySet(),
        ) { it.destroyed = true }
        assertTrue(foliageCache.totalEstimatedBytes <= constrainedBudget.gpuFoliageCacheBytes)
        assertTrue("Detached foliage entries must be destroyed once inactive", activeFoliage.any { it.destroyed })
        assertEquals(0, foliageCache.pendingRetirementCount)
    }

    @Test
    fun `recomputeMemoryBudgetForDeviceTier preserves vramBudgetMb while enforcing constrained ceilings`() {
        val persistedHighVramBudget = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 8L * GIB,
            vramBudgetMb = 512,
            deviceTier = DeviceTier.STANDARD,
        )
        val downgraded = recomputeMemoryBudgetForDeviceTier(persistedHighVramBudget, DeviceTier.CONSTRAINED)

        assertEquals(512, downgraded.vramBudgetMb)
        assertEquals(DeviceTier.CONSTRAINED, downgraded.deviceTier)
        assertTrue(
            "Downgraded 8 GiB / 512 MiB VRAM budget must still drop GPU geometry cache below 76 MiB",
            downgraded.totalGpuGeometryCacheBytes < 76L * MIB,
        )

        val restored = recomputeMemoryBudgetForDeviceTier(downgraded, DeviceTier.STANDARD)
        assertEquals(512, restored.vramBudgetMb)
        assertEquals(DeviceTier.STANDARD, restored.deviceTier)
        assertEquals(76L * MIB, restored.totalGpuGeometryCacheBytes)
    }
}
