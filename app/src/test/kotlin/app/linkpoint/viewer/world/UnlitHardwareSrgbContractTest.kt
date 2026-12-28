package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class UnlitHardwareSrgbContractTest {

    private fun materialsDir(): File {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
    }

    private fun mat(name: String): String {
        val f = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    @Test
    fun baseColorSpaceForFaceReturnsSrgbForHudFullbrightAndAllUnlitShaders() {
        // Lit opaque
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = false,
                glow = 0f,
                allowLitBlend = true,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            ),
        )
        // HUD face (always unlit)
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = true,
                fullbright = false,
                glow = 0f,
                allowLitBlend = false,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            ),
        )
        // Fullbright opaque (UNLIT_OPAQUE)
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = true,
                glow = 0f,
                allowLitBlend = true,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            ),
        )
        // Fullbright alpha blend (UNLIT_BLEND)
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = true,
                glow = 0f,
                allowLitBlend = true,
                faceAlpha = 0.5f,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            ),
        )
        // Non-fullbright alpha blend with allowLitBlend = false (UNLIT_BLEND)
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = false,
                glow = 0f,
                allowLitBlend = false,
                faceAlpha = 0.5f,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            ),
        )
        // Hidden / fully transparent face does not flip color space and trigger duplicate LINEAR fetch
        assertEquals(
            TextureColorSpace.SRGB,
            resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = false,
                glow = 0f,
                allowLitBlend = false,
                faceAlpha = 0f,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = true,
                pbr = null,
                legacyMat = null,
            ),
        )
    }

    @Test
    fun sharedTextureCacheSharesSingleSrgbEntryAcrossLitFullbrightHudAndParticleUses() {
        data class FakeGpuTex(val id: Int, val colorSpace: TextureColorSpace)

        val uploads = AtomicInteger(0)
        val uploadedSpaces = ArrayList<TextureColorSpace>()
        val backend = object : TextureCacheBackend<FakeGpuTex> {
            override fun isPreviewMip(texture: FakeGpuTex): Boolean = false
            override fun targetMaxDimension(texture: FakeGpuTex): Int = 256
            override fun supportsFormat(format: TexturePixelFormat): Boolean = format == TexturePixelFormat.RGBA8
            override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)
            override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): FakeGpuTex = upload(id, data, entry, TextureColorSpace.LINEAR, allowCompactRgb565 = true)

            override fun upload(
                id: UUID,
                data: TextureData,
                entry: SharedTextureEntry?,
                colorSpace: TextureColorSpace,
                allowCompactRgb565: Boolean,
            ): FakeGpuTex {
                uploadedSpaces += colorSpace
                return FakeGpuTex(uploads.incrementAndGet(), colorSpace)
            }

            override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): FakeGpuTex = FakeGpuTex(uploads.incrementAndGet(), TextureColorSpace.LINEAR)

            override fun uploadMediaSubRect(texture: FakeGpuTex, frame: MediaFrame) = Unit
            override fun destroyPromotedPreview(id: UUID, oldTexture: FakeGpuTex, replacement: FakeGpuTex) = Unit
            override fun destroyReplacedMedia(id: UUID, oldTexture: FakeGpuTex, replacement: FakeGpuTex) = Unit
            override fun destroyPrunedMedia(id: UUID, oldTexture: FakeGpuTex) = Unit
            override fun destroyEvictedTexture(id: UUID, oldTexture: FakeGpuTex) = Unit
            override fun destroyOnTeardown(texture: FakeGpuTex) = Unit
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = SharedRenderResourcePool()
        try {
            val sharedId = UUID.randomUUID()
            val sampleData = TextureData(
                width = 64,
                height = 64,
                hasAlpha = true,
                levels = listOf(ByteArray(64 * 64 * 4) { 0x80.toByte() }),
            )
            val fetcher = TextureFetcher(
                http = object : Http {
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
                },
                scope = scope,
                capability = { null },
            )
            pool.putTexture(sharedId, sampleData)

            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = pool,
                backend = backend,
                maxUploadsPerFrame = 8,
            )
            coordinator.beginFrameBudget()

            val litSpace = resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = false,
                glow = 0f,
                allowLitBlend = true,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            )
            val fullbrightSpace = resolveBaseColorSpaceForFace(
                hud = false,
                fullbright = true,
                glow = 0f,
                allowLitBlend = true,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = false,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            )
            val hudSpace = resolveBaseColorSpaceForFace(
                hud = true,
                fullbright = false,
                glow = 0f,
                allowLitBlend = false,
                faceAlpha = 1f,
                isBom = false,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                pbr = null,
                legacyMat = null,
            )

            val litTex = coordinator.get(sharedId, colorSpace = litSpace)
            val fullbrightTex = coordinator.get(sharedId, colorSpace = fullbrightSpace)
            val hudTex = coordinator.get(sharedId, colorSpace = hudSpace)
            val particleTex = coordinator.get(sharedId, targetMaxDimension = 256, colorSpace = TextureColorSpace.SRGB)

            assertEquals(1, uploads.get())
            assertEquals(listOf(TextureColorSpace.SRGB), uploadedSpaces)
            assertSame(litTex, fullbrightTex)
            assertSame(litTex, hudTex)
            assertSame(litTex, particleTex)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun unlitMaterialKeyDistinguishesHardwareSrgbFromRgb565SoftwareDecode() {
        val app = FaceAppearance(UUID.randomUUID(), floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
        val hwSrgbKey = UnlitMaterialKey.of(
            app = app,
            textureNative = 42L,
            blend = false,
            baseTextureRequiresShaderSrgbDecode = false,
        )
        val rgb565Key = UnlitMaterialKey.of(
            app = app,
            textureNative = 42L,
            blend = false,
            baseTextureRequiresShaderSrgbDecode = true,
        )
        assertNotEquals(hwSrgbKey, rgb565Key)
        assertFalse(hwSrgbKey.baseTextureRequiresShaderSrgbDecode)
        assertTrue(rgb565Key.baseTextureRequiresShaderSrgbDecode)
    }

    @Test
    fun allUnlitShadersDecodeRgb565OnlyWhenUseFlagExceedsOnePointFive() {
        val standardUnlitMats = listOf(
            "prim.mat",
            "prim_blend.mat",
            "prim_blend_2pass.mat",
            "prim_mask.mat",
            "particle.mat",
            "particle_add.mat",
        )
        for (name in standardUnlitMats) {
            val src = mat(name)
            assertTrue(
                "$name must conditionally decode RGB565 only when uUseTexture > 1.5",
                src.contains("if (materialParams.uUseTexture > 1.5)") &&
                    src.contains("tex.rgb = srgbToLinear(tex.rgb);"),
            )
            assertFalse(
                "$name must not unconditionally run srgbToLinear on sampled texture",
                src.contains("vec4(srgbToLinear(tex.rgb), tex.a)"),
            )
        }

        val sky = mat("sky.mat")
        assertTrue(
            "sky.mat must guard sun srgbToLinear with uUseSunTexture > 1.5",
            sky.contains("if (materialParams.uUseSunTexture > 1.5)"),
        )
        assertTrue(
            "sky.mat must guard moon srgbToLinear with uUseMoonTexture > 1.5",
            sky.contains("if (materialParams.uUseMoonTexture > 1.5)"),
        )
        assertTrue(
            "sky.mat must guard rainbow srgbToLinear with uUseRainbowTexture > 1.5",
            sky.contains("if (materialParams.uUseRainbowTexture > 1.5)"),
        )
        assertTrue(
            "sky.mat must guard halo srgbToLinear with uUseHaloTexture > 1.5",
            sky.contains("if (materialParams.uUseHaloTexture > 1.5)"),
        )

        val stars = mat("stars.mat")
        assertTrue(
            "stars.mat must declare uUseTexture parameter",
            stars.contains("{ type : float,  name : uUseTexture, default : 1.0 }"),
        )
        assertTrue(
            "stars.mat must guard bloom srgbToLinear with uUseTexture > 1.5",
            stars.contains("if (materialParams.uUseTexture > 1.5)"),
        )
    }
}
