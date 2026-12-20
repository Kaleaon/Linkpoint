package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unit tests and 5,000-object multi-region benchmark verifying:
 * 1. [BoundedGpuGeometryCache] LRU eviction (entry & byte caps) + active-set deferred destruction
 *    across both world `drawn` and `HudRenderer.members` references.
 * 2. [BoundedMaterialCache] LRU eviction through retirement, `onBeforeDestroyTexture` rebinding
 *    on retired entries, and reduced `relight`/`refog` sweep iteration counts after reclamation.
 * 3. [PendingTrimSignal] thread-safe coalescing and [ActiveRenderEngineRegistry] trim forwarding
 *    + clean disposal.
 * 4. Source-level wiring across `WorldRenderer`, `GlesWorldRenderer`, `Materials`, `ViewerHost`,
 *    and `WorldScreen`.
 */
class BoundedRenderCachesTest {

    private class FakeGpuFace(
        val id: String,
        val bytes: Long = 1024L,
    ) {
        var destroyCount: Int = 0
            private set

        fun destroy() {
            destroyCount++
        }
    }

    private class FakeMaterialInstance(
        val id: String,
        val blend: Boolean,
        var nativeHandle: Long,
        var boundTexture: String = "white",
        var useTextureFlag: Float = 1f,
    )

    private data class FakeBoundSlot(
        val instance: FakeMaterialInstance,
        val cacheKey: String,
        val textureParam: String,
        val useFlagParam: String?,
    )

    private class RecordingRenderEngine(
        backend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    ) : FakeWorldRenderEngine(backend) {
        val trimCalls = CopyOnWriteArrayList<Boolean>()
        val flushCalls = CopyOnWriteArrayList<PendingGpuCacheFlushSignal.Request>()

        override fun trimMemory(aggressive: Boolean) {
            trimCalls.add(aggressive)
        }

        override fun invalidateGpuCaches(
            flushTextures: Boolean,
            flushGeometry: Boolean,
            flushMedia: Boolean,
        ) {
            flushCalls.add(
                PendingGpuCacheFlushSignal.Request(
                    flushTextures = flushTextures,
                    flushGeometry = flushGeometry,
                    flushMedia = flushMedia,
                ),
            )
        }
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun <T> identitySetOf(vararg items: T): MutableSet<T> {
        val set: MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
        for (item in items) set.add(item)
        return set
    }

    // ---- 1. Bounded geometry cache + active-set deferred destruction ---------------------------

    @Test
    fun `bounded geometry cache evicts LRU above cap and defers destruction until detached from drawn and HUD`() {
        val cache = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = 2,
            maxEstimatedBytes = 10_000L,
            estimateFaceBytes = { it.bytes },
        )
        val worldFace = FakeGpuFace("world-face", 1024L)
        val hudFace = FakeGpuFace("hud-face", 1024L)
        val staleFace = FakeGpuFace("stale-face", 1024L)
        val freshFace = FakeGpuFace("fresh-face", 1024L)

        cache["k1"] = listOf(worldFace)
        cache["k2"] = listOf(hudFace)
        // Touch k1 so k2 becomes eldest; then add k3 and k4 to evict both k2 (HUD) and k1 (world).
        assertNotNull(cache["k1"])
        cache["k3"] = listOf(staleFace)
        assertNull("Eldest entry k2 must be evicted from LRU", cache["k2"])
        cache["k4"] = listOf(freshFace)
        assertNull("Next eldest entry k1 must be evicted from LRU", cache["k1"])
        assertEquals(2, cache.size)
        assertEquals(2, cache.pendingRetirementCount)

        // Neither worldFace nor hudFace has been destroyed yet because both are still referenced.
        val activeDrawnAndHud = identitySetOf(worldFace, hudFace)
        val firstSweep = cache.sweepPending(activeDrawnAndHud) { it.destroy() }
        assertEquals(0, firstSweep)
        assertEquals(0, worldFace.destroyCount)
        assertEquals(0, hudFace.destroyCount)
        assertEquals(2, cache.pendingRetirementCount)

        // Detach worldFace from drawn, keep hudFace mounted in HudRenderer.members.
        activeDrawnAndHud.remove(worldFace)
        val secondSweep = cache.sweepPending(activeDrawnAndHud) { it.destroy() }
        assertEquals(1, secondSweep)
        assertEquals(1, worldFace.destroyCount)
        assertEquals(0, hudFace.destroyCount)
        assertEquals(1, cache.pendingRetirementCount)

        // Detach hudFace from HudRenderer.members -> now destroyed cleanly once.
        activeDrawnAndHud.remove(hudFace)
        val thirdSweep = cache.sweepPending(activeDrawnAndHud) { it.destroy() }
        assertEquals(1, thirdSweep)
        assertEquals(1, hudFace.destroyCount)
        assertEquals(0, cache.pendingRetirementCount)
    }

    @Test
    fun `bounded geometry cache enforces byte cap and aggressive trim preserves active entries`() {
        val cache = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = 10,
            maxEstimatedBytes = 2500L,
            estimateFaceBytes = { it.bytes },
        )
        val f1 = FakeGpuFace("f1", 1000L)
        val f2 = FakeGpuFace("f2", 1000L)
        val f3 = FakeGpuFace("f3", 1000L)

        cache["a"] = listOf(f1)
        cache["b"] = listOf(f2)
        cache["c"] = listOf(f3) // total would be 3000 > 2500 -> evicts "a"

        assertNull(cache["a"])
        assertNotNull(cache["b"])
        assertNotNull(cache["c"])
        assertEquals(2000L, cache.totalEstimatedBytes)

        // Aggressive trim keeps active "b" cached while retiring inactive "c".
        val active = identitySetOf(f2)
        cache.trim(aggressive = true, activeFaces = active)
        assertNotNull("Active geometry entry must stay cached on aggressive trim", cache["b"])
        assertNull("Inactive geometry entry must be retired on aggressive trim", cache["c"])

        val destroyed = cache.sweepPending(active) { it.destroy() }
        assertEquals(2, destroyed) // f1 and f3 destroyed, f2 untouched
        assertEquals(1, f1.destroyCount)
        assertEquals(0, f2.destroyCount)
        assertEquals(1, f3.destroyCount)
    }

    @Test
    fun `bounded geometry cache evictAll moves every entry to pendingRetirement and defers active faces on sweepPending`() {
        val cache = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = 10,
            maxEstimatedBytes = 10_000L,
            estimateFaceBytes = { it.bytes },
        )
        val activeFace = FakeGpuFace("active", 1024L)
        val detachedFace = FakeGpuFace("detached", 2048L)

        cache["k1"] = listOf(activeFace)
        cache["k2"] = listOf(detachedFace)
        assertEquals(2, cache.size)
        assertEquals(3072L, cache.totalEstimatedBytes)

        cache.evictAll()
        assertEquals(0, cache.size)
        assertEquals(0L, cache.totalEstimatedBytes)
        assertEquals(2, cache.pendingRetirementCount)
        assertNull(cache["k1"])
        assertNull(cache["k2"])

        val active = identitySetOf(activeFace)
        assertEquals(1, cache.sweepPending(active) { it.destroy() })
        assertEquals(0, activeFace.destroyCount)
        assertEquals(1, detachedFace.destroyCount)
        assertEquals(1, cache.pendingRetirementCount)

        active.clear()
        assertEquals(1, cache.sweepPending(active) { it.destroy() })
        assertEquals(1, activeFace.destroyCount)
        assertEquals(0, cache.pendingRetirementCount)
    }

    // ---- 2. Materials LRU eviction, texture rebinding on retired entries, and sweep shrinkage --

    @Test
    fun `materials LRU eviction retires oldest entries, preserves texture rebinding, and shrinks relight and refog sweeps`() {
        val retiredUnlit: MutableSet<FakeMaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
        val retiredBlend: MutableSet<FakeMaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
        val textureBindings = HashMap<String, ArrayList<FakeBoundSlot>>()

        val cache = BoundedMaterialCache<String, FakeMaterialInstance>(maxEntries = 3) { _, evicted ->
            retiredUnlit.add(evicted)
            if (evicted.blend) retiredBlend.add(evicted)
        }

        fun createMaterial(key: String, blend: Boolean, handle: Long, tex: String): FakeMaterialInstance = cache.getOrPut(key) {
            FakeMaterialInstance(key, blend, handle, boundTexture = tex).also { mi ->
                textureBindings.getOrPut(tex) { ArrayList() }.add(
                    FakeBoundSlot(mi, key, "uTexture", "uUseTexture"),
                )
            }
        }

        val m1 = createMaterial("k1", blend = true, handle = 101L, tex = "texA")
        val m2 = createMaterial("k2", blend = false, handle = 102L, tex = "texB")
        val m3 = createMaterial("k3", blend = true, handle = 103L, tex = "texC")
        val m4 = createMaterial("k4", blend = true, handle = 104L, tex = "texD") // evicts m1
        val m5 = createMaterial("k5", blend = true, handle = 105L, tex = "texE") // evicts m2

        assertEquals(3, cache.size)
        assertTrue("Evicted blend material m1 must be retired", m1 in retiredUnlit && m1 in retiredBlend)
        assertTrue("Evicted opaque material m2 must be retired", m2 in retiredUnlit && m2 !in retiredBlend)

        // Before reclaiming, texA is destroyed -> TextureRebindLogic must still rebind retired m1!
        val reboundCount = TextureRebindLogic.rebindSlots(
            slots = textureBindings.remove("texA"),
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.boundTexture = "white"
                slot.instance.useTextureFlag = 0f
            },
            trackReplacement = {},
            retireSlot = { slot -> cache.removeIfSame(slot.cacheKey, slot.instance) },
        )
        assertEquals(1, reboundCount)
        assertEquals("Retired instance must be rebound to white before texture destroy", "white", m1.boundTexture)
        assertEquals(0f, m1.useTextureFlag, 0f)

        // Count relight & refog iterations before reclamation (3 cached + 2 retired = 5 relight, 3 cached blend + 1 retired blend = 4 refog).
        val relightBefore = cache.size + retiredUnlit.size
        val refogBefore = cache.values.count { it.blend } + retiredBlend.size
        assertEquals(5, relightBefore)
        assertEquals(4, refogBefore)

        // Reclaim unused retired instances (m1 and m2 are no longer attached to any renderable).
        val activeHandles = setOf(m3.nativeHandle, m4.nativeHandle, m5.nativeHandle)
        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retiredUnlit,
            activeNativeObjects = activeHandles,
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = { mi -> retiredBlend.remove(mi) },
            onDestroy = { mi ->
                mi.nativeHandle = 0L
                true
            },
        )
        assertEquals(2, reclaimed)

        val relightAfter = cache.size + retiredUnlit.size
        val refogAfter = cache.values.count { it.blend } + retiredBlend.size
        assertEquals(3, relightAfter)
        assertEquals(3, refogAfter)
        assertTrue("relight sweep iterations must shrink after reclamation", relightAfter < relightBefore)
        assertTrue("refog sweep iterations must shrink after reclamation", refogAfter < refogBefore)
    }

    // ---- 3. PendingTrimSignal & ActiveRenderEngineRegistry -------------------------------------

    @Test
    fun `pendingTrimSignal coalesces and upgrades normal to aggressive without downgrading`() {
        val signal = PendingTrimSignal()
        assertNull(signal.consume())

        signal.request(aggressive = false)
        assertEquals(false, signal.consume())
        assertNull(signal.consume())

        signal.request(aggressive = false)
        signal.request(aggressive = true)
        signal.request(aggressive = false) // must NOT downgrade aggressive
        assertEquals(true, signal.consume())
        assertNull(signal.consume())
    }

    @Test
    fun `activeRenderEngineRegistry forwards trimMemory and handles swaps and disposal cleanly`() {
        val registry = ActiveRenderEngineRegistry()
        assertFalse(registry.dispatchTrimMemory(aggressive = false))

        val filamentEngine = RecordingRenderEngine(RenderEngineBackend.FILAMENT)
        val glesEngine = RecordingRenderEngine(RenderEngineBackend.OPENGL_ES)

        registry.register(filamentEngine)
        assertTrue(registry.dispatchTrimMemory(aggressive = false))
        assertTrue(registry.dispatchTrimMemory(aggressive = true))
        assertEquals(listOf(false, true), filamentEngine.trimCalls)

        // Simulate in-place backend swap where new engine registers before old engine disposes.
        registry.register(glesEngine)
        registry.unregister(filamentEngine)
        assertTrue("Unregistering old engine must not clobber newly registered engine", registry.dispatchTrimMemory(aggressive = true))
        assertEquals(listOf(true), glesEngine.trimCalls)

        // Disposing active engine clears the registry cleanly.
        registry.unregister(glesEngine)
        assertNull(registry.current())
        assertFalse(registry.dispatchTrimMemory(aggressive = true))
    }

    @Test
    fun `activeRenderEngineRegistry dispatches MemoryTrimTier to lightweight RenderMemoryTrimmable`() {
        val registry = ActiveRenderEngineRegistry()
        val received = mutableListOf<app.linkpoint.viewer.MemoryTrimTier>()
        val trimmable = object : RenderMemoryTrimmable {
            override fun trimMemory(tier: app.linkpoint.viewer.MemoryTrimTier) {
                received += tier
            }
        }

        registry.register(trimmable)
        assertTrue(registry.dispatchTrimMemory(app.linkpoint.viewer.MemoryTrimTier.MODERATE))
        assertTrue(registry.dispatchTrimMemory(app.linkpoint.viewer.MemoryTrimTier.AGGRESSIVE))
        assertEquals(
            listOf(app.linkpoint.viewer.MemoryTrimTier.MODERATE, app.linkpoint.viewer.MemoryTrimTier.AGGRESSIVE),
            received,
        )
        assertFalse(
            "Lightweight RenderMemoryTrimmable should ignore SL-only invalidateGpuCaches",
            registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = true),
        )

        registry.unregister(trimmable)
        assertFalse(registry.dispatchTrimMemory(app.linkpoint.viewer.MemoryTrimTier.NORMAL))
    }

    @Test
    fun `pendingGpuCacheFlushSignal coalesces texture and geometry bits and supports clear`() {
        val signal = PendingGpuCacheFlushSignal()
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        // No-op request must leave signal idle.
        signal.request(flushTextures = false, flushGeometry = false, flushMedia = false)
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        // Back-to-back Settings clears (textures then meshes) must OR-coalesce without losing either flag.
        signal.request(flushTextures = true, flushGeometry = false)
        signal.request(flushTextures = false, flushGeometry = true)
        assertTrue(signal.isPending)
        val coalesced = signal.consume()
        assertEquals(
            PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = true, flushMedia = false),
            coalesced,
        )
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        // Back-to-back clears involving FLUSH_MEDIA must OR-coalesce with texture and geometry bits.
        signal.request(flushTextures = true, flushGeometry = false, flushMedia = true)
        signal.request(flushTextures = false, flushGeometry = true, flushMedia = false)
        assertTrue(signal.isPending)
        assertEquals(
            PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = true, flushMedia = true),
            signal.consume(),
        )
        assertFalse(signal.isPending)

        // Media-only flush must activate the signal without setting texture or geometry bits.
        signal.request(flushTextures = false, flushGeometry = false, flushMedia = true)
        assertTrue(signal.isPending)
        assertEquals(
            PendingGpuCacheFlushSignal.Request(flushTextures = false, flushGeometry = false, flushMedia = true),
            signal.consume(),
        )
        assertFalse(signal.isPending)

        // Single-flag requests stay scoped.
        signal.request(flushTextures = true, flushGeometry = false)
        assertEquals(
            PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = false),
            signal.consume(),
        )

        // Context loss clear drops pending work.
        signal.request(flushTextures = true, flushGeometry = true, flushMedia = true)
        assertTrue(signal.isPending)
        signal.clear()
        assertFalse(signal.isPending)
        assertNull(signal.consume())
    }

    @Test
    fun `activeRenderEngineRegistry forwards invalidateGpuCaches cleanly`() {
        val registry = ActiveRenderEngineRegistry()
        assertFalse(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = true))

        val filamentEngine = RecordingRenderEngine(RenderEngineBackend.FILAMENT)
        val glesEngine = RecordingRenderEngine(RenderEngineBackend.OPENGL_ES)

        registry.register(filamentEngine)
        assertFalse(registry.dispatchInvalidateGpuCaches(flushTextures = false, flushGeometry = false, flushMedia = false))
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false))
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = false, flushGeometry = true))
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = false, flushGeometry = false, flushMedia = true))
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false, flushMedia = true))
        assertEquals(
            listOf(
                PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = false),
                PendingGpuCacheFlushSignal.Request(flushTextures = false, flushGeometry = true, flushMedia = false),
                PendingGpuCacheFlushSignal.Request(flushTextures = false, flushGeometry = false, flushMedia = true),
                PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = true),
            ),
            filamentEngine.flushCalls,
        )

        registry.register(glesEngine)
        registry.unregister(filamentEngine)
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = true, flushMedia = true))
        assertEquals(
            listOf(PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = true, flushMedia = true)),
            glesEngine.flushCalls,
        )

        registry.unregister(glesEngine)
        assertFalse(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = true))
    }

    @Test
    fun `texture-only GPU cache flush requests preserve flushGeometry false across coalescing and backends`() {
        val signal = PendingGpuCacheFlushSignal()
        signal.request(flushTextures = true, flushGeometry = false)
        signal.request(flushTextures = true, flushGeometry = false)
        assertEquals(
            PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = false),
            signal.consume(),
        )
        assertFalse(signal.isPending)

        val registry = ActiveRenderEngineRegistry()
        val filamentEngine = RecordingRenderEngine(RenderEngineBackend.FILAMENT)
        val glesEngine = RecordingRenderEngine(RenderEngineBackend.OPENGL_ES)

        registry.register(filamentEngine)
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false))
        assertEquals(
            listOf(PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = false)),
            filamentEngine.flushCalls,
        )

        registry.register(glesEngine)
        registry.unregister(filamentEngine)
        assertTrue(registry.dispatchInvalidateGpuCaches(flushTextures = true, flushGeometry = false))
        assertEquals(
            listOf(PendingGpuCacheFlushSignal.Request(flushTextures = true, flushGeometry = false, flushMedia = false)),
            glesEngine.flushCalls,
        )
        assertEquals(1, filamentEngine.flushCalls.size)
    }

    @Test
    fun `geometry flush clearing HUD slots before collectActiveFaces evicts HUD mesh and sculpt faces immediately`() {
        val meshCache = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = 10,
            maxEstimatedBytes = 10_000L,
            estimateFaceBytes = { it.bytes },
        )
        val sculptCache = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = 10,
            maxEstimatedBytes = 10_000L,
            estimateFaceBytes = { it.bytes },
        )
        val worldMeshFace = FakeGpuFace("world-mesh", 1024L)
        val hudMeshFace = FakeGpuFace("hud-mesh", 1024L)
        val hudSculptFace = FakeGpuFace("hud-sculpt", 1024L)

        meshCache["world"] = listOf(worldMeshFace)
        meshCache["hud"] = listOf(hudMeshFace)
        sculptCache["hud-sculpt"] = listOf(hudSculptFace)

        val hudActiveFaces = identitySetOf(hudMeshFace, hudSculptFace)

        meshCache.evictAll()
        sculptCache.evictAll()

        // Without clearing HUD slots first, active HUD faces shield HUD geometry from sweepPending.
        assertEquals(1, meshCache.sweepPending(hudActiveFaces) { it.destroy() })
        assertEquals(0, sculptCache.sweepPending(hudActiveFaces) { it.destroy() })
        assertEquals(1, worldMeshFace.destroyCount)
        assertEquals(0, hudMeshFace.destroyCount)
        assertEquals(0, hudSculptFace.destroyCount)

        // Once HUD slots are cleared (clearAllSlots / clearMembers) before collecting active faces,
        // both HUD mesh and HUD sculpt faces are immediately destroyed.
        hudActiveFaces.clear()
        assertEquals(1, meshCache.sweepPending(hudActiveFaces) { it.destroy() })
        assertEquals(1, sculptCache.sweepPending(hudActiveFaces) { it.destroy() })
        assertEquals(1, hudMeshFace.destroyCount)
        assertEquals(1, hudSculptFace.destroyCount)
        assertEquals(0, meshCache.pendingRetirementCount)
        assertEquals(0, sculptCache.pendingRetirementCount)
    }

    // ---- 4. Before-and-after 5,000-entry multi-region benchmark --------------------------------

    @Test
    fun `benchmark 5000-entry multi-region simulation bounds retained entries and uniform sweep iterations`() {
        val regions = 5
        val objectsPerRegion = 1_000 // 5,000 total unique entries across 5 regions
        val activePerRegion = 120

        // Baseline (unbounded HashMap): retains every geometry and material across all regions.
        val unboundedGeometry = HashMap<String, List<FakeGpuFace>>()
        val unboundedMaterials = HashMap<String, FakeMaterialInstance>()

        // Bounded LRU caches with region-change eviction & trim.
        val boundedGeometry = BoundedGpuGeometryCache<String, FakeGpuFace>(
            maxEntries = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES,
            maxEstimatedBytes = BoundedGpuGeometryCache.DEFAULT_MAX_MESH_BYTES,
            estimateFaceBytes = { it.bytes },
        )
        val retiredMaterials: MutableSet<FakeMaterialInstance> = Collections.newSetFromMap(IdentityHashMap())
        val boundedMaterials = BoundedMaterialCache<String, FakeMaterialInstance>(
            maxEntries = Materials.DEFAULT_MAX_LIT_INSTANCES,
        ) { _, evicted -> retiredMaterials.add(evicted) }

        var nextHandle = 1L
        var activeFaces: MutableSet<FakeGpuFace> = Collections.newSetFromMap(IdentityHashMap())
        var activeMaterialHandles: MutableSet<Long> = HashSet()

        for (r in 0 until regions) {
            // Simulate region teleport: previous region objects detach, active set resets.
            activeFaces = Collections.newSetFromMap(IdentityHashMap())
            activeMaterialHandles = HashSet()
            if (r > 0) {
                boundedGeometry.trim(aggressive = true, activeFaces = activeFaces)
                boundedGeometry.sweepPending(activeFaces) { it.destroy() }
                boundedMaterials.evictAll()
                MaterialRetirementLogic.reclaimUnused(
                    retired = retiredMaterials,
                    activeNativeObjects = activeMaterialHandles,
                    nativeObjectOf = { it.nativeHandle },
                    onDestroy = {
                        it.nativeHandle = 0L
                        true
                    },
                )
            }

            for (i in 0 until objectsPerRegion) {
                val key = "r$r:obj$i"
                val face = FakeGpuFace(key, bytes = 8_192L)
                val mat = FakeMaterialInstance(key, blend = (i % 4 == 0), nativeHandle = nextHandle++)

                unboundedGeometry[key] = listOf(face)
                unboundedMaterials[key] = mat

                boundedGeometry[key] = listOf(FakeGpuFace(key, bytes = 8_192L))
                val cachedMat = boundedMaterials.getOrPut(key) {
                    FakeMaterialInstance(key, blend = (i % 4 == 0), nativeHandle = nextHandle++)
                }

                // Only the final activePerRegion objects in the region remain visible in frustum.
                if (i >= objectsPerRegion - activePerRegion) {
                    boundedGeometry[key]?.let { activeFaces.addAll(it) }
                    activeMaterialHandles.add(cachedMat.nativeHandle)
                }
            }

            // Periodic end-of-sync reclamation sweep.
            boundedGeometry.sweepPending(activeFaces) { it.destroy() }
            MaterialRetirementLogic.reclaimUnused(
                retired = retiredMaterials,
                activeNativeObjects = activeMaterialHandles,
                nativeObjectOf = { it.nativeHandle },
                onDestroy = {
                    it.nativeHandle = 0L
                    true
                },
            )
        }

        // Simulate Android onTrimMemory(aggressive = false) while standing in final region.
        boundedGeometry.trim(aggressive = false, activeFaces = activeFaces)
        boundedGeometry.sweepPending(activeFaces) { it.destroy() }
        boundedMaterials.evictOldestTo(boundedMaterials.maxEntries / 2)
        MaterialRetirementLogic.reclaimUnused(
            retired = retiredMaterials,
            activeNativeObjects = activeMaterialHandles,
            nativeObjectOf = { it.nativeHandle },
            onDestroy = {
                it.nativeHandle = 0L
                true
            },
        )

        val baselineGeometryEntries = unboundedGeometry.size
        val boundedGeometryEntries = boundedGeometry.size
        val baselineUniformSweeps = unboundedMaterials.size
        val boundedUniformSweeps = boundedMaterials.size + retiredMaterials.size

        println(
            "BENCHMARK 5000-entry multi-region: " +
                "geometry entries $baselineGeometryEntries -> $boundedGeometryEntries, " +
                "uniform sweep iterations $baselineUniformSweeps -> $boundedUniformSweeps",
        )

        assertEquals(5_000, baselineGeometryEntries)
        assertEquals(5_000, baselineUniformSweeps)
        assertTrue(
            "Bounded geometry entries ($boundedGeometryEntries) must stay <= ${BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES}",
            boundedGeometryEntries <= BoundedGpuGeometryCache.DEFAULT_MAX_MESH_ENTRIES,
        )
        assertTrue(
            "Bounded material entries (${boundedMaterials.size}) must stay <= ${Materials.DEFAULT_MAX_LIT_INSTANCES}",
            boundedMaterials.size <= Materials.DEFAULT_MAX_LIT_INSTANCES,
        )
        assertTrue(
            "Uniform sweep iterations ($boundedUniformSweeps) must be < 15% of unbounded baseline ($baselineUniformSweeps)",
            boundedUniformSweeps * 100 < baselineUniformSweeps * 15,
        )
    }

    // ---- 5. Source wiring guardrails -----------------------------------------------------------

    @Test
    fun `renderers, materials, host, and worldScreen wire bounded caches and thread-safe trim hooks`() {
        val worldRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val glesRenderer = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val materials = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val hud = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/HudRenderer.kt")

        val pickingSupport = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedWorldPickingSupport.kt")

        assertTrue("WorldRenderer uses BoundedGpuGeometryCache", worldRenderer.contains("BoundedGpuGeometryCache<PrimCacheKey, GpuFace>"))
        assertTrue("WorldRenderer sweeps active HUD faces", worldRenderer.contains("hudRenderer.collectActiveFaces(active)"))
        assertTrue("HudRenderer exposes collectActiveFaces", hud.contains("fun collectActiveFaces("))
        assertTrue("WorldRenderer uses PendingTrimSignal", worldRenderer.contains("private val pendingTrim = PendingTrimSignal()"))
        assertTrue("WorldRenderer evicts inactive caches on region change", worldRenderer.contains("evictInactiveCachesOnRegionChange()"))
        assertTrue("WorldRenderer clears shared sculptFaceCache on trim/region change", worldRenderer.contains("pickingSupport.clearSculptFaceCache()"))

        assertTrue("GlesWorldRenderer uses BoundedGpuGeometryCache", glesRenderer.contains("BoundedGpuGeometryCache<PrimCacheKey, GlesMeshBuffer>"))
        assertTrue("SharedWorldPickingSupport bounds sculptFaceCache", pickingSupport.contains("sculptFaceCacheMaxEntries: Int = 64"))
        assertTrue("GlesWorldRenderer clears shared sculptFaceCache on trim/region change", glesRenderer.contains("pickingSupport.clearSculptFaceCache()"))
        assertTrue("GlesWorldRenderer uses PendingTrimSignal", glesRenderer.contains("private val pendingTrim = PendingTrimSignal()"))
        assertTrue("GlesWorldRenderer evicts inactive caches on region change", glesRenderer.contains("evictInactiveCachesOnRegionChange()"))

        assertTrue("Materials uses BoundedMaterialCache", materials.contains("BoundedMaterialCache<UnlitMaterialKey, MaterialInstance>"))
        assertTrue("Materials exposes trimCaches", materials.contains("fun trimCaches(aggressive: Boolean)"))

        assertTrue("ViewerHost registers active render engine", host.contains("fun registerActiveRenderEngine(engine: WorldRenderEngine)"))
        assertTrue("ViewerHost forwards trimMemory to active engine", host.contains("activeRenderEngineRegistry.dispatchTrimMemory(tier)"))
        assertTrue(
            "ViewerHost flushes live GPU textures, geometry, and media on full cache clears and grid switches",
            host.contains("flushTextures = true,\n            flushGeometry = true,\n            flushMedia = true,"),
        )
        assertTrue(
            "ViewerHost flushes live GPU textures and media on TEXTURES bucket clear",
            Regex("""flushTextures = true,\s+flushGeometry = false,\s+flushMedia = true,""").containsMatchIn(host),
        )
        assertTrue(
            "ViewerHost flushes live GPU geometry on MESHES_ASSETS bucket clear",
            host.contains("activeRenderEngineRegistry.dispatchInvalidateGpuCaches(flushTextures = false, flushGeometry = true)"),
        )
        assertTrue(
            "WorldRenderer uses PendingGpuCacheFlushSignal and drains it on the render thread",
            worldRenderer.contains("private val pendingGpuCacheFlush = PendingGpuCacheFlushSignal()") &&
                worldRenderer.contains("drainPendingGpuCacheFlush()") &&
                worldRenderer.contains("gpuTextures.flushCachedTextures()") &&
                "gpuTextures.clearMediaTextures()" in worldRenderer,
        )
        assertTrue(
            "GlesWorldRenderer uses PendingGpuCacheFlushSignal, drains it on the GL thread, and clears on context loss",
            glesRenderer.contains("private val pendingGpuCacheFlush = PendingGpuCacheFlushSignal()") &&
                glesRenderer.contains("drainPendingGpuCacheFlush()") &&
                glesRenderer.contains("textures?.flushCachedTextures()") &&
                "textures?.clearMediaTextures()" in glesRenderer &&
                glesRenderer.contains("pendingGpuCacheFlush.clear()"),
        )
        assertTrue("WorldRenderer uses RenderThreadTrimDispatcher", worldRenderer.contains("RenderThreadTrimDispatcher("))
        assertTrue("WorldRenderer trims gpuTextures on drain", worldRenderer.contains("gpuTextures.trimMemory(tier"))
        assertTrue(
            "WorldRenderer bounds Filament flushes on stopped trim and teardown, has no zero-argument flushAndWait(), and gates textureDestroyer.flushAll() on flush success",
            "engine.flushAndWait(" in worldRenderer &&
                "engine.flushAndWait()" !in worldRenderer &&
                "flushStoppedTrimTexturesBounded(" in worldRenderer &&
                "textureDestroyer.flushAll()" in worldRenderer,
        )
        assertTrue("WorldRenderer cancels pending trim callbacks on destroy", worldRenderer.contains("trimDispatcher.cancel()"))
        assertTrue("GlesWorldRenderer uses RenderThreadTrimDispatcher", glesRenderer.contains("RenderThreadTrimDispatcher("))
        assertTrue("GlesWorldRenderer trims GLES textures on drain", glesRenderer.contains("textures?.trimMemory(tier"))
        assertTrue("GlesWorldRenderer binds offscreen pbuffer on stopped trim", glesRenderer.contains("glContext.makeCurrentOffscreenStatus()"))
        assertTrue("GlesWorldRenderer cancels pending trim callbacks on destroy", glesRenderer.contains("trimDispatcher.cancel()"))
        assertTrue("WorldScreen registers renderer with host", worldScreen.contains("host.registerActiveRenderEngine(renderer)"))
        assertTrue("WorldScreen unregisters renderer on dispose", worldScreen.contains("host.unregisterActiveRenderEngine(renderer)"))
    }

    @Test
    fun `world renderer main thread flush timeouts stay well below Android ANR window`() {
        assertTrue(
            "Stopped-trim flush timeout should be within 500 ms..1.2 s",
            WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS in 500_000_000L..1_200_000_000L,
        )
        assertEquals(
            "Destroy flush timeout should match SwapChainLifecycleCoordinator surface destroy budget",
            SwapChainLifecycleCoordinator.DEFAULT_SURFACE_DESTROY_FLUSH_TIMEOUT_NS,
            WORLD_DESTROY_FLUSH_TIMEOUT_NS,
        )
        assertTrue(
            "Destroy flush timeout must stay well below Android's 5 s input ANR threshold",
            WORLD_DESTROY_FLUSH_TIMEOUT_NS < 5_000_000_000L,
        )
    }

    @Test
    fun `flushStoppedTrimTexturesBounded flushes deferred textures only when bounded flush succeeds`() {
        val destroyedTextures = mutableListOf<String>()
        val queue = DeferredTextureDestroyQueue<String>(
            frameDelay = 3,
            isAlive = { true },
            destroy = { destroyedTextures += it },
        )
        val _ = queue.enqueue("tex-1")
        val _ = queue.enqueue("tex-2")

        var observedTimeoutNs = -1L
        var loggedTimeoutNs = -1L
        val timedOutResult = flushStoppedTrimTexturesBounded(
            timeoutNanos = WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS,
            flushAndWait = { timeoutNs ->
                observedTimeoutNs = timeoutNs
                false
            },
            flushAllTextures = { val _ = queue.flushAll() },
            onTimeout = { loggedTimeoutNs = it },
        )

        assertFalse("Timed-out stopped-trim flush should return false", timedOutResult)
        assertEquals(WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS, observedTimeoutNs)
        assertEquals(WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS, loggedTimeoutNs)
        assertEquals("Retired textures must stay queued when stopped-trim flush times out", 2, queue.pendingCount)
        assertTrue("No texture may be destroyed when stopped-trim flush times out", destroyedTextures.isEmpty())

        var successTimeoutLogged = false
        val successResult = flushStoppedTrimTexturesBounded(
            timeoutNanos = WORLD_STOPPED_TRIM_FLUSH_TIMEOUT_NS,
            flushAndWait = { true },
            flushAllTextures = { val _ = queue.flushAll() },
            onTimeout = { successTimeoutLogged = true },
        )

        assertTrue("Successful stopped-trim flush should return true", successResult)
        assertFalse("Successful flush should not log a timeout warning", successTimeoutLogged)
        assertEquals("Deferred texture queue should drain once bounded flush succeeds", 0, queue.pendingCount)
        assertEquals(listOf("tex-1", "tex-2"), destroyedTextures)
    }

    @Test
    fun `flushFilamentEngineBounded logs timeout on destroy without preventing teardown`() {
        var observedTimeoutNs = -1L
        var loggedTimeoutNs = -1L
        val flushed = flushFilamentEngineBounded(
            timeoutNanos = WORLD_DESTROY_FLUSH_TIMEOUT_NS,
            flushAndWait = { timeoutNs ->
                observedTimeoutNs = timeoutNs
                false
            },
            onTimeout = { loggedTimeoutNs = it },
        )

        assertFalse(flushed)
        assertEquals(WORLD_DESTROY_FLUSH_TIMEOUT_NS, observedTimeoutNs)
        assertEquals(WORLD_DESTROY_FLUSH_TIMEOUT_NS, loggedTimeoutNs)

        var loggedOnSuccess = false
        assertTrue(
            flushFilamentEngineBounded(
                timeoutNanos = WORLD_DESTROY_FLUSH_TIMEOUT_NS,
                flushAndWait = { true },
                onTimeout = { loggedOnSuccess = true },
            ),
        )
        assertFalse(loggedOnSuccess)
    }
}
