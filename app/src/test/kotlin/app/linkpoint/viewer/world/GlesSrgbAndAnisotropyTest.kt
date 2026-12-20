package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.viewer.world.gles.GlesAnisotropyPolicy
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawShadowState
import app.linkpoint.viewer.world.gles.GlesResolvedTextureBinding
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.GlesTextureCompressionPolicy
import app.linkpoint.viewer.world.gles.GlesTextureSlot
import app.linkpoint.viewer.world.gles.applyUploadedTexturesToDrawItems
import app.linkpoint.viewer.world.gles.rebindOrClearDrawItemsTexture
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.TextureColorSpace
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

/**
 * Pure-JVM unit tests for OpenGL ES 3.0 hardware sRGB decoding and anisotropic filtering:
 * - `GL_EXT_texture_filter_anisotropic` capability probing and `GraphicsPreset.anisotropyLevel` clamping
 * - Dynamic resident texture anisotropy updates in [GlesTextureCache.setAnisotropy]
 * - Hardware sRGB vs linear internal format selection across ES 3.0 and ES 2.0
 * - `forceLinearColorSpace = !isEs3` dual-role caching and memory budget accounting
 * - ES 3.0 lit/unlit shader hardware sRGB decode gating and ES 2.0 preservation
 */
class GlesSrgbAndAnisotropyTest {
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

    private fun makeRgbaData(
        width: Int = 64,
        height: Int = 64,
        usage: TextureUsage = TextureUsage.LINEAR_DATA,
    ): TextureData = TextureData(
        width = width,
        height = height,
        hasAlpha = false,
        levels = listOf(ByteArray(width * height * 4)),
        pixelFormat = TexturePixelFormat.RGBA8,
        usage = usage,
    )

    @Test
    fun anisotropyCapabilityProbingHandlesExtensionPresenceAbsenceAndInvalidQueries() {
        assertTrue(
            GlesAnisotropyPolicy.supportsAnisotropy(
                "GL_OES_rgb8_rgba8 GL_EXT_texture_filter_anisotropic GL_KHR_texture_compression_astc_ldr",
            ),
        )
        assertFalse(GlesAnisotropyPolicy.supportsAnisotropy("GL_OES_rgb8_rgba8 GL_EXT_texture_filter_anisotropic_extra"))
        assertFalse(GlesAnisotropyPolicy.supportsAnisotropy(""))
        assertFalse(GlesAnisotropyPolicy.supportsAnisotropy(null))

        // When extension is absent, queryMaxAnisotropy must not be invoked and defaults to 1.0f.
        var queried = false
        val unsupportedMax = GlesAnisotropyPolicy.resolveHardwareMaxAnisotropy(
            extensions = "GL_OES_rgb8_rgba8",
            queryMaxAnisotropy = {
                queried = true
                16.0f
            },
        )
        assertFalse(queried)
        assertEquals(1.0f, unsupportedMax, 1e-6f)

        // When extension is present, returns reported hardware ceiling (clamped to >= 1.0f).
        val supportedMax = GlesAnisotropyPolicy.resolveHardwareMaxAnisotropy(
            extensions = "GL_EXT_texture_filter_anisotropic",
            queryMaxAnisotropy = {
                queried = true
                16.0f
            },
        )
        assertTrue(queried)
        assertEquals(16.0f, supportedMax, 1e-6f)

        // Invalid or sub-1.0f driver queries default safely to 1.0f.
        assertEquals(
            1.0f,
            GlesAnisotropyPolicy.resolveHardwareMaxAnisotropy("GL_EXT_texture_filter_anisotropic") { Float.NaN },
            1e-6f,
        )
        assertEquals(
            1.0f,
            GlesAnisotropyPolicy.resolveHardwareMaxAnisotropy("GL_EXT_texture_filter_anisotropic") { 0.0f },
            1e-6f,
        )
    }

    @Test
    fun presetAnisotropyLevelsClampToHardwareLimitsWhenPresentOrAbsent() {
        // Extension absent (hardware max 1.0f): every preset clamps to 1.0f.
        for (preset in GraphicsPreset.entries) {
            assertEquals(
                "Preset ${preset.name} must clamp to 1.0f when anisotropy is unsupported",
                1.0f,
                GlesAnisotropyPolicy.clampAnisotropy(preset.anisotropyLevel, maxHardwareAnisotropy = 1.0f),
                1e-6f,
            )
        }

        // Hardware max 4.0f: 0f -> 1.0f, 2f -> 2.0f, 4f -> 4.0f, 8f -> 4.0f.
        assertEquals(1.0f, GlesAnisotropyPolicy.clampAnisotropy(GraphicsPreset.LOW.anisotropyLevel, 4.0f), 1e-6f)
        assertEquals(2.0f, GlesAnisotropyPolicy.clampAnisotropy(GraphicsPreset.LOW_MID.anisotropyLevel, 4.0f), 1e-6f)
        assertEquals(4.0f, GlesAnisotropyPolicy.clampAnisotropy(GraphicsPreset.MID.anisotropyLevel, 4.0f), 1e-6f)
        assertEquals(4.0f, GlesAnisotropyPolicy.clampAnisotropy(GraphicsPreset.ULTRA.anisotropyLevel, 4.0f), 1e-6f)

        // Hardware max 16.0f: 8f stays 8.0f, NaN/negative clamps to 1.0f.
        assertEquals(8.0f, GlesAnisotropyPolicy.clampAnisotropy(GraphicsPreset.ULTRA.anisotropyLevel, 16.0f), 1e-6f)
        assertEquals(1.0f, GlesAnisotropyPolicy.clampAnisotropy(Float.NaN, 16.0f), 1e-6f)
        assertEquals(1.0f, GlesAnisotropyPolicy.clampAnisotropy(-4.0f, 16.0f), 1e-6f)
    }

    @Test
    fun glesTextureCacheUpdatesResidentAnisotropicTexturesOnPresetChangeWithoutReloading() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val repeatingId = UUID.randomUUID()
            val nonMipId = UUID.randomUUID()
            val _ = pool.putTexture(repeatingId, makeRgbaData(64, 64))
            val _ = pool.putTexture(nonMipId, makeRgbaData(1, 1))

            var nextGlId = 100
            var uploadCount = 0
            val appliedUpdates = ArrayList<Pair<Int, Float>>()
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                blockCompressor = null,
                clockNs = { 1_000_000L },
                maxTextureAnisotropy = 8.0f,
                uploadWithColorSpaceOverride = { id, data, colorSpace, _ ->
                    uploadCount++
                    GlesTexture(
                        glId = nextGlId++,
                        hasAlpha = data.hasAlpha,
                        width = data.width,
                        height = data.height,
                        isSrgb = colorSpace == TextureColorSpace.SRGB,
                        isAnisotropicEligible = id == repeatingId,
                    )
                },
                deleteOverride = {},
                applyAnisotropyOverride = { glId, level ->
                    val _ = appliedUpdates.add(glId to level)
                },
            )

            cache.beginFrame()
            val repTex = cache.get(repeatingId, colorSpace = TextureColorSpace.SRGB)
            val nonMipTex = cache.get(nonMipId, colorSpace = TextureColorSpace.SRGB)
            assertNotNull(repTex)
            assertNotNull(nonMipTex)
            assertEquals(2, uploadCount)
            assertEquals(1.0f, cache.currentAnisotropy, 1e-6f)

            // Switch to High/Ultra (8x): updates only the repeating mipmapped texture without re-uploading.
            assertTrue(cache.setAnisotropy(GraphicsPreset.ULTRA.anisotropyLevel))
            assertEquals(8.0f, cache.currentAnisotropy, 1e-6f)
            assertEquals(listOf(repTex!!.glId to 8.0f), appliedUpdates)
            assertEquals(2, uploadCount)

            // Redundant call with same effective level is a no-op.
            appliedUpdates.clear()
            assertFalse(cache.setAnisotropy(16.0f)) // Clamps to 8.0f == currentAnisotropy
            assertTrue(appliedUpdates.isEmpty())

            // Switch down to Low-Mid (2x) updates the resident texture in place.
            assertTrue(cache.setAnisotropy(GraphicsPreset.LOW_MID.anisotropyLevel))
            assertEquals(2.0f, cache.currentAnisotropy, 1e-6f)
            assertEquals(listOf(repTex.glId to 2.0f), appliedUpdates)

            // Evicted textures are no longer touched on subsequent preset updates.
            appliedUpdates.clear()
            assertTrue(cache.evictTexture(repeatingId))
            assertTrue(cache.setAnisotropy(GraphicsPreset.MID.anisotropyLevel))
            assertTrue(appliedUpdates.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun internalFormatSelectionMapsSrgbAndLinearAcrossEs3AndEs2() {
        // ES 3.0 hardware sRGB formats for color textures.
        assertEquals(
            GlesTextureCompressionPolicy.GL_SRGB8_ALPHA8,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RGBA8, TextureColorSpace.SRGB, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_SRGB8_ALPHA8_ASTC_4x4_KHR,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_SRGB8_ETC2,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.SRGB, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_SRGB8_ALPHA8_ETC2_EAC,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.SRGB, isEs3 = true),
        )
        // RG8 (tangent-space normal maps) is always linear even if SRGB is requested.
        assertEquals(
            GlesTextureCompressionPolicy.GL_RG8,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.SRGB, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_RG8,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.LINEAR, isEs3 = true),
        )

        // ES 3.0 linear formats for non-color data textures.
        assertEquals(
            GlesTextureCompressionPolicy.GL_RGBA8,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RGBA8, TextureColorSpace.LINEAR, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA_ASTC_4x4_KHR,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.LINEAR, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGB8_ETC2,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.LINEAR, isEs3 = true),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA8_ETC2_EAC,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.LINEAR, isEs3 = true),
        )

        // ES 2.0 never selects hardware sRGB formats and does not support RG8.
        assertEquals(
            GlesTextureCompressionPolicy.GL_RGBA,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RGBA8, TextureColorSpace.SRGB, isEs3 = false),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_RGBA,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RGBA8, TextureColorSpace.LINEAR, isEs3 = false),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA_ASTC_4x4_KHR,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ASTC_4X4, TextureColorSpace.SRGB, isEs3 = false),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGB8_ETC2,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_RGB8, TextureColorSpace.SRGB, isEs3 = false),
        )
        assertEquals(
            GlesTextureCompressionPolicy.GL_COMPRESSED_RGBA8_ETC2_EAC,
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.ETC2_EAC_RGBA8, TextureColorSpace.SRGB, isEs3 = false),
        )
        assertNull(
            GlesTextureCompressionPolicy.glInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.LINEAR, isEs3 = false),
        )
        assertNull(
            GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.RGBA8, TextureColorSpace.SRGB, isEs3 = true),
        )
        assertNull(
            GlesTextureCompressionPolicy.glCompressedInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.LINEAR, isEs3 = true),
        )
    }

    @Test
    fun glesTextureCacheUsesForceLinearOnlyOnEs2AndHonorsDualRoleMemoryBudgetOnEs3() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val pool = SharedRenderResourcePool()
            val dualId = UUID.randomUUID()
            val data = makeRgbaData(64, 64)
            val _ = pool.putTexture(dualId, data)

            // ES 3.0 allows SRGB and LINEAR variants to coexist and accounts for both in textureBytesUsed.
            val es3Uploads = ArrayList<TextureColorSpace>()
            var es3NextId = 10
            val es3Cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = pool,
                blockCompressor = null,
                clockNs = { 1_000_000L },
                uploadWithColorSpaceOverride = { _, d, cs, _ ->
                    val _ = es3Uploads.add(cs)
                    GlesTexture(
                        glId = es3NextId++,
                        hasAlpha = d.hasAlpha,
                        width = d.width,
                        height = d.height,
                        isSrgb = cs == TextureColorSpace.SRGB,
                    )
                },
                deleteOverride = {},
            )
            val singleBytes = es3Cache.estimatedGlBytes(data)
            es3Cache.beginFrame()
            val srgbTex = es3Cache.get(dualId, colorSpace = TextureColorSpace.SRGB)
            val linearTex = es3Cache.get(dualId, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = false)
            assertNotNull(srgbTex)
            assertNotNull(linearTex)
            assertTrue(srgbTex!!.isSrgb)
            assertFalse(linearTex!!.isSrgb)
            assertTrue(es3Cache.isSrgbGlId(srgbTex.glId))
            assertFalse(es3Cache.isSrgbGlId(linearTex.glId))
            assertEquals(listOf(TextureColorSpace.SRGB, TextureColorSpace.LINEAR), es3Uploads)
            assertEquals(singleBytes * 2L, es3Cache.textureBytesUsed)

            // Enforcing a budget smaller than 2 variants evicts cleanly after aging past the 2-frame LRU protection window.
            es3Cache.beginFrame()
            es3Cache.beginFrame()
            es3Cache.applyBudgetBytes(singleBytes)
            assertTrue(es3Cache.textureBytesUsed <= singleBytes)

            // ES 2.0 forces forceLinearColorSpace = true, collapsing SRGB requests to LINEAR.
            val es2Uploads = ArrayList<TextureColorSpace>()
            var es2NextId = 50
            val es2Cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = false,
                sharedPool = pool,
                blockCompressor = null,
                clockNs = { 1_000_000L },
                uploadWithColorSpaceOverride = { _, d, cs, _ ->
                    val _ = es2Uploads.add(cs)
                    GlesTexture(
                        glId = es2NextId++,
                        hasAlpha = d.hasAlpha,
                        width = d.width,
                        height = d.height,
                        isSrgb = false,
                    )
                },
                deleteOverride = {},
            )
            es2Cache.beginFrame()
            val es2Tex = es2Cache.get(dualId, colorSpace = TextureColorSpace.SRGB)
            assertNotNull(es2Tex)
            assertFalse(es2Tex!!.isSrgb)
            assertEquals(listOf(TextureColorSpace.LINEAR), es2Uploads)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun es3LitAndUnlitShadersAvoidDoubleSrgbDecodeWhilePreservingLinearMathAndEs2Fallback() {
        for (id in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(id, useEs3 = true).fragmentSource
            assertTrue("${id.name} ES3 must declare uColorTexLinear", es3Fs.contains("uniform vec2 uColorTexLinear;"))
            assertTrue(
                "${id.name} ES3 must gate emissive map srgbToLinear on uColorTexLinear.y",
                es3Fs.contains("emissive *= (uColorTexLinear.y > 0.5) ? srgbToLinear(emTex) : emTex;"),
            )
            assertTrue(
                "${id.name} ES3 PBR branch must gate base texture srgbToLinear on uColorTexLinear.x",
                es3Fs.contains("vec3 texLin = (uColorTexLinear.x > 0.5) ? srgbToLinear(clamp(tex.rgb, 0.0, 1.0)) : clamp(tex.rgb, 0.0, 1.0);"),
            )
            assertTrue(
                "${id.name} ES3 non-PBR branch must skip srgbToLinear(tex.rgb) on hardware sRGB textures while decoding uColor",
                es3Fs.contains("base.rgb = tex.rgb * srgbToLinear(uColor.rgb);"),
            )
            assertTrue(
                "${id.name} ES3 must keep linear fog decoding",
                es3Fs.contains("vec3 fogLin = srgbToLinear(uFogColor);") &&
                    es3Fs.contains("vec3 fogInscatterLin = srgbToLinear(uFogInscatterColor);"),
            )

            val es2Fs = GlesShaderCatalog.shaderPair(id, useEs3 = false).fragmentSource
            assertFalse("${id.name} ES2 must not declare uColorTexLinear", es2Fs.contains("uColorTexLinear"))
            assertFalse("${id.name} ES2 must not call srgbToLinear", es2Fs.contains("srgbToLinear("))
        }

        val unlitEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_UNLIT, useEs3 = true).fragmentSource
        assertTrue("PRIM_UNLIT ES3 must declare uColorTexLinear", unlitEs3.contains("uniform vec2 uColorTexLinear;"))
        assertTrue(
            "PRIM_UNLIT ES3 must skip srgbToLinear(tex.rgb) on hardware sRGB textures while decoding uColor",
            unlitEs3.contains("vec3 baseLin = tex.rgb * srgbToLinear(uColor.rgb);"),
        )
        assertTrue("PRIM_UNLIT ES3 must keep linear fog decoding", unlitEs3.contains("srgbToLinear(uFogColor)"))

        val unlitEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_UNLIT, useEs3 = false).fragmentSource
        assertFalse("PRIM_UNLIT ES2 must not declare uColorTexLinear", unlitEs2.contains("uColorTexLinear"))
    }

    @Test
    fun drawListAndShadowStatePropagateHardwareSrgbFlags() {
        val diffId = UUID.randomUUID()
        val emId = UUID.randomUUID()
        val items = mutableListOf(
            GlesDrawItem(
                localId = 1L,
                mesh = "mesh",
                modelMatrix = FloatArray(16),
                textureGlId = 99,
                colorR = 1f,
                colorG = 1f,
                colorB = 1f,
                colorA = 1f,
                diffuseTextureId = diffId,
                emissiveTextureId = emId,
            ),
        )
        val rebindResult = applyUploadedTexturesToDrawItems(
            items = items,
            uploadedIds = setOf(diffId, emId),
            whiteTextureId = 99,
            resolveBinding = { _, slot ->
                when (slot) {
                    GlesTextureSlot.DIFFUSE -> GlesResolvedTextureBinding(glId = 201, isSrgb = true)
                    GlesTextureSlot.EMISSIVE -> GlesResolvedTextureBinding(glId = 202, isSrgb = true)
                    else -> null
                }
            },
        )
        assertEquals(1, rebindResult.updatedCount)
        assertTrue(items[0].textureIsSrgb)
        assertTrue(items[0].emissiveTexIsSrgb)

        // Promotion to a linear fallback (e.g. RGB565) clears textureIsSrgb; eviction clears emissiveTexIsSrgb.
        assertTrue(
            rebindOrClearDrawItemsTexture(
                items = items,
                oldGlId = 201,
                replacementGlId = 301,
                whiteTextureId = 99,
                replacementIsSrgb = false,
            ),
        )
        assertFalse(items[0].textureIsSrgb)
        assertTrue(items[0].emissiveTexIsSrgb)

        assertTrue(
            rebindOrClearDrawItemsTexture(
                items = items,
                oldGlId = 202,
                replacementGlId = null,
                whiteTextureId = 99,
            ),
        )
        assertFalse(items[0].emissiveTexIsSrgb)

        val shadowState = GlesDrawShadowState()
        assertFalse(shadowState.shouldUploadColorTexLinear(-1, baseLinear = false, emissiveLinear = false))
        assertTrue(shadowState.shouldUploadColorTexLinear(7, baseLinear = false, emissiveLinear = false))
        assertFalse(shadowState.shouldUploadColorTexLinear(7, baseLinear = false, emissiveLinear = false))
        assertTrue(shadowState.shouldUploadColorTexLinear(7, baseLinear = true, emissiveLinear = false))
        shadowState.reset()
        assertTrue(shadowState.shouldUploadColorTexLinear(7, baseLinear = true, emissiveLinear = false))
    }
}
