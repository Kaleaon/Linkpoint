package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral unit tests for [TerrainMaterialOwnership] verifying that [TerrainRenderer]'s unlit
 * chunk material instance is dedicated and caller-owned rather than borrowed from [Materials]'s
 * evictable face cache, so aggressive cache trim/eviction during teleports never destroys it.
 */
class TerrainMaterialOwnershipTest {

    private class FakeMaterialInstance(val handle: Long, val label: String) {
        var destroyed: Boolean = false
    }

    @Test
    fun `lit mode aliases chunkInstance to litInstance and destroys it once`() {
        val lit = FakeMaterialInstance(handle = 100L, label = "terrain-lit")
        var unlitFactoryCalls = 0
        val ownership = TerrainMaterialOwnership(
            useLitMaterial = true,
            litInstance = lit,
            createUnlitInstance = {
                unlitFactoryCalls++
                FakeMaterialInstance(handle = 101L, label = "unexpected-unlit")
            },
        )

        assertSame("Lit mode must bind litInstance directly", lit, ownership.chunkInstance)
        assertFalse("Lit mode must not own a separate chunk instance", ownership.ownsDedicatedChunkInstance)
        assertEquals("Lit mode must not allocate an unlit instance", 0, unlitFactoryCalls)

        val unregisteredLit = mutableListOf<FakeMaterialInstance>()
        val unregisteredUnlit = mutableListOf<FakeMaterialInstance>()
        val destroyed = mutableListOf<FakeMaterialInstance>()

        ownership.destroy(
            unregisterLit = { unregisteredLit += it },
            unregisterUnlit = { unregisteredUnlit += it },
            destroyInstance = {
                assertFalse("MaterialInstance must not be double-destroyed", it.destroyed)
                it.destroyed = true
                destroyed += it
            },
        )

        assertEquals(listOf(lit), unregisteredLit)
        assertTrue("Lit mode must not unregister an unlit terrain instance", unregisteredUnlit.isEmpty())
        assertEquals(listOf(lit), destroyed)
        assertTrue(lit.destroyed)
    }

    @Test
    fun `unlit mode owns a dedicated instance independent of Materials face cache eviction and trim`() {
        val retiredFaceInstances = mutableListOf<FakeMaterialInstance>()
        val faceCache = BoundedMaterialCache<String, FakeMaterialInstance>(maxEntries = 4) { _, evicted ->
            retiredFaceInstances += evicted
        }

        // Populate Materials' evictable face cache with unrelated world face instances.
        val cachedFace1 = faceCache.getOrPut("face-1") { FakeMaterialInstance(handle = 201L, label = "face-1") }
        val cachedFace2 = faceCache.getOrPut("face-2") { FakeMaterialInstance(handle = 202L, label = "face-2") }

        val lit = FakeMaterialInstance(handle = 300L, label = "terrain-lit")
        val ownership = TerrainMaterialOwnership(
            useLitMaterial = false,
            litInstance = lit,
            createUnlitInstance = { FakeMaterialInstance(handle = 301L, label = "terrain-unlit-owned") },
        )

        assertNotSame("Unlit mode must allocate a dedicated chunk instance", lit, ownership.chunkInstance)
        assertTrue("Unlit mode must report owning a dedicated chunk instance", ownership.ownsDedicatedChunkInstance)
        assertEquals("Dedicated unlit terrain instance must not enter face cache", 2, faceCache.size)

        // Simulate aggressive teleport/trim cache eviction + retirement reclamation when terrain
        // chunks have been reset (activeNativeObjects is empty).
        faceCache.evictAll()
        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retiredFaceInstances,
            activeNativeObjects = emptySet(),
            nativeObjectOf = { if (it.destroyed) 0L else it.handle },
            onDestroy = { mi ->
                mi.destroyed = true
                true
            },
        )

        assertEquals("All cached face instances should be reclaimed after aggressive trim", 2, reclaimed)
        assertTrue(cachedFace1.destroyed)
        assertTrue(cachedFace2.destroyed)
        assertFalse(
            "TerrainRenderer's dedicated unlit chunkMaterialInstance must survive face cache eviction and trim",
            ownership.chunkInstance.destroyed,
        )
        assertFalse("Lit terrain instance must survive face cache eviction and trim", ownership.litInstance.destroyed)

        // Finally, TerrainRenderer.destroy() must unregister and destroy both owned instances.
        val unregisteredLit = mutableListOf<FakeMaterialInstance>()
        val unregisteredUnlit = mutableListOf<FakeMaterialInstance>()
        val destroyed = mutableListOf<FakeMaterialInstance>()

        ownership.destroy(
            unregisterLit = { unregisteredLit += it },
            unregisterUnlit = { unregisteredUnlit += it },
            destroyInstance = {
                assertFalse("MaterialInstance must not be double-destroyed", it.destroyed)
                it.destroyed = true
                destroyed += it
            },
        )

        assertEquals(listOf(lit), unregisteredLit)
        assertEquals(listOf(ownership.chunkInstance), unregisteredUnlit)
        assertEquals(listOf(lit, ownership.chunkInstance), destroyed)
        assertTrue(lit.destroyed)
        assertTrue(ownership.chunkInstance.destroyed)
    }
}
