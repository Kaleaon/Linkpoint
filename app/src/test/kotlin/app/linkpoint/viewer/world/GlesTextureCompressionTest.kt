package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.GlesHudDrawPlanner
import app.linkpoint.viewer.world.gles.GlesHudFaceCandidate
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.GlesTextureCompressionPolicy
import app.linkpoint.viewer.world.gles.handleGlesTerrainDetailTextureDestroy
import app.linkpoint.viewer.world.gles.reconcileGlesTerrainDetailSlots
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GlesTextureCompressionTest {
    private val dummyHttp = object : Http {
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

    private fun makeCompressedTextureData(
        width: Int,
        height: Int,
        format: TexturePixelFormat,
        hasAlpha: Boolean,
    ): TextureData {
        val levels = ArrayList<ByteArray>()
        var w = width
        var h = height
        while (true) {
            levels += ByteArray(format.mipLevelBytes(w, h).toInt())
            if (w <= 1 && h <= 1) break
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
        }
        return TextureData(
            width = width,
            height = height,
            hasAlpha = hasAlpha,
            levels = levels,
            pixelFormat = format,
        )
    }

    private fun makeUncompressedTextureData(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
    ): TextureData = TextureData(
        width = width,
        height = height,
        hasAlpha = hasAlpha,
        levels = listOf(ByteArray(width * height * 4)),
        pixelFormat = TexturePixelFormat.RGBA8,
    )

    @Test
    fun compressionPolicySelectsAstc4x4FromExtensionOrFormatList() {
        val fromExt = GlesTextureCompressionPolicy.selectCompressionProfile(
            glMajorVersion = 3,
            extensions = "GL_OES_rgb8_rgba8 GL_KHR_texture_compression_astc_ldr GL_EXT_color_buffer_half_float",
            compressedFormats = intArrayOf(),
        )
        assertEquals(TexturePixelFormat.ASTC_4X4, fromExt.opaqueFormat)
        assertEquals(TexturePixelFormat.ASTC_4X4, fromExt.alphaFormat)
        assertTrue(fromExt.isEnabled)

        val fromFormatList = GlesTextureCompressionPolicy.selectCompressionProfile(
            glMajorVersion = 2,
            extensions = null,
            compressedFormats = intArrayOf(GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA_ASTC_4x4_KHR),
        )
        assertEquals(TexturePixelFormat.ASTC_4X4, fromFormatList.opaqueFormat)
        assertEquals(TexturePixelFormat.ASTC_4X4, fromFormatList.alphaFormat)
        assertTrue(fromFormatList.isEnabled)
    }

    @Test
    fun compressionPolicySelectsEs3MandatoryEtc2WhenAstcUnavailable() {
        val profile = GlesTextureCompressionPolicy.selectCompressionProfile(
            glMajorVersion = 3,
            extensions = "GL_OES_rgb8_rgba8",
            compressedFormats = intArrayOf(),
        )
        assertEquals(TexturePixelFormat.ETC2_RGB8, profile.opaqueFormat)
        assertEquals(TexturePixelFormat.ETC2_EAC_RGBA8, profile.alphaFormat)
        assertTrue(profile.isEnabled)
    }

    @Test
    fun compressionPolicyFallsBackToUncompressedOnLegacyEs2WithoutExtensions() {
        val profile = GlesTextureCompressionPolicy.selectCompressionProfile(
            glMajorVersion = 2,
            extensions = "GL_OES_rgb8_rgba8 GL_OES_depth24",
            compressedFormats = intArrayOf(),
        )
        assertEquals(TextureCompressionProfile.UNCOMPRESSED, profile)
        assertFalse(profile.isEnabled)

        val es2PartialEtc2 = GlesTextureCompressionPolicy.selectCompressionProfile(
            glMajorVersion = 2,
            extensions = "",
            compressedFormats = intArrayOf(GlesTextureCompressionPolicy.GL_COMPRESSED_RGB8_ETC2),
        )
        assertEquals(TexturePixelFormat.ETC2_RGB8, es2PartialEtc2.opaqueFormat)
        assertEquals(TexturePixelFormat.RGBA8, es2PartialEtc2.alphaFormat)
    }

    @Test
    fun glCompressedInternalFormatMapsAllPixelFormats() {
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA_ASTC_4x4_KHR,
            GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.ASTC_4X4),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGB8_ETC2,
            GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.ETC2_RGB8),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA8_ETC2_EAC,
            GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8),
        )
        assertNull(GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.RGBA8))
    }

    @Test
    fun glesTextureCacheConfiguresFetcherAcceptsSupportedFormatsAndRetainsPoolEntriesOnBackendSwap() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val fakeCompressor = TextureBlockCompressor { _, w, h, fmt, _ ->
                listOf(ByteArray(fmt.mipLevelBytes(w, h).toInt()))
            }

            val astcId = UUID.randomUUID()
            val etc2RgbId = UUID.randomUUID()
            val etc2RgbaId = UUID.randomUUID()
            val rgbaId = UUID.randomUUID()
            val _ = pool.putTexture(astcId, makeCompressedTextureData(64, 64, TexturePixelFormat.ASTC_4X4, hasAlpha = false))
            val _ = pool.putTexture(etc2RgbId, makeCompressedTextureData(64, 64, TexturePixelFormat.ETC2_RGB8, hasAlpha = false))
            val _ = pool.putTexture(etc2RgbaId, makeCompressedTextureData(64, 64, TexturePixelFormat.ETC2_EAC_RGBA8, hasAlpha = true))
            val _ = pool.putTexture(rgbaId, makeUncompressedTextureData(64, 64, hasAlpha = false))

            val astcProfile = TextureCompressionProfile(
                opaqueFormat = TexturePixelFormat.ASTC_4X4,
                alphaFormat = TexturePixelFormat.ASTC_4X4,
            )
            val astcCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                compressionProfile = astcProfile,
                blockCompressor = fakeCompressor,
            )
            assertEquals(astcProfile, fetcher.activeCompressionProfile)
            assertTrue(astcCache.supportsFormat(TexturePixelFormat.ASTC_4X4))
            assertTrue(astcCache.supportsFormat(TexturePixelFormat.RGBA8))
            assertFalse(astcCache.supportsFormat(TexturePixelFormat.ETC2_RGB8))
            assertFalse(astcCache.supportsFormat(TexturePixelFormat.ETC2_EAC_RGBA8))

            // Compatible ASTC and RGBA8 entries survive backend swap; incompatible ETC2 entries are purged.
            assertNotNull(pool.peekTexture(astcId))
            assertNotNull(pool.peekTexture(rgbaId))
            assertNull(pool.peekTexture(etc2RgbId))
            assertNull(pool.peekTexture(etc2RgbaId))

            // Now swap to ETC2 profile on a pool containing ASTC, ETC2, and RGBA8.
            val _ = pool.putTexture(etc2RgbId, makeCompressedTextureData(64, 64, TexturePixelFormat.ETC2_RGB8, hasAlpha = false))
            val _ = pool.putTexture(etc2RgbaId, makeCompressedTextureData(64, 64, TexturePixelFormat.ETC2_EAC_RGBA8, hasAlpha = true))
            val etc2Profile = TextureCompressionProfile(
                opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
            )
            val etc2Cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                compressionProfile = etc2Profile,
                blockCompressor = fakeCompressor,
            )
            assertEquals(etc2Profile, fetcher.activeCompressionProfile)
            assertTrue(etc2Cache.supportsFormat(TexturePixelFormat.ETC2_RGB8))
            assertTrue(etc2Cache.supportsFormat(TexturePixelFormat.ETC2_EAC_RGBA8))
            assertTrue(etc2Cache.supportsFormat(TexturePixelFormat.RGBA8))
            assertFalse(etc2Cache.supportsFormat(TexturePixelFormat.ASTC_4X4))
            assertNull(pool.peekTexture(astcId))
            assertNotNull(pool.peekTexture(etc2RgbId))
            assertNotNull(pool.peekTexture(etc2RgbaId))
            assertNotNull(pool.peekTexture(rgbaId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun estimatedGlBytesReflects4xAnd8xSavingsAndPreservesConserveRgb565() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                compressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                    alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
                ),
                blockCompressor = null,
            )

            val rgbaData = makeUncompressedTextureData(256, 256, hasAlpha = false)
            val astcData = makeCompressedTextureData(256, 256, TexturePixelFormat.ASTC_4X4, hasAlpha = true)
            val etc2RgbaData = makeCompressedTextureData(256, 256, TexturePixelFormat.ETC2_EAC_RGBA8, hasAlpha = true)
            val etc2RgbData = makeCompressedTextureData(256, 256, TexturePixelFormat.ETC2_RGB8, hasAlpha = false)

            val rgbaBytes = cache.estimatedGlBytes(rgbaData)
            val astcBytes = cache.estimatedGlBytes(astcData)
            val etc2RgbaBytes = cache.estimatedGlBytes(etc2RgbaData)
            val etc2RgbBytes = cache.estimatedGlBytes(etc2RgbData)

            assertEquals(TextureEviction.gpuBytes(rgbaData), rgbaBytes)
            assertEquals(TextureEviction.gpuBytes(astcData), astcBytes)
            assertEquals(TextureEviction.gpuBytes(etc2RgbaData), etc2RgbaBytes)
            assertEquals(TextureEviction.gpuBytes(etc2RgbData), etc2RgbBytes)

            // ASTC 4x4 & ETC2 RGBA8 are ~4x smaller than RGBA8; ETC2 RGB8 is ~8x smaller.
            assertTrue("ASTC ($astcBytes) should be ~4x smaller than RGBA8 ($rgbaBytes)", rgbaBytes.toDouble() / astcBytes.toDouble() >= 3.9)
            assertTrue("ETC2 RGBA8 ($etc2RgbaBytes) should be ~4x smaller than RGBA8 ($rgbaBytes)", rgbaBytes.toDouble() / etc2RgbaBytes.toDouble() >= 3.9)
            assertTrue("ETC2 RGB8 ($etc2RgbBytes) should be ~8x smaller than RGBA8 ($rgbaBytes)", rgbaBytes.toDouble() / etc2RgbBytes.toDouble() >= 7.8)

            // CONSERVE tier compacts uncompressed opaque RGBA8 to RGB565 (2x smaller) without distorting compressed sizes.
            val conserveBudget = AdaptiveFrameGovernor.BudgetSnapshot(
                tier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                emaFrameTimeMs = 33f,
                targetFrameTimeMs = 16.6f,
                uploadTimeBudgetNs = 900_000L,
                maxUploadsPerFrame = 2,
                maxPreloadUploadsPerFrame = 0,
                maxUploadBytesPerFrame = 1L * 1024L * 1024L,
                maxCreatePerSync = 8,
                lodScaleMultiplier = 0.68f,
                maxParticles = 384,
                particleStepDivisor = 3,
                distantDiscardBoost = 2,
                preferCompactOpaqueRgb565 = true,
                predictivePreloadsAllowed = false,
                dynamicResMaxScale = 0.72f,
                dynamicResMinScale = 0.50f,
                drawDistanceScale = 0.60f,
                sunCascadeReduction = 2,
                allowSpotShadows = false,
                allowWaterRefraction = false,
            )
            cache.beginFrame(conserveBudget)
            assertEquals(TextureEviction.gpuBytesRgb565(rgbaData), cache.estimatedGlBytes(rgbaData))
            assertEquals(
                TextureEviction.gpuBytes(rgbaData),
                cache.estimatedGlBytes(rgbaData, allowCompactRgb565 = false),
            )
            assertEquals(etc2RgbBytes, cache.estimatedGlBytes(etc2RgbData))
            assertEquals(etc2RgbBytes, cache.estimatedGlBytes(etc2RgbData, allowCompactRgb565 = false))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun constrainedStartupGovernorSnapshotEnablesRgb565CompactionFromFrameZero() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                compressionProfile = TextureCompressionProfile.UNCOMPRESSED,
                blockCompressor = null,
            )
            val opaque = makeUncompressedTextureData(256, 256, hasAlpha = false)

            // CONSTRAINED startup snapshot (BALANCED) compacts opaque RGBA8 to RGB565 from frame zero.
            val constrainedGov = AdaptiveFrameGovernor(deviceTier = DeviceTier.CONSTRAINED)
            cache.beginFrame(constrainedGov.currentSnapshot)
            assertEquals(TextureEviction.gpuBytesRgb565(opaque), cache.estimatedGlBytes(opaque))
            assertEquals(
                TextureEviction.gpuBytes(opaque),
                cache.estimatedGlBytes(opaque, allowCompactRgb565 = false),
            )

            // STANDARD and HIGH_END startup snapshots keep full RGBA8 accounting.
            for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
                val gov = AdaptiveFrameGovernor(deviceTier = tier)
                cache.beginFrame(gov.currentSnapshot)
                assertEquals(TextureEviction.gpuBytes(opaque), cache.estimatedGlBytes(opaque))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun glesTextureCacheForwardsCollectActiveTextureIdsAndDrawnObjectTracksPbrIds() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                blockCompressor = null,
            )
            assertNull(cache.collectActiveTextureIds)

            val diffuseId = UUID.randomUUID()
            val normalId = UUID.randomUUID()
            val mrId = UUID.randomUUID()
            val emissiveId = UUID.randomUUID()
            val drawn = GlesDrawnObject(
                localId = 42L,
                signature = 1,
                faces = listOf(
                    GlesMeshBuffer(
                        vbo = 0,
                        ibo = 0,
                        indexCount = 0,
                        indexType = 0,
                        vertexCount = 0,
                        faceIndex = 0,
                        isRigged = false,
                        boundsCenter = Vec3.ZERO,
                        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                    ),
                ),
                apps = listOf(null),
            )
            assertNull(drawn.appliedTextureIds[0])
            assertNull(drawn.appliedNormalIds[0])
            assertNull(drawn.appliedMrIds[0])
            assertNull(drawn.appliedEmissiveIds[0])

            drawn.appliedTextureIds[0] = diffuseId
            drawn.appliedNormalIds[0] = normalId
            drawn.appliedMrIds[0] = mrId
            drawn.appliedEmissiveIds[0] = emissiveId

            val collector: () -> Set<UUID> = {
                buildSet {
                    drawn.appliedTextureIds.filterNotNullTo(this)
                    drawn.appliedNormalIds.filterNotNullTo(this)
                    drawn.appliedMrIds.filterNotNullTo(this)
                    drawn.appliedEmissiveIds.filterNotNullTo(this)
                }
            }
            cache.collectActiveTextureIds = collector
            assertEquals(setOf(diffuseId, normalId, mrId, emissiveId), cache.collectActiveTextureIds?.invoke())

            cache.collectActiveTextureIds = null
            assertNull(cache.collectActiveTextureIds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun compressedUploadPlanHandlesPartialMipChainsAndEs2NpotSafety() {
        // ES 3.0 full 256x256 mip chain (9 levels): repeat wrap, mipmap filtering, no GL_TEXTURE_MAX_LEVEL override needed.
        val es3Full = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 9, isEs3 = true)
        assertEquals(9, es3Full.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es3Full.wrapMode)
        assertTrue(es3Full.useMipmapFilter)
        assertNull(es3Full.maxLevelToSet)

        // ES 3.0 partial mip chain (4 of 9 levels): sets GL_TEXTURE_MAX_LEVEL = 3.
        val es3Partial = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 4, isEs3 = true)
        assertEquals(4, es3Partial.levelsToUpload)
        assertTrue(es3Partial.useMipmapFilter)
        assertEquals(3, es3Partial.maxLevelToSet)

        // ES 2.0 NPOT texture: must use GL_CLAMP_TO_EDGE and non-mipmapped single level.
        val es2Npot = GlesTextureCache.planCompressedUpload(300, 200, availableLevels = 5, isEs3 = false)
        assertEquals(1, es2Npot.levelsToUpload)
        assertEquals(GlesTextureCache.GL_CLAMP_TO_EDGE_ENUM, es2Npot.wrapMode)
        assertFalse(es2Npot.useMipmapFilter)
        assertNull(es2Npot.maxLevelToSet)

        // ES 2.0 POT with partial mip chain: falls back to level 0 non-mipmapped (ES 2.0 lacks GL_TEXTURE_MAX_LEVEL).
        val es2Partial = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 4, isEs3 = false)
        assertEquals(1, es2Partial.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es2Partial.wrapMode)
        assertFalse(es2Partial.useMipmapFilter)
        assertNull(es2Partial.maxLevelToSet)
    }

    @Test
    fun texturedShadersDeclareFlipUniformsAndPreserveTangentSpaceNormalDerivatives() {
        val singleTexPrograms = listOf(
            GlesShaderProgramId.PRIM_LIT,
            GlesShaderProgramId.PRIM_UNLIT,
            GlesShaderProgramId.RIGGED_MESH,
            GlesShaderProgramId.PARTICLE,
            GlesShaderProgramId.HUD,
        )
        for (id in singleTexPrograms) {
            for (useEs3 in listOf(true, false)) {
                val fs = GlesShaderCatalog.shaderPair(id, useEs3).fragmentSource
                assertTrue("${id.name} (es3=$useEs3) must declare uTexFlipY", fs.contains("uniform float uTexFlipY;"))
                assertTrue("${id.name} (es3=$useEs3) must flip V with 1.0 -", fs.contains("1.0 - "))
            }
        }

        for (useEs3 in listOf(true, false)) {
            val terrainFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3).fragmentSource
            assertTrue("TERRAIN (es3=$useEs3) must declare uDetailFlipY", terrainFs.contains("uniform vec4 uDetailFlipY;"))
            assertTrue("TERRAIN (es3=$useEs3) must apply per-detail flip", terrainFs.contains("uDetailFlipY.x") && terrainFs.contains("uDetailFlipY.w"))

            val waterFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WATER, useEs3).fragmentSource
            assertTrue("WATER (es3=$useEs3) must declare uNormalMapFlipY", waterFs.contains("uniform float uNormalMapFlipY;"))
            assertTrue("WATER (es3=$useEs3) must flip water normal UVs", waterFs.contains("mix(uv1.y, 1.0 - uv1.y, uNormalMapFlipY)"))
        }

        // ES 3.0 litFragmentShader must declare uPbrMapFlipY and pass unflipped normUv to cotangentFrame.
        for (litId in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(litId, useEs3 = true).fragmentSource
            assertTrue("${litId.name} ES3 must declare uPbrMapFlipY", es3Fs.contains("uniform vec4 uPbrMapFlipY;"))
            assertTrue(
                "${litId.name} ES3 must sample uNormalMap with normSampleUv",
                es3Fs.contains("texture(uNormalMap, normSampleUv)"),
            )
            assertTrue(
                "${litId.name} ES3 must keep cotangentFrame derivatives on unflipped normUv",
                es3Fs.contains("cotangentFrame(geomN, vWorldPos, normUv)"),
            )
        }
    }

    @Test
    fun hudAndTerrainDetailPlannersPropagateTopDownOrientationFlags() {
        val compressedId = UUID.randomUUID()
        val uncompressedId = UUID.randomUUID()
        val identity = FloatArray(16).also {
            it[0] = 1f
            it[5] = 1f
            it[10] = 1f
            it[15] = 1f
        }
        val hudPlan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(
                    0,
                    0f,
                    identity,
                    "compressed",
                    FaceAppearance(compressedId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                ),
                GlesHudFaceCandidate(
                    0,
                    0f,
                    identity,
                    "uncompressed",
                    FaceAppearance(uncompressedId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                ),
            ),
            whiteTextureId = 99,
            resolveTexture = { id ->
                when (id) {
                    compressedId -> GlesTexture(glId = 11, hasAlpha = false, width = 64, height = 64, isTopDown = true)
                    uncompressedId -> GlesTexture(glId = 12, hasAlpha = false, width = 64, height = 64, isTopDown = false)
                    else -> null
                }
            },
        )
        assertEquals(2, hudPlan.opaque.size)
        assertTrue(hudPlan.opaque[0].textureFlipY)
        assertFalse(hudPlan.opaque[1].textureFlipY)

        // Terrain detail slots track per-slot flipY across reconcile, promotion, and eviction.
        val glIds = IntArray(4)
        val applied = BooleanArray(4)
        val ids = arrayOfNulls<UUID>(4)
        val isPreview = BooleanArray(4)
        val flipY = BooleanArray(4)
        reconcileGlesTerrainDetailSlots(
            detailTextureIds = listOf(compressedId, uncompressedId, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID),
            detailGlIds = glIds,
            detailApplied = applied,
            detailIds = ids,
            detailIsPreview = isPreview,
            resolveTexture = { id ->
                when (id) {
                    compressedId -> 11 to true
                    uncompressedId -> 12 to false
                    else -> null
                }
            },
            detailFlipY = flipY,
            resolveTopDown = { id -> id == compressedId },
        )
        assertArrayEquals(booleanArrayOf(true, false, false, false), flipY)

        // Promote slot 0 to a replacement texture with topDown = false; evict slot 1.
        handleGlesTerrainDetailTextureDestroy(
            oldGlId = 11,
            replacementGlId = 21,
            detailGlIds = glIds,
            detailApplied = applied,
            detailIds = ids,
            detailIsPreview = isPreview,
            detailFlipY = flipY,
            replacementFlipY = false,
        )
        assertEquals(21, glIds[0])
        assertFalse(flipY[0])
    }
}
