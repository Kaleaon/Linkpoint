package app.linkpoint.viewer.world

import android.opengl.GLES20
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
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
import app.linkpoint.viewer.world.gles.GlesTextureGlOps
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
import java.nio.ByteBuffer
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
        val es3Full = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 9, isEs3 = true, maxTextureSize = 2048)
        assertNotNull(es3Full)
        assertEquals(0, es3Full!!.startLevel)
        assertEquals(256, es3Full.uploadWidth)
        assertEquals(256, es3Full.uploadHeight)
        assertEquals(9, es3Full.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es3Full.wrapMode)
        assertTrue(es3Full.useMipmapFilter)
        assertNull(es3Full.maxLevelToSet)

        // ES 3.0 partial mip chain (4 of 9 levels): sets GL_TEXTURE_MAX_LEVEL = 3.
        val es3Partial = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 4, isEs3 = true, maxTextureSize = 2048)
        assertNotNull(es3Partial)
        assertEquals(0, es3Partial!!.startLevel)
        assertEquals(4, es3Partial.levelsToUpload)
        assertTrue(es3Partial.useMipmapFilter)
        assertEquals(3, es3Partial.maxLevelToSet)

        // ES 2.0 NPOT texture: must use GL_CLAMP_TO_EDGE and non-mipmapped single level.
        val es2Npot = GlesTextureCache.planCompressedUpload(300, 200, availableLevels = 5, isEs3 = false, maxTextureSize = 2048)
        assertNotNull(es2Npot)
        assertEquals(0, es2Npot!!.startLevel)
        assertEquals(300, es2Npot.uploadWidth)
        assertEquals(200, es2Npot.uploadHeight)
        assertEquals(1, es2Npot.levelsToUpload)
        assertEquals(GlesTextureCache.GL_CLAMP_TO_EDGE_ENUM, es2Npot.wrapMode)
        assertFalse(es2Npot.useMipmapFilter)
        assertNull(es2Npot.maxLevelToSet)

        // ES 2.0 POT with partial mip chain: falls back to level 0 non-mipmapped (ES 2.0 lacks GL_TEXTURE_MAX_LEVEL).
        val es2Partial = GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 4, isEs3 = false, maxTextureSize = 2048)
        assertNotNull(es2Partial)
        assertEquals(0, es2Partial!!.startLevel)
        assertEquals(1, es2Partial.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es2Partial.wrapMode)
        assertFalse(es2Partial.useMipmapFilter)
        assertNull(es2Partial.maxLevelToSet)
    }

    @Test
    fun compressedUploadPlanClampsOversizedMipsAndRejectsUnfittableTextures() {
        // ES 3.0 oversized 4096x4096 full mip chain (13 levels) clamped to maxTextureSize = 1024 -> starts at level 2 (1024x1024, 11 levels).
        val es3ClampedFull = GlesTextureCache.planCompressedUpload(4096, 4096, availableLevels = 13, isEs3 = true, maxTextureSize = 1024)
        assertNotNull(es3ClampedFull)
        assertEquals(2, es3ClampedFull!!.startLevel)
        assertEquals(1024, es3ClampedFull.uploadWidth)
        assertEquals(1024, es3ClampedFull.uploadHeight)
        assertEquals(11, es3ClampedFull.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es3ClampedFull.wrapMode)
        assertTrue(es3ClampedFull.useMipmapFilter)
        assertNull(es3ClampedFull.maxLevelToSet)

        // ES 3.0 oversized partial mip chain (4096x4096, 5 levels) clamped to 2048 -> starts at level 1 (2048x2048, 4 levels, maxLevel = 3).
        val es3ClampedPartial = GlesTextureCache.planCompressedUpload(4096, 4096, availableLevels = 5, isEs3 = true, maxTextureSize = 2048)
        assertNotNull(es3ClampedPartial)
        assertEquals(1, es3ClampedPartial!!.startLevel)
        assertEquals(2048, es3ClampedPartial.uploadWidth)
        assertEquals(2048, es3ClampedPartial.uploadHeight)
        assertEquals(4, es3ClampedPartial.levelsToUpload)
        assertTrue(es3ClampedPartial.useMipmapFilter)
        assertEquals(3, es3ClampedPartial.maxLevelToSet)

        // ES 2.0 oversized NPOT mip chain (600x400, 5 levels) clamped to 256 -> starts at level 2 (150x100), NPOT clamp & single level.
        val es2ClampedNpot = GlesTextureCache.planCompressedUpload(600, 400, availableLevels = 5, isEs3 = false, maxTextureSize = 256)
        assertNotNull(es2ClampedNpot)
        assertEquals(2, es2ClampedNpot!!.startLevel)
        assertEquals(150, es2ClampedNpot.uploadWidth)
        assertEquals(100, es2ClampedNpot.uploadHeight)
        assertEquals(1, es2ClampedNpot.levelsToUpload)
        assertEquals(GlesTextureCache.GL_CLAMP_TO_EDGE_ENUM, es2ClampedNpot.wrapMode)
        assertFalse(es2ClampedNpot.useMipmapFilter)
        assertNull(es2ClampedNpot.maxLevelToSet)

        // ES 2.0 oversized POT partial chain (2048x2048, 4 levels) clamped to 1024 -> 3 remaining levels (< 11 full) -> single level, no mipmap filter.
        val es2ClampedPartial = GlesTextureCache.planCompressedUpload(2048, 2048, availableLevels = 4, isEs3 = false, maxTextureSize = 1024)
        assertNotNull(es2ClampedPartial)
        assertEquals(1, es2ClampedPartial!!.startLevel)
        assertEquals(1024, es2ClampedPartial.uploadWidth)
        assertEquals(1024, es2ClampedPartial.uploadHeight)
        assertEquals(1, es2ClampedPartial.levelsToUpload)
        assertEquals(GlesTextureCache.GL_REPEAT_ENUM, es2ClampedPartial.wrapMode)
        assertFalse(es2ClampedPartial.useMipmapFilter)
        assertNull(es2ClampedPartial.maxLevelToSet)

        // Single-level oversized compressed texture cannot fit maxTextureSize -> returns null.
        assertNull(GlesTextureCache.planCompressedUpload(4096, 4096, availableLevels = 1, isEs3 = true, maxTextureSize = 2048))
        assertNull(GlesTextureCache.planCompressedUpload(4096, 4096, availableLevels = 1, isEs3 = false, maxTextureSize = 2048))

        // Multi-level oversized chain whose smallest available mip still exceeds maxTextureSize -> returns null.
        assertNull(GlesTextureCache.planCompressedUpload(4096, 2048, availableLevels = 2, isEs3 = true, maxTextureSize = 1024))

        // Invalid dimensions or empty mip chain -> returns null.
        assertNull(GlesTextureCache.planCompressedUpload(0, 256, availableLevels = 1, isEs3 = true, maxTextureSize = 2048))
        assertNull(GlesTextureCache.planCompressedUpload(256, 256, availableLevels = 0, isEs3 = true, maxTextureSize = 2048))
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

    private class FakeGlesTextureGlOps(
        private var nextHandle: Int = 101,
    ) : GlesTextureGlOps {
        val deletedIds = ArrayList<Int>()
        val unpackAlignments = ArrayList<Int>()
        val texImageTypes = ArrayList<Int>()
        val staleErrors = ArrayDeque<Int>()
        var boundTextureId: Int = -1
        var texImageError: Int = GLES20.GL_NO_ERROR
        var texImageErrorOnLevel: Int? = null
        var generateMipmapError: Int = GLES20.GL_NO_ERROR
        private var pendingError: Int = GLES20.GL_NO_ERROR

        override fun glGenTexture(): Int = nextHandle++

        override fun glDeleteTexture(glId: Int) {
            deletedIds += glId
        }

        override fun glActiveTexture(texture: Int) = Unit

        override fun glBindTexture(target: Int, texture: Int) {
            if (target == GLES20.GL_TEXTURE_2D) {
                boundTextureId = texture
            }
        }

        override fun glTexParameteri(target: Int, pname: Int, param: Int) = Unit

        override fun glPixelStorei(pname: Int, param: Int) {
            if (pname == GLES20.GL_UNPACK_ALIGNMENT) {
                unpackAlignments += param
            }
        }

        override fun glTexImage2D(
            target: Int,
            level: Int,
            internalFormat: Int,
            width: Int,
            height: Int,
            border: Int,
            format: Int,
            type: Int,
            pixels: ByteBuffer,
        ) {
            texImageTypes += type
            val levelMatches = texImageErrorOnLevel == null || texImageErrorOnLevel == level
            if (levelMatches && texImageError != GLES20.GL_NO_ERROR && pendingError == GLES20.GL_NO_ERROR) {
                pendingError = texImageError
            }
        }

        override fun glCompressedTexImage2D(
            target: Int,
            level: Int,
            internalFormat: Int,
            width: Int,
            height: Int,
            border: Int,
            imageSize: Int,
            data: ByteBuffer,
        ) = Unit

        override fun glGenerateMipmap(target: Int) {
            if (generateMipmapError != GLES20.GL_NO_ERROR && pendingError == GLES20.GL_NO_ERROR) {
                pendingError = generateMipmapError
            }
        }

        override fun glGetError(): Int {
            if (staleErrors.isNotEmpty()) {
                return staleErrors.removeFirst()
            }
            val err = pendingError
            pendingError = GLES20.GL_NO_ERROR
            return err
        }
    }

    @Test
    fun uncompressedUploadFailureDeletesHandlePreservesPoolBufferAndRetriesAfterErrorsClear() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val glOps = FakeGlesTextureGlOps(nextHandle = 101)
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                blockCompressor = null,
                glOps = glOps,
            )

            val texId = UUID.randomUUID()
            val _ = pool.putTexture(texId, makeUncompressedTextureData(64, 64, hasAlpha = true))

            // 1. glTexImage2D fails with GL_OUT_OF_MEMORY -> handle deleted, not resident, CPU buffer kept.
            glOps.texImageError = GLES20.GL_OUT_OF_MEMORY
            assertNull(cache.get(texId))
            assertEquals(listOf(101), glOps.deletedIds)
            assertEquals(0, glOps.boundTextureId)
            assertNull(cache.peekResident(texId))
            assertEquals(0L, cache.textureBytesUsed)
            assertNotNull("Failed upload must leave CPU buffer in sharedPool for retry", pool.peekTexture(texId))

            // 2. glTexImage2D succeeds but glGenerateMipmap fails -> handle deleted, CPU buffer kept.
            glOps.texImageError = GLES20.GL_NO_ERROR
            glOps.generateMipmapError = GLES20.GL_OUT_OF_MEMORY
            assertNull(cache.get(texId))
            assertEquals(listOf(101, 102), glOps.deletedIds)
            assertEquals(0, glOps.boundTextureId)
            assertNull(cache.peekResident(texId))
            assertNotNull("Failed glGenerateMipmap must leave CPU buffer in sharedPool", pool.peekTexture(texId))

            // 3. Stale pre-existing GL errors are drained before upload; retry succeeds and consumes CPU buffer.
            glOps.generateMipmapError = GLES20.GL_NO_ERROR
            glOps.staleErrors.addLast(GLES20.GL_INVALID_ENUM)
            glOps.staleErrors.addLast(GLES20.GL_INVALID_VALUE)
            glOps.staleErrors.addLast(GLES20.GL_INVALID_OPERATION)
            val uploaded = cache.get(texId)
            assertNotNull("Retry after VRAM recovery must succeed", uploaded)
            assertEquals(103, uploaded!!.glId)
            assertTrue("All stale GL errors must be drained before upload", glOps.staleErrors.isEmpty())
            assertEquals(0, glOps.boundTextureId)
            assertEquals(103, cache.peekResident(texId)?.glId)
            assertNull("Successful upload must consume CPU buffer from sharedPool", pool.peekTexture(texId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rgb565UploadFailureRestoresUnpackAlignmentUnbindsTextureAndPreservesPoolBuffer() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val glOps = FakeGlesTextureGlOps(nextHandle = 201)
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                blockCompressor = null,
                glOps = glOps,
            )
            // Enable compact RGB565 upload path via CONSTRAINED tier startup snapshot.
            cache.beginFrame(AdaptiveFrameGovernor(deviceTier = DeviceTier.CONSTRAINED).currentSnapshot)

            val texId = UUID.randomUUID()
            val _ = pool.putTexture(texId, makeUncompressedTextureData(32, 32, hasAlpha = false))
            glOps.texImageError = GLES20.GL_OUT_OF_MEMORY

            assertNull(cache.get(texId))
            assertEquals(listOf(GLES20.GL_UNSIGNED_SHORT_5_6_5), glOps.texImageTypes)
            assertEquals(listOf(2, 1), glOps.unpackAlignments)
            assertEquals(0, glOps.boundTextureId)
            assertEquals(listOf(201), glOps.deletedIds)
            assertNull(cache.peekResident(texId))
            assertNotNull(pool.peekTexture(texId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun normalMipChainUploadFailureDeletesHandleSkipsTopDownAndPreservesPoolBuffer() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val glOps = FakeGlesTextureGlOps(nextHandle = 301)
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                blockCompressor = null,
                glOps = glOps,
            )

            val rg8Id = UUID.randomUUID()
            val rg8Normal = TextureData(
                width = 4,
                height = 4,
                hasAlpha = false,
                levels = listOf(
                    ByteArray(4 * 4 * 2),
                    ByteArray(2 * 2 * 2),
                    ByteArray(1 * 1 * 2),
                ),
                pixelFormat = TexturePixelFormat.RG8,
                usage = TextureUsage.TANGENT_NORMAL,
                isTopDown = true,
            )
            val _ = pool.putTexture(rg8Id, rg8Normal)

            // Fail on mip level 1 -> handle deleted, not tracked as top-down, not resident, CPU buffer kept.
            glOps.texImageError = GLES20.GL_OUT_OF_MEMORY
            glOps.texImageErrorOnLevel = 1
            assertNull(cache.get(rg8Id, usage = TextureUsage.TANGENT_NORMAL))
            assertEquals(listOf(301), glOps.deletedIds)
            assertEquals(0, glOps.boundTextureId)
            assertFalse(cache.isTopDownGlId(301))
            assertNull(cache.peekResident(rg8Id, usage = TextureUsage.TANGENT_NORMAL))
            assertEquals(0L, cache.textureBytesUsed)
            assertNotNull(pool.peekTexture(rg8Id))

            // Retry after VRAM pressure clears -> succeeds, tracked as top-down, CPU buffer consumed.
            glOps.texImageError = GLES20.GL_NO_ERROR
            glOps.texImageErrorOnLevel = null
            val uploaded = cache.get(rg8Id, usage = TextureUsage.TANGENT_NORMAL)
            assertNotNull(uploaded)
            assertEquals(302, uploaded!!.glId)
            assertTrue(uploaded.isTopDown)
            assertTrue(cache.isTopDownGlId(302))
            assertEquals(302, cache.peekResident(rg8Id, usage = TextureUsage.TANGENT_NORMAL)?.glId)
            assertNull(pool.peekTexture(rg8Id))
        } finally {
            scope.cancel()
        }
    }
}
