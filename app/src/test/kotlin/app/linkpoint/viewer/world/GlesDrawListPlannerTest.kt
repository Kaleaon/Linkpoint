package app.linkpoint.viewer.world

import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesLightUniform
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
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
    private val dummyBones = FloatArray(16)

    private fun drawItem(
        id: Long,
        mesh: String,
        isTransparent: Boolean = false,
        isRigged: Boolean = false,
        boneMatrices: FloatArray? = null,
        boneCount: Int = if (boneMatrices != null) 1 else 0,
        skeletonGroupKey: Long = 0L,
        alphaCutoff: Float = 0f,
        fullbright: Boolean = false,
        distSq: Float = 0f,
        textureGlId: Int = 0,
        isPbr: Boolean = false,
        emissiveR: Float = 0f,
        emissiveMask: Boolean = false,
        hasEmissiveMap: Boolean = false,
        baseKhr: TextureTransform? = null,
        isSilhouette: Boolean = false,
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
        boneMatrices = boneMatrices,
        boneCount = boneCount,
        distSq = distSq,
        skeletonGroupKey = skeletonGroupKey,
        isPbr = isPbr,
        emissiveR = emissiveR,
        emissiveMask = emissiveMask,
        hasEmissiveMap = hasEmissiveMap,
        baseKhr = baseKhr,
        isSilhouette = isSilhouette,
    )

    private fun countProgramSwitches(items: List<GlesDrawItem<String>>): Int {
        var switches = 0
        var prev: GlesShaderProgramId? = null
        for (item in items) {
            val prog = GlesDrawListPlanner.resolveProgramId(item)
            if (prev != null && prog != prev) switches++
            prev = prog
        }
        return switches
    }

    private fun countTextureRebinds(items: List<GlesDrawItem<String>>): Int {
        var rebinds = 0
        var prevTex: Int? = null
        for (item in items) {
            if (prevTex != null && item.textureGlId != prevTex) rebinds++
            prevTex = item.textureGlId
        }
        return rebinds
    }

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
    fun opaqueSortingRespectsAllComparatorKeysInOrder() {
        val items = listOf(
            // Silhouette items resolve to AVATAR_SILHOUETTE and come last
            drawItem(11, "silhouette_rigged", isSilhouette = true, isRigged = true, boneMatrices = dummyBones, distSq = 1f),
            drawItem(12, "silhouette_static", isSilhouette = true, distSq = 2f),
            // Rigged items with bones resolve to RIGGED_MESH, sorted by skeletonGroupKey
            drawItem(1, "rigged_skel_max", isRigged = true, boneMatrices = dummyBones, skeletonGroupKey = Long.MAX_VALUE, distSq = 1f),
            drawItem(2, "rigged_skel_min", isRigged = true, boneMatrices = dummyBones, skeletonGroupKey = Long.MIN_VALUE, distSq = 99f),
            drawItem(3, "rigged_skel_0", isRigged = true, boneMatrices = dummyBones, skeletonGroupKey = 0L, distSq = 50f),
            // Plain fullbright items resolve to PRIM_UNLIT (after PRIM_LIT, before RIGGED_MESH)
            drawItem(4, "unlit_masked", alphaCutoff = 0.5f, fullbright = true, distSq = 20f, textureGlId = 2),
            drawItem(6, "unlit_solid", alphaCutoff = 0f, fullbright = true, distSq = 30f, textureGlId = 1),
            // Lit items resolve to PRIM_LIT: skeletonGroupKey < alphaCutoff>0 < depthBucket < textureGlId < distSq
            drawItem(5, "lit_masked", alphaCutoff = 0.5f, fullbright = false, distSq = 100f, textureGlId = 99),
            drawItem(7, "lit_solid_bucket0_tex10_far", alphaCutoff = 0f, fullbright = false, distSq = 40f, textureGlId = 10),
            drawItem(8, "lit_solid_bucket0_tex2_far", alphaCutoff = 0f, fullbright = false, distSq = 50f, textureGlId = 2),
            drawItem(9, "lit_solid_bucket0_tex2_near", alphaCutoff = 0f, fullbright = false, distSq = 4f, textureGlId = 2),
            drawItem(13, "lit_solid_bucket1_tex1", alphaCutoff = 0f, fullbright = false, distSq = 100f, textureGlId = 1),
            drawItem(10, "lit_neg_skel", skeletonGroupKey = -5L, alphaCutoff = 0.8f, fullbright = false, distSq = 500f),
        )

        val buckets = GlesDrawListPlanner.planDrawLists(items)
        assertTrue(buckets.transparent.isEmpty())
        assertEquals(
            listOf(
                "lit_neg_skel",
                "lit_solid_bucket0_tex2_near",
                "lit_solid_bucket0_tex2_far",
                "lit_solid_bucket0_tex10_far",
                "lit_solid_bucket1_tex1",
                "lit_masked",
                "unlit_solid",
                "unlit_masked",
                "rigged_skel_min",
                "rigged_skel_0",
                "rigged_skel_max",
                "silhouette_static",
                "silhouette_rigged",
            ),
            buckets.opaque.map { it.mesh },
        )
        // Only 3 program switches across 4 distinct resolved programs (PRIM_LIT -> PRIM_UNLIT -> RIGGED_MESH -> AVATAR_SILHOUETTE).
        assertEquals(3, countProgramSwitches(buckets.opaque))
    }

    @Test
    fun opaqueSortingGroupsResolvedShaderProgramsWithoutInterleavingPbrEmissiveOrSilhouette() {
        val khr = TextureTransform(offsetU = 0.1f, offsetV = 0.2f)
        val items = listOf(
            drawItem(1, "plain_unlit_a", fullbright = true, distSq = 1f, textureGlId = 5),
            drawItem(2, "fb_pbr", fullbright = true, isPbr = true, distSq = 2f, textureGlId = 5),
            drawItem(3, "silhouette_a", isSilhouette = true, distSq = 3f, textureGlId = 1),
            drawItem(4, "plain_lit", fullbright = false, distSq = 4f, textureGlId = 5),
            drawItem(5, "fb_emissive_factor", fullbright = true, emissiveR = 0.8f, distSq = 5f, textureGlId = 5),
            drawItem(6, "plain_unlit_b", fullbright = true, distSq = 6f, textureGlId = 2),
            drawItem(7, "fb_emissive_mask", fullbright = true, emissiveMask = true, distSq = 7f, textureGlId = 5),
            drawItem(8, "rigged_a", isRigged = true, boneMatrices = dummyBones, distSq = 8f, textureGlId = 3),
            drawItem(9, "fb_emissive_map", fullbright = true, hasEmissiveMap = true, distSq = 9f, textureGlId = 5),
            drawItem(10, "silhouette_b", isSilhouette = true, fullbright = true, distSq = 10f, textureGlId = 1),
            drawItem(11, "fb_khr", fullbright = true, baseKhr = khr, distSq = 11f, textureGlId = 5),
            drawItem(12, "rigged_b", isRigged = true, boneMatrices = dummyBones, fullbright = true, distSq = 12f, textureGlId = 3),
        )

        val opaque = GlesDrawListPlanner.planDrawLists(items).opaque
        val programSequence = opaque.map { GlesDrawListPlanner.resolveProgramId(it) }

        assertEquals(
            listOf(
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_UNLIT,
                GlesShaderProgramId.PRIM_UNLIT,
                GlesShaderProgramId.RIGGED_MESH,
                GlesShaderProgramId.RIGGED_MESH,
                GlesShaderProgramId.AVATAR_SILHOUETTE,
                GlesShaderProgramId.AVATAR_SILHOUETTE,
            ),
            programSequence,
        )
        assertEquals(3, countProgramSwitches(opaque))
    }

    @Test
    fun opaqueSortingBatchesSharedTexturesWithinQuantizedDepthBucketWhilePreservingCoarseFrontToBack() {
        // Items at distinct distances inside bucket 0 (< 8m, distSq < 64) share textures 10 and 20
        // and would alternate if sorted by raw distSq. Bucket 2 (16..32m, distSq in 256..1024)
        // must still render after bucket 0 for early-Z even when its texture ID is smaller.
        val items = listOf(
            drawItem(1, "near_tex10_a", distSq = 4f, textureGlId = 10),
            drawItem(2, "near_tex20_a", distSq = 9f, textureGlId = 20),
            drawItem(3, "near_tex10_b", distSq = 16f, textureGlId = 10),
            drawItem(4, "near_tex20_b", distSq = 25f, textureGlId = 20),
            drawItem(5, "near_tex10_c", distSq = 49f, textureGlId = 10),
            drawItem(6, "mid_tex1_b", distSq = 784f, textureGlId = 1),
            drawItem(7, "mid_tex1_a", distSq = 400f, textureGlId = 1),
            drawItem(8, "mid_tex5", distSq = 576f, textureGlId = 5),
        )

        val opaque = GlesDrawListPlanner.planDrawLists(items).opaque
        assertEquals(
            listOf(
                "near_tex10_a",
                "near_tex10_b",
                "near_tex10_c",
                "near_tex20_a",
                "near_tex20_b",
                "mid_tex1_a",
                "mid_tex1_b",
                "mid_tex5",
            ),
            opaque.map { it.mesh },
        )
        // Only 3 texture rebinds (10 -> 20 -> 1 -> 5) instead of 7 with unquantized distSq.
        assertEquals(3, countTextureRebinds(opaque))
    }

    @Test
    fun quantizeOpaqueDepthBucketHandlesThresholdsAndEdgeValues() {
        assertEquals(0, GlesDrawListPlanner.quantizeOpaqueDepthBucket(-1f))
        assertEquals(0, GlesDrawListPlanner.quantizeOpaqueDepthBucket(0f))
        assertEquals(0, GlesDrawListPlanner.quantizeOpaqueDepthBucket(63.99f))
        assertEquals(1, GlesDrawListPlanner.quantizeOpaqueDepthBucket(64f))
        assertEquals(1, GlesDrawListPlanner.quantizeOpaqueDepthBucket(255.99f))
        assertEquals(2, GlesDrawListPlanner.quantizeOpaqueDepthBucket(256f))
        assertEquals(3, GlesDrawListPlanner.quantizeOpaqueDepthBucket(1024f))
        assertEquals(4, GlesDrawListPlanner.quantizeOpaqueDepthBucket(4096f))
        assertEquals(5, GlesDrawListPlanner.quantizeOpaqueDepthBucket(16384f))
        assertEquals(6, GlesDrawListPlanner.quantizeOpaqueDepthBucket(65536f))
        assertEquals(6, GlesDrawListPlanner.quantizeOpaqueDepthBucket(Float.POSITIVE_INFINITY))
        assertEquals(7, GlesDrawListPlanner.quantizeOpaqueDepthBucket(Float.NaN))
    }

    @Test
    fun opaqueSortingMatchesReferenceCompareByChain() {
        val items = listOf(
            drawItem(1, "a", isRigged = true, boneMatrices = dummyBones, skeletonGroupKey = 2L, alphaCutoff = 0.5f, fullbright = true, distSq = 5f, textureGlId = 3),
            drawItem(2, "b", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = 0f, fullbright = false, distSq = 5f, textureGlId = 1),
            drawItem(3, "c", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = 0f, fullbright = false, distSq = 5f, textureGlId = 1),
            drawItem(4, "d", isRigged = false, skeletonGroupKey = 1L, alphaCutoff = -0.1f, fullbright = false, distSq = 5f, textureGlId = 0),
            drawItem(5, "e", isRigged = true, boneMatrices = dummyBones, skeletonGroupKey = -1L, alphaCutoff = 0.1f, fullbright = false, distSq = 1f, textureGlId = 9),
            drawItem(6, "f", isRigged = false, skeletonGroupKey = 0L, alphaCutoff = 0.2f, fullbright = true, distSq = 0f, textureGlId = 4),
            drawItem(7, "g", isRigged = false, skeletonGroupKey = 0L, alphaCutoff = 0f, fullbright = true, isPbr = true, distSq = 12f, textureGlId = 2),
            drawItem(8, "h", isSilhouette = true, distSq = Float.NaN, textureGlId = 7),
            drawItem(9, "i", isRigged = false, skeletonGroupKey = 0L, alphaCutoff = 0f, fullbright = false, distSq = Float.POSITIVE_INFINITY, textureGlId = 0),
        )

        fun programRank(item: GlesDrawItem<String>): Int = when (GlesDrawListPlanner.resolveProgramId(item)) {
            GlesShaderProgramId.PRIM_LIT -> 0
            GlesShaderProgramId.PRIM_UNLIT -> 1
            GlesShaderProgramId.RIGGED_MESH -> 2
            GlesShaderProgramId.AVATAR_SILHOUETTE -> 3
            else -> 4
        }

        val expected =
            items.sortedWith(
                compareBy<GlesDrawItem<String>> { programRank(it) }
                    .thenBy { it.isRigged }
                    .thenBy { it.skeletonGroupKey }
                    .thenBy { it.alphaCutoff > 0f }
                    .thenBy { GlesDrawListPlanner.quantizeOpaqueDepthBucket(it.distSq) }
                    .thenBy { it.textureGlId }
                    .thenBy { it.distSq },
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
