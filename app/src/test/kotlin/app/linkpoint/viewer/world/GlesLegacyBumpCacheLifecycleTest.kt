package app.linkpoint.viewer.world

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesLegacyBumpCache
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.rebindOrClearDrawItemsTexture
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-Kotlin JVM unit tests for [GlesLegacyBumpCache] pre-delete callback ordering and
 * draw-item scrubbing across procedural [GlesLegacyBumpCache.destroy] /
 * [GlesLegacyBumpCache.resetAfterContextLoss], [GlesLegacyBumpCache.clearLuminanceCache],
 * and [GlesTextureCache]-owned async luminance bump eviction/flushing.
 */
class GlesLegacyBumpCacheLifecycleTest {
    private val identity = FloatArray(16)

    private fun rampJ2k(size: Int = 32, levels: Int = 1): ByteArray {
        val pixels = ByteArray(size * size * 3)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val lum = ((x * 255) / (size - 1)).coerceIn(0, 255).toByte()
                val o = (y * size + x) * 3
                pixels[o] = lum
                pixels[o + 1] = lum
                pixels[o + 2] = lum
            }
        }
        return J2kEncoder.encodeCodestream(pixels, size, size, components = 3, levels = levels)
    }

    private fun staticHttp(bytes: ByteArray): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, bytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun rg8Compressor(): TextureBlockCompressor = TextureBlockCompressor { rgbaTopDown, width, height, format, _ ->
        when (format) {
            TexturePixelFormat.RG8 -> {
                val rg8 = ByteArray(width * height * 2)
                for (i in 0 until width * height) {
                    rg8[i * 2] = rgbaTopDown[i * 4]
                    rg8[i * 2 + 1] = rgbaTopDown[i * 4 + 1]
                }
                listOf(rg8)
            }

            else -> null
        }
    }

    private fun drawItem(
        localId: Long,
        mesh: String,
        textureGlId: Int,
        normalTexGlId: Int,
        hasNormalMap: Boolean = normalTexGlId != 0,
        normalTexFlipY: Boolean = false,
        isTransparent: Boolean = false,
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
        normalTexGlId = normalTexGlId,
        hasNormalMap = hasNormalMap,
        normalTexFlipY = normalTexFlipY,
    )

    @Test
    fun destroyNotifiesBeforeDeleteForAllProceduralPresets() {
        var nextGlId = 1000
        val events = ArrayList<String>()
        val deletedIds = HashSet<Int>()

        val cache = GlesLegacyBumpCache(
            uploadNormalTexture = { data ->
                GlesLegacyBumpCache.Entry(glId = nextGlId++, isTopDown = data.isTopDown)
            },
            deleteGlTextures = { ids ->
                for (id in ids) {
                    val _ = deletedIds.add(id)
                    events += "delete:$id"
                }
            },
        )
        cache.onBeforeDestroyTexture = { oldGlId ->
            assertFalse("Callback must fire before GL texture $oldGlId is deleted", oldGlId in deletedIds)
            events += "before:$oldGlId"
        }

        val wood = cache.getOrCreate(LegacySurfaceMaterial.BUMP_WOODGRAIN, null)!!
        val bark = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BARK, null)!!
        val bricks = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BRICKS, null)!!
        assertTrue("No deletions should occur while populating procedural presets", events.isEmpty())

        cache.destroy()

        val expectedIds = listOf(wood.glId, bark.glId, bricks.glId)
        val beforeIndices = expectedIds.map { events.indexOf("before:$it") }
        val deleteIndices = expectedIds.map { events.indexOf("delete:$it") }
        assertTrue("All pre-delete callbacks must be recorded", beforeIndices.all { it >= 0 })
        assertTrue("All deletions must be recorded", deleteIndices.all { it >= 0 })
        assertTrue(
            "All pre-delete callbacks must execute before glDeleteTextures",
            beforeIndices.max() < deleteIndices.min(),
        )
    }

    @Test
    fun clearLuminanceCachePreservesProceduralPresetsAndTextureFlushNotifiesBeforeDelete() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k = rampJ2k()
            val texIds = listOf(UUID(0L, 1L), UUID(0L, 2L))
            val compressor = rg8Compressor()
            val fetcher = TextureFetcher(
                http = staticHttp(j2k),
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.RGBA8,
                    alphaFormat = TexturePixelFormat.RGBA8,
                ),
            )
            var nextGlId = 2000
            val events = ArrayList<String>()
            val deletedIds = HashSet<Int>()

            val glesCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = SharedRenderResourcePool(),
                blockCompressor = compressor,
                clockNs = { 0L },
                uploadOverride = { _, data ->
                    GlesTexture(
                        glId = nextGlId++,
                        width = data.width,
                        height = data.height,
                        hasAlpha = data.hasAlpha,
                        isTopDown = data.isTopDown,
                    )
                },
                deleteOverride = { glId ->
                    val _ = deletedIds.add(glId)
                    events += "delete:$glId"
                },
            )
            glesCache.onBeforeDestroyTexture = { _, oldGlId, _ ->
                assertFalse("Callback must fire before GL texture $oldGlId is deleted", oldGlId in deletedIds)
                events += "before:$oldGlId"
            }

            val bumpCache = GlesLegacyBumpCache(
                uploadNormalTexture = { data ->
                    GlesLegacyBumpCache.Entry(glId = nextGlId++, isTopDown = data.isTopDown)
                },
                deleteGlTextures = { ids ->
                    for (id in ids) {
                        val _ = deletedIds.add(id)
                        events += "delete:$id"
                    }
                },
            )
            bumpCache.onBeforeDestroyTexture = { oldGlId ->
                assertFalse("Callback must fire before GL texture $oldGlId is deleted", oldGlId in deletedIds)
                events += "before:$oldGlId"
            }

            val proceduralEntry = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_WOODGRAIN, null)
            assertNotNull(proceduralEntry)

            // Enqueue async luminance bumps and wait for upload.
            glesCache.beginFrame()
            val _ = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, texIds[0], glesCache)
            val _ = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, texIds[1], glesCache)
            val _ = glesCache.drainPriorityQueueAndCollectUploaded()
            scope.awaitIdle(timeoutMs = 10_000L, what = "luminance bump decode")
            glesCache.beginFrame()
            val _ = glesCache.drainPriorityQueueAndCollectUploaded()

            val lum1 = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, texIds[0], glesCache)!!
            val lum2 = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, texIds[1], glesCache)!!

            // Flushing luminance bumps via GlesTextureCache + clearLuminanceCache notifies before delete
            // while keeping procedural presets warm.
            glesCache.flushCachedTextures()
            bumpCache.clearLuminanceCache()

            for (glId in listOf(lum1.glId, lum2.glId)) {
                val beforeIdx = events.indexOf("before:$glId")
                val deleteIdx = events.indexOf("delete:$glId")
                assertTrue("Luminance pre-delete callback must be recorded for $glId", beforeIdx >= 0)
                assertTrue("Luminance deletion must be recorded for $glId", deleteIdx >= 0)
                assertTrue(
                    "Pre-delete callback must execute before glDeleteTextures for $glId",
                    beforeIdx < deleteIdx,
                )
            }
            assertFalse("Procedural preset must survive flush", proceduralEntry!!.glId in deletedIds)
            assertEquals(proceduralEntry, bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_WOODGRAIN, null))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun flushAndDestroyScrubScratchAndRetainedDrawItemsWithoutTouchingDiffuseOrExplicitNormals() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k = rampJ2k()
            val texId0 = UUID(0L, 10L)
            val texId1 = UUID(0L, 11L)
            val compressor = rg8Compressor()
            val fetcher = TextureFetcher(
                http = staticHttp(j2k),
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.RGBA8,
                    alphaFormat = TexturePixelFormat.RGBA8,
                ),
            )
            var nextGlId = 3000
            val deletedIds = HashSet<Int>()

            val glesCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = SharedRenderResourcePool(),
                blockCompressor = compressor,
                clockNs = { 0L },
                uploadOverride = { _, data ->
                    GlesTexture(
                        glId = nextGlId++,
                        width = data.width,
                        height = data.height,
                        hasAlpha = data.hasAlpha,
                        isTopDown = data.isTopDown,
                    )
                },
                deleteOverride = { glId ->
                    val _ = deletedIds.add(glId)
                },
            )
            val bumpCache = GlesLegacyBumpCache(
                uploadNormalTexture = { data ->
                    GlesLegacyBumpCache.Entry(glId = nextGlId++, isTopDown = data.isTopDown)
                },
                deleteGlTextures = { ids ->
                    for (id in ids) {
                        val _ = deletedIds.add(id)
                    }
                },
            )
            val retainedCache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
            val scratchDrawItems = ArrayList<GlesDrawItem<String>>()
            var isBuildingDrawItems = false

            glesCache.onBeforeDestroyTexture = { _, oldGlId, replacementGlId ->
                retainedCache.onBeforeDestroyTexture(oldGlId, replacementGlId, WHITE_TEX)
                if (isBuildingDrawItems) {
                    val _ = rebindOrClearDrawItemsTexture(
                        items = scratchDrawItems,
                        oldGlId = oldGlId,
                        replacementGlId = replacementGlId,
                        whiteTextureId = WHITE_TEX,
                    )
                }
            }
            bumpCache.onBeforeDestroyTexture = { oldGlId ->
                if (isBuildingDrawItems) {
                    val _ = rebindOrClearDrawItemsTexture(
                        items = scratchDrawItems,
                        oldGlId = oldGlId,
                        replacementGlId = null,
                        whiteTextureId = WHITE_TEX,
                    )
                } else {
                    retainedCache.onBeforeDestroyTexture(
                        oldGlId = oldGlId,
                        replacementGlId = null,
                        whiteTextureId = WHITE_TEX,
                    )
                }
            }

            // Pre-decode luminance bump textures asynchronously.
            glesCache.beginFrame()
            val _ = bumpCache.getOrCreate(
                LegacySurfaceMaterial.BUMP_BRIGHTNESS,
                texId0,
                glesCache,
                PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                1f,
            )
            val _ = bumpCache.getOrCreate(
                LegacySurfaceMaterial.BUMP_DARKNESS,
                texId1,
                glesCache,
                PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                2f,
            )
            glesCache.beginFrame()
            val _ = glesCache.drainPriorityQueueAndCollectUploaded()
            scope.awaitIdle(timeoutMs = 10_000L, what = "luminance bump decode")
            glesCache.beginFrame()
            val _ = glesCache.drainPriorityQueueAndCollectUploaded()

            val explicitNormalGlId = 9001
            val buckets =
                retainedCache.getOrRebuild(1L, true, 0f, 0f, 0f, hasPendingTextures = false) {
                    isBuildingDrawItems = true
                    try {
                        scratchDrawItems.clear()
                        scratchDrawItems +=
                            drawItem(
                                localId = 1000L,
                                mesh = "explicit_normal",
                                textureGlId = 500,
                                normalTexGlId = explicitNormalGlId,
                                normalTexFlipY = true,
                            )
                        val lum0 = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_BRIGHTNESS, texId0, glesCache)!!
                        val lum1 = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_DARKNESS, texId1, glesCache)!!
                        val proc = bumpCache.getOrCreate(LegacySurfaceMaterial.BUMP_WOODGRAIN, null, glesCache)!!
                        scratchDrawItems +=
                            drawItem(
                                localId = 1L,
                                mesh = "face_lum_0",
                                textureGlId = 600,
                                normalTexGlId = lum0.glId,
                                normalTexFlipY = lum0.isTopDown,
                                isTransparent = true,
                            )
                        scratchDrawItems +=
                            drawItem(
                                localId = 2L,
                                mesh = "face_lum_1",
                                textureGlId = 601,
                                normalTexGlId = lum1.glId,
                                normalTexFlipY = lum1.isTopDown,
                            )
                        scratchDrawItems +=
                            drawItem(
                                localId = 3L,
                                mesh = "face_proc",
                                textureGlId = 602,
                                normalTexGlId = proc.glId,
                                normalTexFlipY = proc.isTopDown,
                            )
                        scratchDrawItems
                    } finally {
                        isBuildingDrawItems = false
                    }
                }

            // Flushing GlesTextureCache scrubs luminance bump handles and invalidates retainedCache,
            // while keeping procedural and explicit normal handles intact.
            glesCache.flushCachedTextures()
            assertTrue("Post-build luminance flush must invalidate retained draw cache", retainedCache.isDirty)

            val face0 = buckets.transparent.single()
            assertEquals(600, face0.textureGlId)
            assertEquals(0, face0.normalTexGlId)
            assertFalse(face0.hasNormalMap)
            assertFalse(face0.normalTexFlipY)

            val face1 = buckets.opaque.first { it.localId == 2L }
            assertEquals(601, face1.textureGlId)
            assertEquals(0, face1.normalTexGlId)
            assertFalse(face1.hasNormalMap)
            assertFalse(face1.normalTexFlipY)

            val faceProc = buckets.opaque.first { it.localId == 3L }
            assertTrue("Procedural face should still have its normal map after texture flush", faceProc.hasNormalMap)
            assertTrue(faceProc.normalTexGlId != 0)

            // Destroying GlesLegacyBumpCache scrubs the procedural normal handle too.
            bumpCache.destroy()
            val faceProcAfterDestroy = buckets.opaque.first { it.localId == 3L }
            assertEquals(0, faceProcAfterDestroy.normalTexGlId)
            assertFalse(faceProcAfterDestroy.hasNormalMap)
            assertEquals(602, faceProcAfterDestroy.textureGlId)

            // Explicit normal map not owned by either cache stays untouched.
            val explicitAfterFlush = buckets.opaque.first { it.localId == 1000L }
            assertEquals(explicitNormalGlId, explicitAfterFlush.normalTexGlId)
            assertTrue(explicitAfterFlush.hasNormalMap)
            for (deleted in deletedIds) {
                assertFalse("Deleted GL ID $deleted must not be tracked as referenced", retainedCache.isTextureReferenced(deleted))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearingCallbackBeforeContextLossAndDestroySkipsStaleNotifications() {
        var nextGlId = 4000
        var callbackCount = 0
        val deletedIds = ArrayList<Int>()

        val cache = GlesLegacyBumpCache(
            uploadNormalTexture = { data ->
                GlesLegacyBumpCache.Entry(glId = nextGlId++, isTopDown = data.isTopDown)
            },
            deleteGlTextures = { ids ->
                for (id in ids) {
                    deletedIds += id
                }
            },
        )
        cache.onBeforeDestroyTexture = { callbackCount++ }

        val proc = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BARK, null)!!

        // Context loss: detach callback first, reset without GL delete calls.
        cache.onBeforeDestroyTexture = null
        cache.resetAfterContextLoss()
        assertEquals(0, callbackCount)
        assertTrue("resetAfterContextLoss must not call glDeleteTextures", deletedIds.isEmpty())

        // Re-populate and tear down via destroy() with callback detached.
        cache.onBeforeDestroyTexture = { callbackCount++ }
        val proc2 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_BARK, null)!!
        val proc3 = cache.getOrCreate(LegacySurfaceMaterial.BUMP_WEAVE, null)!!
        assertTrue(proc2.glId != proc.glId && proc3.glId != proc2.glId)

        cache.onBeforeDestroyTexture = null
        cache.destroy()
        assertEquals(0, callbackCount)
        assertEquals(setOf(proc2.glId, proc3.glId), deletedIds.toSet())
    }

    companion object {
        private const val WHITE_TEX = 1
    }
}
