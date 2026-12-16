package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureCacheKey
import app.linkpoint.viewer.world.shared.TextureColorSpace
import app.linkpoint.viewer.world.shared.defaultTextureUsage
import com.google.android.filament.Texture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TextureUsageRoutingTest {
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

    @Test
    fun gpuTexturesFormatHelpersSupportRg8AndExcludeNormalsFromRgb565() {
        val astcProfile = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.ASTC_4X4,
            alphaFormat = TexturePixelFormat.ASTC_4X4,
        )
        assertTrue(GpuTextures.supportsFormat(astcProfile, TexturePixelFormat.RG8))
        assertTrue(GpuTextures.supportsFormat(TextureCompressionProfile.UNCOMPRESSED, TexturePixelFormat.RG8))

        assertEquals(Texture.InternalFormat.RG8, GpuTextures.filamentInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.LINEAR))
        assertEquals(Texture.InternalFormat.RG8, GpuTextures.filamentInternalFormat(TexturePixelFormat.RG8, TextureColorSpace.SRGB))
        assertNull(GpuTextures.filamentCompressedType(TexturePixelFormat.RG8, TextureColorSpace.LINEAR))

        val rg8Normal = TextureData(
            width = 16,
            height = 16,
            hasAlpha = false,
            levels = listOf(ByteArray(16 * 16 * 2)),
            pixelFormat = TexturePixelFormat.RG8,
            usage = TextureUsage.TANGENT_NORMAL,
            isTopDown = true,
        )
        val rgbaNormal = TextureData(
            width = 16,
            height = 16,
            hasAlpha = false,
            levels = listOf(ByteArray(16 * 16 * 4)),
            pixelFormat = TexturePixelFormat.RGBA8,
            usage = TextureUsage.TANGENT_NORMAL,
            isTopDown = true,
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = rg8Normal,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        assertFalse(
            GpuTextures.shouldUseCompactRgb565(
                data = rgbaNormal,
                colorSpace = TextureColorSpace.LINEAR,
                preferCompactOpaqueRgb565 = true,
                allowCompactRgb565 = true,
                supportsRgb565 = true,
            ),
        )
        assertEquals(
            TextureEviction.gpuBytes(rgbaNormal) / 2L,
            GpuTextures.estimateGpuBytes(rg8Normal, useCompactRgb565 = false),
        )
    }

    @Test
    fun litMaterialKeyDistinguishesRg8AndRgba8NormalMaps() {
        val app = FaceAppearance(
            textureId = UUID.randomUUID(),
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val resolved = LitMaterial.LEGACY_PRIM_PBR
        val identity = TextureTransform()
        val rg8Key = LitMaterialKey.ofOpaque(
            app = app,
            textureNative = 1L,
            resolved = resolved,
            khrBase = identity,
            normalNative = 2L,
            khrNormal = identity,
            mrNative = 0L,
            khrMr = identity,
            emissiveNative = 0L,
            khrEmissive = identity,
            normalMapIsRg8 = true,
        )
        val rgbaKey = LitMaterialKey.ofOpaque(
            app = app,
            textureNative = 1L,
            resolved = resolved,
            khrBase = identity,
            normalNative = 2L,
            khrNormal = identity,
            mrNative = 0L,
            khrMr = identity,
            emissiveNative = 0L,
            khrEmissive = identity,
            normalMapIsRg8 = false,
        )
        assertNotEquals(rg8Key, rgbaKey)
    }

    @Test
    fun coordinatorCacheKeySeparatesLinearDataAndTangentNormalForSameUuid() {
        val id = UUID.randomUUID()
        assertEquals(TextureUsage.SRGB_COLOR, defaultTextureUsage(TextureColorSpace.SRGB))
        assertEquals(TextureUsage.LINEAR_DATA, defaultTextureUsage(TextureColorSpace.LINEAR))

        val srgbKey = TextureCacheKey(id, TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR)
        val linearKey = TextureCacheKey(id, TextureColorSpace.LINEAR, TextureUsage.LINEAR_DATA)
        val normalKey = TextureCacheKey(id, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL)

        assertNotEquals(srgbKey, linearKey)
        assertNotEquals(linearKey, normalKey)
        assertNotEquals(srgbKey, normalKey)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val backend = object : TextureCacheBackend<String> {
                override fun isPreviewMip(texture: String): Boolean = false
                override fun targetMaxDimension(texture: String): Int = 64
                override fun supportsFormat(format: TexturePixelFormat): Boolean = true
                override fun estimateBytes(data: TextureData): Long = 64L
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): String = "${data.usage}:${data.pixelFormat}"
                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): String = "media"
                override fun uploadMediaSubRect(texture: String, frame: MediaFrame) {}
                override fun destroyPromotedPreview(id: UUID, oldTexture: String, replacement: String) {}
                override fun destroyReplacedMedia(id: UUID, oldTexture: String, replacement: String) {}
                override fun destroyPrunedMedia(id: UUID, oldTexture: String) {}
                override fun destroyEvictedTexture(id: UUID, oldTexture: String) {}
                override fun destroyOnTeardown(texture: String) {}
            }
            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = null,
                backend = backend,
                maxUploadsPerFrame = 8,
            )
            coordinator.recordHint(id, TextureColorSpace.LINEAR, allowCompactRgb565 = false, usage = TextureUsage.TANGENT_NORMAL)
            coordinator.recordHint(id, TextureColorSpace.SRGB, allowCompactRgb565 = true, usage = TextureUsage.SRGB_COLOR)
            assertTrue(coordinator.hasQueuedHints(id))
            assertNull(coordinator.peekResident(id, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL))
            assertNull(coordinator.peekResident(id, TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR))
            coordinator.destroy()
        } finally {
            scope.cancel()
        }
    }
}
