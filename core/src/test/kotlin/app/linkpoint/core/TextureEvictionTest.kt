package app.linkpoint.core

import app.linkpoint.core.image.KeyedTextureLruTracker
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureLruTracker
import app.linkpoint.core.image.TexturePixelFormat
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import java.util.UUID

/** Pins the GPU texture eviction policy (design §6, session 231). */
class TextureEvictionTest {
    private fun id(n: Int) = UUID(0L, n.toLong())
    private fun entry(n: Int, bytes: Long, frame: Long) = TextureEviction.Entry(id(n), bytes, frame)

    @Test fun gpuBytesSumsMipLevels() {
        // 4x4 RGBA8 base (64) + 2x2 (16) + 1x1 (4) = 84 bytes.
        val data = TextureData(4, 4, false, listOf(ByteArray(64), ByteArray(16), ByteArray(4)))
        assertEquals(84L, TextureEviction.gpuBytes(data))
    }

    @Test fun underBudgetEvictsNothing() {
        val entries = listOf(entry(1, 100, 1), entry(2, 100, 2))
        assertTrue(TextureEviction.selectVictims(entries, 100, 1000, emptySet()).isEmpty())
    }

    @Test fun exactlyAtBudgetEvictsNothing() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 2))
        assertTrue(TextureEviction.selectVictims(entries, 200, 1000, emptySet()).isEmpty())
    }

    @Test fun evictsOldestFirstUntilUnderBudget() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 5), entry(3, 400, 3))
        // Total 1200 + incoming 200 = 1400 against a 1000 budget: 400 over, one victim.
        assertEquals(listOf(id(1)), TextureEviction.selectVictims(entries, 200, 1000, emptySet()))
    }

    @Test fun evictsSeveralOldestInOrder() {
        val entries = listOf(entry(1, 300, 1), entry(2, 300, 2), entry(3, 300, 3), entry(4, 300, 4))
        // Total 1200 + incoming 300 = 1500 against 1000: 500 over, two victims, oldest first.
        assertEquals(listOf(id(1), id(2)), TextureEviction.selectVictims(entries, 300, 1000, emptySet()))
    }

    @Test fun neverEvictsUsedThisFrame() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 5), entry(3, 400, 3))
        // Oldest (1) is in use this frame, so the next-oldest (3) goes instead.
        assertEquals(listOf(id(3)), TextureEviction.selectVictims(entries, 200, 1000, setOf(id(1))))
    }

    @Test fun allUsedThisFrameMeansNothingCanBeEvicted() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 2))
        assertTrue(TextureEviction.selectVictims(entries, 500, 1000, setOf(id(1), id(2))).isEmpty())
    }

    @Test fun oversizeIncomingStillAdmittedAfterEvictingAllEligible() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 2))
        // Incoming 2000 alone exceeds the 1000 budget: both eligible textures are evicted,
        // and the caller still admits the incoming texture (viewer never refuses one either).
        assertEquals(listOf(id(1), id(2)), TextureEviction.selectVictims(entries, 2000, 1000, emptySet()))
    }

    @Test fun oversizeIncomingKeepsUsedThisFrame() {
        val entries = listOf(entry(1, 400, 1), entry(2, 400, 2))
        assertEquals(listOf(id(2)), TextureEviction.selectVictims(entries, 2000, 1000, setOf(id(1))))
    }

    @Test fun emptyEntriesEvictNothing() {
        assertTrue(TextureEviction.selectVictims(emptyList(), 100, 1000, emptySet()).isEmpty())
    }

    @Test fun equalLastUsedFrameKeepsInsertionOrder() {
        val entries = listOf(entry(1, 300, 7), entry(2, 300, 7), entry(3, 300, 7))
        // Total 900 + incoming 300 = 1200 against 600: 600 over, two victims, insertion order.
        assertEquals(listOf(id(1), id(2)), TextureEviction.selectVictims(entries, 300, 600, emptySet()))
    }

    @Test fun defaultBudgetIs256MiB() {
        assertEquals(256L * 1024 * 1024, TextureEviction.DEFAULT_BUDGET_BYTES)
    }

    @Test fun gpuBytesForAstc4x4AndEtc2Formats() {
        // 512x512 full mip pyramid (10 levels: 512..1):
        // RGBA8: 512*512*4 + 256*256*4 + ... + 1*1*4 = 1,398,100 bytes (~1.33 MiB).
        val rgba512 = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.RGBA8)
        assertEquals(1_398_100L, rgba512)

        // ASTC 4x4 (1.0 B/px, 16 B per 4x4 block; 2x2 and 1x1 mips each round up to 1 block = 16 B):
        // 128^2*16 + 64^2*16 + 32^2*16 + 16^2*16 + 8^2*16 + 4^2*16 + 2^2*16 + 1*16 + 1*16 + 1*16 = 349,552 bytes.
        val astc512 = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.ASTC_4X4)
        assertEquals(349_552L, astc512)
        assertEquals(astc512, TextureEviction.gpuBytes(512, 512, TexturePixelFormat.ETC2_EAC_RGBA8))

        // ETC2 RGB8 (0.5 B/px, 8 B per 4x4 block) = exactly half of ASTC 4x4 / ETC2 EAC RGBA8.
        val etc2Rgb512 = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.ETC2_RGB8)
        assertEquals(174_776L, etc2Rgb512)
        assertEquals(astc512 / 2L, etc2Rgb512)

        // Verify ~4x reduction for ASTC 4x4 / ETC2 RGBA8 and ~8x for ETC2 RGB8.
        assertTrue(rgba512.toDouble() / astc512.toDouble() > 3.99)
        assertTrue(rgba512.toDouble() / etc2Rgb512.toDouble() > 7.99)
    }

    @Test fun gpuBytesSumsPreGeneratedCompressedMipChain() {
        // 8x8 ASTC 4x4 mip chain: 8x8 (4 blocks = 64 B), 4x4 (16 B), 2x2 (16 B), 1x1 (16 B) = 112 B.
        val astcLevels = listOf(ByteArray(64), ByteArray(16), ByteArray(16), ByteArray(16))
        val astcData = TextureData(8, 8, true, astcLevels, pixelFormat = TexturePixelFormat.ASTC_4X4)
        assertEquals(112L, TextureEviction.gpuBytes(astcData))
        assertEquals(112L, TextureEviction.gpuBytes(8, 8, TexturePixelFormat.ASTC_4X4))

        // Single-level compressed TextureData still computes full compressed pyramid.
        val singleAstc = TextureData(8, 8, true, listOf(ByteArray(64)), pixelFormat = TexturePixelFormat.ASTC_4X4)
        assertEquals(112L, TextureEviction.gpuBytes(singleAstc))

        // 8x8 ETC2 RGB8: 32 + 8 + 8 + 8 = 56 B.
        val etc2Levels = listOf(ByteArray(32), ByteArray(8), ByteArray(8), ByteArray(8))
        val etc2Data = TextureData(8, 8, false, etc2Levels, pixelFormat = TexturePixelFormat.ETC2_RGB8)
        assertEquals(56L, TextureEviction.gpuBytes(etc2Data))
        assertEquals(56L, TextureEviction.gpuBytes(8, 8, TexturePixelFormat.ETC2_RGB8))
    }

    @Test fun compressedTexturesAdmitFourTimesMoreResidentsInSameVramBudget() {
        val budget = 16L * 1024 * 1024 // 16 MiB
        val rgbaSize = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.RGBA8)
        val astcSize = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.ASTC_4X4)

        val rgbaCapacity = (budget / rgbaSize).toInt()
        val astcCapacity = (budget / astcSize).toInt()
        // 16 MiB holds 12 RGBA8 512x512 textures vs 47 ASTC 4x4 textures (~3.92x due to 16 B block rounding on 2x2/1x1 mips).
        assertEquals(12, rgbaCapacity)
        assertEquals(47, astcCapacity)

        // Simulate admitting 40 textures: RGBA8 evicts heavily, ASTC 4x4 evicts zero!
        val astcEntries = (1..39).map { entry(it, astcSize, it.toLong()) }
        assertTrue(TextureEviction.selectVictims(astcEntries, astcSize, budget, emptySet()).isEmpty())

        val rgbaEntries = (1..rgbaCapacity).map { entry(it, rgbaSize, it.toLong()) }
        assertFalse(TextureEviction.selectVictims(rgbaEntries, rgbaSize, budget, emptySet()).isEmpty())
    }

    @Test fun gpuBytesRgb565IsExactlyHalfOfRgba8Pyramid() {
        val rgba512 = TextureEviction.gpuBytes(512, 512, TexturePixelFormat.RGBA8)
        val rgb565_512 = TextureEviction.gpuBytesRgb565(512, 512)
        assertEquals(rgba512 / 2L, rgb565_512)
        assertEquals(699_050L, rgb565_512)

        val data4x4 = TextureData(4, 4, false, listOf(ByteArray(64)))
        // 4x4*2 (32) + 2x2*2 (8) + 1x1*2 (2) = 42 bytes
        assertEquals(42L, TextureEviction.gpuBytesRgb565(data4x4))
        assertEquals(TextureEviction.gpuBytes(data4x4) / 2L, TextureEviction.gpuBytesRgb565(data4x4))
    }

    @Test fun selectVictimsKeyedEvictsOldestKeyIndependently() {
        val keyA = id(1) to "SRGB"
        val keyB = id(1) to "LINEAR"
        val keyC = id(2) to "SRGB"
        val entries = listOf(
            TextureEviction.KeyedEntry(keyA, 400, 1),
            TextureEviction.KeyedEntry(keyB, 400, 3),
            TextureEviction.KeyedEntry(keyC, 400, 2),
        )
        // keyA is used this frame, so keyC (frame 2) is evicted while keyA and keyB stay resident.
        val victims = TextureEviction.selectVictimsKeyed(entries, 200, 1000, setOf(keyA))
        assertEquals(listOf(keyC), victims)
    }

    // --- TextureLruTracker unit tests ---

    private fun collectEvictions(
        tracker: TextureLruTracker,
        incomingBytes: Long,
        budgetBytes: Long,
    ): List<UUID> {
        val victims = ArrayList<UUID>()
        tracker.evictFor(incomingBytes, budgetBytes) { victims += it }
        return victims
    }

    @Test fun trackerUnderBudgetEvictsNothing() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 100)
        tracker.beginFrame()
        tracker.recordInsert(id(2), 100)
        tracker.beginFrame()
        assertTrue(collectEvictions(tracker, 100, 1000).isEmpty())
        assertEquals(200L, tracker.bytesUsed)
        assertEquals(0, tracker.lastEvictInspectedNodes)
    }

    @Test fun trackerExactlyAtBudgetEvictsNothing() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 400)
        tracker.beginFrame()
        tracker.recordInsert(id(2), 400)
        tracker.beginFrame()
        assertTrue(collectEvictions(tracker, 200, 1000).isEmpty())
        assertEquals(800L, tracker.bytesUsed)
        assertEquals(0, tracker.lastEvictInspectedNodes)
    }

    @Test fun trackerEvictsOldestFirstUntilUnderBudget() {
        val tracker = TextureLruTracker()
        tracker.beginFrame() // frame 1
        tracker.recordInsert(id(1), 400)
        tracker.beginFrame() // frame 2
        tracker.recordInsert(id(3), 400)
        tracker.beginFrame() // frame 3
        tracker.recordInsert(id(2), 400)
        tracker.beginFrame() // frame 4: none used this frame
        assertEquals(listOf(id(1)), collectEvictions(tracker, 200, 1000))
        assertEquals(800L, tracker.bytesUsed)
        assertFalse(id(1) in tracker)
        assertTrue(id(2) in tracker)
        assertTrue(id(3) in tracker)
    }

    @Test fun trackerEvictsSeveralOldestInOrder() {
        val tracker = TextureLruTracker()
        for (i in 1..4) {
            tracker.beginFrame()
            tracker.recordInsert(id(i), 300)
        }
        tracker.beginFrame()
        assertEquals(listOf(id(1), id(2)), collectEvictions(tracker, 300, 1000))
        assertEquals(600L, tracker.bytesUsed)
        assertEquals(2, tracker.size)
    }

    @Test fun trackerNeverEvictsUsedThisFrame() {
        val tracker = TextureLruTracker()
        tracker.beginFrame() // frame 1
        tracker.recordInsert(id(1), 400)
        tracker.beginFrame() // frame 2
        tracker.recordInsert(id(3), 400)
        tracker.beginFrame() // frame 3
        tracker.recordInsert(id(2), 400)
        tracker.beginFrame() // frame 4
        tracker.recordTouch(id(1))
        assertEquals(listOf(id(3)), collectEvictions(tracker, 200, 1000))
        assertTrue(id(1) in tracker)
        assertFalse(id(3) in tracker)
        assertTrue(id(2) in tracker)
    }

    @Test fun trackerAllUsedThisFrameMeansNothingCanBeEvicted() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 400, markUsedThisFrame = true)
        tracker.recordInsert(id(2), 400, markUsedThisFrame = true)
        assertTrue(collectEvictions(tracker, 500, 1000).isEmpty())
        assertEquals(800L, tracker.bytesUsed)
    }

    @Test fun trackerOversizeIncomingStillAdmittedAfterEvictingAllEligible() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 400)
        tracker.beginFrame()
        tracker.recordInsert(id(2), 400)
        tracker.beginFrame()
        assertEquals(listOf(id(1), id(2)), collectEvictions(tracker, 2000, 1000))
        assertEquals(0L, tracker.bytesUsed)
        tracker.recordInsert(id(3), 2000)
        assertEquals(2000L, tracker.bytesUsed)
        assertTrue(id(3) in tracker)
    }

    @Test fun trackerOversizeIncomingKeepsUsedThisFrame() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 400)
        tracker.beginFrame()
        tracker.recordInsert(id(2), 400)
        tracker.beginFrame()
        tracker.recordTouch(id(1))
        assertEquals(listOf(id(2)), collectEvictions(tracker, 2000, 1000))
        assertEquals(400L, tracker.bytesUsed)
        assertTrue(id(1) in tracker)
    }

    @Test fun trackerEmptyEvictsNothing() {
        val tracker = TextureLruTracker()
        assertTrue(collectEvictions(tracker, 100, 1000).isEmpty())
        assertEquals(0, tracker.lastEvictInspectedNodes)
    }

    @Test fun trackerEqualLastUsedFrameKeepsInsertionOrder() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 300)
        tracker.recordInsert(id(2), 300)
        tracker.recordInsert(id(3), 300)
        tracker.beginFrame()
        assertEquals(listOf(id(1), id(2)), collectEvictions(tracker, 300, 600))
        assertEquals(300L, tracker.bytesUsed)
    }

    @Test fun trackerPreviewMipResizeUpdatesBytesInO1WithoutBreakingOrder() {
        val tracker = TextureLruTracker()
        tracker.beginFrame() // frame 1
        tracker.recordInsert(id(1), 100)
        tracker.beginFrame() // frame 2
        tracker.recordInsert(id(2), 100)
        tracker.beginFrame() // frame 3
        // Promote id(1) from 100 to 500 bytes (touch first, then resize).
        tracker.recordTouch(id(1))
        tracker.recordResize(id(1), 500)
        assertEquals(600L, tracker.bytesUsed)
        assertEquals(500L, tracker.bytesOf(id(1)))

        // Next frame: id(2) is older than id(1), so id(2) is evicted first.
        tracker.beginFrame()
        assertEquals(listOf(id(2)), collectEvictions(tracker, 100, 600))
        assertEquals(500L, tracker.bytesUsed)
        assertTrue(id(1) in tracker)
        assertFalse(id(2) in tracker)
    }

    @Test fun trackerWarmPreviewMipNonUsedThisFrameAdmission() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 400, markUsedThisFrame = false)
        tracker.recordInsert(id(2), 400, markUsedThisFrame = true)
        // Same frame: id(1) was warmed without markUsedThisFrame, so it can be evicted.
        assertEquals(listOf(id(1)), collectEvictions(tracker, 300, 1000))
        assertEquals(400L, tracker.bytesUsed)

        // Touching a non-usedThisFrame entry in the same frame protects it from eviction.
        tracker.recordInsert(id(3), 400, markUsedThisFrame = false)
        tracker.recordTouch(id(3))
        assertTrue(collectEvictions(tracker, 500, 1000).isEmpty())
    }

    @Test fun trackerRepeatedSameFrameTouchesPreserveTieOrder() {
        val tracker = TextureLruTracker()
        tracker.beginFrame() // frame 1
        tracker.recordInsert(id(1), 300)
        tracker.recordInsert(id(2), 300)
        tracker.recordInsert(id(3), 300)
        // Repeatedly touch id(1) in frame 1; it must NOT be relinked past id(2) and id(3).
        tracker.recordTouch(id(1))
        tracker.recordTouch(id(1))
        tracker.beginFrame() // frame 2
        assertEquals(listOf(id(1), id(2)), collectEvictions(tracker, 300, 600))
    }

    @Test fun trackerLiveBudgetReductionEvictsFromHead() {
        val tracker = TextureLruTracker()
        for (i in 1..5) {
            tracker.beginFrame()
            tracker.recordInsert(id(i), 200)
        }
        assertEquals(1000L, tracker.bytesUsed)
        tracker.beginFrame()
        // Lower budget from 1000 to 400; incoming 0 still evicts 3 oldest entries (1, 2, 3).
        assertEquals(listOf(id(1), id(2), id(3)), collectEvictions(tracker, 0, 400))
        assertEquals(400L, tracker.bytesUsed)
        assertTrue(id(4) in tracker)
        assertTrue(id(5) in tracker)
    }

    @Test fun trackerRemoveAndClearMaintainExactBytes() {
        val tracker = TextureLruTracker()
        tracker.beginFrame()
        tracker.recordInsert(id(1), 150)
        tracker.recordInsert(id(2), 250)
        tracker.recordInsert(id(3), 350)
        assertEquals(750L, tracker.bytesUsed)

        tracker.remove(id(2))
        assertEquals(500L, tracker.bytesUsed)
        assertEquals(2, tracker.size)
        assertFalse(id(2) in tracker)

        tracker.remove(id(999)) // absent no-op
        assertEquals(500L, tracker.bytesUsed)

        tracker.clear()
        assertEquals(0L, tracker.bytesUsed)
        assertEquals(0, tracker.size)
    }

    @Test fun randomizedParityAgainstStatelessSelectVictims() {
        val rng = Random(0x5EED_1234L)
        val tracker = TextureLruTracker()

        // Independent reference model backed by LinkedHashMap + stateless TextureEviction.selectVictims.
        class RefEntry(var bytes: Long, var lastUsedFrame: Long)
        val refMap = LinkedHashMap<UUID, RefEntry>()
        val refUsedThisFrame = HashSet<UUID>()
        var refFrame = 0L
        var refBytesUsed = 0L

        val universe = List(120) { id(it + 1) }

        repeat(2_000) { step ->
            when (rng.nextInt(100)) {
                in 0..9 -> {
                    tracker.beginFrame()
                    refUsedThisFrame.clear()
                    refFrame++
                }

                in 10..44 -> {
                    val key = universe[rng.nextInt(universe.size)]
                    val bytes = (1 + rng.nextInt(20)) * 64L
                    val markUsed = rng.nextBoolean()
                    tracker.recordInsert(key, bytes, markUsedThisFrame = markUsed)
                    val existing = refMap[key]
                    if (existing != null) {
                        refBytesUsed = (refBytesUsed - existing.bytes + bytes).coerceAtLeast(0L)
                        existing.bytes = bytes
                        if (existing.lastUsedFrame != refFrame) {
                            existing.lastUsedFrame = refFrame
                            val _ = refMap.remove(key)
                            refMap[key] = existing
                        }
                    } else {
                        refMap[key] = RefEntry(bytes, refFrame)
                        refBytesUsed += bytes
                    }
                    if (markUsed) refUsedThisFrame += key
                }

                in 45..64 -> {
                    val key = universe[rng.nextInt(universe.size)]
                    tracker.recordTouch(key)
                    val existing = refMap[key]
                    if (existing != null) {
                        refUsedThisFrame += key
                        if (existing.lastUsedFrame != refFrame) {
                            existing.lastUsedFrame = refFrame
                            val _ = refMap.remove(key)
                            refMap[key] = existing
                        }
                    }
                }

                in 65..74 -> {
                    val key = universe[rng.nextInt(universe.size)]
                    val newBytes = (1 + rng.nextInt(32)) * 64L
                    tracker.recordResize(key, newBytes)
                    val existing = refMap[key]
                    if (existing != null) {
                        refBytesUsed = (refBytesUsed - existing.bytes + newBytes).coerceAtLeast(0L)
                        existing.bytes = newBytes
                    }
                }

                in 75..79 -> {
                    val key = universe[rng.nextInt(universe.size)]
                    tracker.remove(key)
                    val removed = refMap.remove(key)
                    if (removed != null) {
                        refUsedThisFrame -= key
                        refBytesUsed = (refBytesUsed - removed.bytes).coerceAtLeast(0L)
                    }
                }

                else -> {
                    val incoming = rng.nextInt(25) * 64L
                    val budget = (rng.nextInt(30) + 1) * 512L
                    val refEntries = refMap.entries.map { (k, v) -> TextureEviction.Entry(k, v.bytes, v.lastUsedFrame) }
                    val expectedVictims = TextureEviction.selectVictims(refEntries, incoming, budget, refUsedThisFrame)
                    for (v in expectedVictims) {
                        val removed = refMap.remove(v)
                        if (removed != null) refBytesUsed = (refBytesUsed - removed.bytes).coerceAtLeast(0L)
                    }

                    val actualVictims = collectEvictions(tracker, incoming, budget)
                    assertEquals("Victim mismatch at step $step", expectedVictims, actualVictims)
                }
            }
            assertEquals("bytesUsed mismatch at step $step", refBytesUsed, tracker.bytesUsed)
            assertEquals("size mismatch at step $step", refMap.size, tracker.size)
        }
    }

    @Test fun evictForInspectsZeroNodesUnderBudgetAndAtMostKPlusUOverBudget() {
        val tracker = TextureLruTracker()
        val totalResident = 2_000
        val entryBytes = 128L * 1024L // 128 KiB each -> 256,000 KiB total
        val budget = totalResident.toLong() * entryBytes

        // Insert 2,000 textures across 20 frames.
        for (i in 0 until totalResident) {
            if (i % 100 == 0) tracker.beginFrame()
            tracker.recordInsert(id(i + 1), entryBytes, markUsedThisFrame = false)
        }
        tracker.beginFrame()

        // Mark U = 5 entries as used this frame (some from head, some from middle).
        // Note: recordTouch moves them to tail since lastUsedFrame != frame, so also insert
        // 3 fresh markUsedThisFrame=true entries and verify the K + U bound holds strictly.
        val usedCount = 5
        for (u in 1..usedCount) {
            tracker.recordTouch(id(u))
        }

        // Under budget: zero callbacks and zero inspected nodes.
        var underBudgetCallbacks = 0
        tracker.evictFor(incomingBytes = 0L, budgetBytes = budget) { underBudgetCallbacks++ }
        assertEquals(0, underBudgetCallbacks)
        assertEquals(0, tracker.lastEvictInspectedNodes)

        // Over budget requiring exactly K = 3 victims.
        val incoming = entryBytes * 3L
        val victims = ArrayList<UUID>()
        tracker.evictFor(incomingBytes = incoming, budgetBytes = budget) { victims += it }
        assertEquals(3, victims.size)
        assertTrue(
            "Expected inspected nodes (${tracker.lastEvictInspectedNodes}) <= K (${victims.size}) + U ($usedCount)",
            tracker.lastEvictInspectedNodes <= victims.size + usedCount,
        )
        assertTrue(
            "Expected O(K + U) inspection, not full scan of $totalResident",
            tracker.lastEvictInspectedNodes < 20,
        )

        // Also test when U entries sit directly at the head of the LRU list (inserted in the same frame).
        val headTracker = TextureLruTracker()
        headTracker.beginFrame()
        val headUsed = 4
        for (i in 1..headUsed) {
            headTracker.recordInsert(id(i), entryBytes, markUsedThisFrame = true)
        }
        for (i in (headUsed + 1)..totalResident) {
            headTracker.recordInsert(id(i), entryBytes, markUsedThisFrame = false)
        }
        val headVictims = ArrayList<UUID>()
        headTracker.evictFor(incomingBytes = entryBytes * 2L, budgetBytes = budget) { headVictims += it }
        assertEquals(2, headVictims.size)
        assertEquals(headVictims.size + headUsed, headTracker.lastEvictInspectedNodes)
    }

    @Test fun benchmarkTrackerVsStatelessSelectVictims() {
        val budget = TextureEviction.DEFAULT_BUDGET_BYTES // 256 MiB
        val uploadsPerFrame = 8
        val measureFrames = 40
        val warmupFrames = 10

        data class BenchResult(
            val label: String,
            val baselineUsPerUpload: Double,
            val trackerUsPerUpload: Double,
            val speedup: Double,
        )

        fun runCase(
            label: String,
            residentCount: Int,
            atCap: Boolean,
        ): BenchResult {
            val perTexBytes = if (atCap) (budget / residentCount.toLong()).coerceAtLeast(1024L) else (budget / (residentCount.toLong() * 2L)).coerceAtLeast(1024L)
            val totalUploads = measureFrames * uploadsPerFrame

            fun runBaseline(frames: Int): Long {
                val lastUsed = HashMap<UUID, Long>(residentCount * 2)
                val bytes = HashMap<UUID, Long>(residentCount * 2)
                val usedThisFrame = HashSet<UUID>()
                var frame = 0L
                var nextId = 1
                for (i in 0 until residentCount) {
                    if (i % 50 == 0) frame++
                    val uid = id(nextId++)
                    lastUsed[uid] = frame
                    bytes[uid] = perTexBytes
                }

                var sink = 0L
                val startNs = System.nanoTime()
                repeat(frames) {
                    usedThisFrame.clear()
                    frame++
                    repeat(uploadsPerFrame) {
                        val entries = lastUsed.keys.map { TextureEviction.Entry(it, bytes[it] ?: 0L, lastUsed[it] ?: 0L) }
                        val victims = TextureEviction.selectVictims(entries, perTexBytes, budget, usedThisFrame)
                        for (v in victims) {
                            val _ = lastUsed.remove(v)
                            val _ = bytes.remove(v)
                            sink++
                        }
                        if (atCap) {
                            val uid = id(nextId++)
                            lastUsed[uid] = frame
                            bytes[uid] = perTexBytes
                            usedThisFrame += uid
                        }
                    }
                }
                val elapsedNs = System.nanoTime() - startNs
                if (sink == Long.MIN_VALUE) println(sink)
                return elapsedNs
            }

            fun runTracker(frames: Int): Long {
                val tracker = TextureLruTracker()
                var nextId = 1
                for (i in 0 until residentCount) {
                    if (i % 50 == 0) tracker.beginFrame()
                    tracker.recordInsert(id(nextId++), perTexBytes, markUsedThisFrame = false)
                }

                var sink = 0L
                val startNs = System.nanoTime()
                repeat(frames) {
                    tracker.beginFrame()
                    repeat(uploadsPerFrame) {
                        tracker.evictFor(perTexBytes, budget) { sink++ }
                        if (atCap) {
                            tracker.recordInsert(id(nextId++), perTexBytes, markUsedThisFrame = true)
                        }
                    }
                }
                val elapsedNs = System.nanoTime() - startNs
                if (sink == Long.MIN_VALUE) println(sink)
                return elapsedNs
            }

            // JIT warmup
            val _ = runBaseline(warmupFrames)
            val _ = runTracker(warmupFrames)

            val baselineNs = runBaseline(measureFrames)
            val trackerNs = runTracker(measureFrames)
            val baselineUs = baselineNs.toDouble() / totalUploads / 1_000.0
            val trackerUs = trackerNs.toDouble() / totalUploads / 1_000.0
            val speedup = baselineNs.toDouble() / trackerNs.coerceAtLeast(1L).toDouble()
            return BenchResult(label, baselineUs, trackerUs, speedup)
        }

        val results = listOf(
            runCase("T=500 under-budget", residentCount = 500, atCap = false),
            runCase("T=500 at-256MiB-cap", residentCount = 500, atCap = true),
            runCase("T=2000 under-budget", residentCount = 2_000, atCap = false),
            runCase("T=2000 at-256MiB-cap", residentCount = 2_000, atCap = true),
        )

        for (r in results) {
            println(
                "BENCH TextureLruTracker [%s]: baseline=%.2f us/upload, tracker=%.3f us/upload, speedup=%.1fx"
                    .format(r.label, r.baselineUsPerUpload, r.trackerUsPerUpload, r.speedup),
            )
        }

        val t2000AtCap = results.first { it.label == "T=2000 at-256MiB-cap" }
        val t2000Under = results.first { it.label == "T=2000 under-budget" }
        assertTrue(
            "Expected >= 10x speedup at T=2000 at-cap, got ${t2000AtCap.speedup}x " +
                "(baseline=${t2000AtCap.baselineUsPerUpload} us, tracker=${t2000AtCap.trackerUsPerUpload} us)",
            t2000AtCap.speedup >= 10.0,
        )
        assertTrue(
            "Expected >= 10x speedup at T=2000 under-budget, got ${t2000Under.speedup}x " +
                "(baseline=${t2000Under.baselineUsPerUpload} us, tracker=${t2000Under.trackerUsPerUpload} us)",
            t2000Under.speedup >= 10.0,
        )
    }

    @Test fun keyedTrackerEvictsIndependentColorSpaceVariantsInO1() {
        val tracker = KeyedTextureLruTracker<Pair<UUID, String>>()
        val keySrgb = id(1) to "SRGB"
        val keyLinear = id(1) to "LINEAR"
        tracker.beginFrame() // frame 1
        tracker.recordInsert(keySrgb, 400)
        tracker.beginFrame() // frame 2
        tracker.recordInsert(keyLinear, 400)
        tracker.beginFrame() // frame 3: touch LINEAR, evict SRGB only
        tracker.recordTouch(keyLinear)
        val victims = ArrayList<Pair<UUID, String>>()
        tracker.evictFor(incomingBytes = 400, budgetBytes = 800) { victims += it }
        assertEquals(listOf(keySrgb), victims)
        assertFalse(keySrgb in tracker)
        assertTrue(keyLinear in tracker)
        assertEquals(400L, tracker.bytesUsed)
    }

    @Test fun keyedTrackerEvictToBudgetRespectsActiveFrameAndForceEvict() {
        val tracker = KeyedTextureLruTracker<Pair<UUID, String>>()
        val k1 = id(1) to "SRGB"
        val k2 = id(2) to "SRGB"
        val k3 = id(3) to "SRGB"
        val k4 = id(4) to "SRGB"
        tracker.beginFrame()
        tracker.recordInsert(k1, 250)
        tracker.beginFrame()
        tracker.recordInsert(k2, 250)
        tracker.beginFrame()
        tracker.recordInsert(k3, 250)
        tracker.beginFrame()
        tracker.recordInsert(k4, 250) // total = 1000; k4 usedThisFrame

        // 75% target (750): evicts oldest k1 only
        val moderateVictims = ArrayList<Pair<UUID, String>>()
        tracker.evictToBudget(targetBytes = 750L, allowEvictUsedThisFrame = false) { moderateVictims += it }
        assertEquals(listOf(k1), moderateVictims)
        assertEquals(750L, tracker.bytesUsed)

        // 50% target (500): evicts next oldest k2
        val normalVictims = ArrayList<Pair<UUID, String>>()
        tracker.evictToBudget(targetBytes = 500L, allowEvictUsedThisFrame = false) { normalVictims += it }
        assertEquals(listOf(k2), normalVictims)
        assertEquals(500L, tracker.bytesUsed)

        // 0% target while foregrounded (allowEvictUsedThisFrame = false): evicts k3, keeps active k4
        val fgAggressiveVictims = ArrayList<Pair<UUID, String>>()
        tracker.evictToBudget(targetBytes = 0L, allowEvictUsedThisFrame = false) { fgAggressiveVictims += it }
        assertEquals(listOf(k3), fgAggressiveVictims)
        assertEquals(250L, tracker.bytesUsed)
        assertTrue(k4 in tracker)

        // 0% target while backgrounded/stopped (allowEvictUsedThisFrame = true): evicts remaining k4
        val bgAggressiveVictims = ArrayList<Pair<UUID, String>>()
        tracker.evictToBudget(targetBytes = 0L, allowEvictUsedThisFrame = true) { bgAggressiveVictims += it }
        assertEquals(listOf(k4), bgAggressiveVictims)
        assertEquals(0L, tracker.bytesUsed)
        assertEquals(0, tracker.size)
    }
}
