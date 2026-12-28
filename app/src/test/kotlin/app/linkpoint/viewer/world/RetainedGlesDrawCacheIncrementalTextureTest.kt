package app.linkpoint.viewer.world

import app.linkpoint.viewer.world.gles.GlesDiffuseAlphaPolicy
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesResolvedTextureBinding
import app.linkpoint.viewer.world.gles.GlesTextureSlot
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.buildDrawItemsSinglePassWithPostUploadPatch
import app.linkpoint.viewer.world.gles.shouldInvalidateDrawCacheForTextures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-Kotlin JVM behavioral unit tests for incremental texture binding in [RetainedGlesDrawCache]
 * and single-pass [buildDrawItemsSinglePassWithPostUploadPatch].
 */
class RetainedGlesDrawCacheIncrementalTextureTest {
    private fun modelAt(
        x: Float = 0f,
        y: Float = 0f,
        z: Float = 0f,
    ): FloatArray = FloatArray(16).apply {
        this[0] = 1f
        this[5] = 1f
        this[10] = 1f
        this[12] = x
        this[13] = y
        this[14] = z
        this[15] = 1f
    }

    private fun drawItem(
        localId: Long,
        mesh: String,
        textureGlId: Int = WHITE_TEX,
        distSq: Float = 0f,
        modelMatrix: FloatArray = modelAt(),
        isTransparent: Boolean = false,
        alphaCutoff: Float = 0f,
        colorR: Float = 1f,
        colorG: Float = 1f,
        colorB: Float = 1f,
        isPbr: Boolean = false,
        isSilhouette: Boolean = false,
        normalTexGlId: Int = 0,
        mrTexGlId: Int = 0,
        emissiveTexGlId: Int = 0,
        diffuseTextureId: UUID? = null,
        normalTextureId: UUID? = null,
        mrTextureId: UUID? = null,
        emissiveTextureId: UUID? = null,
        diffuseAlphaPolicy: GlesDiffuseAlphaPolicy = GlesDiffuseAlphaPolicy.FIXED,
        usesAvatarPlaceholderTint: Boolean = false,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = localId,
        mesh = mesh,
        modelMatrix = modelMatrix,
        textureGlId = textureGlId,
        colorR = colorR,
        colorG = colorG,
        colorB = colorB,
        colorA = if (isTransparent) 0.5f else 1f,
        alphaCutoff = alphaCutoff,
        isTransparent = isTransparent,
        distSq = distSq,
        isPbr = isPbr,
        isSilhouette = isSilhouette,
        normalTexGlId = normalTexGlId,
        mrTexGlId = mrTexGlId,
        emissiveTexGlId = emissiveTexGlId,
        hasNormalMap = normalTexGlId != 0,
        hasMrMap = mrTexGlId != 0,
        hasEmissiveMap = emissiveTexGlId != 0,
        diffuseTextureId = diffuseTextureId,
        normalTextureId = normalTextureId,
        mrTextureId = mrTextureId,
        emissiveTextureId = emissiveTextureId,
        diffuseAlphaPolicy = diffuseAlphaPolicy,
        usesAvatarPlaceholderTint = usesAvatarPlaceholderTint,
    )

    @Test
    fun unrelatedTextureUploadIsNoOpWithoutInvalidatingOrRebuildingCache() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val sceneTex = UUID.randomUUID()
        val hudTex = UUID.randomUUID()

        val initial =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(localId = 1L, mesh = "wall", diffuseTextureId = sceneTex))
            }
        assertEquals(1L, cache.rebuildCount)
        assertTrue(cache.isTextureUuidReferenced(sceneTex))
        assertFalse(cache.isTextureUuidReferenced(hudTex))

        var resolveCalls = 0
        val requiresRebuild =
            cache.applyUploadedTextures(
                uploadedIds = setOf(hudTex),
                resolveBinding = { _, _ ->
                    resolveCalls++
                    GlesResolvedTextureBinding(glId = 999)
                },
            )
        assertFalse(requiresRebuild)
        assertEquals("Unrelated upload must short-circuit before resolving bindings", 0, resolveCalls)
        assertFalse(cache.isDirty)
        assertFalse(
            shouldInvalidateDrawCacheForTextures(
                textureUpdateRequiresRebuild = requiresRebuild,
                hasPendingDrawTextures = true,
                materialVersion = 1L,
                lastMaterialVersion = 1L,
            ),
        )

        val next =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Unrelated texture upload must not rebuild RetainedGlesDrawCache")
            }
        assertSame(initial, next)
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.reuseHits)
    }

    @Test
    fun diffuseNormalMrAndEmissiveUploadsBindInPlaceWithoutInvalidatingAndTrackGlIds() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val diffUuid = UUID.randomUUID()
        val normUuid = UUID.randomUUID()
        val mrUuid = UUID.randomUUID()
        val emisUuid = UUID.randomUUID()

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 10L,
                        mesh = "pbr_box",
                        isPbr = true,
                        diffuseTextureId = diffUuid,
                        normalTextureId = normUuid,
                        mrTextureId = mrUuid,
                        emissiveTextureId = emisUuid,
                    ),
                )
            }
        assertEquals(WHITE_TEX, buckets.opaque.single().textureGlId)
        assertEquals(0, buckets.opaque.single().normalTexGlId)
        assertFalse(buckets.opaque.single().hasNormalMap)

        val resident =
            mapOf(
                (diffUuid to GlesTextureSlot.DIFFUSE) to GlesResolvedTextureBinding(glId = 101, isTopDown = true),
                (normUuid to GlesTextureSlot.NORMAL) to GlesResolvedTextureBinding(glId = 102, isTopDown = false),
                (mrUuid to GlesTextureSlot.METALLIC_ROUGHNESS) to GlesResolvedTextureBinding(glId = 103, isTopDown = true),
                (emisUuid to GlesTextureSlot.EMISSIVE) to GlesResolvedTextureBinding(glId = 104, isTopDown = false),
            )

        // Upload one texture per frame across 4 frames; cache must never invalidate or rebuild.
        for (uploaded in listOf(diffUuid, normUuid, mrUuid, emisUuid)) {
            val requiresRebuild =
                cache.applyUploadedTextures(
                    uploadedIds = setOf(uploaded),
                    resolveBinding = { id, slot -> resident[id to slot] },
                )
            assertFalse("In-place upload of $uploaded must not require full rebuild", requiresRebuild)
            assertFalse(cache.isDirty)
            val reused =
                cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                    error("Cache must reuse draw list after incremental upload of $uploaded")
                }
            assertSame(buckets, reused)
        }

        assertEquals(1L, cache.rebuildCount)
        assertEquals(4L, cache.reuseHits)

        val item = buckets.opaque.single()
        assertEquals(101, item.textureGlId)
        assertTrue(item.textureFlipY)
        assertEquals(102, item.normalTexGlId)
        assertTrue(item.hasNormalMap)
        assertFalse(item.normalTexFlipY)
        assertEquals(103, item.mrTexGlId)
        assertTrue(item.hasMrMap)
        assertTrue(item.mrTexFlipY)
        assertEquals(104, item.emissiveTexGlId)
        assertTrue(item.hasEmissiveMap)
        assertFalse(item.emissiveTexFlipY)

        // Newly bound GL IDs must be tracked so subsequent preview-mip promotion / eviction works.
        assertTrue(cache.isTextureReferenced(101))
        assertTrue(cache.isTextureReferenced(102))
        assertTrue(cache.isTextureReferenced(103))
        assertTrue(cache.isTextureReferenced(104))

        cache.onBeforeDestroyTexture(oldGlId = 101, replacementGlId = 201, whiteTextureId = WHITE_TEX, replacementFlipY = false)
        assertFalse(cache.isDirty)
        assertEquals(201, buckets.opaque.single().textureGlId)
        assertFalse(buckets.opaque.single().textureFlipY)

        // Calling applyUploadedTextures after preview-mip promotion must also stay clean (no rebuild).
        val afterPromoRebuild =
            cache.applyUploadedTextures(
                uploadedIds = setOf(diffUuid),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 201, isTopDown = false) },
            )
        assertFalse(afterPromoRebuild)
        assertFalse(cache.isDirty)
    }

    @Test
    fun blendOnAlphaDiffuseUploadMovesOpaqueItemToTransparentBucketInPlace() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val alphaTex = UUID.randomUUID()
        val solidTex = UUID.randomUUID()

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 1L,
                        mesh = "window_far",
                        distSq = 100f,
                        modelMatrix = modelAt(z = 10f),
                        diffuseTextureId = alphaTex,
                        diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA,
                    ),
                    drawItem(
                        localId = 2L,
                        mesh = "stone_wall",
                        distSq = 25f,
                        modelMatrix = modelAt(z = 5f),
                        diffuseTextureId = solidTex,
                        diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA,
                    ),
                    drawItem(
                        localId = 3L,
                        mesh = "glass_near",
                        distSq = 16f,
                        modelMatrix = modelAt(z = 4f),
                        isTransparent = true,
                    ),
                )
            }
        assertEquals(2, buckets.opaque.size)
        assertEquals(1, buckets.transparent.size)

        val becameTransparent = mutableListOf<Long>()
        val requiresRebuild =
            cache.applyUploadedTextures(
                uploadedIds = setOf(alphaTex),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 301, hasAlpha = true) },
                onItemBecameTransparent = { becameTransparent += it },
            )

        assertFalse("Alpha bucket move must not require full rebuild", requiresRebuild)
        assertFalse(cache.isDirty)
        assertEquals(listOf(1L), becameTransparent)
        assertEquals(listOf(2L), buckets.opaque.map { it.localId })
        // Transparent bucket must be sorted back-to-front (distSq 100 before 16).
        assertEquals(listOf(1L, 3L), buckets.transparent.map { it.localId })
        assertEquals(301, buckets.transparent.first().textureGlId)
        assertTrue(buckets.transparent.first().isTransparent)

        val next =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Moving opaque item to transparent must not rebuild cache")
            }
        assertSame(buckets, next)
        assertEquals(1L, cache.rebuildCount)
    }

    @Test
    fun avatarBodyDiffuseUploadClearsPlaceholderTintAndEnablesAlphaMaskInPlace() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val bakedUpper = UUID.randomUUID()

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 50L,
                        mesh = "avatar_upper",
                        colorR = 0.84f,
                        colorG = 0.70f,
                        colorB = 0.60f,
                        diffuseTextureId = bakedUpper,
                        diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.AVATAR_MASK_ON_ALPHA,
                        usesAvatarPlaceholderTint = true,
                    ),
                )
            }

        val requiresRebuild =
            cache.applyUploadedTextures(
                uploadedIds = setOf(bakedUpper),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 401, hasAlpha = true, isTopDown = true) },
            )
        assertFalse(requiresRebuild)
        assertFalse(cache.isDirty)

        val item = buckets.opaque.single()
        assertEquals(401, item.textureGlId)
        assertTrue(item.textureFlipY)
        assertEquals(1f, item.colorR, 1e-6f)
        assertEquals(1f, item.colorG, 1e-6f)
        assertEquals(1f, item.colorB, 1e-6f)
        assertEquals(0.5f, item.alphaCutoff, 1e-6f)
        assertFalse(item.usesAvatarPlaceholderTint)
    }

    @Test
    fun structuralDiffuseTransitionsRequestFullRebuild() {
        val silhouetteTex = UUID.randomUUID()
        val fullyTransparentTex = UUID.randomUUID()
        val highlightTex = UUID.randomUUID()

        // 1. Avatar loading silhouette receiving its body texture must rebuild so reveal transitions.
        val cache1 = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val _ =
            cache1.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 1L,
                        mesh = "avatar_silhouette",
                        isTransparent = true,
                        isSilhouette = true,
                        diffuseTextureId = silhouetteTex,
                    ),
                )
            }
        assertTrue(
            cache1.applyUploadedTextures(
                uploadedIds = setOf(silhouetteTex),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 501) },
            ),
        )

        // 2. Fully transparent diffuse texture must rebuild so face hiding applies.
        val cache2 = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val _ =
            cache2.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(localId = 2L, mesh = "hidden_candidate", diffuseTextureId = fullyTransparentTex))
            }
        assertTrue(
            cache2.applyUploadedTextures(
                uploadedIds = setOf(fullyTransparentTex),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 502, hasAlpha = true, isFullyTransparent = true) },
            ),
        )

        // 3. Debug highlightTransparent face receiving alpha texture must rebuild.
        val cache3 = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val _ =
            cache3.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 3L,
                        mesh = "debug_face",
                        diffuseTextureId = highlightTex,
                        diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.REBUILD_ON_ALPHA,
                    ),
                )
            }
        assertTrue(
            cache3.applyUploadedTextures(
                uploadedIds = setOf(highlightTex),
                resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 503, hasAlpha = true) },
            ),
        )
    }

    @Test
    fun rebindPendingResidentTexturesBindsOnlyUnboundSlotsWithoutInvalidatingOnOffscreenWarmup() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val pendingTex = UUID.randomUUID()
        val alreadyBoundTex = UUID.randomUUID()

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(localId = 1L, mesh = "pending_face", textureGlId = WHITE_TEX, diffuseTextureId = pendingTex),
                    drawItem(localId = 2L, mesh = "bound_face", textureGlId = 77, diffuseTextureId = alreadyBoundTex),
                )
            }

        // Off-screen predictive warmup: pendingTex is still not resident -> no invalidation.
        val queried = mutableListOf<UUID>()
        assertFalse(
            cache.rebindPendingResidentTextures(
                whiteTextureId = WHITE_TEX,
                resolveBinding = { id, _ ->
                    queried += id
                    null
                },
            ),
        )
        assertEquals(listOf(pendingTex), queried)
        assertFalse(cache.isDirty)

        // Predictive warmup finishes pendingTex -> bound in place without rebuilding.
        assertFalse(
            cache.rebindPendingResidentTextures(
                whiteTextureId = WHITE_TEX,
                resolveBinding = { id, _ ->
                    if (id == pendingTex) GlesResolvedTextureBinding(glId = 88) else null
                },
            ),
        )
        assertFalse(cache.isDirty)
        assertEquals(88, buckets.opaque.first { it.localId == 1L }.textureGlId)
        assertEquals(77, buckets.opaque.first { it.localId == 2L }.textureGlId)
    }

    @Test
    fun singlePassRebuildPatchesPostUploadedTexturesInPlaceWithoutSecondBuildDrawItemsPass() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val scratch = ArrayList<GlesDrawItem<String>>()
        val opaqueTex = UUID.randomUUID()
        val alphaTex = UUID.randomUUID()
        val normalTex = UUID.randomUUID()

        var buildPasses = 0
        var drainCalls = 0
        val becameTransparent = mutableListOf<Long>()

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                val pending =
                    buildDrawItemsSinglePassWithPostUploadPatch(
                        scratchItems = scratch,
                        buildDrawItems = {
                            buildPasses++
                            scratch.clear()
                            scratch +=
                                drawItem(
                                    localId = 1L,
                                    mesh = "opaque_prim",
                                    textureGlId = WHITE_TEX,
                                    diffuseTextureId = opaqueTex,
                                    normalTextureId = normalTex,
                                    diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA,
                                )
                            scratch +=
                                drawItem(
                                    localId = 2L,
                                    mesh = "alpha_prim",
                                    textureGlId = WHITE_TEX,
                                    diffuseTextureId = alphaTex,
                                    diffuseAlphaPolicy = GlesDiffuseAlphaPolicy.BLEND_ON_ALPHA,
                                )
                            true
                        },
                        canAcceptForegroundUpload = { true },
                        drainPostUploads = {
                            drainCalls++
                            setOf(opaqueTex, alphaTex, normalTex)
                        },
                        resolveBinding = { id, slot ->
                            when {
                                id == opaqueTex && slot == GlesTextureSlot.DIFFUSE ->
                                    GlesResolvedTextureBinding(glId = 601, isTopDown = true)

                                id == normalTex && slot == GlesTextureSlot.NORMAL ->
                                    GlesResolvedTextureBinding(glId = 602, isTopDown = false)

                                id == alphaTex && slot == GlesTextureSlot.DIFFUSE ->
                                    GlesResolvedTextureBinding(glId = 603, hasAlpha = true)

                                else -> null
                            }
                        },
                        onItemBecameTransparent = { becameTransparent += it },
                        onRequiresNextFrameRebuild = { cache.invalidate() },
                    )
                assertTrue(pending)
                scratch
            }

        assertEquals("buildDrawItems must run exactly once even when postUploaded is non-empty", 1, buildPasses)
        assertEquals(1, drainCalls)
        assertEquals(1L, cache.rebuildCount)
        assertFalse("Non-structural post-upload patch must leave cache clean", cache.isDirty)
        assertEquals(listOf(2L), becameTransparent)

        // Opaque item got both diffuse and normal patched in place before planDrawLists ran once.
        val opaqueItem = buckets.opaque.single()
        assertEquals(1L, opaqueItem.localId)
        assertEquals(601, opaqueItem.textureGlId)
        assertTrue(opaqueItem.textureFlipY)
        assertEquals(602, opaqueItem.normalTexGlId)
        assertTrue(opaqueItem.hasNormalMap)

        // Alpha item flipped to transparent before planDrawLists partitioned and sorted once.
        val alphaItem = buckets.transparent.single()
        assertEquals(2L, alphaItem.localId)
        assertEquals(603, alphaItem.textureGlId)
        assertTrue(alphaItem.isTransparent)
    }

    @Test
    fun singlePassRebuildMarksCacheDirtyForNextFrameOnStructuralPostUploadWithoutDoublePass() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val scratch = ArrayList<GlesDrawItem<String>>()
        val silhouetteTex = UUID.randomUUID()
        var buildPasses = 0

        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                val _ =
                    buildDrawItemsSinglePassWithPostUploadPatch(
                        scratchItems = scratch,
                        buildDrawItems = {
                            buildPasses++
                            scratch.clear()
                            scratch +=
                                drawItem(
                                    localId = 7L,
                                    mesh = "avatar_loading",
                                    isTransparent = true,
                                    isSilhouette = true,
                                    diffuseTextureId = silhouetteTex,
                                )
                            true
                        },
                        canAcceptForegroundUpload = { true },
                        drainPostUploads = { setOf(silhouetteTex) },
                        resolveBinding = { _, _ -> GlesResolvedTextureBinding(glId = 701) },
                        onRequiresNextFrameRebuild = { cache.invalidate() },
                    )
                scratch
            }

        assertEquals("Structural post-upload must still run buildDrawItems only once this frame", 1, buildPasses)
        assertTrue("Structural post-upload must mark cache dirty for next frame", cache.isDirty)
    }

    companion object {
        private const val WHITE_TEX = 1
    }
}
