package app.linkpoint.viewer.world

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.Water
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesEnvironmentPasses
import app.linkpoint.viewer.world.gles.GlesHudPass
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Behavioral JVM unit tests verifying lazy active-UUID protection and unbind LRU touches across
 * [GlesTextureCache], [GlesEnvironmentPasses], [GlesHudPass], and [RetainedGlesDrawCache].
 */
class GlesActiveTextureCollectorTest {
    private val stubHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun sampleRgbaTexture(size: Int = 32): TextureData = TextureData(
        width = size,
        height = size,
        hasAlpha = false,
        levels = listOf(ByteArray(size * size * 4) { 0x7F }),
        isFullyTransparent = false,
        isPreviewMip = false,
        targetMaxDimension = size,
        pixelFormat = TexturePixelFormat.RGBA8,
    )

    private data class CacheHarness(
        val scope: CoroutineScope,
        val pool: SharedRenderResourcePool,
        val fetcher: TextureFetcher,
        val cache: GlesTextureCache,
        val deletedGlIds: MutableList<Int>,
    ) {
        fun close() {
            pool.shutdown()
            scope.cancel()
        }
    }

    private fun createCacheHarness(): CacheHarness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        val fetcher = TextureFetcher(stubHttp, scope, { null })
        val nextGlId = AtomicInteger(100)
        val deletedGlIds = ArrayList<Int>()
        val cache = GlesTextureCache(
            fetcher = fetcher,
            isEs3 = true,
            sharedPool = pool,
            uploadOverride = { _, data ->
                GlesTexture(
                    glId = nextGlId.getAndIncrement(),
                    hasAlpha = data.hasAlpha,
                    width = data.width,
                    height = data.height,
                    isFullyTransparent = data.isFullyTransparent,
                    isPreviewMip = data.isPreviewMip,
                    targetMaxDimension = data.targetMaxDimension,
                )
            },
            deleteOverride = { glId -> deletedGlIds += glId },
            clockNs = { 1_000_000L },
        )
        return CacheHarness(scope, pool, fetcher, cache, deletedGlIds)
    }

    @Test
    fun glesTextureCacheProtectsCollectedActiveUuidsAcrossEvictForAndForegroundTrimAfterMultipleBeginFrameRotations() {
        val harness = createCacheHarness()
        try {
            val data = sampleRgbaTexture(size = 32)
            val singleTexBytes = TextureEviction.gpuBytes(data)
            val activeWorldId = UUID.randomUUID()
            val activePbrId = UUID.randomUUID()
            val staleId = UUID.randomUUID()
            val incomingId = UUID.randomUUID()

            harness.pool.putTexture(activeWorldId, data)
            harness.pool.putTexture(activePbrId, data)
            harness.pool.putTexture(staleId, data)
            harness.pool.putTexture(incomingId, data)

            // Budget fits 3 textures; uploading a 4th forces evictFor.
            harness.cache.budgetBytes = singleTexBytes * 3L
            val activeSet = mutableSetOf(activeWorldId, activePbrId)
            var collectorInvocations = 0
            harness.cache.collectActiveTextureIds = {
                collectorInvocations++
                activeSet.toSet()
            }

            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(activeWorldId))
            assertNotNull(harness.cache.get(activePbrId))
            assertNotNull(harness.cache.get(staleId))
            assertEquals("Collector must not run when within budget", 0, collectorInvocations)

            // Advance more than 2 beginFrame rotations without touching active textures,
            // simulating retained draw cache hits across steady-state frames.
            repeat(5) { harness.cache.beginFrame() }
            assertEquals("beginFrame rotations must not invoke collector", 0, collectorInvocations)

            // Uploading incomingId exceeds budget -> evictFor must invoke collector and evict staleId only.
            assertNotNull(harness.cache.get(incomingId))
            assertTrue("Over-budget evictFor must invoke collector", collectorInvocations >= 1)
            assertNotNull("Active world texture must survive evictFor", harness.cache.peekResident(activeWorldId))
            assertNotNull("Active PBR texture must survive evictFor", harness.cache.peekResident(activePbrId))
            assertNull("Inactive stale texture must be evicted", harness.cache.peekResident(staleId))
            assertNotNull("Incoming texture must remain resident", harness.cache.peekResident(incomingId))

            // Foreground memory trims (MODERATE, NORMAL, AGGRESSIVE with protectActiveFrame = true)
            // after more frame rotations must still preserve collected active UUIDs while evicting incomingId.
            repeat(4) { harness.cache.beginFrame() }
            harness.cache.trimMemory(MemoryTrimTier.MODERATE, protectActiveFrame = true)
            harness.cache.trimMemory(MemoryTrimTier.NORMAL, protectActiveFrame = true)
            harness.cache.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)

            assertNotNull("Active world texture must survive foreground trim", harness.cache.peekResident(activeWorldId))
            assertNotNull("Active PBR texture must survive foreground trim", harness.cache.peekResident(activePbrId))
            assertNull("Unprotected texture must be evicted by foreground trim", harness.cache.peekResident(incomingId))
        } finally {
            harness.close()
        }
    }

    @Test
    fun glesTextureCacheAggressiveTrimWithProtectActiveFrameFalseEvictsAllResidentTextures() {
        val harness = createCacheHarness()
        try {
            val data = sampleRgbaTexture(size = 32)
            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            harness.pool.putTexture(id1, data)
            harness.pool.putTexture(id2, data)

            var collectorCalls = 0
            harness.cache.collectActiveTextureIds = {
                collectorCalls++
                setOf(id1, id2)
            }

            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(id1))
            assertNotNull(harness.cache.get(id2))
            assertEquals(0, collectorCalls)

            // Background aggressive trim must bypass collector and reclaim all VRAM.
            harness.cache.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertEquals("Background aggressive trim must not consult active collector", 0, collectorCalls)
            assertNull(harness.cache.peekResident(id1))
            assertNull(harness.cache.peekResident(id2))
            assertEquals(0L, harness.cache.textureBytesUsed)
            assertEquals(2, harness.deletedGlIds.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun glesTextureCacheTouchRefreshesLruOrderForUnboundTextures() {
        val harness = createCacheHarness()
        try {
            val data = sampleRgbaTexture(size = 32)
            val singleTexBytes = TextureEviction.gpuBytes(data)
            val idA = UUID.randomUUID()
            val idB = UUID.randomUUID()
            val idC = UUID.randomUUID()
            harness.pool.putTexture(idA, data)
            harness.pool.putTexture(idB, data)
            harness.pool.putTexture(idC, data)

            // Budget fits 2 textures.
            harness.cache.budgetBytes = singleTexBytes * 2L
            harness.cache.collectActiveTextureIds = { emptySet() }

            // Upload idA on frame 1, idB on frame 2 -> idA is older.
            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(idA))
            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(idB))

            // Advance past 2-frame window, then unbind idA (touching idA on frame 5)
            // so idB is now least-recently-unbound.
            repeat(3) { harness.cache.beginFrame() }
            harness.cache.touch(idA)
            repeat(3) { harness.cache.beginFrame() }

            // Uploading idC must evict idB (older) and keep idA (more recently unbound).
            assertNotNull(harness.cache.get(idC))
            assertNotNull("More recently touched idA must remain resident", harness.cache.peekResident(idA))
            assertNull("Least-recently-unbound idB must be evicted first", harness.cache.peekResident(idB))
            assertNotNull(harness.cache.peekResident(idC))
        } finally {
            harness.close()
        }
    }

    @Test
    fun glesEnvironmentPassesCollectsTerrainDetailAndWaterNormalAndClearsOnDestroyAndContextLoss() {
        val harness = createCacheHarness()
        try {
            val data = sampleRgbaTexture(size = 16)
            val detail0 = UUID.randomUUID()
            val detail1 = UUID.randomUUID()
            val detail0Replacement = UUID.randomUUID()
            val waterNormal1 = UUID.randomUUID()
            val waterNormal2 = UUID.randomUUID()
            for (id in listOf(detail0, detail1, detail0Replacement, waterNormal1, waterNormal2)) {
                harness.pool.putTexture(id, data)
            }

            val envPasses = GlesEnvironmentPasses(harness.cache, isEs3 = true)
            val baseSample = RegionEnvironment(cycle = null, dayLength = 14400.0, dayOffset = 0.0).sample(0.0)
            val lighting = Lighting()

            fun waterWithNormal(normalMap: UUID): Water {
                val w = baseSample.water
                return Water(
                    fogColor = w.fogColor,
                    fogDensity = w.fogDensity,
                    fogMod = w.fogMod,
                    fresnelOffset = w.fresnelOffset,
                    fresnelScale = w.fresnelScale,
                    blurMultiplier = w.blurMultiplier,
                    normalScale = w.normalScale,
                    scaleAbove = w.scaleAbove,
                    scaleBelow = w.scaleBelow,
                    wave1Direction = w.wave1Direction,
                    wave2Direction = w.wave2Direction,
                    normalMap = normalMap,
                    transparentTexture = w.transparentTexture,
                )
            }

            fun terrainInfo(details: List<UUID>): TerrainInfo = TerrainInfo(
                detailTextureIds = details,
                startHeights = floatArrayOf(10f, 10f, 10f, 10f),
                heightRanges = floatArrayOf(20f, 20f, 20f, 20f),
            )

            harness.cache.beginFrame()
            val sample1 = EnvSample(
                sky = baseSample.sky,
                water = waterWithNormal(waterNormal1),
                state = baseSample.state,
                estimated = false,
            )
            envPasses.updateEnvironment(sample1, waterHeight = 20f, camera = floatArrayOf(0f, 0f, 25f), lighting = lighting)
            envPasses.updateTerrain(
                h = Heightmap(),
                info = terrainInfo(listOf(detail0, detail1, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID)),
                gridX = 0,
                gridY = 0,
                nowNanos = 1_000_000L,
            )

            val active = HashSet<UUID>()
            envPasses.collectActiveTextures(active)
            assertEquals(setOf(detail0, detail1, waterNormal1), active)

            // Replace detail0 and waterNormal1 -> active set updates and previous UUIDs are no longer reported.
            val sample2 = EnvSample(
                sky = baseSample.sky,
                water = waterWithNormal(waterNormal2),
                state = baseSample.state,
                estimated = false,
            )
            envPasses.updateEnvironment(sample2, waterHeight = 20f, camera = floatArrayOf(0f, 0f, 25f), lighting = lighting)
            envPasses.updateTerrain(
                h = Heightmap(),
                info = terrainInfo(listOf(detail0Replacement, detail1, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID)),
                gridX = 0,
                gridY = 0,
                nowNanos = 2_000_000L,
            )

            active.clear()
            envPasses.collectActiveTextures(active)
            assertEquals(setOf(detail0Replacement, detail1, waterNormal2), active)

            // handleContextLost() clears detailIds and waterNormalId without touching GL.
            envPasses.handleContextLost()
            active.clear()
            envPasses.collectActiveTextures(active)
            assertTrue("handleContextLost must clear active terrain and water UUIDs", active.isEmpty())

            // Re-populate and verify destroy() also clears detailIds and waterNormalId.
            envPasses.updateEnvironment(sample2, waterHeight = 20f, camera = floatArrayOf(0f, 0f, 25f), lighting = lighting)
            envPasses.updateTerrain(
                h = Heightmap(),
                info = terrainInfo(listOf(detail0Replacement, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID)),
                gridX = 0,
                gridY = 0,
                nowNanos = 3_000_000L,
            )
            active.clear()
            envPasses.collectActiveTextures(active)
            assertEquals(setOf(detail0Replacement, waterNormal2), active)

            envPasses.destroy()
            active.clear()
            envPasses.collectActiveTextures(active)
            assertTrue("destroy must clear active terrain and water UUIDs", active.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun glesHudPassCollectsResidentHudFaceTexturesOmitsDetachedSlotsAndTouchesUnboundTextures() {
        val harness = createCacheHarness()
        try {
            val session = ViewerSession(stubHttp, harness.scope)
            val meshes = MeshFetcher(stubHttp, harness.scope, { null })
            val sculpts = SculptFetcher(stubHttp, harness.scope, { null })

            val hud1Tex = UUID.randomUUID()
            val hud2Tex = UUID.randomUUID()
            val data = sampleRgbaTexture(size = 16)
            val singleTexBytes = TextureEviction.gpuBytes(data)
            val fillerTex = UUID.randomUUID()
            harness.pool.putTexture(hud1Tex, data)
            harness.pool.putTexture(hud2Tex, data)
            harness.pool.putTexture(fillerTex, data)

            fun faceApp(textureId: UUID): FaceAppearance = FaceAppearance(
                textureId = textureId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            )

            val hud1Obj = SimObject(
                localId = 101L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.2f, 0.2f, 0.2f),
                attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                textures = TextureEntry(
                    default = faceApp(hud1Tex),
                    faces = mapOf(1 to faceApp(AvatarTextureSlots.IMG_INVISIBLE)),
                ),
            )
            val hud2Obj = SimObject(
                localId = 102L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.2f, 0.2f, 0.2f),
                attachmentPoint = AttachmentPoint.HUD_BOTTOM_RIGHT,
                textures = TextureEntry(
                    default = faceApp(hud2Tex),
                    faces = emptyMap(),
                ),
            )
            session.scene.putForTest(hud1Obj)
            session.scene.putForTest(hud2Obj)

            val hudPass = GlesHudPass(
                session = session,
                meshes = meshes,
                sculpts = sculpts,
                textures = harness.cache,
                isEs3 = true,
                uploadFacesOverride = { _, _ ->
                    listOf(
                        GlesMeshBuffer(
                            vbo = 0,
                            ibo = 0,
                            indexCount = 6,
                            indexType = 0,
                            vertexCount = 4,
                            faceIndex = 0,
                            isRigged = false,
                            boundsCenter = Vec3.ZERO,
                            boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                        ),
                        GlesMeshBuffer(
                            vbo = 0,
                            ibo = 0,
                            indexCount = 6,
                            indexType = 0,
                            vertexCount = 4,
                            faceIndex = 1,
                            isRigged = false,
                            boundsCenter = Vec3.ZERO,
                            boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                        ),
                    )
                },
            )

            // Sync both HUDs (program = null skips GL draw while building slots).
            val _ = hudPass.syncAndDraw(
                program = null,
                visibleHudIds = listOf(101L, 102L),
                transformFor = { HudLayoutTransform() },
            )

            val active = HashSet<UUID>()
            hudPass.collectActiveTextures(active)
            assertEquals(
                "Active HUD textures must include real face textures and exclude invisible sentinels",
                setOf(hud1Tex, hud2Tex),
                active,
            )

            // Upload hud1Tex on frame 1, hud2Tex on frame 2, then detach hud1 on frame 6
            // so hud1Tex is touched on unbind and becomes newer than an untouched stale texture.
            harness.cache.budgetBytes = singleTexBytes * 2L
            harness.cache.collectActiveTextureIds = {
                HashSet<UUID>().also { hudPass.collectActiveTextures(it) }
            }
            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(hud1Tex))
            harness.cache.beginFrame()
            assertNotNull(harness.cache.get(hud2Tex))
            repeat(4) { harness.cache.beginFrame() }

            // Detach hud1; only hud2 stays visible.
            val _ = hudPass.syncAndDraw(
                program = null,
                visibleHudIds = listOf(102L),
                transformFor = { HudLayoutTransform() },
            )
            active.clear()
            hudPass.collectActiveTextures(active)
            assertEquals("Detached HUD slot must be omitted from collectActiveTextures", setOf(hud2Tex), active)

            // Advance past 2-frame window and upload fillerTex -> hud2Tex is protected, hud1Tex is evicted.
            repeat(3) { harness.cache.beginFrame() }
            assertNotNull(harness.cache.get(fillerTex))
            assertNotNull("Active HUD texture must survive eviction", harness.cache.peekResident(hud2Tex))
            assertNull("Detached HUD texture must be evicted once outside active set", harness.cache.peekResident(hud1Tex))

            // Detach remaining HUD -> active set becomes empty.
            val _ = hudPass.syncAndDraw(
                program = null,
                visibleHudIds = emptyList(),
                transformFor = { HudLayoutTransform() },
            )
            active.clear()
            hudPass.collectActiveTextures(active)
            assertTrue(active.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun retainedGlesDrawCacheAvoidsWhiteFallbackAndInvalidationWhenCollectorProtectsActiveDiffuseAndPbrTextures() {
        val harness = createCacheHarness()
        try {
            val data = sampleRgbaTexture(size = 32)
            val singleTexBytes = TextureEviction.gpuBytes(data)

            val diffuseId = UUID.randomUUID()
            val normalId = UUID.randomUUID()
            val mrId = UUID.randomUUID()
            val emissiveId = UUID.randomUUID()
            val offscreenStaleId = UUID.randomUUID()
            val streamingIncomingId = UUID.randomUUID()
            for (id in listOf(diffuseId, normalId, mrId, emissiveId, offscreenStaleId, streamingIncomingId)) {
                harness.pool.putTexture(id, data)
            }

            // Budget fits 5 textures; 4 are active on a PBR draw item and 1 is off-screen stale.
            harness.cache.budgetBytes = singleTexBytes * 5L
            val activeIds = setOf(diffuseId, normalId, mrId, emissiveId)
            harness.cache.collectActiveTextureIds = { activeIds }

            val drawCache = RetainedGlesDrawCache<String>(cameraCellMeters = 1.0f)
            val whiteTextureId = 1
            harness.cache.onBeforeDestroyTexture = { _, oldGlId, replacementGlId ->
                drawCache.onBeforeDestroyTexture(oldGlId, replacementGlId, whiteTextureId)
            }

            harness.cache.beginFrame()
            val diffuseTex = requireNotNull(harness.cache.get(diffuseId))
            val normalTex = requireNotNull(harness.cache.get(normalId))
            val mrTex = requireNotNull(harness.cache.get(mrId))
            val emissiveTex = requireNotNull(harness.cache.get(emissiveId))
            assertNotNull(harness.cache.get(offscreenStaleId))

            val identity = FloatArray(16)
            val buckets = drawCache.getOrRebuild(
                sceneVersion = 1L,
                glowOn = true,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                hasPendingTextures = false,
            ) {
                listOf(
                    GlesDrawItem(
                        localId = 42L,
                        mesh = "pbr_object",
                        modelMatrix = identity,
                        textureGlId = diffuseTex.glId,
                        colorR = 1f,
                        colorG = 1f,
                        colorB = 1f,
                        colorA = 1f,
                        isPbr = true,
                        normalTexGlId = normalTex.glId,
                        mrTexGlId = mrTex.glId,
                        emissiveTexGlId = emissiveTex.glId,
                        hasNormalMap = true,
                        hasMrMap = true,
                        hasEmissiveMap = true,
                    ),
                )
            }
            assertFalse(drawCache.isDirty)
            assertEquals(1L, drawCache.rebuildCount)

            // Simulate 5 steady-state frames hitting retainedDrawCache (no buildDrawItems calls),
            // then stream an over-budget texture, advance 3 more frames so streamingIncomingId leaves
            // the 2-frame LRU window, and trigger a foreground memory trim.
            repeat(5) { harness.cache.beginFrame() }
            assertNotNull(harness.cache.get(streamingIncomingId))
            repeat(3) { harness.cache.beginFrame() }
            harness.cache.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)

            // Active diffuse and PBR handles must stay intact without whiteTextureId fallback or invalidation.
            assertFalse("Protected active textures must not invalidate RetainedGlesDrawCache", drawCache.isDirty)
            val item = buckets.opaque.single()
            assertEquals(diffuseTex.glId, item.textureGlId)
            assertEquals(normalTex.glId, item.normalTexGlId)
            assertEquals(mrTex.glId, item.mrTexGlId)
            assertEquals(emissiveTex.glId, item.emissiveTexGlId)
            assertTrue(item.hasNormalMap)
            assertTrue(item.hasMrMap)
            assertTrue(item.hasEmissiveMap)
            assertNull("Off-screen stale texture must be evicted", harness.cache.peekResident(offscreenStaleId))
            assertNull("Unprotected incoming texture must be evicted by foreground trim", harness.cache.peekResident(streamingIncomingId))

            // Next frame reuses the retained draw cache cleanly without rebuilding.
            val reused = drawCache.getOrRebuild(
                sceneVersion = 1L,
                glowOn = true,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                hasPendingTextures = false,
            ) {
                error("RetainedGlesDrawCache must reuse buckets when active textures survive eviction")
            }
            assertEquals(1L, drawCache.rebuildCount)
            assertEquals(1L, drawCache.reuseHits)
            assertEquals(diffuseTex.glId, reused.opaque.single().textureGlId)
        } finally {
            harness.close()
        }
    }
}
