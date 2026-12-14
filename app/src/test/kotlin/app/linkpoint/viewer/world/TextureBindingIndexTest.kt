package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Complexity, correctness, and microbenchmark regression tests for [TextureBindingIndexLogic]
 * (bidirectional `textureBindings` / `instanceTextures` index in [Materials]).
 */
class TextureBindingIndexTest {

    private class FakeTexture(val label: String)

    private class FakeMaterialInstance(
        val id: Int,
        var nativeHandle: Long = id.toLong() + 1L,
    ) {
        val boundParams = LinkedHashMap<String, FakeTexture>()
        val useFlags = LinkedHashMap<String, Float>()
    }

    private data class FakeSlot(
        val instance: FakeMaterialInstance,
        val cacheKey: String,
        val textureParam: String,
        val useFlagParam: String?,
    )

    /**
     * [MutableMap] wrapper backed by [IdentityHashMap] that records every key visited via [get]
     * or [remove] so complexity tests can assert exact texture-entry visitation counts.
     */
    private class CountingIdentityMap<K, V> : MutableMap<K, V> {
        private val delegate = IdentityHashMap<K, V>()
        val visitedGetKeys: MutableList<K> = ArrayList()
        val distinctVisitedGetKeys: MutableSet<K> = Collections.newSetFromMap(IdentityHashMap())

        fun resetCounters() {
            visitedGetKeys.clear()
            distinctVisitedGetKeys.clear()
        }

        override val size: Int get() = delegate.size
        override fun isEmpty(): Boolean = delegate.isEmpty()
        override fun containsKey(key: K): Boolean = delegate.containsKey(key)
        override fun containsValue(value: V): Boolean = delegate.containsValue(value)
        override operator fun get(key: K): V? {
            visitedGetKeys.add(key)
            distinctVisitedGetKeys.add(key)
            return delegate[key]
        }

        override val keys: MutableSet<K> get() = delegate.keys
        override val values: MutableCollection<V> get() = delegate.values
        override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = delegate.entries
        override fun put(key: K, value: V): V? = delegate.put(key, value)
        override fun remove(key: K): V? = delegate.remove(key)
        override fun putAll(from: Map<out K, V>) = delegate.putAll(from)
        override fun clear() = delegate.clear()
    }

    private fun <T> identitySetOf(vararg items: T): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap<T, Boolean>()).apply {
        for (item in items) add(item)
    }

    // ---- 1. Complexity regression tests ---------------------------------------------------------

    @Test
    fun `reclaiming 16 instances out of 2000 tracked textures visits only their bound textures`() {
        val textureBindings = CountingIdentityMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()

        val textures = Array(2_000) { i -> FakeTexture("tex_$i") }
        val instances = Array(2_000) { i -> FakeMaterialInstance(i) }

        for (i in 0 until 2_000) {
            TextureBindingIndexLogic.addBinding(
                textureBindings = textureBindings,
                instanceTextures = instanceTextures,
                texture = textures[i],
                instance = instances[i],
                slot = FakeSlot(instances[i], "k_$i", "uTexture", "uUseTexture"),
            )
        }
        textureBindings.resetCounters()

        val toReclaim = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>())
        val expectedVisited = Collections.newSetFromMap(IdentityHashMap<FakeTexture, Boolean>())
        for (i in 0 until 16) {
            val idx = i * 100
            toReclaim.add(instances[idx])
            expectedVisited.add(textures[idx])
        }

        var slotComparisons = 0
        TextureBindingIndexLogic.removeInstances(
            textureBindings = textureBindings,
            instanceTextures = instanceTextures,
            removedInstances = toReclaim,
            instanceOf = { slot ->
                slotComparisons++
                slot.instance
            },
        )

        assertEquals(
            "Only the 16 bound textures should be visited out of 2,000 tracked textures",
            16,
            textureBindings.visitedGetKeys.size,
        )
        assertEquals(expectedVisited, textureBindings.distinctVisitedGetKeys)
        assertEquals("Each of the 16 single-slot textures should perform 1 slot comparison", 16, slotComparisons)
        assertEquals(2_000 - 16, textureBindings.size)
        assertEquals(2_000 - 16, instanceTextures.size)
        for (tex in expectedVisited) {
            assertFalse("Reclaimed texture entry must be removed from textureBindings", textureBindings.containsKey(tex))
        }
        for (mi in toReclaim) {
            assertFalse("Reclaimed instance must be removed from instanceTextures", instanceTextures.containsKey(mi))
        }
    }

    @Test
    fun `reclaiming 500 instances sharing one texture scans that texture slot list only once`() {
        val textureBindings = CountingIdentityMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()

        val sharedTexture = FakeTexture("shared_atlas")
        val instances = Array(500) { i -> FakeMaterialInstance(i) }
        val toReclaim = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>())

        for (mi in instances) {
            TextureBindingIndexLogic.addBinding(
                textureBindings = textureBindings,
                instanceTextures = instanceTextures,
                texture = sharedTexture,
                instance = mi,
                slot = FakeSlot(mi, "k_${mi.id}", "uTexture", "uUseTexture"),
            )
            toReclaim.add(mi)
        }
        textureBindings.resetCounters()

        var slotComparisons = 0
        TextureBindingIndexLogic.removeInstances(
            textureBindings = textureBindings,
            instanceTextures = instanceTextures,
            removedInstances = toReclaim,
            instanceOf = { slot ->
                slotComparisons++
                slot.instance
            },
        )

        assertEquals("Shared texture must be visited exactly once", 1, textureBindings.visitedGetKeys.size)
        assertSame(sharedTexture, textureBindings.visitedGetKeys.single())
        assertEquals(
            "Shared texture slot list of 500 slots must be scanned once (500 comparisons, not 250,000)",
            500,
            slotComparisons,
        )
        assertTrue("textureBindings must be empty after reclaiming all 500 instances", textureBindings.isEmpty())
        assertTrue("instanceTextures must be empty after reclaiming all 500 instances", instanceTextures.isEmpty())
    }

    // ---- 2. Correctness regression tests --------------------------------------------------------

    @Test
    fun `onBeforeDestroyTexture with null replacement synchronizes both maps and removes empty lists`() {
        val textureBindings = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
        val white = FakeTexture("white")
        val oldTex = FakeTexture("evicted")
        val otherTex = FakeTexture("kept")

        val miOnlyOld = FakeMaterialInstance(1)
        val miOldAndOther = FakeMaterialInstance(2)

        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, oldTex, miOnlyOld, FakeSlot(miOnlyOld, "k1", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, oldTex, miOldAndOther, FakeSlot(miOldAndOther, "k2", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, otherTex, miOldAndOther, FakeSlot(miOldAndOther, "k2", "uNormalMap", "uUseNormalMap"))

        val slots = TextureBindingIndexLogic.removeTexture(textureBindings, instanceTextures, oldTex) { it.instance }
        val rebound = TextureRebindLogic.rebindSlots(
            slots = slots,
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.boundParams[slot.textureParam] = white
                slot.useFlagParam?.let { slot.instance.useFlags[it] = 0f }
            },
            trackReplacement = { error("No replacement expected") },
            retireSlot = {},
        )

        assertEquals(2, rebound)
        assertFalse(textureBindings.containsKey(oldTex))
        assertNull("Instance with no remaining textures must be removed from instanceTextures", instanceTextures[miOnlyOld])
        val remainingForMi2 = instanceTextures[miOldAndOther]
        assertEquals(1, remainingForMi2?.size)
        assertSame(otherTex, remainingForMi2?.single())
        assertSame(white, miOnlyOld.boundParams["uTexture"])
        assertEquals(0f, miOnlyOld.useFlags["uUseTexture"])
    }

    @Test
    fun `onBeforeDestroyTexture with validReplacement re-tracks replacement cleanly in both maps`() {
        val textureBindings = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
        val previewTex = FakeTexture("preview")
        val fullTex = FakeTexture("full")
        val normalTex = FakeTexture("normal")
        val mi = FakeMaterialInstance(1)

        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, previewTex, mi, FakeSlot(mi, "k1", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, normalTex, mi, FakeSlot(mi, "k1", "uNormalMap", "uUseNormalMap"))

        val slots = TextureBindingIndexLogic.removeTexture(textureBindings, instanceTextures, previewTex) { it.instance }
        val rebound = TextureRebindLogic.rebindSlots(
            slots = slots,
            hasReplacement = true,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot -> slot.instance.boundParams[slot.textureParam] = fullTex },
            trackReplacement = { slot ->
                TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, fullTex, slot.instance, slot)
            },
            retireSlot = {},
        )

        assertEquals(1, rebound)
        assertFalse(textureBindings.containsKey(previewTex))
        assertEquals(1, textureBindings[fullTex]?.size)
        assertEquals(1, textureBindings[normalTex]?.size)
        val tracked = instanceTextures[mi]!!
        assertEquals(2, tracked.size)
        assertTrue(tracked.any { it === fullTex })
        assertTrue(tracked.any { it === normalTex })
        assertFalse(tracked.any { it === previewTex })

        // Destroying fullTex subsequently must cleanly remove it from both maps as well.
        val secondSlots = TextureBindingIndexLogic.removeTexture(textureBindings, instanceTextures, fullTex) { it.instance }
        assertEquals(1, secondSlots?.size)
        assertFalse(textureBindings.containsKey(fullTex))
        assertEquals(1, instanceTextures[mi]?.size)
        assertSame(normalTex, instanceTextures[mi]?.single())
    }

    @Test
    fun `duplicate texture bindings on one instance deduplicate reverse index and clean completely`() {
        val textureBindings = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
        val sharedTex = FakeTexture("shared_pbr")
        val replacementTex = FakeTexture("shared_pbr_full")
        val mi1 = FakeMaterialInstance(1)
        val mi2 = FakeMaterialInstance(2)

        // Bind sharedTex to 3 different sampler parameters on mi1, and 2 on mi2.
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, sharedTex, mi1, FakeSlot(mi1, "k1", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, sharedTex, mi1, FakeSlot(mi1, "k1", "uNormalMap", "uUseNormalMap"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, sharedTex, mi1, FakeSlot(mi1, "k1", "uEmissiveMap", "uUseEmissiveMap"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, sharedTex, mi2, FakeSlot(mi2, "k2", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, sharedTex, mi2, FakeSlot(mi2, "k2", "uEmissiveMap", "uUseEmissiveMap"))

        assertEquals("instanceTextures must deduplicate by reference identity", 1, instanceTextures[mi1]?.size)
        assertEquals(1, instanceTextures[mi2]?.size)
        assertEquals(5, textureBindings[sharedTex]?.size)

        // Reclaim mi1 -> all 3 slots for mi1 must vanish while mi2's 2 slots stay intact.
        TextureBindingIndexLogic.removeInstances(textureBindings, instanceTextures, identitySetOf(mi1)) { it.instance }
        assertNull(instanceTextures[mi1])
        assertEquals(2, textureBindings[sharedTex]?.size)
        assertTrue(textureBindings[sharedTex]!!.all { it.instance === mi2 })

        // Destroy sharedTex with valid replacement -> mi2 gets 2 slots on replacementTex and 1 entry in instanceTextures.
        val slots = TextureBindingIndexLogic.removeTexture(textureBindings, instanceTextures, sharedTex) { it.instance }
        assertEquals(2, slots?.size)
        assertNull("All references to sharedTex on mi2 must be removed before trackReplacement", instanceTextures[mi2])
        TextureRebindLogic.rebindSlots(
            slots = slots,
            hasReplacement = true,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = {},
            trackReplacement = { slot ->
                TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, replacementTex, slot.instance, slot)
            },
            retireSlot = {},
        )
        assertEquals(2, textureBindings[replacementTex]?.size)
        assertEquals("Replacement must also be deduplicated in instanceTextures", 1, instanceTextures[mi2]?.size)
        assertSame(replacementTex, instanceTextures[mi2]?.single())
    }

    @Test
    fun `failed destroy preserves retired instance in both textureBindings and instanceTextures`() {
        val textureBindings = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
        val tex = FakeTexture("tex_still_bound")
        val mi = FakeMaterialInstance(1, nativeHandle = 99L)
        val retired = identitySetOf(mi)

        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, tex, mi, FakeSlot(mi, "k1", "uTexture", "uUseTexture"))

        // Pass 1: onDestroy returns false (Filament reports instance still bound to a renderable).
        val removedPass1 = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>())
        val reclaimedPass1 = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = emptySet(),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = { removedPass1.add(it) },
            onDestroy = { false },
        )
        TextureBindingIndexLogic.removeInstances(textureBindings, instanceTextures, removedPass1) { it.instance }

        assertEquals(0, reclaimedPass1)
        assertTrue("Instance must remain retired after failed destroy", mi in retired)
        assertEquals("Instance must remain in textureBindings after failed destroy", 1, textureBindings[tex]?.size)
        assertEquals("Instance must remain in instanceTextures after failed destroy", 1, instanceTextures[mi]?.size)

        // Pass 2: instance detached and onDestroy succeeds -> cleaned from all structures.
        val removedPass2 = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>())
        val reclaimedPass2 = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = emptySet(),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = { removedPass2.add(it) },
            onDestroy = {
                it.nativeHandle = 0L
                true
            },
        )
        TextureBindingIndexLogic.removeInstances(textureBindings, instanceTextures, removedPass2) { it.instance }

        assertEquals(1, reclaimedPass2)
        assertTrue(retired.isEmpty())
        assertTrue(textureBindings.isEmpty())
        assertTrue(instanceTextures.isEmpty())
    }

    @Test
    fun `clear empties both textureBindings and instanceTextures`() {
        val textureBindings = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
        val instanceTextures = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
        val tex = FakeTexture("t")
        val mi = FakeMaterialInstance(1)

        TextureBindingIndexLogic.addBinding(textureBindings, instanceTextures, tex, mi, FakeSlot(mi, "k", "uTexture", "uUseTexture"))
        TextureBindingIndexLogic.clear(textureBindings, instanceTextures)

        assertTrue(textureBindings.isEmpty())
        assertTrue(instanceTextures.isEmpty())
    }

    // ---- 3. Before-and-after microbenchmark (1,536 instances × 4 slots) -------------------------

    @Test
    fun `benchmark full-batch 1536 instances and periodic 16-instance reclamation versus quadratic baseline`() {
        val instanceCount =
            Materials.DEFAULT_MAX_UNLIT_INSTANCES +
                Materials.DEFAULT_MAX_LIT_INSTANCES +
                Materials.DEFAULT_MAX_LIT_MASKED_INSTANCES +
                Materials.DEFAULT_MAX_LIT_BLEND_INSTANCES
        assertEquals(1_536, instanceCount)

        // Realistic texture mix: 64 shared atlas/environment textures + 1 unique texture per instance (4 slots/instance).
        val sharedTextures = Array(64) { i -> FakeTexture("shared_$i") }
        val uniqueTextures = Array(instanceCount) { i -> FakeTexture("unique_$i") }
        val instances = Array(instanceCount) { i -> FakeMaterialInstance(i) }

        fun populate(): Pair<IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>, IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>> {
            val tb = IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>()
            val it = IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>()
            for (i in 0 until instanceCount) {
                val mi = instances[i]
                val baseTex = uniqueTextures[i]
                val normalTex = sharedTextures[i % sharedTextures.size]
                val mrTex = sharedTextures[(i * 7 + 3) % sharedTextures.size]
                val emissiveTex = sharedTextures[(i * 13 + 5) % sharedTextures.size]
                TextureBindingIndexLogic.addBinding(tb, it, baseTex, mi, FakeSlot(mi, "k_$i", "uTexture", "uUseTexture"))
                TextureBindingIndexLogic.addBinding(tb, it, normalTex, mi, FakeSlot(mi, "k_$i", "uNormalMap", "uUseNormalMap"))
                TextureBindingIndexLogic.addBinding(tb, it, mrTex, mi, FakeSlot(mi, "k_$i", "uMetallicRoughnessMap", "uUseMetallicRoughnessMap"))
                TextureBindingIndexLogic.addBinding(tb, it, emissiveTex, mi, FakeSlot(mi, "k_$i", "uEmissiveMap", "uUseEmissiveMap"))
            }
            return tb to it
        }

        fun runBaseline(
            textureBindings: IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>,
            removed: List<FakeMaterialInstance>,
        ): Pair<Long, Long> {
            var comparisons = 0L
            val startNs = System.nanoTime()
            for (mi in removed) {
                val tbIt = textureBindings.entries.iterator()
                while (tbIt.hasNext()) {
                    val entry = tbIt.next()
                    entry.value.removeAll { slot ->
                        comparisons++
                        slot.instance === mi
                    }
                    if (entry.value.isEmpty()) tbIt.remove()
                }
            }
            val elapsedNs = System.nanoTime() - startNs
            return elapsedNs to comparisons
        }

        fun runIndexed(
            textureBindings: IdentityHashMap<FakeTexture, ArrayList<FakeSlot>>,
            instanceTextures: IdentityHashMap<FakeMaterialInstance, ArrayList<FakeTexture>>,
            removed: Set<FakeMaterialInstance>,
        ): Pair<Long, Long> {
            var comparisons = 0L
            val startNs = System.nanoTime()
            TextureBindingIndexLogic.removeInstances(
                textureBindings = textureBindings,
                instanceTextures = instanceTextures,
                removedInstances = removed,
                instanceOf = { slot ->
                    comparisons++
                    slot.instance
                },
            )
            val elapsedNs = System.nanoTime() - startNs
            return elapsedNs to comparisons
        }

        // Warmup JVM JIT with a small run before measuring.
        run {
            val (tbWarmBase, _) = populate()
            val _ = runBaseline(tbWarmBase, instances.take(16))
            val (tbWarmIdx, itWarmIdx) = populate()
            val _ = runIndexed(tbWarmIdx, itWarmIdx, identitySetOf(*instances.take(16).toTypedArray()))
        }

        // --- Scenario A: Full-batch reclamation of all 1,536 instances ---
        val allRemovedList = instances.toList()
        val allRemovedSet = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>()).apply {
            addAll(allRemovedList)
        }
        val (baseFullTb, _) = populate()
        val (baseFullNs, baseFullComparisons) = runBaseline(baseFullTb, allRemovedList)

        val (idxFullTb, idxFullIt) = populate()
        val (idxFullNs, idxFullComparisons) = runIndexed(idxFullTb, idxFullIt, allRemovedSet)

        assertTrue("Baseline full-batch must leave textureBindings empty", baseFullTb.isEmpty())
        assertTrue("Indexed full-batch must leave textureBindings empty", idxFullTb.isEmpty())
        assertTrue("Indexed full-batch must leave instanceTextures empty", idxFullIt.isEmpty())
        assertEquals(
            "Indexed full-batch must check each of the 6,144 slots exactly once",
            instanceCount.toLong() * 4L,
            idxFullComparisons,
        )
        assertTrue(
            "Baseline full-batch should be quadratic (>1,000,000 comparisons), was $baseFullComparisons",
            baseFullComparisons > 1_000_000L,
        )

        // --- Scenario B: Periodic 16-instance reclamation ---
        val periodicRemovedList = instances.take(16)
        val periodicRemovedSet = Collections.newSetFromMap(IdentityHashMap<FakeMaterialInstance, Boolean>()).apply {
            addAll(periodicRemovedList)
        }
        val (basePeriodicTb, _) = populate()
        val (basePeriodicNs, basePeriodicComparisons) = runBaseline(basePeriodicTb, periodicRemovedList)

        val (idxPeriodicTb, idxPeriodicIt) = populate()
        val (idxPeriodicNs, idxPeriodicComparisons) = runIndexed(idxPeriodicTb, idxPeriodicIt, periodicRemovedSet)

        assertEquals("Both implementations must leave identical textureBindings entry count", basePeriodicTb.size, idxPeriodicTb.size)
        assertEquals(instanceCount - 16, idxPeriodicIt.size)
        for ((tex, baseSlots) in basePeriodicTb) {
            val idxSlots = idxPeriodicTb[tex]
            assertEquals("Slot count mismatch for ${tex.label}", baseSlots.size, idxSlots?.size)
        }
        assertTrue(
            "Indexed periodic reclamation ($idxPeriodicComparisons comparisons) must be far smaller than baseline ($basePeriodicComparisons)",
            idxPeriodicComparisons * 10L < basePeriodicComparisons,
        )

        println(
            String.format(
                Locale.US,
                "BENCHMARK full_batch(n=%d): baseline=%.3f ms (%d comparisons) vs indexed=%.3f ms (%d comparisons) [%.1fx fewer comparisons]",
                instanceCount,
                baseFullNs / 1_000_000.0,
                baseFullComparisons,
                idxFullNs / 1_000_000.0,
                idxFullComparisons,
                baseFullComparisons.toDouble() / idxFullComparisons.toDouble(),
            ),
        )
        println(
            String.format(
                Locale.US,
                "BENCHMARK periodic_16(n=%d): baseline=%.3f ms (%d comparisons) vs indexed=%.3f ms (%d comparisons) [%.1fx fewer comparisons]",
                instanceCount,
                basePeriodicNs / 1_000_000.0,
                basePeriodicComparisons,
                idxPeriodicNs / 1_000_000.0,
                idxPeriodicComparisons,
                basePeriodicComparisons.toDouble() / idxPeriodicComparisons.toDouble(),
            ),
        )
    }
}
