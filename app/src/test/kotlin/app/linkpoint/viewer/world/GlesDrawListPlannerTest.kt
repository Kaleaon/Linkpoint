package app.linkpoint.viewer.world

import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesLightUniform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral unit tests for [GlesDrawListPlanner.planDrawLists] and
 * [GlesDrawListPlanner.selectNearestLights].
 */
class GlesDrawListPlannerTest {
    private val identity = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun drawItem(
        id: Long,
        mesh: String,
        isTransparent: Boolean = false,
        isRigged: Boolean = false,
        skeletonGroupKey: Long = 0L,
        alphaCutoff: Float = 0f,
        fullbright: Boolean = false,
        distSq: Float = 0f,
        textureGlId: Int = 0,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = id,
        mesh = mesh,
        modelMatrix = identity,
        textureGlId = textureGlId,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        colorA = if (isTransparent) 0.5f else 1f,
        alphaCutoff = alphaCutoff,
        fullbright = fullbright,
        isTransparent = isTransparent,
        isRigged = isRigged,
        distSq = distSq,
        skeletonGroupKey = skeletonGroupKey,
    )

    private fun light(
        x: Float,
        y: Float = 0f,
        z: Float = 0f,
        radius: Float = 10f,
        intensity: Float = 1f,
        r: Float = 1f,
    ): GlesLightUniform = GlesLightUniform(
        x = x,
        y = y,
        z = z,
        radius = radius,
        r = r,
        g = 1f,
        b = 1f,
        intensity = intensity,
    )

    @Test
    fun planDrawListsEmptyInputReturnsEmptyBuckets() {
        val buckets = GlesDrawListPlanner.planDrawLists<String>(emptyList())
        assertTrue(buckets.opaque.isEmpty())
        assertTrue(buckets.transparent.isEmpty())
    }

    @Test
    fun opaqueSortingRespectsAllSixComparatorKeysInOrder() {
        val items = listOf(
            // Rigged items should come after non-rigged, sorted by skeletonGroupKey
            drawItem(1, "rigged_skel_max", isRigged = true, skeletonGroupKey = Long.MAX_VALUE, distSq = 1f),
            drawItem(2, "rigged_skel_min", isRigged = true, skeletonGroupKey = Long.MIN_VALUE, distSq = 99f),
            drawItem(3, "rigged_skel_0", isRigged = true, skeletonGroupKey = 0L, distSq = 50f),
            // Non-rigged: skeletonGroupKey < alphaCutoff>0 < fullbright < distSq < textureGlId
            drawItem(4, "static_masked_fb_far_tex2", alphaCutoff = 0.5f, fullbright = true, distSq = 20f, textureGlId = 2),
            drawItem(5, "static_masked_lit", alphaCutoff = 0.5f, fullbright = false, distSq = 100f, textureGlId = 99),
            drawItem(6, "static_solid_fb_far", alphaCutoff = 0f, fullbright = true, distSq = 30f, textureGlId = 1),
            drawItem(7, "static_solid_lit_far_tex10", alphaCutoff = 0f, fullbright = false, distSq = 10f, textureGlId = 10),
            drawItem(8, "static_solid_lit_far_tex2", alphaCutoff = 0f, fullbright = false, distSq = 10f, textureGlId = 2),
            drawItem(9, "static_solid_lit_near_tex50", alphaCutoff = 0f, fullbright = false, distSq = 4f, textureGlId = 50),
            drawItem(10, "static_neg_skel", skeletonGroupKey = -5L, alphaCutoff = 0.8f, fullbright = true, distSq = 500f),
        )

        val buckets = GlesDrawListPlanner.planDrawLists(items)
        assertTrue(buckets.transparent.isEmpty())
        assertEquals(
            listOf(
                "static_neg_skel",
                "static_solid_lit_near_tex50",
                "static_solid_lit_far_tex2",
                "static_solid_lit_far_tex10",
                "static_solid_fb_far",
                "static_masked_lit",
                "static_masked_fb_far_tex2",
                "rigged_skel_min",
                "rigged_skel_0",
                "rigged_skel_max",
            ),
            buckets.opaque.map { it.mesh },
        )
    }

    @Test
    fun opaqueSortingMatchesReferenceCompareByChain() {
        val items = listOf(
            drawItem(1, "a", isRigged = true, skeletonGroupKey = 2L, alphaCutoff = 0.5f, fullbright = true, distSq = 5f, textureGlId = 3),
            drawItem(2, "b", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = 0f, fullbright = false, distSq = 5f, textureGlId = 1),
            drawItem(3, "c", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = 0f, fullbright = false, distSq = 5f, textureGlId = 1),
            drawItem(4, "d", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = -0.1f, fullbright = false, distSq = 5f, textureGlId = 0),
            drawItem(5, "e", isRigged = true, skeletonGroupKey = -1L, alphaCutoff = 0.1f, fullbright = false, distSq = 1f, textureGlId = 9),
            drawItem(6, "f", isRigged = false, skeletonGroupKey = 0L, alphaCutoff = 0.2f, fullbright = true, distSq = 0f, textureGlId = 4),
            drawItem(7, "g", isRigged = false, skeletonGroupKey = 0L, alphaCutoff = 0f, fullbright = true, distSq = 12f, textureGlId = 2),
        )

        val expected =
            items.sortedWith(
                compareBy<GlesDrawItem<String>> { it.isRigged }
                    .thenBy { it.skeletonGroupKey }
                    .thenBy { it.alphaCutoff > 0f }
                    .thenBy { it.fullbright }
                    .thenBy { it.distSq }
                    .thenBy { it.textureGlId },
            )

        val actual = GlesDrawListPlanner.planDrawLists(items).opaque
        assertEquals(expected.map { it.mesh }, actual.map { it.mesh })
    }

    @Test
    fun transparentSortingIsBackToFrontAndStableOnTies() {
        val items = listOf(
            drawItem(1, "near", isTransparent = true, distSq = 4f),
            drawItem(2, "mid_first", isTransparent = true, distSq = 16f),
            drawItem(3, "far", isTransparent = true, distSq = 100f),
            drawItem(4, "mid_second", isTransparent = true, distSq = 16f),
            drawItem(5, "opaque_item", isTransparent = false, distSq = 50f),
        )

        val buckets = GlesDrawListPlanner.planDrawLists(items)
        assertEquals(listOf("opaque_item"), buckets.opaque.map { it.mesh })
        assertEquals(
            listOf("far", "mid_first", "mid_second", "near"),
            buckets.transparent.map { it.mesh },
        )
    }

    @Test
    fun selectNearestLightsHandlesEdgeCasesAndFiltering() {
        val eye = Vec3(0f, 0f, 0f)
        assertTrue(GlesDrawListPlanner.selectNearestLights(emptyList(), eye).isEmpty())
        assertTrue(GlesDrawListPlanner.selectNearestLights(listOf(light(1f)), eye, maxLights = 0).isEmpty())
        assertTrue(GlesDrawListPlanner.selectNearestLights(listOf(light(1f)), eye, maxLights = -3).isEmpty())

        val filteredOut = listOf(
            light(1f, radius = 0.05f, intensity = 1f),
            light(1f, radius = 0f, intensity = 1f),
            light(1f, radius = Float.NaN, intensity = 1f),
            light(1f, radius = 10f, intensity = 0.01f),
            light(1f, radius = 10f, intensity = 0f),
            light(1f, radius = 10f, intensity = Float.NaN),
        )
        assertTrue(GlesDrawListPlanner.selectNearestLights(filteredOut, eye, maxLights = 4).isEmpty())
    }

    @Test
    fun selectNearestLightsMatchesReferenceSortingAndStability() {
        val eye = Vec3(10f, 20f, 30f)
        val candidates = listOf(
            light(x = 30f, y = 20f, z = 30f, radius = 2f, r = 0.1f), // distSq=400, score=100
            light(x = 20f, y = 20f, z = 30f, radius = 10f, r = 0.2f), // distSq=100, score=1
            light(x = 12f, y = 20f, z = 30f, radius = 0.5f, r = 0.3f), // distSq=4, denom=1, score=4
            light(x = 14f, y = 20f, z = 30f, radius = 2f, r = 0.4f), // distSq=16, denom=4, score=4 (tie with 0.3f)
            light(x = 10f, y = 20f, z = 30f, radius = 5f, r = 0.5f), // distSq=0, score=0
            light(x = 10f, y = 30f, z = 30f, radius = 10f, r = 0.6f), // distSq=100, score=1 (tie with 0.2f)
            light(x = 11f, y = 20f, z = 30f, radius = 0.01f, r = 0.7f), // filtered out (radius <= 0.05f)
            light(x = 11f, y = 20f, z = 30f, radius = 5f, intensity = 0.005f, r = 0.8f), // filtered out (intensity <= 0.01f)
            light(x = 18f, y = 20f, z = 30f, radius = 4f, r = 0.9f), // distSq=64, denom=16, score=4 (third tie)
        )

        fun reference(maxLights: Int): List<GlesLightUniform> = candidates
            .filter { it.radius > 0.05f && it.intensity > 0.01f }
            .sortedBy { l ->
                val dx = l.x - eye.x
                val dy = l.y - eye.y
                val dz = l.z - eye.z
                (dx * dx + dy * dy + dz * dz) / (l.radius * l.radius).coerceAtLeast(1f)
            }
            .take(maxLights)

        for (maxLights in listOf(1, 2, 3, 4, 5, 8, 16)) {
            val expected = reference(maxLights)
            val actual = GlesDrawListPlanner.selectNearestLights(candidates, eye, maxLights = maxLights)
            assertEquals("Mismatch for maxLights=$maxLights", expected, actual)
        }
    }
}
