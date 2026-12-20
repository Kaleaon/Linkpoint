package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies that [SharedTextureCacheCoordinator] (which backs both Filament [app.linkpoint.viewer.world.GpuTextures]
 * and GLES [app.linkpoint.viewer.world.gles.GlesTextureCache]) resolves synthetic Local Texture UUIDs
 * directly from [LocalTextureRegistry] with zero network requests and evicts GPU handles cleanly
 * on removal or session clear.
 */
class LocalTextureRendererResolutionTest {

    private data class FakeGpuHandle(
        val id: Int,
        val width: Int,
        val height: Int,
    )

    private class RecordingBackend : TextureCacheBackend<FakeGpuHandle> {
        private val nextId = AtomicInteger(1)
        val uploadedIds = mutableListOf<UUID>()
        val evictedIds = mutableListOf<UUID>()

        override fun isPreviewMip(texture: FakeGpuHandle): Boolean = false

        override fun targetMaxDimension(texture: FakeGpuHandle): Int = maxOf(texture.width, texture.height)

        override fun supportsFormat(format: TexturePixelFormat): Boolean = format == TexturePixelFormat.RGBA8

        override fun isValid(texture: FakeGpuHandle): Boolean = texture.id != 0

        override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
        ): FakeGpuHandle {
            uploadedIds += id
            return FakeGpuHandle(nextId.getAndIncrement(), data.width, data.height)
        }

        override fun createMediaTexture(
            width: Int,
            height: Int,
            backgroundColorArgb: Int,
        ): FakeGpuHandle = FakeGpuHandle(nextId.getAndIncrement(), width, height)

        override fun uploadMediaSubRect(texture: FakeGpuHandle, frame: MediaFrame) = Unit

        override fun destroyPromotedPreview(id: UUID, oldTexture: FakeGpuHandle, replacement: FakeGpuHandle) = Unit

        override fun destroyReplacedMedia(id: UUID, oldTexture: FakeGpuHandle, replacement: FakeGpuHandle) = Unit

        override fun destroyPrunedMedia(id: UUID, oldTexture: FakeGpuHandle) = Unit

        override fun destroyEvictedTexture(id: UUID, oldTexture: FakeGpuHandle) {
            evictedIds += id
        }

        override fun destroyOnTeardown(texture: FakeGpuHandle) = Unit
    }

    @Test
    fun resolvesLocalTextureWithoutNetworkCallsAndEvictsCleanly() {
        val httpCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpCalls.incrementAndGet()
                return HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                httpCalls.incrementAndGet()
                return HttpResponse(404, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        val registry = LocalTextureRegistry()
        try {
            val (localEntry, _) = registry.register(
                displayName = "Brick Wall",
                width = 64,
                height = 64,
                rgbaBottomUp = ByteArray(64 * 64 * 4) { 0x60 },
                hasAlpha = false,
                pngBytes = byteArrayOf(1, 2, 3, 4),
            )
            val serverTextureId = UUID.randomUUID()

            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/get_texture" },
                localTextureResolver = registry::resolveTextureData,
            )
            // Seed a regular server texture in the shared pool for contrast.
            pool.putTexture(
                serverTextureId,
                TextureData(
                    width = 32,
                    height = 32,
                    hasAlpha = false,
                    levels = listOf(ByteArray(32 * 32 * 4) { 0x44 }),
                    isFullyTransparent = false,
                ),
            )
            pool.enqueueReadyForGpuIfPooled(
                serverTextureId,
                PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                4f,
                highPriority = true,
            )

            val backend = RecordingBackend()
            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = pool,
                backend = backend,
                maxUploadsPerFrame = 4,
                clockNs = { 1_000_000L },
                maxUploadTimeBudgetNs = 0L,
            )

            coordinator.beginFrameBudget()
            val _ = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 4)
            val localHandle = coordinator.get(localEntry.id)
            // Pin the request to the seeded 32px dimension: a default-target get()
            // legitimately queues a higher-resolution upgrade fetch for the server
            // texture, whose HTTP call would race the zero-HTTP assertion below.
            val serverHandle = coordinator.get(serverTextureId, targetMaxDimension = 32)

            assertNotNull("Synthetic Local Texture must resolve to a GPU handle", localHandle)
            assertEquals(64, localHandle!!.width)
            assertEquals(64, localHandle.height)
            assertNotNull("Server texture must resolve to a GPU handle", serverHandle)
            assertEquals("Zero HTTP calls should be made for local textures", 0, httpCalls.get())
            assertTrue(localEntry.id in backend.uploadedIds)

            // Evicting all local textures must destroy the local GPU handle while preserving server textures.
            val evictedCount = coordinator.evictLocalTextures()
            assertEquals(1, evictedCount)
            assertTrue(localEntry.id in backend.evictedIds)
            assertTrue(serverTextureId !in backend.evictedIds)

            // After removing from registry, re-requesting the synthetic ID returns null with zero HTTP calls.
            val _ = registry.removeTexture(localEntry.id)
            coordinator.beginFrameBudget()
            assertNull(coordinator.get(localEntry.id))
            assertEquals(0, httpCalls.get())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }
}
