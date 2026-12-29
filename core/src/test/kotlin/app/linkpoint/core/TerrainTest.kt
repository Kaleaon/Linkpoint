package app.linkpoint.core

import app.linkpoint.core.mock.TerrainEncoder
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

class TerrainTest {
    @Test fun bitOrderMatchesTheReference() {
        val w = BitWriter()
        w.bits(0x2A5, 10)
        w.bits(1, 1)
        w.bits(0xABCD, 16)
        w.float(123.5f)
        val r = BitReader(w.toByteArray())
        assertEquals(0x2A5, r.int(10))
        assertEquals(1, r.int(1))
        assertEquals(0xABCD, r.int(16))
        assertEquals(123.5f, r.float(), 0f)
        // First 8 stream bits are the low byte of a wide value.
        assertEquals(0xCD, BitReader(byteArrayOf(0xCD.toByte(), 0xAB.toByte())).int(8))
        assertEquals(0xABCD, BitReader(byteArrayOf(0xCD.toByte(), 0xAB.toByte())).int(16))
    }

    @Test fun copyMatrixIsAPermutationStartingAtTheCorner() {
        val m = TerrainDecoder.copyMatrix
        assertEquals((0 until 256).toList(), m.sorted())
        assertEquals(0, m[0])
        assertEquals(1, m[1])
        assertEquals(2, m[16])
    }

    private fun surface(x0: Int, y0: Int) = FloatArray(256) { i ->
        val x = x0 * 16 + i % 16
        val y = y0 * 16 + i / 16
        20f + 0.15f * x + 8f * kotlin.math.sin(y / 17.0).toFloat()
    }

    @Test fun roundTripReconstructsHeightsWithinQuantisation() {
        val src = listOf(Triple(0, 0, surface(0, 0)), Triple(3, 5, surface(3, 5)), Triple(15, 15, surface(15, 15)))
        val g = TerrainDecoder.decode(TerrainEncoder.layer(src))
        assertEquals(3, g.patches.size)
        for ((p, s) in g.patches.zip(src)) {
            assertEquals(s.first, p.x)
            assertEquals(s.second, p.y)
            val range = (s.third.max() - s.third.min()) + 1f
            val tolerance = range / 1024f * 40f // coarse: quantisation of the DCT coefficients
            var worst = 0f
            for (i in 0 until 256) worst = maxOf(worst, abs(p.heights[i] - s.third[i]))
            assertTrue("patch ${p.x},${p.y} worst error $worst over tolerance $tolerance", worst <= maxOf(tolerance, 0.5f))
        }
    }

    @Test fun flatPatchRoundTripsExactlyEnough() {
        val flat = FloatArray(256) { 21.5f }
        val g = TerrainDecoder.decode(TerrainEncoder.layer(listOf(Triple(7, 2, flat))))
        for (h in g.patches[0].heights) assertEquals(21.5f, h, 0.05f)
    }

    @Test fun nonLandLayersAndBadDataAreHandled() {
        val w = BitWriter()
        w.bits(264, 16)
        w.bits(16, 8)
        w.bits(0x57, 8)
        w.bits(97, 8)
        assertTrue(TerrainDecoder.decode(w.toByteArray()).patches.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { TerrainDecoder.decode(byteArrayOf(1, 2)) }
        val w2 = BitWriter()
        w2.bits(264, 16)
        w2.bits(32, 8)
        w2.bits(0x4C, 8)
        assertThrows(IllegalArgumentException::class.java) { TerrainDecoder.decode(w2.toByteArray()) }
    }

    @Test fun heightmapAssemblesPatches() {
        val h = Heightmap()
        assertNull(h.at(5f, 5f))
        val g = TerrainDecoder.decode(TerrainEncoder.layer(listOf(Triple(1, 1, FloatArray(256) { 30f }))))
        g.patches.forEach(h::put)
        assertEquals(30f, h.at(20f, 20f)!!, 0.1f)
        assertNull(h.at(5f, 5f))
        assertEquals(1, h.patchCount)
    }

    @Test fun heightmapTracksDirtyPatchesOnPutAndClear() {
        val h = Heightmap()
        assertFalse(h.isPatchDirty(0, 0))
        assertFalse(h.isPatchDirty(3, 5))

        h.put(TerrainPatch(3, 5, FloatArray(256) { 42f }))
        assertTrue(h.isPatchDirty(3, 5))
        assertFalse(h.isPatchDirty(0, 0))

        val consumed = h.consumeDirtyPatches()
        assertEquals(1, consumed.count { it })
        assertTrue(consumed[5 * Heightmap.PATCHES_PER_EDGE + 3])
        assertFalse(h.isPatchDirty(3, 5))

        h.put(TerrainPatch(15, 14, FloatArray(256) { 12.5f }))
        val (heights, dirty) = h.snapshotHeightsAndConsumeDirty()
        assertEquals(1, dirty.count { it })
        assertTrue(dirty[14 * Heightmap.PATCHES_PER_EDGE + 15])
        assertEquals(12.5f, heights[(14 * 16) * Heightmap.SIZE + (15 * 16)], 0f)
        assertFalse(h.isPatchDirty(15, 14))

        h.clear()
        assertEquals(0, h.patchCount)
        assertTrue(h.isPatchDirty(0, 0))
        assertTrue(h.isPatchDirty(15, 15))
        val clearedDirty = h.consumeDirtyPatches()
        assertEquals(Heightmap.PATCHES_PER_EDGE * Heightmap.PATCHES_PER_EDGE, clearedDirty.count { it })
        assertFalse(h.isPatchDirty(0, 0))
    }

    @Test fun heightmapSnapshotHeightsCopiesWithoutConsumingDirtyPatches() {
        val h = Heightmap()
        h.put(TerrainPatch(2, 4, FloatArray(256) { 33.25f }))
        assertTrue(h.isPatchDirty(2, 4))

        val snapshot = h.snapshotHeights()
        assertEquals(Heightmap.SIZE * Heightmap.SIZE, snapshot.size)
        val sampleIndex = (4 * 16) * Heightmap.SIZE + (2 * 16)
        assertEquals(33.25f, snapshot[sampleIndex], 0f)

        // Dirty flags must remain untouched for the 3D terrain mesh builder.
        assertTrue(h.isPatchDirty(2, 4))

        // Mutating the returned copy or subsequent puts must not alias each other.
        snapshot[sampleIndex] = -999f
        assertEquals(33.25f, h.at(2 * 16f, 4 * 16f)!!, 0f)
        h.put(TerrainPatch(2, 4, FloatArray(256) { 48.5f }))
        assertEquals(-999f, snapshot[sampleIndex], 0f)
        assertEquals(48.5f, h.snapshotHeights()[sampleIndex], 0f)
        assertTrue(h.isPatchDirty(2, 4))
    }

    @Test fun compositionRisesWithHeight() {
        val low = FloatArray(256 * 256) { 5f }
        val high = FloatArray(256 * 256) { 60f }
        val p = TerrainComposition.Params(floatArrayOf(10f, 10f, 10f, 10f), floatArrayOf(40f, 40f, 40f, 40f))
        val lowV = TerrainComposition.compose(low, 256, p).average()
        val highV = TerrainComposition.compose(high, 256, p).average()
        assertTrue(lowV < 1.0 && highV > 2.0)
        assertTrue(TerrainComposition.compose(high, 256, p).all { it in 0f..3f })
        val b = TerrainComposition.toBytes(floatArrayOf(0f, 1.5f, 3f))
        assertArrayEquals(byteArrayOf(0, Math.round(0.5f * 255f).toByte(), (-1).toByte()), b)
        assertEquals(0.0, TerrainComposition.noise2(3.0, 4.0), 1e-9) // lattice points are zero
    }

    @Test fun terrainCompositionToBytesHandlesNaNLikeMathRound() {
        val bytes = TerrainComposition.toBytes(floatArrayOf(Float.NaN, 0f, 3f, Float.NaN))
        assertArrayEquals(byteArrayOf(0, 0, (-1).toByte(), 0), bytes)
    }

    @Test fun cachedCompositionIsBitIdenticalAcrossHeightsAndInvalidatesOnOriginOrSizeChange() {
        val size = 64
        val count = size * size
        val heightsA = FloatArray(count) { idx ->
            val x = idx % size
            val y = idx / size
            15f + 0.25f * x + 6f * cos((y * PI / 16.0)).toFloat()
        }
        val heightsB = FloatArray(count) { idx ->
            val x = idx % size
            val y = idx / size
            35f - 0.15f * y + 4f * cos((x * PI / 12.0)).toFloat()
        }
        val params = TerrainComposition.Params(
            startHeights = floatArrayOf(8f, 12f, 10f, 14f),
            heightRanges = floatArrayOf(35f, 40f, 45f, 38f),
            originX = 1000.0 * 256.0,
            originY = 1000.0 * 256.0,
        )

        // Compute uncached reference for heightsA and heightsB.
        TerrainComposition.clearNoiseCache()
        val uncachedA = TerrainComposition.compose(heightsA, size, params)
        val firstNoiseTable = TerrainComposition.noiseOffsetsFor(size, params.originX, params.originY)

        TerrainComposition.clearNoiseCache()
        val uncachedB = TerrainComposition.compose(heightsB, size, params)

        // Populate cache with heightsA, then evaluate heightsB using cached noise and scratch buffers.
        TerrainComposition.clearNoiseCache()
        val scratchValues = FloatArray(count)
        val scratchBytes = ByteArray(count)
        val cachedA = TerrainComposition.compose(heightsA, size, params, scratchValues)
        assertSame(scratchValues, cachedA)
        val cachedNoiseAfterA = TerrainComposition.noiseOffsetsFor(size, params.originX, params.originY)
        assertNotSame(firstNoiseTable, cachedNoiseAfterA)
        for (i in 0 until count) {
            assertEquals("heightsA mismatch at $i", uncachedA[i].toRawBits(), cachedA[i].toRawBits())
        }

        val cachedB = TerrainComposition.compose(heightsB, size, params, scratchValues)
        assertSame(scratchValues, cachedB)
        val cachedNoiseAfterB = TerrainComposition.noiseOffsetsFor(size, params.originX, params.originY)
        assertSame("Same (size, originX, originY) must reuse cached noise table", cachedNoiseAfterA, cachedNoiseAfterB)
        for (i in 0 until count) {
            assertEquals("heightsB mismatch at $i", uncachedB[i].toRawBits(), cachedB[i].toRawBits())
        }

        val expectedBytesB = TerrainComposition.toBytes(uncachedB)
        val actualBytesB = TerrainComposition.toBytes(cachedB, scratchBytes)
        assertSame(scratchBytes, actualBytesB)
        assertArrayEquals(expectedBytesB, actualBytesB)

        // Invalidation when originX changes.
        val paramsOriginX = TerrainComposition.Params(params.startHeights, params.heightRanges, 1001.0 * 256.0, params.originY)
        val outOriginX = TerrainComposition.compose(heightsA, size, paramsOriginX)
        val noiseOriginX = TerrainComposition.noiseOffsetsFor(size, paramsOriginX.originX, paramsOriginX.originY)
        assertNotSame("Changing originX must invalidate noise cache", cachedNoiseAfterB, noiseOriginX)
        TerrainComposition.clearNoiseCache()
        val uncachedOriginX = TerrainComposition.compose(heightsA, size, paramsOriginX)
        for (i in 0 until count) {
            assertEquals("originX mismatch at $i", uncachedOriginX[i].toRawBits(), outOriginX[i].toRawBits())
        }

        // Invalidation when originY changes.
        val paramsOriginY = TerrainComposition.Params(params.startHeights, params.heightRanges, paramsOriginX.originX, 1002.0 * 256.0)
        val noiseBeforeY = TerrainComposition.noiseOffsetsFor(size, paramsOriginX.originX, paramsOriginX.originY)
        val outOriginY = TerrainComposition.compose(heightsA, size, paramsOriginY)
        val noiseOriginY = TerrainComposition.noiseOffsetsFor(size, paramsOriginY.originX, paramsOriginY.originY)
        assertNotSame("Changing originY must invalidate noise cache", noiseBeforeY, noiseOriginY)
        TerrainComposition.clearNoiseCache()
        val uncachedOriginY = TerrainComposition.compose(heightsA, size, paramsOriginY)
        for (i in 0 until count) {
            assertEquals("originY mismatch at $i", uncachedOriginY[i].toRawBits(), outOriginY[i].toRawBits())
        }

        // Invalidation when size changes.
        val smallSize = 32
        val smallHeights = FloatArray(smallSize * smallSize) { 22f }
        val noiseBeforeSize = TerrainComposition.noiseOffsetsFor(size, paramsOriginY.originX, paramsOriginY.originY)
        val outSmall = TerrainComposition.compose(smallHeights, smallSize, paramsOriginY)
        val noiseSmall = TerrainComposition.noiseOffsetsFor(smallSize, paramsOriginY.originX, paramsOriginY.originY)
        assertNotSame("Changing size must invalidate noise cache", noiseBeforeSize, noiseSmall)
        assertEquals(smallSize * smallSize, noiseSmall.size)
        TerrainComposition.clearNoiseCache()
        val uncachedSmall = TerrainComposition.compose(smallHeights, smallSize, paramsOriginY)
        for (i in 0 until smallSize * smallSize) {
            assertEquals("size mismatch at $i", uncachedSmall[i].toRawBits(), outSmall[i].toRawBits())
        }
    }

    @Test fun terrainRebuildThrottleBypassesOnceOnCompletionEnforcesCooldownAndResetsOnClear() {
        val h = Heightmap()
        val throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L)
        val flat = FloatArray(256) { 20f }

        // Empty heightmap never rebuilds.
        assertFalse(throttle.shouldRebuild(h, nowNanos = 0L))

        // First patch builds immediately.
        h.put(TerrainPatch(0, 0, flat))
        assertTrue(throttle.shouldRebuild(h, nowNanos = 100_000_000L))
        assertFalse(throttle.hasShownComplete)

        // Same version does not rebuild.
        assertFalse(throttle.shouldRebuild(h, nowNanos = 2_000_000_000L))

        // Second patch within 1s cooldown is throttled while incomplete.
        h.put(TerrainPatch(1, 0, flat))
        assertFalse(throttle.shouldRebuild(h, nowNanos = 300_000_000L))

        // Fill remaining patches so Heightmap.isComplete transitions false -> true.
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                if (!h.has(px, py)) {
                    h.put(TerrainPatch(px, py, flat))
                }
            }
        }
        assertTrue(h.isComplete)

        // Completion bypasses the 1s cooldown exactly once.
        assertTrue(throttle.shouldRebuild(h, nowNanos = 400_000_000L))
        assertTrue(throttle.hasShownComplete)

        // Subsequent terraforming patch within 1s cooldown MUST be throttled.
        h.put(TerrainPatch(5, 5, FloatArray(256) { 25f }))
        assertTrue(h.isComplete)
        assertFalse(throttle.shouldRebuild(h, nowNanos = 500_000_000L))
        assertFalse(throttle.shouldRebuild(h, nowNanos = 1_399_999_999L))

        // Once 1s has elapsed since the completion build, terraforming rebuild proceeds.
        assertTrue(throttle.shouldRebuild(h, nowNanos = 1_400_000_000L))
        assertTrue(throttle.hasShownComplete)

        // Heightmap.clear() resets isComplete to false, which resets shownComplete.
        h.clear()
        assertFalse(h.isComplete)
        assertFalse(throttle.shouldRebuild(h, nowNanos = 1_450_000_000L))
        assertFalse(throttle.hasShownComplete)

        // Reloading a new region: partial patch waits for cooldown, then completion bypasses once again.
        h.put(TerrainPatch(0, 0, flat))
        assertFalse(throttle.shouldRebuild(h, nowNanos = 1_500_000_000L))
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                if (!h.has(px, py)) {
                    h.put(TerrainPatch(px, py, flat))
                }
            }
        }
        assertTrue(h.isComplete)
        assertTrue(throttle.shouldRebuild(h, nowNanos = 1_600_000_000L))
        assertTrue(throttle.hasShownComplete)

        // Post-completion terraforming in the new region is throttled again.
        h.put(TerrainPatch(3, 3, FloatArray(256) { 30f }))
        assertFalse(throttle.shouldRebuild(h, nowNanos = 1_700_000_000L))
    }

    private fun buildRegionHandshakePrefix(
        regionName: String,
        simOwner: UUID,
        detailIds: List<UUID>,
        starts: FloatArray,
        ranges: FloatArray,
    ): WireWriter {
        val w = WireWriter()
            .u32(0x1234L)
            .u8(13)
            .str1(regionName)
            .uuid(simOwner)
            .bool(true)
            .f32(20f)
            .f32(1f)
            .uuid(UUID.randomUUID())
        repeat(4) { val _ = w.uuid(Messages.NULL_UUID) }
        detailIds.forEach { val _ = w.uuid(it) }
        starts.forEach { val _ = w.f32(it) }
        ranges.forEach { val _ = w.f32(it) }
        return w
    }

    @Test fun regionHandshakeDecodesLegacyOnlyPayloadWithoutRegressions() {
        val owner = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val regionId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val details = listOf(
            UUID.fromString("10000000-0000-0000-0000-000000000001"),
            UUID.fromString("10000000-0000-0000-0000-000000000002"),
            UUID.fromString("10000000-0000-0000-0000-000000000003"),
            UUID.fromString("10000000-0000-0000-0000-000000000004"),
        )
        val starts = floatArrayOf(10f, 11f, 12f, 13f)
        val ranges = floatArrayOf(40f, 41f, 42f, 43f)

        // Legacy payload stopping right after RegionInfo.
        val legacyOnly = buildRegionHandshakePrefix("LegacySim", owner, details, starts, ranges).toByteArray()
        val decodedLegacy = Messages.parse(Msg.RegionHandshake, legacyOnly) as Incoming.RegionHandshake
        assertEquals("LegacySim", decodedLegacy.regionName)
        assertEquals(details, decodedLegacy.terrainDetail)
        assertArrayEquals(starts, decodedLegacy.terrainStartHeights, 0f)
        assertArrayEquals(ranges, decodedLegacy.terrainHeightRanges, 0f)
        assertNull(decodedLegacy.regionId)
        assertTrue(decodedLegacy.terrainMaterialIds.isEmpty())
        assertTrue(decodedLegacy.terrainMaterialTransforms.isEmpty())

        val legacyInfo = TerrainInfo(
            decodedLegacy.terrainDetail,
            decodedLegacy.terrainStartHeights!!,
            decodedLegacy.terrainHeightRanges!!,
        )
        assertFalse(legacyInfo.hasPbrMaterials)
        assertEquals(listOf(null, null, null, null), legacyInfo.materialIds)

        // Standard SL payload through RegionInfo4 (no trailing PBR block).
        val withInfo4 = buildRegionHandshakePrefix("StandardSim", owner, details, starts, ranges)
            .uuid(regionId)
            .s32(7)
            .s32(1)
            .str1("AWS")
            .str1("SKU")
            .str1("Mainland")
            .u8(1)
            .u64(0x1234L)
            .u64(0x1L)
            .toByteArray()
        val decodedInfo4 = Messages.parse(Msg.RegionHandshake, withInfo4) as Incoming.RegionHandshake
        assertEquals(regionId, decodedInfo4.regionId)
        assertEquals(details, decodedInfo4.terrainDetail)
        assertTrue(decodedInfo4.terrainMaterialIds.isEmpty())
    }

    @Test fun regionHandshakeDecodesPbrMaterialIdsAndTransforms() {
        val owner = UUID.fromString("00000000-0000-0000-0000-000000000010")
        val regionId = UUID.fromString("00000000-0000-0000-0000-000000000020")
        val details = List(4) { UUID.fromString("20000000-0000-0000-0000-00000000000${it + 1}") }
        val starts = floatArrayOf(5f, 6f, 7f, 8f)
        val ranges = floatArrayOf(30f, 31f, 32f, 33f)
        val mat0 = UUID.fromString("30000000-0000-0000-0000-000000000001")
        val mat2 = UUID.fromString("30000000-0000-0000-0000-000000000003")

        val w = buildRegionHandshakePrefix("PbrSim", owner, details, starts, ranges)
            .uuid(regionId)
            .s32(7)
            .s32(1)
            .str1("Colo")
            .str1("SKU")
            .str1("PBR Mainland")
            .u8(1)
            .u64(0L)
            .u64(1L)
            // Trailing PBR terrain block: count = 1, 4 material UUIDs, 4 TextureTransforms.
            .u8(1)
            .uuid(mat0)
            .uuid(Messages.NULL_UUID)
            .uuid(mat2)
            .uuid(Messages.NULL_UUID)
            // Transform 0
            .f32(0.25f)
            .f32(0.5f)
            .f32(2f)
            .f32(3f)
            .f32(0.75f)
            // Transform 1 (identity)
            .f32(0f)
            .f32(0f)
            .f32(1f)
            .f32(1f)
            .f32(0f)
            // Transform 2 (non-finite values sanitized)
            .f32(Float.NaN)
            .f32(Float.POSITIVE_INFINITY)
            .f32(Float.NaN)
            .f32(4f)
            .f32(Float.NEGATIVE_INFINITY)
            // Transform 3
            .f32(-0.1f)
            .f32(0.2f)
            .f32(0.5f)
            .f32(0.5f)
            .f32(1.5f)

        val decoded = Messages.parse(Msg.RegionHandshake, w.toByteArray()) as Incoming.RegionHandshake
        assertEquals("PbrSim", decoded.regionName)
        assertEquals(regionId, decoded.regionId)
        assertEquals(listOf(mat0, null, mat2, null), decoded.terrainMaterialIds)
        assertEquals(4, decoded.terrainMaterialTransforms.size)
        assertEquals(TextureTransform(0.25f, 0.5f, 2f, 3f, 0.75f), decoded.terrainMaterialTransforms[0])
        assertEquals(TextureTransform(), decoded.terrainMaterialTransforms[1])
        assertEquals(TextureTransform(0f, 0f, 1f, 4f, 0f), decoded.terrainMaterialTransforms[2])
        assertEquals(TextureTransform(-0.1f, 0.2f, 0.5f, 0.5f, 1.5f), decoded.terrainMaterialTransforms[3])

        val terrainInfo = TerrainInfo(
            detailTextureIds = decoded.terrainDetail,
            startHeights = decoded.terrainStartHeights!!,
            heightRanges = decoded.terrainHeightRanges!!,
            materialIds = decoded.terrainMaterialIds,
            materialTransforms = decoded.terrainMaterialTransforms,
        )
        assertTrue(terrainInfo.hasPbrMaterials)
        assertEquals(mat0, terrainInfo.materialIds[0])
        assertNull(terrainInfo.materialIds[1])
        assertEquals(mat2, terrainInfo.materialIds[2])
    }

    @Test fun heightmapRaycastHitsFlatAndSlopedTerrain() {
        val h = Heightmap()
        // Patch (2, 2) covers x in [32..47], y in [32..47] with a steady slope z = 20 + 0.5 * (x - 32).
        val sloped = FloatArray(256) { idx ->
            val lx = idx % 16
            20f + 0.5f * lx
        }
        h.put(TerrainPatch(2, 2, sloped))

        // Vertical downward ray at (36.5, 38.25): expected height = 20 + 0.5 * 4.5 = 22.25.
        val verticalRay = Ray3(origin = Vec3(36.5f, 38.25f, 50f), dir = Vec3(0f, 0f, -1f))
        val verticalHit = h.raycast(verticalRay)
        assertNotNull("Vertical ray must hit loaded sloped patch", verticalHit)
        assertEquals(27.75f, verticalHit!!.distance, 1e-3f)
        assertEquals(36.5f, verticalHit.worldPoint.x, 1e-3f)
        assertEquals(38.25f, verticalHit.worldPoint.y, 1e-3f)
        assertEquals(22.25f, verticalHit.worldPoint.z, 1e-3f)

        // Oblique ray descending toward the sloped patch from x=33, z=28 with direction (+1, 0, -0.5) normalized.
        // Plane is z = 20 + 0.5*(x - 32) = 4 + 0.5x. Ray is z = 28 - 0.5*(x - 33) = 44.5 - 0.5x.
        // Intersection: x = 40.5, z = 24.25.
        val obliqueDir = Vec3(1f, 0f, -0.5f).normalized()
        val obliqueRay = Ray3(origin = Vec3(33f, 35.5f, 28f), dir = obliqueDir)
        val obliqueHit = h.raycast(obliqueRay)
        assertNotNull("Oblique ray must intersect sloped terrain", obliqueHit)
        assertEquals(40.5f, obliqueHit!!.worldPoint.x, 1e-2f)
        assertEquals(35.5f, obliqueHit.worldPoint.y, 1e-2f)
        assertEquals(24.25f, obliqueHit.worldPoint.z, 1e-2f)

        // Ray pointing upward above terrain misses.
        val skyRay = Ray3(origin = Vec3(36f, 36f, 40f), dir = Vec3(0f, 1f, 0.25f).normalized())
        assertNull("Upward ray above terrain must miss", h.raycast(skyRay))
    }

    @Test fun heightmapRaycastRespectsMissingPatchesAndEmptyHeightmap() {
        val h = Heightmap()
        val downRay = Ray3(origin = Vec3(10f, 10f, 40f), dir = Vec3(0f, 0f, -1f))
        assertNull("Empty heightmap must return null", h.raycast(downRay))

        // Load only patch (2, 0) at x in [32..47], y in [0..15] with flat height 25m; leave patches (0,0) and (1,0) missing.
        h.put(TerrainPatch(2, 0, FloatArray(256) { 25f }))

        // Downward ray over unloaded patch (0, 0) must return null.
        assertNull("Unloaded patch must not be intersected", h.raycast(downRay))

        // Oblique ray traversing across unloaded patch (1, 0) into loaded patch (2, 0) must skip the gap and hit patch (2, 0).
        val crossGapDir = Vec3(1f, 0f, -0.25f).normalized()
        val crossGapRay = Ray3(origin = Vec3(18f, 8f, 30f), dir = crossGapDir)
        // Ray reaches z = 25 at x = 18 + 5 / 0.25 = 38 (inside loaded patch (2, 0)).
        val hit = h.raycast(crossGapRay)
        assertNotNull("Ray crossing missing patch should hit loaded patch behind it", hit)
        assertEquals(38f, hit!!.worldPoint.x, 1e-2f)
        assertEquals(8f, hit.worldPoint.y, 1e-2f)
        assertEquals(25f, hit.worldPoint.z, 1e-2f)
    }

    @Test fun dirtyRectForPatchesComputesTightBounds() {
        val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
        val empty = BooleanArray(patchesPerEdge * patchesPerEdge)
        assertNull(TerrainComposition.dirtyRectForPatches(empty))

        val single = BooleanArray(patchesPerEdge * patchesPerEdge)
        single[5 * patchesPerEdge + 3] = true
        assertEquals(
            TerrainComposition.DirtyRect(x = 48, y = 80, width = 16, height = 16),
            TerrainComposition.dirtyRectForPatches(single),
        )

        val multi = BooleanArray(patchesPerEdge * patchesPerEdge)
        multi[2 * patchesPerEdge + 1] = true
        multi[7 * patchesPerEdge + 10] = true
        assertEquals(
            TerrainComposition.DirtyRect(x = 16, y = 32, width = 160, height = 96),
            TerrainComposition.dirtyRectForPatches(multi),
        )

        val full = BooleanArray(patchesPerEdge * patchesPerEdge) { true }
        assertEquals(
            TerrainComposition.DirtyRect(x = 0, y = 0, width = 256, height = 256),
            TerrainComposition.dirtyRectForPatches(full),
        )
    }

    @Test fun composeSubRectAndToSubRectBytesMatchFullComposeBitIdentically() {
        val size = Heightmap.SIZE
        val heights = FloatArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            18f + 0.12f * x + 5f * cos((y * PI / 24.0)).toFloat()
        }
        val params = TerrainComposition.Params(
            startHeights = floatArrayOf(10f, 14f, 12f, 16f),
            heightRanges = floatArrayOf(35f, 40f, 38f, 42f),
            originX = 1000.0 * 256.0,
            originY = 1001.0 * 256.0,
        )

        val fullValues = TerrainComposition.compose(heights, size, params)
        val fullBytes = TerrainComposition.toBytes(fullValues)

        val rects = listOf(
            TerrainComposition.DirtyRect(0, 0, 16, 16),
            TerrainComposition.DirtyRect(48, 80, 16, 16),
            TerrainComposition.DirtyRect(240, 240, 16, 16),
            TerrainComposition.DirtyRect(32, 64, 48, 32),
        )
        val scratchValues = FloatArray(size * size) { -1f }
        val scratchBytes = ByteArray(size * size)

        for (rect in rects) {
            scratchValues.fill(-1f)
            val composed = TerrainComposition.composeSubRect(heights, size, params, rect, scratchValues)
            val subBytes = TerrainComposition.toSubRectBytes(composed, size, rect, scratchBytes)
            var packedIdx = 0
            for (j in rect.y until rect.y + rect.height) {
                for (i in rect.x until rect.x + rect.width) {
                    val fullIdx = j * size + i
                    assertEquals(
                        "Float mismatch at ($i, $j) for $rect",
                        fullValues[fullIdx].toRawBits(),
                        composed[fullIdx].toRawBits(),
                    )
                    assertEquals(
                        "Byte mismatch at ($i, $j) for $rect",
                        fullBytes[fullIdx],
                        subBytes[packedIdx++],
                    )
                }
            }
            assertEquals(rect.sampleCount, packedIdx)
        }
    }
}
