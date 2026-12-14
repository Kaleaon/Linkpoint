package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.TextureUploadBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class SharedTextureCacheCoordinatorTest {
    private data class FakeHandle(
        val handleId: Int,
        val isPreview: Boolean,
        val width: Int,
        val height: Int,
        val targetMaxDimension: Int = maxOf(width, height),
    )

    private data class DestroyEvent(
        val kind: String,
        val id: UUID?,
        val oldHandle: FakeHandle,
        val replacement: FakeHandle? = null,
    )

    private open class FakeBackend(
        private val supportedFormats: Set<TexturePixelFormat> = setOf(TexturePixelFormat.RGBA8),
    ) : TextureCacheBackend<FakeHandle> {
        private val nextId = AtomicInteger(1)
        var failNextUpload: Boolean = false
        var failNextMediaCreate: Boolean = false
        val destroyEvents = ArrayList<DestroyEvent>()
        val mediaSubRectUploads = ArrayList<Pair<FakeHandle, MediaFrame>>()

        override fun isPreviewMip(texture: FakeHandle): Boolean = texture.isPreview

        override fun targetMaxDimension(texture: FakeHandle): Int = texture.targetMaxDimension

        override fun supportsFormat(format: TexturePixelFormat): Boolean = format in supportedFormats

        override fun isValid(texture: FakeHandle): Boolean = texture.handleId != 0

        override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)

        override fun upload(
            id: UUID,
            data: TextureData,
            entry: SharedTextureEntry?,
        ): FakeHandle {
            if (failNextUpload) {
                failNextUpload = false
                return FakeHandle(0, data.isPreviewMip, data.width, data.height, data.targetMaxDimension)
            }
            return FakeHandle(nextId.getAndIncrement(), data.isPreviewMip, data.width, data.height, data.targetMaxDimension)
        }

        override fun createMediaTexture(
            width: Int,
            height: Int,
            backgroundColorArgb: Int,
        ): FakeHandle {
            if (failNextMediaCreate) {
                failNextMediaCreate = false
                return FakeHandle(0, isPreview = false, width = width, height = height)
            }
            return FakeHandle(nextId.getAndIncrement(), isPreview = false, width = width, height = height)
        }

        override fun uploadMediaSubRect(
            texture: FakeHandle,
            frame: MediaFrame,
        ) {
            mediaSubRectUploads += texture to frame
        }

        override fun destroyPromotedPreview(
            id: UUID,
            oldTexture: FakeHandle,
            replacement: FakeHandle,
        ) {
            destroyEvents += DestroyEvent("promoted", id, oldTexture, replacement)
        }

        override fun destroyReplacedMedia(
            id: UUID,
            oldTexture: FakeHandle,
            replacement: FakeHandle,
        ) {
            destroyEvents += DestroyEvent("replaced_media", id, oldTexture, replacement)
        }

        override fun destroyPrunedMedia(
            id: UUID,
            oldTexture: FakeHandle,
        ) {
            destroyEvents += DestroyEvent("pruned_media", id, oldTexture)
        }

        override fun destroyEvictedTexture(
            id: UUID,
            oldTexture: FakeHandle,
        ) {
            destroyEvents += DestroyEvent("evicted", id, oldTexture)
        }

        override fun destroyOnTeardown(texture: FakeHandle) {
            destroyEvents += DestroyEvent("teardown", null, texture)
        }
    }

    private fun dummyHttp(): Http = object : Http {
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

    private fun sampleTexture(
        size: Int,
        isPreviewMip: Boolean = false,
        targetMaxDimension: Int = size,
        pixelFormat: TexturePixelFormat = TexturePixelFormat.RGBA8,
    ): TextureData = TextureData(
        width = size,
        height = size,
        hasAlpha = false,
        levels = listOf(ByteArray(pixelFormat.mipLevelBytes(size, size).toInt()) { 0x7F }),
        isFullyTransparent = false,
        isPreviewMip = isPreviewMip,
        targetMaxDimension = targetMaxDimension,
        pixelFormat = pixelFormat,
    )

    private fun mediaFrame(
        width: Int,
        height: Int,
    ): MediaFrame = MediaFrame(
        textureWidth = width,
        textureHeight = height,
        dirtyX = 0,
        dirtyY = 0,
        dirtyWidth = width,
        dirtyHeight = height,
        rgba = ByteArray(width * height * 4) { 0x40 },
    )

    @Test
    fun `upload budgeting defers excess textures and resets on beginFrameBudget`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            var nowNs = 1_000_000L
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 2,
                    maxPreloadUploadsPerFrame = 1,
                    maxUploadBytesPerFrame = 4L * 1024L * 1024L,
                    clockNs = { nowNs },
                    maxUploadTimeBudgetNs = 0L,
                )

            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            val id3 = UUID.randomUUID()
            pool.putTexture(id1, sampleTexture(16))
            pool.putTexture(id2, sampleTexture(16))
            pool.putTexture(id3, sampleTexture(16))
            pool.enqueueReadyForGpuIfPooled(id1, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f, highPriority = true)
            pool.enqueueReadyForGpuIfPooled(id2, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 4f, highPriority = false)
            pool.enqueueReadyForGpuIfPooled(id3, PriorityTextureLoadQueue.TIER_WORLD_DISTANT, 16f, highPriority = false)

            coordinator.beginFrameBudget()
            val firstFrame = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8)
            assertEquals(setOf(id1, id2), firstFrame)
            assertTrue(coordinator.isResidentFull(id1))
            assertTrue(coordinator.isResidentFull(id2))
            assertFalse(coordinator.isResidentFull(id3))
            assertFalse(coordinator.canAcceptForegroundUpload())

            // Next frame resets the budget and uploads the deferred texture.
            nowNs += 16_000_000L
            coordinator.beginFrameBudget()
            assertTrue(coordinator.canAcceptForegroundUpload())
            val secondFrame = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8)
            assertEquals(setOf(id3), secondFrame)
            assertTrue(coordinator.isResidentFull(id3))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `upload time budget defers subsequent textures within same frame and resets on beginFrameBudget`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            var nowNs = 1_000_000L
            val slowBackend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                    ): FakeHandle {
                        // Exceeds 4ms DEFAULT_MAX_TIME_BUDGET_NS after first upload.
                        nowNs += TextureUploadBudget.DEFAULT_MAX_TIME_BUDGET_NS + 1L
                        return super.upload(id, data, entry)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = slowBackend,
                    maxUploadsPerFrame = 4,
                    clockNs = { nowNs },
                )

            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            pool.putTexture(id1, sampleTexture(16))
            pool.putTexture(id2, sampleTexture(16))
            pool.enqueueReadyForGpuIfPooled(id1, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f, highPriority = true)
            pool.enqueueReadyForGpuIfPooled(id2, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 4f, highPriority = false)

            coordinator.beginFrameBudget()
            val firstFrame = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8)
            assertEquals(setOf(id1), firstFrame)
            assertTrue(coordinator.isResidentFull(id1))
            assertFalse(coordinator.isResidentFull(id2))
            assertFalse(coordinator.canAcceptForegroundUpload())

            // Next frame resets the time budget and uploads the deferred texture.
            nowNs += 16_000_000L
            coordinator.beginFrameBudget()
            assertTrue(coordinator.canAcceptForegroundUpload())
            val secondFrame = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8)
            assertEquals(setOf(id2), secondFrame)
            assertTrue(coordinator.isResidentFull(id2))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `preview mip warms and promotes in place with destroyPromotedPreview hook`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val id = UUID.randomUUID()
            val previewData = sampleTexture(8, isPreviewMip = true)
            val fullData = sampleTexture(32, isPreviewMip = false)
            pool.putTexture(id, previewData)

            coordinator.beginFrameBudget()
            assertTrue(coordinator.warmPreviewMip(id))
            val previewHandle = coordinator.peekResident(id)
            assertNotNull(previewHandle)
            assertTrue(previewHandle!!.isPreview)
            assertFalse(coordinator.isResidentFull(id))
            assertEquals(1, coordinator.previewMipCount)
            assertEquals(TextureEviction.gpuBytes(previewData), coordinator.textureBytesUsed)

            // Replace pool entry with full-res texture and request via get() to trigger in-place promotion.
            pool.putTexture(id, fullData)
            val upgraded = coordinator.get(id, highPriority = true)
            assertNotNull(upgraded)
            assertFalse(upgraded!!.isPreview)
            assertTrue(coordinator.isResidentFull(id))
            assertEquals(0, coordinator.previewMipCount)
            assertEquals(1, coordinator.upgradedOnGpuCount)
            assertEquals(TextureEviction.gpuBytes(fullData), coordinator.textureBytesUsed)

            assertEquals(1, backend.destroyEvents.size)
            val event = backend.destroyEvents.single()
            assertEquals("promoted", event.kind)
            assertEquals(id, event.id)
            assertSame(previewHandle, event.oldHandle)
            assertSame(upgraded, event.replacement)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `invalid backend handle aborts upload and media creation without corrupting state`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val texId = UUID.randomUUID()
            pool.putTexture(texId, sampleTexture(16))
            coordinator.beginFrameBudget()

            backend.failNextUpload = true
            assertNull(coordinator.get(texId))
            assertNull(coordinator.peekResident(texId))
            assertFalse(coordinator.isResidentFull(texId))
            assertEquals(0L, coordinator.textureBytesUsed)

            val mediaId = UUID.randomUUID()
            backend.failNextMediaCreate = true
            assertFalse(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF000000.toInt(), clearFirst = false))
            assertNull(coordinator.peekResident(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `lru eviction evicts oldest unused texture and spares current-frame textures`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val texData = sampleTexture(32)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            // Budget fits at most 2 textures.
            coordinator.budgetBytes = oneTexBytes * 2L

            val idOldest = UUID.randomUUID()
            val idKept = UUID.randomUUID()
            val idIncoming = UUID.randomUUID()
            pool.putTexture(idOldest, texData)
            pool.putTexture(idKept, texData)
            pool.putTexture(idIncoming, texData)

            // Frame 1: upload oldest.
            coordinator.beginFrameBudget()
            val oldestHandle = coordinator.get(idOldest)
            assertNotNull(oldestHandle)

            // Frame 2: upload kept.
            coordinator.beginFrameBudget()
            val keptHandle = coordinator.get(idKept)
            assertNotNull(keptHandle)

            // Frame 3: touch kept (so it is in usedThisFrame), then upload incoming -> oldest must be evicted.
            coordinator.beginFrameBudget()
            assertSame(keptHandle, coordinator.get(idKept))
            val incomingHandle = coordinator.get(idIncoming)
            assertNotNull(incomingHandle)

            assertNull(coordinator.peekResident(idOldest))
            assertFalse(coordinator.isResidentFull(idOldest))
            assertSame(keptHandle, coordinator.peekResident(idKept))
            assertSame(incomingHandle, coordinator.peekResident(idIncoming))
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)

            assertEquals(1, backend.destroyEvents.size)
            val event = backend.destroyEvents.single()
            assertEquals("evicted", event.kind)
            assertEquals(idOldest, event.id)
            assertSame(oldestHandle, event.oldHandle)
            assertNull(event.replacement)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `media textures support dirty-rect updates, resize replacement, idle pruning, and teardown`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var nowMs = 1_000L
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                )

            val mediaId = UUID.randomUUID()
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            val firstHandle = coordinator.peekResident(mediaId)
            assertNotNull(firstHandle)
            assertTrue(coordinator.isResidentFull(mediaId))
            assertEquals(8L * 8L * 4L, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.mediaSubRectUploads.size)

            // Same size without clearFirst reuses handle and uploads sub-rect only.
            nowMs += 5_000L
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            assertSame(firstHandle, coordinator.peekResident(mediaId))
            assertEquals(2, backend.mediaSubRectUploads.size)
            assertTrue(backend.destroyEvents.isEmpty())

            // Resizing replaces the media texture and fires destroyReplacedMedia.
            nowMs += 5_000L
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(16, 16), 0xFF112233.toInt(), clearFirst = false))
            val resizedHandle = coordinator.peekResident(mediaId)
            assertNotNull(resizedHandle)
            assertEquals(16L * 16L * 4L, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("replaced_media", backend.destroyEvents[0].kind)
            assertSame(firstHandle, backend.destroyEvents[0].oldHandle)
            assertSame(resizedHandle, backend.destroyEvents[0].replacement)

            // Idle past MAX_INACTIVE_MS prunes the media texture and fires destroyPrunedMedia.
            coordinator.pruneMediaTextures(nowMs + ObjectMediaPlayback.MAX_INACTIVE_MS + 1L)
            assertNull(coordinator.peekResident(mediaId))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(2, backend.destroyEvents.size)
            assertEquals("pruned_media", backend.destroyEvents[1].kind)
            assertSame(resizedHandle, backend.destroyEvents[1].oldHandle)

            // Re-add media texture and verify destroy() tears it down via destroyOnTeardown.
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(4, 4), 0, clearFirst = false))
            val finalHandle = coordinator.peekResident(mediaId)
            coordinator.destroy()
            assertNull(coordinator.peekResident(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals("teardown", backend.destroyEvents.last().kind)
            assertSame(finalHandle, backend.destroyEvents.last().oldHandle)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `concurrent isResidentFull and markResidentFullForTest are thread-safe`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = FakeBackend(),
                    maxUploadsPerFrame = 8,
                )

            val ids = List(256) { UUID.randomUUID() }
            val errors = CopyOnWriteArrayList<Throwable>()
            val startLatch = CountDownLatch(1)

            val writer =
                Thread {
                    try {
                        startLatch.await()
                        repeat(50) { round ->
                            val add = round % 2 == 0
                            for (id in ids) {
                                coordinator.markResidentFullForTest(id, add)
                            }
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    }
                }
            val readers =
                (0 until 4).map {
                    Thread {
                        try {
                            startLatch.await()
                            repeat(50) {
                                for (id in ids) {
                                    coordinator.isResidentFull(id)
                                }
                            }
                        } catch (t: Throwable) {
                            errors.add(t)
                        }
                    }
                }

            writer.start()
            readers.forEach { it.start() }
            startLatch.countDown()
            writer.join(5_000L)
            readers.forEach { it.join(5_000L) }

            assertTrue("Expected zero thread races on isResidentFull, got: $errors", errors.isEmpty())
            val id = ids.first()
            coordinator.markResidentFullForTest(id, true)
            assertTrue(coordinator.isResidentFull(id))
            coordinator.markResidentFullForTest(id, false)
            assertFalse(coordinator.isResidentFull(id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `same uuid bound as srgb and linear stores separate handles without destroying live handle`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploadedSpaces = ArrayList<Pair<TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploadedSpaces += colorSpace to allowCompactRgb565
                        return super.upload(id, data, entry)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val sharedId = UUID.randomUUID()
            val texData = sampleTexture(32)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            pool.putTexture(sharedId, texData)

            // Frame 1: upload SRGB variant.
            coordinator.beginFrameBudget()
            val srgbHandle = coordinator.get(sharedId, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertNotNull(srgbHandle)
            assertTrue(coordinator.isResidentFull(sharedId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(sharedId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(sharedId))

            // Frame 2: upload LINEAR variant of the SAME UUID (e.g. reused as normal/unlit).
            // Must NOT destroy the live SRGB handle.
            pool.putTexture(sharedId, texData)
            coordinator.beginFrameBudget()
            val linearHandle = coordinator.get(sharedId, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = false)
            assertNotNull(linearHandle)
            assertTrue(srgbHandle !== linearHandle)
            assertTrue(coordinator.isResidentFull(sharedId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(sharedId, TextureColorSpace.LINEAR))
            assertSame(srgbHandle, coordinator.peekResident(sharedId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.peekResident(sharedId, TextureColorSpace.LINEAR))
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)
            assertTrue("Uploading second color space must not destroy the first handle", backend.destroyEvents.isEmpty())
            assertEquals(
                listOf(TextureColorSpace.SRGB to true, TextureColorSpace.LINEAR to false),
                uploadedSpaces,
            )

            // Frame 3: tight budget evicts only the older unused SRGB entry while keeping LINEAR alive.
            coordinator.budgetBytes = oneTexBytes * 2L
            val incomingId = UUID.randomUUID()
            pool.putTexture(incomingId, texData)
            coordinator.beginFrameBudget()
            assertSame(linearHandle, coordinator.get(sharedId, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = false))
            val incomingHandle = coordinator.get(incomingId, colorSpace = TextureColorSpace.SRGB)
            assertNotNull(incomingHandle)

            assertNull(coordinator.peekResident(sharedId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.peekResident(sharedId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(sharedId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(sharedId, TextureColorSpace.LINEAR))
            assertTrue("UUID remains resident via LINEAR variant", coordinator.isResidentFull(sharedId))
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("evicted", backend.destroyEvents[0].kind)
            assertSame(srgbHandle, backend.destroyEvents[0].oldHandle)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `partial distance-targeted texture upgrades across intermediate step-ups and full resolution`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null }, maxDimension = 512)
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            val id = UUID.randomUUID()
            val coarse = sampleTexture(64, isPreviewMip = true, targetMaxDimension = 64)
            val medium = sampleTexture(128, isPreviewMip = true, targetMaxDimension = 128)
            val full = sampleTexture(512, isPreviewMip = false, targetMaxDimension = 512)

            pool.putTexture(id, coarse)
            coordinator.beginFrameBudget()
            val h64 = coordinator.get(id, targetMaxDimension = 64)
            assertNotNull(h64)
            assertTrue(h64!!.isPreview)
            assertEquals(64, h64.targetMaxDimension)
            assertFalse(coordinator.isResidentFull(id))

            // Intermediate step-up: 64 -> 128 (still partial, isPreviewMip = true).
            pool.putTexture(id, medium)
            val h128 = coordinator.get(id, targetMaxDimension = 128)
            assertNotNull(h128)
            assertTrue(h128!!.isPreview)
            assertEquals(128, h128.targetMaxDimension)
            assertFalse(coordinator.isResidentFull(id))
            assertEquals(1, coordinator.upgradedOnGpuCount)
            assertEquals(1, backend.destroyEvents.size)
            assertSame(h64, backend.destroyEvents[0].oldHandle)
            assertSame(h128, backend.destroyEvents[0].replacement)

            // Final promotion to full resolution: 128 -> 512.
            pool.putTexture(id, full)
            val h512 = coordinator.get(id, targetMaxDimension = 512)
            assertNotNull(h512)
            assertFalse(h512!!.isPreview)
            assertEquals(512, h512.targetMaxDimension)
            assertTrue(coordinator.isResidentFull(id))
            assertEquals(2, coordinator.upgradedOnGpuCount)
            assertEquals(2, backend.destroyEvents.size)
            assertSame(h128, backend.destroyEvents[1].oldHandle)
            assertSame(h512, backend.destroyEvents[1].replacement)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `gles backend rejects pooled compressed texture without charging budget or evicting resident textures`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val requestedUrls = CopyOnWriteArrayList<String>()
            val trackingHttp =
                object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        requestedUrls.add(url)
                        return HttpResponse(404, ByteArray(0))
                    }

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(404, ByteArray(0))
                }
            val fetcher = TextureFetcher(trackingHttp, scope, { "https://sim.test/GetTexture" }, maxDimension = 128)
            val glesBackend = FakeBackend(supportedFormats = setOf(TexturePixelFormat.RGBA8))
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = glesBackend,
                    maxUploadsPerFrame = 1,
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            // Fill VRAM budget with one healthy resident RGBA8 texture on frame 1.
            val healthyId = UUID.randomUUID()
            val healthyData = sampleTexture(32, pixelFormat = TexturePixelFormat.RGBA8)
            val healthyBytes = TextureEviction.gpuBytes(healthyData)
            coordinator.budgetBytes = healthyBytes
            pool.putTexture(healthyId, healthyData)
            coordinator.beginFrameBudget()
            val healthyHandle = coordinator.get(healthyId)
            assertNotNull(healthyHandle)

            // Frame 2: encounter a pooled ASTC_4X4 texture (leftover from Filament).
            val compressedId = UUID.randomUUID()
            val compressedData = sampleTexture(64, pixelFormat = TexturePixelFormat.ASTC_4X4)
            pool.beginBackendSwapPin()
            pool.putTexture(compressedId, compressedData)

            coordinator.beginFrameBudget()
            assertNull(coordinator.get(compressedId))

            // Must NOT charge upload budget, must NOT evict healthyId, must purge compressedId from pool,
            // and must re-request an uncompressed decode via fetcher.
            assertTrue("Upload budget must remain available after rejecting incompatible format", coordinator.canAcceptForegroundUpload())
            assertTrue("Healthy resident texture must not be evicted", glesBackend.destroyEvents.isEmpty())
            assertSame(healthyHandle, coordinator.peekResident(healthyId))
            assertNull("Stale compressed entry must be removed from sharedPool even when pinned", pool.peekTexture(compressedId))
            assertTrue("Fetcher must have queued a replacement uncompressed decode", fetcher.hasAny(compressedId))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `failed backend upload neither consumes upload budget nor evicts healthy resident textures`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 1,
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            val healthyId = UUID.randomUUID()
            val failingId = UUID.randomUUID()
            val texData = sampleTexture(32)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes

            pool.putTexture(healthyId, texData)
            pool.putTexture(failingId, texData)

            coordinator.beginFrameBudget()
            val healthyHandle = coordinator.get(healthyId)
            assertNotNull(healthyHandle)

            coordinator.beginFrameBudget()
            backend.failNextUpload = true
            assertNull(coordinator.get(failingId))
            assertTrue("Failed upload must not consume per-frame upload budget", coordinator.canAcceptForegroundUpload())
            assertTrue("Failed upload must not evict healthy resident textures", backend.destroyEvents.isEmpty())
            assertSame(healthyHandle, coordinator.peekResident(healthyId))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `live budget reduction evicts oldest eligible entries on next upload`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val texData = sampleTexture(32)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes * 4L

            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            val id3 = UUID.randomUUID()
            val id4 = UUID.randomUUID()
            for (id in listOf(id1, id2, id3, id4)) pool.putTexture(id, texData)

            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id1))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id2))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id3))
            assertEquals(oneTexBytes * 3L, coordinator.textureBytesUsed)

            // Lower VRAM budget live to hold at most 2 textures; next upload must evict id1 and id2.
            coordinator.budgetBytes = oneTexBytes * 2L
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id4))

            assertNull(coordinator.peekResident(id1))
            assertNull(coordinator.peekResident(id2))
            assertNotNull(coordinator.peekResident(id3))
            assertNotNull(coordinator.peekResident(id4))
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `warmPreviewMip admission is eligible for same-frame eviction unless touched`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val previewData = sampleTexture(16, isPreviewMip = true)
            val fullData = sampleTexture(16, isPreviewMip = false)
            val oneTexBytes = TextureEviction.gpuBytes(fullData)
            coordinator.budgetBytes = oneTexBytes

            val idPreview = UUID.randomUUID()
            val idForeground = UUID.randomUUID()
            pool.putTexture(idPreview, previewData)
            pool.putTexture(idForeground, fullData)

            coordinator.beginFrameBudget()
            assertTrue(coordinator.warmPreviewMip(idPreview))
            assertNotNull(coordinator.peekResident(idPreview))

            // In the same frame, foreground upload needs the budget and can evict the unwatched preview mip.
            assertNotNull(coordinator.get(idForeground))
            assertNull(coordinator.peekResident(idPreview))
            assertNotNull(coordinator.peekResident(idForeground))
            assertEquals(oneTexBytes, coordinator.textureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `queuedHints pruned after full resolution upload via local queue and shared pool`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val idShared = UUID.randomUUID()
            val idLocal = UUID.randomUUID()
            pool.putTexture(idShared, sampleTexture(16, isPreviewMip = false))
            pool.putTexture(idLocal, sampleTexture(16, isPreviewMip = false))

            coordinator.enqueuePriorityLocal(
                id = idShared,
                priorityTier = PriorityTextureLoadQueue.TIER_SELF_AVATAR,
                distanceSq = 1f,
                targetMaxDimension = 16,
                highPriority = true,
                colorSpace = TextureColorSpace.SRGB,
                allowCompactRgb565 = false,
            )
            pool.enqueueReadyForGpuIfPooled(idShared, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f, highPriority = true)

            coordinator.enqueuePriorityLocal(
                id = idLocal,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 16,
                highPriority = false,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
            )

            assertTrue(coordinator.hasQueuedHints(idShared))
            assertTrue(coordinator.hasQueuedHints(idLocal))

            coordinator.beginFrameBudget()
            val uploaded = coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8)
            assertEquals(setOf(idShared, idLocal), uploaded)
            assertTrue(coordinator.isResidentFull(idShared, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(idLocal, TextureColorSpace.LINEAR))
            assertFalse("Completed shared upload must prune queuedHints", coordinator.hasQueuedHints(idShared))
            assertFalse("Completed local queue upload must prune queuedHints", coordinator.hasQueuedHints(idLocal))
            assertEquals(0, coordinator.queuedHintCount)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `queuedHints retained while deferred or awaiting preview promotion preserving RGB565 restriction`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val recordedAllowRgb565 = ArrayList<Pair<UUID, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        recordedAllowRgb565 += id to allowCompactRgb565
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 1,
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            val idFirst = UUID.randomUUID()
            val idRestricted = UUID.randomUUID()
            pool.putTexture(idFirst, sampleTexture(16, isPreviewMip = false))
            pool.putTexture(idRestricted, sampleTexture(8, isPreviewMip = true))

            coordinator.enqueuePriorityLocal(
                id = idFirst,
                priorityTier = PriorityTextureLoadQueue.TIER_SELF_AVATAR,
                distanceSq = 1f,
                targetMaxDimension = 16,
                highPriority = true,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = true,
            )
            coordinator.enqueuePriorityLocal(
                id = idRestricted,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 32,
                highPriority = false,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
            )
            pool.enqueueReadyForGpuIfPooled(idFirst, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f, highPriority = true)
            pool.enqueueReadyForGpuIfPooled(idRestricted, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 4f, highPriority = false)

            // Frame 1: idFirst uploads full-res and is pruned; idRestricted is deferred by budget and keeps its hint.
            coordinator.beginFrameBudget()
            assertEquals(setOf(idFirst), coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8))
            assertFalse(coordinator.hasQueuedHints(idFirst))
            assertTrue("Deferred upload must retain queuedHints", coordinator.hasQueuedHints(idRestricted))

            // Frame 2: idRestricted uploads preview mip with allowCompactRgb565=false; hint must stay until full-res promotion.
            coordinator.beginFrameBudget()
            assertEquals(setOf(idRestricted), coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8))
            assertTrue("Preview mip awaiting promotion must retain queuedHints", coordinator.hasQueuedHints(idRestricted))
            assertFalse(coordinator.isResidentFull(idRestricted, TextureColorSpace.LINEAR))
            assertEquals(false, recordedAllowRgb565.last { it.first == idRestricted }.second)

            // Frame 3: full-res texture arrives; promotion must still receive allowCompactRgb565=false and then prune hints.
            pool.putTexture(idRestricted, sampleTexture(32, isPreviewMip = false))
            pool.enqueueReadyForGpuIfPooled(idRestricted, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 4f, highPriority = false)
            coordinator.beginFrameBudget()
            assertEquals(setOf(idRestricted), coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8))
            assertTrue(coordinator.isResidentFull(idRestricted, TextureColorSpace.LINEAR))
            assertEquals(false, recordedAllowRgb565.last { it.first == idRestricted }.second)
            assertFalse("Full-res promotion must prune queuedHints", coordinator.hasQueuedHints(idRestricted))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `queuedHints removed on eviction only when no resident variant remains`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val previewData = sampleTexture(16, isPreviewMip = true)
            val fullData = sampleTexture(16, isPreviewMip = false)
            val oneTexBytes = TextureEviction.gpuBytes(previewData)
            coordinator.budgetBytes = oneTexBytes * 2L

            val idTarget = UUID.randomUUID()
            val idEvictor1 = UUID.randomUUID()
            val idEvictor2 = UUID.randomUUID()
            pool.putTexture(idTarget, previewData)
            pool.putTexture(idEvictor1, fullData)
            pool.putTexture(idEvictor2, fullData)

            // Queue hints for both SRGB and LINEAR variants on idTarget and upload preview mips in separate frames.
            coordinator.enqueuePriorityLocal(
                id = idTarget,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 1f,
                targetMaxDimension = 16,
                highPriority = false,
                colorSpace = TextureColorSpace.SRGB,
                allowCompactRgb565 = false,
            )
            coordinator.enqueuePriorityLocal(
                id = idTarget,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 1f,
                targetMaxDimension = 16,
                highPriority = false,
                colorSpace = TextureColorSpace.LINEAR,
                allowCompactRgb565 = false,
            )

            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idTarget, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idTarget, colorSpace = TextureColorSpace.LINEAR, allowCompactRgb565 = false))
            assertTrue(coordinator.hasQueuedHints(idTarget))

            // Frame 3: evict SRGB variant while LINEAR remains resident -> queuedHints must stay.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idEvictor1))
            assertNull(coordinator.peekResident(idTarget, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(idTarget, TextureColorSpace.LINEAR))
            assertTrue("queuedHints must remain while another variant is still resident", coordinator.hasQueuedHints(idTarget))

            // Frame 4: evict LINEAR variant -> no resident variant remains, so queuedHints must be removed.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idEvictor2))
            assertNull(coordinator.peekResident(idTarget, TextureColorSpace.LINEAR))
            assertFalse("Evicting the last resident variant must remove queuedHints", coordinator.hasQueuedHints(idTarget))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `trimMemory evicts GPU textures to tiered budget fractions and prunes stale media`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            var nowMs = 10_000L
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    clockMs = { nowMs },
                )

            val texData = sampleTexture(16)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes * 4L

            val ids = List(4) { UUID.randomUUID() }
            for (id in ids) {
                pool.putTexture(id, texData)
                coordinator.beginFrameBudget()
                assertNotNull(coordinator.get(id))
            }
            assertEquals(oneTexBytes * 4L, coordinator.textureBytesUsed)

            // Add a media texture and advance clock past MAX_INACTIVE_MS so it becomes stale.
            val staleMediaId = UUID.randomUUID()
            assertTrue(coordinator.updateMediaFrame(staleMediaId, mediaFrame(8, 8), 0xFF000000.toInt(), clearFirst = true))
            assertTrue(coordinator.mediaTextureBytesUsed > 0L)
            nowMs += ObjectMediaPlayback.MAX_INACTIVE_MS + 1_000L

            // MODERATE (75% of 4 textures = 3 textures): evicts 1 oldest texture and prunes stale media.
            coordinator.trimMemory(MemoryTrimTier.MODERATE, protectActiveFrame = true)
            assertEquals(oneTexBytes * 3L, coordinator.textureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "evicted" && it.id == ids[0] })
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == staleMediaId })

            // NORMAL (50% of 4 textures = 2 textures): evicts 1 more oldest texture.
            coordinator.trimMemory(MemoryTrimTier.NORMAL, protectActiveFrame = true)
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "evicted" && it.id == ids[1] })

            // AGGRESSIVE while foregrounded (protectActiveFrame = true): preserves ids[3] used in current frame.
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertEquals(oneTexBytes, coordinator.textureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "evicted" && it.id == ids[2] })
            assertNotNull(coordinator.peekResident(ids[3]))

            // AGGRESSIVE while stopped/backgrounded (protectActiveFrame = false): evicts all textures + fresh media.
            val freshMediaId = UUID.randomUUID()
            assertTrue(coordinator.updateMediaFrame(freshMediaId, mediaFrame(8, 8), 0xFF000000.toInt(), clearFirst = true))
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertEquals(0L, coordinator.textureBytesUsed)
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(4, backend.destroyEvents.count { it.kind == "evicted" })
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == freshMediaId })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }
}
