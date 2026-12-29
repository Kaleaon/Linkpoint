package app.linkpoint.viewer.world

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class TextureMemoryTierProbeTest {
    private val gib = 1024L * 1024L * 1024L

    private data class UploadedHandle(
        val id: Int,
        val width: Int,
        val height: Int,
        val isPreview: Boolean,
        val targetMaxDimension: Int,
    )

    private class RecordingBackend : TextureCacheBackend<UploadedHandle> {
        private val nextId = AtomicInteger(1)

        override fun isPreviewMip(texture: UploadedHandle): Boolean = texture.isPreview

        override fun targetMaxDimension(texture: UploadedHandle): Int = texture.targetMaxDimension

        override fun supportsFormat(format: TexturePixelFormat): Boolean = format == TexturePixelFormat.RGBA8

        override fun isValid(texture: UploadedHandle): Boolean = texture.id != 0

        override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
        ): UploadedHandle = UploadedHandle(
            id = nextId.getAndIncrement(),
            width = data.width,
            height = data.height,
            isPreview = data.isPreviewMip,
            targetMaxDimension = data.targetMaxDimension,
        )

        override fun createMediaTexture(
            width: Int,
            height: Int,
            backgroundColorArgb: Int,
        ): UploadedHandle = UploadedHandle(nextId.getAndIncrement(), width, height, false, maxOf(width, height))

        override fun uploadMediaSubRect(texture: UploadedHandle, frame: MediaFrame) {}

        override fun destroyPromotedPreview(id: UUID, oldTexture: UploadedHandle, replacement: UploadedHandle) {}

        override fun destroyReplacedMedia(id: UUID, oldTexture: UploadedHandle, replacement: UploadedHandle) {}

        override fun destroyPrunedMedia(id: UUID, oldTexture: UploadedHandle) {}

        override fun destroyEvictedTexture(id: UUID, oldTexture: UploadedHandle) {}

        override fun destroyOnTeardown(texture: UploadedHandle) {}
    }

    private fun configureActivityManager(
        isLowRam: Boolean,
        totalRamBytes: Long,
        memoryClassMb: Int,
    ): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadow = shadowOf(am)
        shadow.setIsLowRamDevice(isLowRam)
        shadow.setMemoryClass(memoryClassMb)
        val memInfo = ActivityManager.MemoryInfo().apply { totalMem = totalRamBytes }
        shadow.setMemoryInfo(memInfo)
        return context
    }

    @Test
    fun detectTextureMemoryTierClassifiesActivityManagerSignals() {
        val lowRamContext = configureActivityManager(isLowRam = true, totalRamBytes = 8L * gib, memoryClassMb = 512)
        assertEquals(TextureMemoryTier.CONSTRAINED, RenderBackendProbe.detectTextureMemoryTier(lowRamContext))

        val fourGigContext = configureActivityManager(isLowRam = false, totalRamBytes = 4L * gib, memoryClassMb = 256)
        assertEquals(TextureMemoryTier.CONSTRAINED, RenderBackendProbe.detectTextureMemoryTier(fourGigContext))

        val lowClassContext = configureActivityManager(isLowRam = false, totalRamBytes = 6L * gib, memoryClassMb = 192)
        assertEquals(TextureMemoryTier.CONSTRAINED, RenderBackendProbe.detectTextureMemoryTier(lowClassContext))

        val flagshipContext = configureActivityManager(isLowRam = false, totalRamBytes = 8L * gib, memoryClassMb = 256)
        assertEquals(TextureMemoryTier.STANDARD, RenderBackendProbe.detectTextureMemoryTier(flagshipContext))
    }

    @Test
    fun sharedTextureCacheCoordinatorUploadsRespectStartupMemoryTierForBothRenderBackends() = runBlocking {
        val j2k512 = J2kEncoder.encodeCodestream(ByteArray(512 * 512 * 3), 512, 512, components = 3)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, j2k512)

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (tier in listOf(TextureMemoryTier.CONSTRAINED, TextureMemoryTier.STANDARD)) {
                val fetcher = TextureFetcher.forMemoryTier(
                    tier = tier,
                    http = http,
                    scope = scope,
                    capability = { "https://sim.example/GetTexture" },
                    maxDimension = 512,
                    generateCpuMipChain = false,
                )
                assertEquals(tier.maxDimension, fetcher.maxDimension)
                val backend = RecordingBackend()
                val coordinator = SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                )
                val textureId = UUID.randomUUID()
                val targetDim = J2kHeader.recommendedTargetDimension(
                    distanceMeters = 5f,
                    boundingRadiusMeters = 1.0f,
                    maxDimension = fetcher.maxDimension,
                    discardBoost = 0,
                    isAvatarOrAttachment = true,
                )
                assertEquals(tier.maxDimension, targetDim)

                val decodedLatch = CountDownLatch(1)
                assertTrue(
                    fetcher.observeFullAsync(
                        id = textureId,
                        targetMaxDimension = targetDim,
                        highPriority = true,
                        onReady = { decodedLatch.countDown() },
                        onFailed = { decodedLatch.countDown() },
                    ),
                )
                assertTrue("Timed out waiting for $tier texture decode", decodedLatch.await(5, TimeUnit.SECONDS))

                val uploaded = coordinator.get(
                    id = textureId,
                    highPriority = true,
                    targetMaxDimension = targetDim,
                )
                assertNotNull("Expected uploaded handle for $tier", uploaded)
                assertEquals(tier.maxDimension, uploaded!!.width)
                assertEquals(tier.maxDimension, uploaded.height)

                fetcher.updateMaxDimension(1024)
                assertEquals(tier.maxAllowedDimension, fetcher.maxDimension)
            }
        } finally {
            scope.cancel()
        }
    }
}
