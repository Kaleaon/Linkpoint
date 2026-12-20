package app.linkpoint.viewer.world

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.LegacySurfaceMaterial
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Behavioral unit tests for asynchronous luminance bump texture routing through
 * [SharedTextureCacheCoordinator], [GpuTextures], [GlesTextureCache], and [drawnFacesNeedTextureRefresh].
 */
class LuminanceBumpAsyncBindingTest {

    private fun rampJ2k(size: Int, levels: Int = 2): ByteArray {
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

    private data class FakeGpuTex(
        val usage: TextureUsage,
        val format: TexturePixelFormat,
        val width: Int,
        val height: Int,
        val isTopDown: Boolean,
    )

    @Test
    fun coordinatorUploadsDiffuseAndLuminanceBumpForSameUuidWithoutRetainingSharedPoolCpuBuffers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k = rampJ2k(128, levels = 2)
            val id = UUID.randomUUID()
            val compressor = TextureBlockCompressor { rgbaTopDown, width, height, format, _ ->
                when (format) {
                    TexturePixelFormat.ASTC_4X4 -> listOf(ByteArray(format.mipLevelBytes(width, height).toInt()))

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
            val fetcher = TextureFetcher(
                http = staticHttp(j2k),
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                ),
            )
            val sharedPool = SharedRenderResourcePool()
            assertFalse("Default session must not pin CPU texture buffers", sharedPool.isBackendSwapPinned)

            val backend = object : TextureCacheBackend<FakeGpuTex> {
                override fun isPreviewMip(texture: FakeGpuTex): Boolean = false
                override fun targetMaxDimension(texture: FakeGpuTex): Int = maxOf(texture.width, texture.height)
                override fun supportsFormat(format: TexturePixelFormat): Boolean = true
                override fun estimateBytes(data: TextureData): Long = 1024L
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): FakeGpuTex = FakeGpuTex(
                    usage = data.usage,
                    format = data.pixelFormat,
                    width = data.width,
                    height = data.height,
                    isTopDown = data.isTopDown,
                )
                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): FakeGpuTex = FakeGpuTex(TextureUsage.SRGB_COLOR, TexturePixelFormat.RGBA8, width, height, true)
                override fun uploadMediaSubRect(texture: FakeGpuTex, frame: MediaFrame) {}
                override fun destroyPromotedPreview(id: UUID, oldTexture: FakeGpuTex, replacement: FakeGpuTex) {}
                override fun destroyReplacedMedia(id: UUID, oldTexture: FakeGpuTex, replacement: FakeGpuTex) {}
                override fun destroyPrunedMedia(id: UUID, oldTexture: FakeGpuTex) {}
                override fun destroyEvictedTexture(id: UUID, oldTexture: FakeGpuTex) {}
                override fun destroyOnTeardown(texture: FakeGpuTex) {}
            }

            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = sharedPool,
                backend = backend,
                maxUploadsPerFrame = 8,
            )

            // Frame 1: request diffuse SRGB_COLOR first and drain it to completion.
            coordinator.beginFrameBudget()
            coordinator.enqueuePriorityLocal(
                id = id,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 128,
                highPriority = true,
                colorSpace = TextureColorSpace.SRGB,
                usage = TextureUsage.SRGB_COLOR,
            )
            val uploadedFrame1First = coordinator.drainPriorityQueueAndCollectUploaded()
            assertTrue(uploadedFrame1First.isEmpty())
            scope.awaitIdle(timeoutMs = 10_000L, what = "diffuse decode")

            coordinator.beginFrameBudget()
            val uploadedFrame2 = coordinator.drainPriorityQueueAndCollectUploaded()
            assertTrue("Diffuse upload must report UUID", id in uploadedFrame2)
            val diffuseResident = coordinator.peekResident(id, TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR)
            assertNotNull(diffuseResident)
            assertEquals(TexturePixelFormat.ASTC_4X4, diffuseResident!!.format)
            assertNull(
                "Normal sessions must not retain CPU diffuse pixels in SharedRenderResourcePool",
                sharedPool.getTexture(id),
            )

            // Frame 3: request LUMINANCE_BUMP_BRIGHTNESS for the SAME UUID after diffuse is already resident.
            coordinator.beginFrameBudget()
            assertNull(
                coordinator.peekResident(id, TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_BRIGHTNESS),
            )
            coordinator.enqueuePriorityLocal(
                id = id,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM,
                highPriority = true,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
                usage = TextureUsage.LUMINANCE_BUMP_BRIGHTNESS,
            )
            val _ = coordinator.drainPriorityQueueAndCollectUploaded()
            scope.awaitIdle(timeoutMs = 10_000L, what = "luminance bump decode")

            // Frame 4: coordinator must upload the derived luminance normal map and report UUID in uploadedIds
            // so WorldRenderer/GlesWorldRenderer rebind the affected face.
            coordinator.beginFrameBudget()
            val uploadedFrame4 = coordinator.drainPriorityQueueAndCollectUploaded()
            assertTrue("Luminance bump upload must report UUID for face rebinding", id in uploadedFrame4)

            val bumpResident = coordinator.peekResident(
                id,
                TextureColorSpace.LINEAR,
                TextureUsage.LUMINANCE_BUMP_BRIGHTNESS,
            )
            assertNotNull("Luminance bump normal texture must now be resident", bumpResident)
            assertEquals(TexturePixelFormat.RG8, bumpResident!!.format)
            assertEquals(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, bumpResident.usage)
            assertTrue(bumpResident.isTopDown)
            assertTrue(bumpResident.width <= LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM)
            assertTrue(bumpResident.height <= LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM)

            // Darkness usage for the same UUID stays isolated until requested.
            assertNull(
                coordinator.peekResident(id, TextureColorSpace.LINEAR, TextureUsage.LUMINANCE_BUMP_DARKNESS),
            )
            // Diffuse entry remains intact and ASTC-compressed.
            assertEquals(
                TexturePixelFormat.ASTC_4X4,
                coordinator.peekResident(id, TextureColorSpace.SRGB, TextureUsage.SRGB_COLOR)?.format,
            )
            // SharedRenderResourcePool still holds no CPU diffuse buffer.
            assertNull(sharedPool.getTexture(id))

            coordinator.destroy()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun glesLegacyBumpCacheRoutesLuminanceBumpAsynchronouslyThroughGlesTextureCache() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k = rampJ2k(128, levels = 2)
            val id = UUID.randomUUID()
            val compressor = TextureBlockCompressor { rgbaTopDown, width, height, format, _ ->
                when (format) {
                    TexturePixelFormat.ASTC_4X4 -> listOf(ByteArray(format.mipLevelBytes(width, height).toInt()))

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
            val fetcher = TextureFetcher(
                http = staticHttp(j2k),
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                ),
            )
            var nextGlId = 100
            val uploadedUsages = mutableListOf<Pair<TextureUsage, TexturePixelFormat>>()
            val glesCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                sharedPool = SharedRenderResourcePool(),
                compressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                ),
                blockCompressor = compressor,
                uploadOverride = { _, data ->
                    uploadedUsages += (data.usage to data.pixelFormat)
                    app.linkpoint.viewer.world.gles.GlesTexture(
                        glId = nextGlId++,
                        width = data.width,
                        height = data.height,
                        hasAlpha = data.hasAlpha,
                        isTopDown = data.isTopDown,
                    )
                },
                deleteOverride = {},
            )
            val legacyBumpCache = app.linkpoint.viewer.world.gles.GlesLegacyBumpCache()

            // First call: luminance bump is not resident yet, returns null and enqueues async request.
            val initial = legacyBumpCache.getOrCreate(
                bumpiness = LegacySurfaceMaterial.BUMP_BRIGHTNESS,
                diffuseTextureId = id,
                textures = glesCache,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
            )
            assertNull(initial)
            val _ = glesCache.drainPriorityQueueAndCollectUploaded()
            scope.awaitIdle(timeoutMs = 10_000L, what = "gles luminance bump decode")

            val uploaded = glesCache.drainPriorityQueueAndCollectUploaded()
            assertTrue("GLES cache must report uploaded luminance bump UUID", id in uploaded)

            val resolved = legacyBumpCache.getOrCreate(
                bumpiness = LegacySurfaceMaterial.BUMP_BRIGHTNESS,
                diffuseTextureId = id,
                textures = glesCache,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
            )
            assertNotNull("GLES legacy bump cache must return uploaded luminance normal map", resolved)
            assertTrue(resolved!!.glId >= 100)
            assertTrue("Derived luminance bump normal map must be top-down", resolved.isTopDown)
            assertTrue(
                uploadedUsages.any { (u, fmt) ->
                    u == TextureUsage.LUMINANCE_BUMP_BRIGHTNESS && fmt == TexturePixelFormat.RG8
                },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun filamentAndGlesNeverDownconvertLuminanceBumpTexturesToRgb565() {
        for (usage in listOf(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, TextureUsage.LUMINANCE_BUMP_DARKNESS)) {
            val rg8 = TextureData(
                width = 32,
                height = 32,
                hasAlpha = false,
                levels = listOf(ByteArray(32 * 32 * 2)),
                pixelFormat = TexturePixelFormat.RG8,
                usage = usage,
                isTopDown = true,
            )
            val rgba8 = TextureData(
                width = 32,
                height = 32,
                hasAlpha = false,
                levels = listOf(ByteArray(32 * 32 * 4)),
                pixelFormat = TexturePixelFormat.RGBA8,
                usage = usage,
                isTopDown = true,
            )
            assertFalse(
                GpuTextures.shouldUseCompactRgb565(
                    data = rg8,
                    colorSpace = TextureColorSpace.LINEAR,
                    preferCompactOpaqueRgb565 = true,
                    allowCompactRgb565 = true,
                    supportsRgb565 = true,
                ),
            )
            assertFalse(
                GpuTextures.shouldUseCompactRgb565(
                    data = rgba8,
                    colorSpace = TextureColorSpace.LINEAR,
                    preferCompactOpaqueRgb565 = true,
                    allowCompactRgb565 = true,
                    supportsRgb565 = true,
                ),
            )
        }
    }

    @Test
    fun drawnFacesNeedTextureRefreshTriggersWhenPendingLuminanceBumpCompletes() {
        val diffuseId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val applied = arrayOf<UUID?>(diffuseId)
        val appliedNormal = arrayOf<UUID?>(null)
        val appliedMr = arrayOf<UUID?>(null)
        val appliedEmissive = arrayOf<UUID?>(null)
        val desiredBase = arrayOf<UUID?>(null)
        val desiredNormal = arrayOf<UUID?>(diffuseId)
        val desiredMr = arrayOf<UUID?>(null)
        val desiredEmissive = arrayOf<UUID?>(null)
        val falseFlags = booleanArrayOf(false)

        assertFalse(
            drawnFacesNeedTextureRefresh(
                faceCount = 1,
                applied = applied,
                appliedNormal = appliedNormal,
                appliedMr = appliedMr,
                appliedEmissive = appliedEmissive,
                desiredBase = desiredBase,
                desiredNormal = desiredNormal,
                desiredMr = desiredMr,
                desiredEmissive = desiredEmissive,
                appliedHidden = falseFlags,
                appliedPreview = falseFlags,
                appliedPbrPreview = falseFlags,
                uploaded = setOf(otherId),
            ),
        )
        assertTrue(
            drawnFacesNeedTextureRefresh(
                faceCount = 1,
                applied = applied,
                appliedNormal = appliedNormal,
                appliedMr = appliedMr,
                appliedEmissive = appliedEmissive,
                desiredBase = desiredBase,
                desiredNormal = desiredNormal,
                desiredMr = desiredMr,
                desiredEmissive = desiredEmissive,
                appliedHidden = falseFlags,
                appliedPreview = falseFlags,
                appliedPbrPreview = falseFlags,
                uploaded = setOf(diffuseId),
            ),
        )
    }
}
