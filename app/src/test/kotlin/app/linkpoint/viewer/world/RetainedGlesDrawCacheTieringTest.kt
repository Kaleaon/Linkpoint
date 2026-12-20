package app.linkpoint.viewer.world

import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral pure-Kotlin JVM unit tests and microbenchmark for 3-tier camera distance
 * re-sorting in [RetainedGlesDrawCache]:
 * - Fine tier (0.5 m): in-place transparent `distSq` update + back-to-front re-sort.
 * - Medium tier (4.0 m): in-place opaque `distSq` update + front-to-back early-Z re-sort.
 * - Coarse tier (8.0 m): full `builder` rebuild for texture LOD & secondary material maps.
 * - Targeted transparent re-sort flag ([RetainedGlesDrawCache.invalidateTransparentSort]).
 */
class RetainedGlesDrawCacheTieringTest {
    private fun translationMatrix(
        x: Float,
        y: Float = 0f,
        z: Float = 0f,
    ): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, z, 1f,
    )

    private fun drawItem(
        id: Long,
        mesh: String,
        x: Float,
        y: Float = 0f,
        z: Float = 0f,
        isTransparent: Boolean = false,
        isRigged: Boolean = false,
        skeletonGroupKey: Long = 0L,
        alphaCutoff: Float = 0f,
        fullbright: Boolean = false,
        textureGlId: Int = 1,
        camX: Float = 0f,
        camY: Float = 0f,
        camZ: Float = 0f,
        modelMatrix: FloatArray = translationMatrix(x, y, z),
    ): GlesDrawItem<String> {
        val dx = x - camX
        val dy = y - camY
        val dz = z - camZ
        return GlesDrawItem(
            localId = id,
            mesh = mesh,
            modelMatrix = modelMatrix,
            textureGlId = textureGlId,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            colorA = if (isTransparent) 0.5f else 1f,
            alphaCutoff = alphaCutoff,
            fullbright = fullbright,
            isTransparent = isTransparent,
            isRigged = isRigged,
            distSq = dx * dx + dy * dy + dz * dz,
            skeletonGroupKey = skeletonGroupKey,
        )
    }

    @Test
    fun fineTierCameraCrossingResortsTransparentInPlaceWithZeroRebuildsOrAllocations() {
        val cache = RetainedGlesDrawCache<String>()
        val near = drawItem(1L, "t_at_1m", x = 1f, isTransparent = true)
        val mid = drawItem(2L, "t_at_3m", x = 3f, isTransparent = true)
        val far = drawItem(3L, "t_at_5m", x = 5f, isTransparent = true)
        val opaque = drawItem(4L, "opaque_at_2m", x = 2f, isTransparent = false)

        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(near, mid, far, opaque)
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(0L, cache.distanceResortHits)
        assertEquals(0L, cache.transparentResortCount)
        assertEquals(0L, cache.opaqueResortCount)
        assertEquals(0L, cache.reuseHits)
        assertEquals(listOf("t_at_5m", "t_at_3m", "t_at_1m"), initial.transparent.map { it.mesh })

        // Move within the same 0.5 m cell -> pure reuse hit, no re-sort.
        val sameCell =
            cache.getOrRebuild(1L, true, 0.2f, 0f, 0f, hasPendingTextures = false) {
                error("Same cell must not invoke builder")
            }
        assertSame(initial, sameCell)
        assertEquals(1L, cache.reuseHits)
        assertEquals(0L, cache.distanceResortHits)
        assertEquals(1L, cache.rebuildCount)

        // Move camera to x = 3.6 m (past t_at_1m and t_at_3m, still < 4.0 m medium tier).
        // Distances from 3.6: t_at_1m -> 2.6^2=6.76, t_at_5m -> 1.4^2=1.96, t_at_3m -> 0.6^2=0.36
        val afterFineMove =
            cache.getOrRebuild(1L, true, 3.6f, 0f, 0f, hasPendingTextures = false) {
                error("Fine tier cell crossing must not invoke builder")
            }
        assertSame("Buckets wrapper must be reused in place", initial, afterFineMove)
        assertSame("Transparent list must be sorted in place", initial.transparent, afterFineMove.transparent)
        assertSame("Opaque list must be reused in place", initial.opaque, afterFineMove.opaque)
        assertEquals(listOf("t_at_1m", "t_at_5m", "t_at_3m"), afterFineMove.transparent.map { it.mesh })
        assertSame(near, afterFineMove.transparent[0])
        assertSame(far, afterFineMove.transparent[1])
        assertSame(mid, afterFineMove.transparent[2])
        assertEquals(2.6f * 2.6f, near.distSq, 1e-4f)
        assertEquals(1.4f * 1.4f, far.distSq, 1e-4f)
        assertEquals(0.6f * 0.6f, mid.distSq, 1e-4f)

        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.distanceResortHits)
        assertEquals(1L, cache.transparentResortCount)
        assertEquals(0L, cache.opaqueResortCount)
        assertEquals(1L, cache.reuseHits)
    }

    @Test
    fun fineTierWithEmptyTransparentBucketCountsPureReuseHit() {
        val cache = RetainedGlesDrawCache<String>()
        val opaque = drawItem(1L, "wall", x = 10f, isTransparent = false)
        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(opaque)
            }
        assertTrue(initial.transparent.isEmpty())

        // Cross multiple 0.5 m cells within 4.0 m medium threshold.
        for (step in 1..6) {
            val camX = step * 0.6f
            val reused =
                cache.getOrRebuild(1L, true, camX, 0f, 0f, hasPendingTextures = false) {
                    error("Must not rebuild within coarse threshold at camX=$camX")
                }
            assertSame(initial, reused)
        }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(0L, cache.distanceResortHits)
        assertEquals(0L, cache.transparentResortCount)
        assertEquals(0L, cache.opaqueResortCount)
        assertEquals(6L, cache.reuseHits)
    }

    @Test
    fun mediumTierCameraTravelResortsOpaqueFrontToBackPreservingComparatorKeysWithoutRebuild() {
        val cache = RetainedGlesDrawCache<String>()
        val staticNear = drawItem(1L, "static_at_1m", x = 1f, isTransparent = false)
        val staticFar = drawItem(2L, "static_at_6m", x = 6f, isTransparent = false)
        val masked = drawItem(3L, "masked_at_0m", x = 0f, alphaCutoff = 0.5f, isTransparent = false)
        val rigged = drawItem(4L, "rigged_at_0m", x = 0f, isRigged = true, isTransparent = false)

        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(rigged, masked, staticFar, staticNear)
            }
        assertEquals(
            listOf("static_at_1m", "static_at_6m", "masked_at_0m", "rigged_at_0m"),
            initial.opaque.map { it.mesh },
        )

        // Move 3.5 m (< 4.0 m medium tier): opaque order must NOT be re-sorted yet.
        val beforeMedium =
            cache.getOrRebuild(1L, true, 3.5f, 0f, 0f, hasPendingTextures = false) {
                error("Must not rebuild at 3.5 m")
            }
        assertSame(initial, beforeMedium)
        assertEquals(0L, cache.opaqueResortCount)
        assertEquals(listOf("static_at_1m", "static_at_6m", "masked_at_0m", "rigged_at_0m"), beforeMedium.opaque.map { it.mesh })

        // Move to 5.5 m (>= 4.0 m medium tier, < 8.0 m coarse tier): static_at_6m is now closer than static_at_1m,
        // while masked and rigged stay grouped after solid static items per OPAQUE_COMPARATOR.
        val atMedium =
            cache.getOrRebuild(1L, true, 5.5f, 0f, 0f, hasPendingTextures = false) {
                error("Medium tier travel must not trigger full rebuild")
            }
        assertSame(initial, atMedium)
        assertSame(initial.opaque, atMedium.opaque)
        assertEquals(
            listOf("static_at_6m", "static_at_1m", "masked_at_0m", "rigged_at_0m"),
            atMedium.opaque.map { it.mesh },
        )
        assertSame(staticFar, atMedium.opaque[0])
        assertSame(staticNear, atMedium.opaque[1])
        assertEquals(0.25f, staticFar.distSq, 1e-4f)
        assertEquals(20.25f, staticNear.distSq, 1e-4f)
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.opaqueResortCount)
        assertEquals(1L, cache.distanceResortHits)

        // Move another 1.0 m (to 6.5 m: only 1.0 m from last opaque sort, 6.5 m from last rebuild) -> no opaque re-sort.
        val _ =
            cache.getOrRebuild(1L, true, 6.5f, 0f, 0f, hasPendingTextures = false) {
                error("Must not rebuild at 6.5 m")
            }
        assertEquals(1L, cache.opaqueResortCount)
        assertEquals(1L, cache.rebuildCount)
    }

    @Test
    fun coarseTierCameraTravelTriggersFullRebuildAndResetsAnchors() {
        val cache = RetainedGlesDrawCache<String>()
        var buildCalls = 0

        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                buildCalls++
                listOf(
                    drawItem(1L, "opaque", x = 10f, isTransparent = false),
                    drawItem(2L, "alpha", x = 5f, isTransparent = true),
                )
            }
        assertEquals(1, buildCalls)
        assertEquals(1L, cache.rebuildCount)

        // Move 7.9 m (< 8.0 m coarse threshold): triggers medium + fine re-sorts, NO full rebuild.
        val _ =
            cache.getOrRebuild(1L, true, 7.9f, 0f, 0f, hasPendingTextures = false) {
                error("7.9 m travel must stay below 8.0 m coarse rebuild threshold")
            }
        assertEquals(1, buildCalls)
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.opaqueResortCount)
        assertEquals(1L, cache.transparentResortCount)
        assertEquals(1L, cache.distanceResortHits)

        // Move to 8.0 m (>= 8.0 m coarse threshold): triggers full rebuild.
        val _ =
            cache.getOrRebuild(1L, true, 8.0f, 0f, 0f, hasPendingTextures = false) {
                buildCalls++
                listOf(
                    drawItem(1L, "opaque_lod_updated", x = 10f, camX = 8.0f, isTransparent = false),
                    drawItem(2L, "alpha_lod_updated", x = 5f, camX = 8.0f, isTransparent = true),
                )
            }
        assertEquals(2, buildCalls)
        assertEquals(2L, cache.rebuildCount)

        // After coarse rebuild at 8.0 m, moving to 11.5 m (3.5 m from new anchor) does NOT rebuild or opaque re-sort.
        val _ =
            cache.getOrRebuild(1L, true, 11.5f, 0f, 0f, hasPendingTextures = false) {
                error("3.5 m travel after coarse rebuild must not trigger rebuild")
            }
        assertEquals(2, buildCalls)
        assertEquals(2L, cache.rebuildCount)
        assertEquals(1L, cache.opaqueResortCount)
        assertEquals(2L, cache.transparentResortCount)
    }

    @Test
    fun structuralGlowPendingTexturesAndInvalidateStillForceFullRebuilds() {
        val cache = RetainedGlesDrawCache<String>()
        var builds = 0
        fun buildOnce(): List<GlesDrawItem<String>> {
            builds++
            return listOf(drawItem(1L, "wall_$builds", x = 4f))
        }

        val _ = cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) { buildOnce() }
        assertEquals(1L, cache.rebuildCount)

        // sceneVersion change -> full rebuild.
        val _ = cache.getOrRebuild(2L, true, 0f, 0f, 0f, hasPendingTextures = false) { buildOnce() }
        assertEquals(2L, cache.rebuildCount)

        // glowOn change -> full rebuild.
        val _ = cache.getOrRebuild(2L, false, 0f, 0f, 0f, hasPendingTextures = false) { buildOnce() }
        assertEquals(3L, cache.rebuildCount)

        // hasPendingTextures = true -> full rebuild (and leaves dirty = true).
        val _ = cache.getOrRebuild(2L, false, 0f, 0f, 0f, hasPendingTextures = true) { buildOnce() }
        assertEquals(4L, cache.rebuildCount)
        assertTrue(cache.isDirty)

        // Next frame rebuilds once to clear dirty, then reuses.
        val _ = cache.getOrRebuild(2L, false, 0f, 0f, 0f, hasPendingTextures = false) { buildOnce() }
        assertEquals(5L, cache.rebuildCount)
        assertFalse(cache.isDirty)

        // Explicit invalidate() -> full rebuild.
        cache.invalidate()
        assertTrue(cache.isDirty)
        val _ = cache.getOrRebuild(2L, false, 0f, 0f, 0f, hasPendingTextures = false) { buildOnce() }
        assertEquals(6L, cache.rebuildCount)
    }

    @Test
    fun targetedTransparentResortFlagResortsMovedTransparentItemsWithoutFullRebuild() {
        val cache = RetainedGlesDrawCache<String>()
        val movingMatrix = translationMatrix(x = 2f)
        val staticMatrix = translationMatrix(x = 5f)
        val movingAlpha = drawItem(1L, "moving_glass", x = 2f, isTransparent = true, modelMatrix = movingMatrix)
        val staticAlpha = drawItem(2L, "static_glass", x = 5f, isTransparent = true, modelMatrix = staticMatrix)
        val opaque = drawItem(3L, "opaque_floor", x = 3f, isTransparent = false)

        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(movingAlpha, staticAlpha, opaque)
            }
        assertEquals(listOf("static_glass", "moving_glass"), initial.transparent.map { it.mesh })

        // Simulate patchMovedDrawnTransforms updating d.tx (shared with modelMatrix) in place:
        // moving_glass moves from x = 2 m to x = 9 m (now farther than static_glass at x = 5 m).
        movingMatrix[12] = 9f
        cache.invalidateTransparentSort()
        assertFalse("Targeted transparent sort must not mark full cache dirty", cache.isDirty)
        assertTrue(cache.isTransparentSortDirty)

        // Stationary camera: getOrRebuild re-sorts transparent in place without invoking builder.
        val afterMove =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Moving transparent object without LOD change must not invoke builder")
            }
        assertSame(initial, afterMove)
        assertFalse(cache.isTransparentSortDirty)
        assertEquals(listOf("moving_glass", "static_glass"), afterMove.transparent.map { it.mesh })
        assertEquals(81f, movingAlpha.distSq, 1e-4f)
        assertEquals(25f, staticAlpha.distSq, 1e-4f)
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.transparentResortCount)
        assertEquals(0L, cache.opaqueResortCount)
        assertEquals(1L, cache.distanceResortHits)

        // Following stationary frame is a pure reuse hit.
        val steady =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Steady frame must not invoke builder")
            }
        assertSame(initial, steady)
        assertEquals(1L, cache.reuseHits)
        assertEquals(1L, cache.distanceResortHits)
    }

    @Test
    fun clearResetsTierTrackingAndForcesRebuild() {
        val cache = RetainedGlesDrawCache<String>()
        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(1L, "alpha", x = 2f, isTransparent = true))
            }
        cache.invalidateTransparentSort()
        cache.clear()
        assertTrue(cache.isDirty)
        assertFalse(cache.isTransparentSortDirty)

        var rebuilt = false
        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                rebuilt = true
                listOf(drawItem(1L, "alpha", x = 2f, isTransparent = true))
            }
        assertTrue(rebuilt)
        assertEquals(2L, cache.rebuildCount)
    }

    @Test
    fun regressionWalkingTenHalfMeterStepsInvokesBuilderZeroTimesAfterInitialBuild() {
        val cache = RetainedGlesDrawCache<String>()
        val items =
            List(12) { idx ->
                drawItem(
                    id = idx.toLong() + 1L,
                    mesh = "alpha_$idx",
                    x = idx * 0.9f,
                    isTransparent = true,
                )
            } +
                List(24) { idx ->
                    drawItem(
                        id = 100L + idx,
                        mesh = "opaque_$idx",
                        x = idx * 0.5f,
                        isTransparent = false,
                    )
                }

        var builderCalls = 0
        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                builderCalls++
                items
            }
        assertEquals(1, builderCalls)

        // Walk 10 consecutive 0.5 m steps (0.5 m .. 5.0 m), staying inside the 8.0 m coarse radius.
        for (step in 1..10) {
            val camX = step * 0.5f
            val buckets =
                cache.getOrRebuild(1L, true, camX, 0f, 0f, hasPendingTextures = false) {
                    builderCalls++
                    items
                }
            assertSame(initial, buckets)
            // Verify strict back-to-front ordering after every 0.5 m step.
            for (i in 1 until buckets.transparent.size) {
                assertTrue(
                    "Transparent bucket out of back-to-front order at step $step index $i",
                    buckets.transparent[i - 1].distSq >= buckets.transparent[i].distSq,
                )
            }
        }

        assertEquals("0.5 m camera steps must never revert to full rebuilds", 1, builderCalls)
        assertEquals(1L, cache.rebuildCount)
        assertEquals(10L, cache.transparentResortCount)
        assertEquals(1L, cache.opaqueResortCount)
        assertEquals(10L, cache.distanceResortHits)
    }
}
