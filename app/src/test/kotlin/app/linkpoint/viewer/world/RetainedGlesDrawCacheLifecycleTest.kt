package app.linkpoint.viewer.world

import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.rebindOrClearDrawItemsTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-Kotlin JVM unit tests for [RetainedGlesDrawCache] texture destruction lifecycle:
 * - preview-mip promotion (`replacementGlId != null`),
 * - media texture replacement (`replacementGlId != null`),
 * - LRU VRAM eviction (`replacementGlId == null`),
 * - media texture pruning (`replacementGlId == null`),
 * - PBR map slot clearing (`normalTexGlId`, `mrTexGlId`, `emissiveTexGlId` + flags),
 * - unreferenced-handle fast path (HUD, particles, off-screen preloads),
 * - mid-build eviction/promotion safety against `scratchDrawItems`.
 */
class RetainedGlesDrawCacheLifecycleTest {
    private val identity = FloatArray(16)

    private fun drawItem(
        localId: Long,
        mesh: String,
        textureGlId: Int,
        isTransparent: Boolean = false,
        isPbr: Boolean = false,
        normalTexGlId: Int = 0,
        mrTexGlId: Int = 0,
        emissiveTexGlId: Int = 0,
        hasNormalMap: Boolean = normalTexGlId != 0,
        hasMrMap: Boolean = mrTexGlId != 0,
        hasEmissiveMap: Boolean = emissiveTexGlId != 0,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = localId,
        mesh = mesh,
        modelMatrix = identity,
        textureGlId = textureGlId,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        colorA = if (isTransparent) 0.5f else 1f,
        isTransparent = isTransparent,
        isPbr = isPbr,
        normalTexGlId = normalTexGlId,
        mrTexGlId = mrTexGlId,
        emissiveTexGlId = emissiveTexGlId,
        hasNormalMap = hasNormalMap,
        hasMrMap = hasMrMap,
        hasEmissiveMap = hasEmissiveMap,
    )

    private fun glesFile(name: String): String {
        val relPath = "src/main/kotlin/app/linkpoint/viewer/world/gles/$name"
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun previewMipPromotionRebindsAllMatchingSlotsInPlaceWithoutInvalidatingCache() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val initialItems =
            listOf(
                drawItem(
                    localId = 1L,
                    mesh = "opaque_diffuse",
                    textureGlId = 10,
                    isPbr = true,
                    normalTexGlId = 20,
                    mrTexGlId = 30,
                    emissiveTexGlId = 40,
                ),
                drawItem(
                    localId = 2L,
                    mesh = "alpha_shared_diffuse_and_emissive",
                    textureGlId = 10,
                    isTransparent = true,
                    isPbr = true,
                    emissiveTexGlId = 10,
                ),
                drawItem(
                    localId = 3L,
                    mesh = "opaque_unrelated",
                    textureGlId = 99,
                ),
            )

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) { initialItems }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(0L, cache.reuseHits)
        assertFalse(cache.isDirty)
        assertTrue(cache.isTextureReferenced(10))
        assertTrue(cache.isTextureReferenced(20))
        assertTrue(cache.isTextureReferenced(30))
        assertTrue(cache.isTextureReferenced(40))

        // Promote preview mip 10 -> 110, normal 20 -> 120, mr 30 -> 130, emissive 40 -> 140.
        cache.onBeforeDestroyTexture(oldGlId = 10, replacementGlId = 110, whiteTextureId = WHITE_TEX)
        cache.onBeforeDestroyTexture(oldGlId = 20, replacementGlId = 120, whiteTextureId = WHITE_TEX)
        cache.onBeforeDestroyTexture(oldGlId = 30, replacementGlId = 130, whiteTextureId = WHITE_TEX)
        cache.onBeforeDestroyTexture(oldGlId = 40, replacementGlId = 140, whiteTextureId = WHITE_TEX)

        assertFalse("Promotion must not invalidate draw cache", cache.isDirty)
        assertFalse(cache.isTextureReferenced(10))
        assertTrue(cache.isTextureReferenced(110))
        assertTrue(cache.isTextureReferenced(120))
        assertTrue(cache.isTextureReferenced(130))
        assertTrue(cache.isTextureReferenced(140))

        // Already-obtained buckets reference reflects in-place updates immediately.
        val opaque1 = buckets.opaque.first { it.localId == 1L }
        assertEquals(110, opaque1.textureGlId)
        assertEquals(120, opaque1.normalTexGlId)
        assertEquals(130, opaque1.mrTexGlId)
        assertEquals(140, opaque1.emissiveTexGlId)
        assertTrue(opaque1.hasNormalMap)
        assertTrue(opaque1.hasMrMap)
        assertTrue(opaque1.hasEmissiveMap)

        val alpha2 = buckets.transparent.single()
        assertEquals(110, alpha2.textureGlId)
        assertEquals(110, alpha2.emissiveTexGlId)
        assertTrue(alpha2.hasEmissiveMap)

        val unrelated = buckets.opaque.first { it.localId == 3L }
        assertEquals(99, unrelated.textureGlId)

        // Next frame hits cache without rebuilding.
        val nextBuckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Cache must not rebuild after preview-mip promotion")
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.reuseHits)
        assertEquals(110, nextBuckets.opaque.first { it.localId == 1L }.textureGlId)

        // Subsequent promotion of the newly tracked handle (110 -> 210) also works.
        cache.onBeforeDestroyTexture(oldGlId = 110, replacementGlId = 210, whiteTextureId = WHITE_TEX)
        assertEquals(210, nextBuckets.opaque.first { it.localId == 1L }.textureGlId)
        assertEquals(210, nextBuckets.transparent.single().textureGlId)
        assertFalse(cache.isDirty)
    }

    @Test
    fun mediaTextureReplacementRebindsInPlaceAndPruningClearsAndInvalidates() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val initialBuckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(localId = 7L, mesh = "media_screen", textureGlId = 500))
            }

        // Media texture resize / replacement (500 -> 501) rebinds in place without rebuild.
        cache.onBeforeDestroyTexture(oldGlId = 500, replacementGlId = 501, whiteTextureId = WHITE_TEX)
        assertFalse(cache.isDirty)
        assertEquals(501, initialBuckets.opaque.single().textureGlId)
        val reused =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Media replacement must not force draw-cache rebuild")
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.reuseHits)
        assertEquals(501, reused.opaque.single().textureGlId)

        // Media pruning (501 -> null) falls back to whiteTextureId and marks cache dirty.
        cache.onBeforeDestroyTexture(oldGlId = 501, replacementGlId = null, whiteTextureId = WHITE_TEX)
        assertEquals(WHITE_TEX, reused.opaque.single().textureGlId)
        assertTrue("Media pruning must mark cache dirty", cache.isDirty)
        assertFalse(cache.isTextureReferenced(501))

        val rebuilt =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(localId = 7L, mesh = "media_screen", textureGlId = WHITE_TEX))
            }
        assertEquals(2L, cache.rebuildCount)
        assertEquals(WHITE_TEX, rebuilt.opaque.single().textureGlId)
    }

    @Test
    fun lruEvictionFallsBackDiffuseToWhiteAndClearsPbrMapFlagsAndInvalidates() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(
                    drawItem(
                        localId = 10L,
                        mesh = "pbr_surface",
                        textureGlId = 101,
                        isPbr = true,
                        normalTexGlId = 102,
                        mrTexGlId = 103,
                        emissiveTexGlId = 104,
                    ),
                )
            }

        // Evict normal map only: normalTexGlId -> 0, hasNormalMap -> false; other slots intact.
        cache.onBeforeDestroyTexture(oldGlId = 102, replacementGlId = null, whiteTextureId = WHITE_TEX)
        var item = buckets.opaque.single()
        assertEquals(101, item.textureGlId)
        assertEquals(0, item.normalTexGlId)
        assertFalse(item.hasNormalMap)
        assertEquals(103, item.mrTexGlId)
        assertTrue(item.hasMrMap)
        assertEquals(104, item.emissiveTexGlId)
        assertTrue(item.hasEmissiveMap)
        assertTrue(cache.isDirty)

        // Evict metallic-roughness map: mrTexGlId -> 0, hasMrMap -> false.
        cache.onBeforeDestroyTexture(oldGlId = 103, replacementGlId = null, whiteTextureId = WHITE_TEX)
        item = buckets.opaque.single()
        assertEquals(0, item.mrTexGlId)
        assertFalse(item.hasMrMap)
        assertEquals(104, item.emissiveTexGlId)
        assertTrue(item.hasEmissiveMap)

        // Evict emissive map: emissiveTexGlId -> 0, hasEmissiveMap -> false.
        cache.onBeforeDestroyTexture(oldGlId = 104, replacementGlId = null, whiteTextureId = WHITE_TEX)
        item = buckets.opaque.single()
        assertEquals(0, item.emissiveTexGlId)
        assertFalse(item.hasEmissiveMap)

        // Evict diffuse texture: textureGlId -> whiteTextureId.
        cache.onBeforeDestroyTexture(oldGlId = 101, replacementGlId = null, whiteTextureId = WHITE_TEX)
        item = buckets.opaque.single()
        assertEquals(WHITE_TEX, item.textureGlId)
        assertEquals(0, item.normalTexGlId)
        assertEquals(0, item.mrTexGlId)
        assertEquals(0, item.emissiveTexGlId)
        assertFalse(item.hasNormalMap)
        assertFalse(item.hasMrMap)
        assertFalse(item.hasEmissiveMap)

        // Next frame rebuilds to re-queue evicted textures.
        var rebuildCalled = false
        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                rebuildCalled = true
                listOf(drawItem(localId = 10L, mesh = "pbr_surface", textureGlId = 201))
            }
        assertTrue(rebuildCalled)
        assertEquals(2L, cache.rebuildCount)
    }

    @Test
    fun unreferencedTextureDeletionIsFastPathNoOpAndPreservesCacheHitRate() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                listOf(drawItem(localId = 1L, mesh = "wall", textureGlId = 55))
            }
        val originalItem = buckets.opaque.single()

        // Evict unrelated HUD, particle, and off-screen preload handles (plus 0).
        cache.onBeforeDestroyTexture(oldGlId = 0, replacementGlId = null, whiteTextureId = WHITE_TEX)
        cache.onBeforeDestroyTexture(oldGlId = 777, replacementGlId = null, whiteTextureId = WHITE_TEX)
        cache.onBeforeDestroyTexture(oldGlId = 888, replacementGlId = 889, whiteTextureId = WHITE_TEX)

        assertFalse("Unreferenced texture deletion must keep dirty=false", cache.isDirty)
        assertEquals(originalItem, buckets.opaque.single())

        val reused =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Unreferenced texture deletions must not trigger draw-cache rebuild")
            }
        assertEquals(1L, cache.rebuildCount)
        assertEquals(1L, cache.reuseHits)
        assertEquals(55, reused.opaque.single().textureGlId)
    }

    @Test
    fun midBuildEvictionCleansScratchDrawItemsAndKeepsCacheDirtyForNextFrame() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val scratch = ArrayList<GlesDrawItem<String>>()
        var isBuilding = false

        fun simulateDestroy(
            oldGlId: Int,
            replacementGlId: Int?,
        ) {
            cache.onBeforeDestroyTexture(oldGlId, replacementGlId, WHITE_TEX)
            if (isBuilding &&
                rebindOrClearDrawItemsTexture(scratch, oldGlId, replacementGlId, WHITE_TEX) &&
                replacementGlId?.takeIf { it != 0 } == null
            ) {
                cache.invalidate()
            }
        }

        // Frame 1: while building scratchDrawItems, face 1 gets texture 300 (diffuse) and 301 (normal).
        // Later during the same build, texture 300 is evicted and texture 301 is promoted to 311.
        val frame1Buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                isBuilding = true
                try {
                    scratch.clear()
                    scratch +=
                        drawItem(
                            localId = 1L,
                            mesh = "face_1",
                            textureGlId = 300,
                            isPbr = true,
                            normalTexGlId = 301,
                        )
                    // Mid-build promotion of 301 -> 311 and eviction of 300 -> null.
                    simulateDestroy(oldGlId = 301, replacementGlId = 311)
                    simulateDestroy(oldGlId = 300, replacementGlId = null)
                    scratch += drawItem(localId = 2L, mesh = "face_2", textureGlId = 302)
                    scratch
                } finally {
                    isBuilding = false
                }
            }

        val face1 = frame1Buckets.opaque.first { it.localId == 1L }
        assertEquals("Current frame must never retain evicted handle 300", WHITE_TEX, face1.textureGlId)
        assertEquals("Mid-build promotion must rebind normal handle", 311, face1.normalTexGlId)
        assertTrue(face1.hasNormalMap)
        assertFalse(cache.isTextureReferenced(300))
        assertTrue(cache.isTextureReferenced(311))
        assertTrue("Mid-build eviction must leave cache dirty for next frame", cache.isDirty)

        // Frame 2: cache must rebuild because of the mid-build eviction in Frame 1.
        var frame2Rebuilt = false
        val frame2Buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                frame2Rebuilt = true
                listOf(
                    drawItem(localId = 1L, mesh = "face_1", textureGlId = 400, isPbr = true, normalTexGlId = 311),
                    drawItem(localId = 2L, mesh = "face_2", textureGlId = 302),
                )
            }
        assertTrue(frame2Rebuilt)
        assertEquals(2L, cache.rebuildCount)
        assertFalse(cache.isDirty)
        assertEquals(400, frame2Buckets.opaque.first { it.localId == 1L }.textureGlId)
    }

    @Test
    fun midBuildPromotionOnlyDoesNotMarkCacheDirty() {
        val cache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
        val scratch = ArrayList<GlesDrawItem<String>>()
        var isBuilding = false

        val buckets =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                isBuilding = true
                try {
                    scratch.clear()
                    scratch += drawItem(localId = 1L, mesh = "face_1", textureGlId = 600)
                    cache.onBeforeDestroyTexture(600, 601, WHITE_TEX)
                    if (isBuilding && rebindOrClearDrawItemsTexture(scratch, 600, 601, WHITE_TEX)) {
                        // Promotion only: do not invalidate.
                    }
                    scratch
                } finally {
                    isBuilding = false
                }
            }

        assertEquals(601, buckets.opaque.single().textureGlId)
        assertFalse("Mid-build promotion alone must keep dirty=false", cache.isDirty)
        val _ =
            cache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                error("Cache must reuse after mid-build promotion")
            }
        assertEquals(1L, cache.reuseHits)
    }

    @Test
    fun glesWorldRendererWiresPreDestroyHookToEnvRetainedDrawCacheAndScratchItems() {
        val rendererSrc = glesFile("GlesWorldRenderer.kt")
        assertTrue(
            "GlesWorldRenderer wires texCache.onBeforeDestroyTexture",
            rendererSrc.contains("texCache.onBeforeDestroyTexture ="),
        )
        assertTrue(
            "GlesWorldRenderer forwards pre-destroy hook to env.onBeforeDestroyTexture",
            rendererSrc.contains("env.onBeforeDestroyTexture(oldGlId, replacementGlId)"),
        )
        assertTrue(
            "GlesWorldRenderer forwards pre-destroy hook to retainedDrawCache.onBeforeDestroyTexture",
            rendererSrc.contains("retainedDrawCache.onBeforeDestroyTexture(oldGlId, replacementGlId, texCache.whiteTextureId)"),
        )
        assertTrue(
            "GlesWorldRenderer cleans scratchDrawItems on mid-build texture destruction",
            rendererSrc.contains("rebindOrClearDrawItemsTexture(") && rendererSrc.contains("items = scratchDrawItems"),
        )
    }

    private companion object {
        const val WHITE_TEX = 1
    }
}
