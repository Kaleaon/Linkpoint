package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.PredictiveTextureUsageHint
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SharedTextureCacheCoordinatorTest {
    private data class FakeHandle(
        val handleId: Int,
        val isPreview: Boolean,
        val width: Int,
        val height: Int,
        val targetMaxDimension: Int = maxOf(width, height),
        val requiresShaderSrgbDecode: Boolean = false,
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
    fun `concurrent isResidentFull with colorSpace and media texture mutations are thread-safe`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var nowMs = 1_000L
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = true
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                )

            val ids = List(64) { UUID.randomUUID() }
            val smallFrame = mediaFrame(8, 8)
            val largeFrame = mediaFrame(16, 16)
            val errors = CopyOnWriteArrayList<Throwable>()
            val startLatch = CountDownLatch(1)
            val writerDone = AtomicBoolean(false)

            val writer =
                Thread {
                    try {
                        startLatch.await()
                        repeat(20) { round ->
                            val frame = if (round % 2 == 0) smallFrame else largeFrame
                            for (id in ids) {
                                val _ = coordinator.updateMediaFrame(id, frame, 0xFF112233.toInt(), clearFirst = false)
                            }
                            when (round % 3) {
                                0 -> {
                                    nowMs += ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
                                    coordinator.pruneMediaTextures(nowMs)
                                }

                                1 -> {
                                    coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
                                }

                                else -> {
                                    coordinator.destroy()
                                }
                            }
                        }
                        coordinator.destroy()
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        writerDone.set(true)
                    }
                }
            val readers =
                (0 until 4).map {
                    Thread {
                        try {
                            startLatch.await()
                            while (!writerDone.get()) {
                                for (id in ids) {
                                    val _ = coordinator.isResidentFull(id, TextureColorSpace.SRGB)
                                    val _ = coordinator.isResidentFull(id, TextureColorSpace.LINEAR)
                                    val _ = coordinator.isResidentFull(id)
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
            writer.join(10_000L)
            readers.forEach { it.join(10_000L) }

            assertFalse("Writer thread did not finish in time", writer.isAlive)
            assertTrue("Reader threads did not finish in time", readers.none { it.isAlive })
            assertTrue("Expected zero thread races on media isResidentFull, got: $errors", errors.isEmpty())

            // After destroy(), no media texture should report residency.
            for (id in ids) {
                assertFalse(coordinator.isResidentFull(id, TextureColorSpace.SRGB))
                assertFalse(coordinator.isResidentFull(id, TextureColorSpace.LINEAR))
                assertFalse(coordinator.isResidentFull(id))
            }

            val probeId = ids.first()
            // Failed allocation must not mark media residency.
            backend.failNextMediaCreate = true
            assertFalse(coordinator.updateMediaFrame(probeId, smallFrame, 0, clearFirst = false))
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(probeId))

            // Successful upload marks residency for both active media color spaces.
            assertTrue(coordinator.updateMediaFrame(probeId, smallFrame, 0, clearFirst = false))
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(probeId))

            // flushCachedTextures retains resident media textures.
            coordinator.flushCachedTextures()
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(probeId))

            // Stale pruning clears media residency.
            nowMs += ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
            coordinator.pruneMediaTextures(nowMs)
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(probeId))

            // Aggressive trimMemory clears media residency.
            assertTrue(coordinator.updateMediaFrame(probeId, smallFrame, 0, clearFirst = false))
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))

            // Teardown destroy() clears media residency.
            assertTrue(coordinator.updateMediaFrame(probeId, smallFrame, 0, clearFirst = false))
            assertTrue(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
            coordinator.destroy()
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(probeId, TextureColorSpace.LINEAR))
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
    fun `applyBudgetBytes and enforceBudget evict non-active resident textures immediately without waiting for upload`() {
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
            val idActive = UUID.randomUUID()
            for (id in listOf(id1, id2, id3, idActive)) pool.putTexture(id, texData)

            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id1))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id2))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id3))
            // Advance past the 2-frame protection window for id3 before touching idActive.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idActive))
            assertEquals(oneTexBytes * 4L, coordinator.textureBytesUsed)

            // idActive was touched in the current frame; applyBudgetBytes to 1 texture must evict
            // id1, id2, id3 immediately without any new upload while preserving idActive.
            coordinator.applyBudgetBytes(oneTexBytes)

            assertEquals(oneTexBytes, coordinator.budgetBytes)
            assertNull("oldest non-active texture id1 must be evicted immediately", coordinator.peekResident(id1))
            assertNull("non-active texture id2 must be evicted immediately", coordinator.peekResident(id2))
            assertNull("non-active texture id3 must be evicted immediately", coordinator.peekResident(id3))
            assertNotNull("texture touched this frame must stay protected", coordinator.peekResident(idActive))
            assertEquals(oneTexBytes, coordinator.textureBytesUsed)
            assertEquals(3, backend.destroyEvents.count { it.kind == "evicted" })

            // After aging past the 2-frame protection window, lowering budgetBytes + enforceBudget() evicts idActive too.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.budgetBytes = 0L
            coordinator.enforceBudget()
            assertNull(coordinator.peekResident(idActive))
            assertEquals(0L, coordinator.textureBytesUsed)
            assertEquals(4, backend.destroyEvents.count { it.kind == "evicted" })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `flushCachedTextures evicts all asset textures via destroyEvictedTexture, preserves media, and resets residency`() {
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

            val assetId1 = UUID.randomUUID()
            val assetId2 = UUID.randomUUID()
            val queuedId = UUID.randomUUID()
            val mediaId = UUID.randomUUID()
            val texData = sampleTexture(32)
            pool.putTexture(assetId1, texData)
            pool.putTexture(assetId2, texData)
            pool.putTexture(queuedId, texData)

            coordinator.beginFrameBudget()
            val h1Linear = coordinator.get(assetId1, colorSpace = TextureColorSpace.LINEAR)
            val h1Srgb = coordinator.get(assetId1, colorSpace = TextureColorSpace.SRGB)
            val h2Linear = coordinator.get(assetId2, colorSpace = TextureColorSpace.LINEAR)
            assertNotNull(h1Linear)
            assertNotNull(h1Srgb)
            assertNotNull(h2Linear)

            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            val mediaHandle = coordinator.peekResident(mediaId)
            assertNotNull(mediaHandle)
            val expectedMediaBytes = 8L * 8L * 4L

            coordinator.enqueuePriorityLocal(
                id = queuedId,
                priorityTier = PriorityTextureLoadQueue.TIER_SELF_AVATAR,
                distanceSq = 1f,
                targetMaxDimension = 512,
                highPriority = true,
            )

            assertTrue(coordinator.textureBytesUsed > 0L)
            assertTrue(coordinator.isResidentFull(assetId1, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(assetId1, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(assetId2, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(mediaId))

            coordinator.flushCachedTextures()

            // Every cached asset texture (both color spaces) must be destroyed via destroyEvictedTexture.
            assertEquals(3, backend.destroyEvents.size)
            assertTrue(backend.destroyEvents.all { it.kind == "evicted" && it.replacement == null })
            val destroyedHandles = backend.destroyEvents.map { it.oldHandle }.toSet()
            assertEquals(setOf(h1Linear, h1Srgb, h2Linear), destroyedHandles)

            // Asset residency and byte accounting must be fully reset.
            assertEquals(0L, coordinator.textureBytesUsed)
            assertNull(coordinator.peekResident(assetId1, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekResident(assetId1, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(assetId2, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(assetId1))
            assertFalse(coordinator.isResidentFull(assetId1, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(assetId1, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(assetId2))

            // Queued pre-flush uploads must be cleared.
            coordinator.beginFrameBudget()
            assertTrue(coordinator.drainPriorityQueueAndCollectUploaded().isEmpty())
            assertNull(coordinator.peekResident(queuedId))

            // Active media textures must stay intact.
            assertSame(mediaHandle, coordinator.peekResident(mediaId))
            assertTrue(coordinator.isResidentFull(mediaId))
            assertEquals(expectedMediaBytes, coordinator.mediaTextureBytesUsed)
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

            // AGGRESSIVE while foregrounded (protectActiveFrame = true):
            // ids[2] is still in usedLastFrame and ids[3] is in usedThisFrame, so both survive.
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)
            assertNotNull(coordinator.peekResident(ids[2]))
            assertNotNull(coordinator.peekResident(ids[3]))

            // Advance one frame: ids[3] moves into usedLastFrame and stays protected; ids[2] is evicted.
            coordinator.beginFrameBudget()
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

    @Test
    fun `warmReadyPrefetches uploads into hinted color spaces and respects PBR non-RGB565 restriction`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Triple<UUID, TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += Triple(id, colorSpace, allowCompactRgb565)
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    maxPreloadUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val idLit = UUID.randomUUID()
            val idFullbright = UUID.randomUUID()
            val idNormal = UUID.randomUUID()
            val idDualRole = UUID.randomUUID()
            val previewData = sampleTexture(16, isPreviewMip = true)
            for (id in listOf(idLit, idFullbright, idNormal, idDualRole)) {
                val _ = pool.putTexture(id, previewData)
            }

            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idLit,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 1f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR,
                ),
            )
            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idFullbright,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 2f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.LINEAR_COLOR,
                ),
            )
            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idNormal,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 3f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.LINEAR_DATA,
                ),
            )
            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idDualRole,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 4f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR.merge(PredictiveTextureUsageHint.LINEAR_DATA),
                ),
            )

            coordinator.beginFrameBudget()
            assertEquals(4, coordinator.warmReadyPrefetches(maxItems = 8))

            // Lit texture warmed only in SRGB with RGB565 allowed (no orphaned LINEAR copy).
            assertNotNull(coordinator.peekResident(idLit, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(idLit, TextureColorSpace.LINEAR))
            assertEquals(listOf(Triple(idLit, TextureColorSpace.SRGB, true)), uploads.filter { it.first == idLit })

            // Fullbright texture warmed only in LINEAR with RGB565 allowed.
            assertNotNull(coordinator.peekResident(idFullbright, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekResident(idFullbright, TextureColorSpace.SRGB))
            assertEquals(listOf(Triple(idFullbright, TextureColorSpace.LINEAR, true)), uploads.filter { it.first == idFullbright })

            // PBR normal/metallic-roughness warmed only in LINEAR with compact RGB565 disabled.
            assertNotNull(coordinator.peekResident(idNormal, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekResident(idNormal, TextureColorSpace.SRGB))
            assertEquals(listOf(Triple(idNormal, TextureColorSpace.LINEAR, false)), uploads.filter { it.first == idNormal })

            // Dual-role texture warmed in both SRGB and non-RGB565 LINEAR from a single pooled entry.
            assertNotNull(coordinator.peekResident(idDualRole, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(idDualRole, TextureColorSpace.LINEAR))
            assertEquals(
                listOf(
                    Triple(idDualRole, TextureColorSpace.SRGB, true),
                    Triple(idDualRole, TextureColorSpace.LINEAR, false),
                ),
                uploads.filter { it.first == idDualRole },
            )
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `small full-resolution prefetched lit texture hits SRGB get on first viewport access without redundant decode`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val httpRequests = AtomicInteger(0)
            val countingHttp =
                object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        httpRequests.incrementAndGet()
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
            val fetcher = TextureFetcher(countingHttp, scope, { "https://sim.test/GetTexture" })
            val uploadCalls = AtomicInteger(0)
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploadCalls.incrementAndGet()
                        // Mirror GpuTextures.uploadTexture RAM eviction once full-res upload completes.
                        if (!data.isPreviewMip) {
                            val _ = pool.consumeAfterGpuUpload(id)
                        }
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    maxPreloadUploadsPerFrame = 4,
                    clockNs = { 1_000_000L },
                )

            val smallLitId = UUID.randomUUID()
            // Small textures decode at full resolution (isPreviewMip = false) for the active cap.
            val _ = pool.putTexture(
                smallLitId,
                sampleTexture(32, isPreviewMip = false, targetMaxDimension = fetcher.maxDimension),
            )
            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = smallLitId,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 1f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR,
                ),
            )

            coordinator.beginFrameBudget()
            assertEquals(1, coordinator.warmReadyPrefetches(maxItems = 2))
            assertEquals("Expected single GPU upload in SRGB", 1, uploadCalls.get())
            assertNull("RAM copy should be evicted after full-res GPU upload", pool.peekTexture(smallLitId))
            assertTrue(coordinator.isResidentFull(smallLitId, TextureColorSpace.SRGB))
            assertNull("No orphaned LINEAR variant should be uploaded", coordinator.peekResident(smallLitId, TextureColorSpace.LINEAR))
            assertFalse("Completed full-res prefetch hint must be pruned", coordinator.hasQueuedHints(smallLitId))

            // Viewport entry queries SRGB: must hit immediately without re-decoding or re-uploading.
            coordinator.beginFrameBudget()
            val handle = coordinator.get(smallLitId, colorSpace = TextureColorSpace.SRGB)
            assertNotNull("First viewport SRGB access must hit prefetched GPU texture", handle)
            assertEquals("No second GPU upload may occur on viewport entry", 1, uploadCalls.get())
            assertEquals("No redundant HTTP/decode request may occur", 0, httpRequests.get())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `forceLinearColorSpace normalizes all propagated prefetch hints to LINEAR for OpenGL ES`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Pair<UUID, TextureColorSpace>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += id to colorSpace
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
                    }
                }
            val glesCoordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    maxPreloadUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    forceLinearColorSpace = true,
                )

            val idSrgb = UUID.randomUUID()
            val idDual = UUID.randomUUID()
            val idFallbackWarm = UUID.randomUUID()
            val fullData = sampleTexture(16, isPreviewMip = false)
            val previewData = sampleTexture(16, isPreviewMip = true)
            val _ = pool.putTexture(idSrgb, fullData)
            val _ = pool.putTexture(idDual, fullData)
            val _ = pool.putTexture(idFallbackWarm, previewData)

            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idSrgb,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 1f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR,
                ),
            )
            assertTrue(
                pool.enqueueReadyForGpuIfPooled(
                    id = idDual,
                    priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    distanceSq = 2f,
                    highPriority = false,
                    usageHint = PredictiveTextureUsageHint.SRGB_COLOR.merge(PredictiveTextureUsageHint.LINEAR_DATA),
                ),
            )

            glesCoordinator.beginFrameBudget()
            assertEquals(2, glesCoordinator.warmReadyPrefetches(maxItems = 4))
            assertTrue(glesCoordinator.warmPreviewMip(idFallbackWarm, PredictiveTextureUsageHint.SRGB_COLOR))

            // Every single upload on GLES must use LINEAR (single-key residency).
            assertEquals(3, uploads.size)
            assertTrue("All GLES uploads must target LINEAR", uploads.all { it.second == TextureColorSpace.LINEAR })
            assertNotNull(glesCoordinator.peekResident(idSrgb, TextureColorSpace.LINEAR))
            assertNotNull(glesCoordinator.peekResident(idDual, TextureColorSpace.LINEAR))
            assertNotNull(glesCoordinator.peekResident(idFallbackWarm, TextureColorSpace.LINEAR))
            assertFalse("Completed GLES full-res hints must be pruned", glesCoordinator.hasQueuedHints(idSrgb))
            assertFalse("Completed GLES dual hints must be pruned", glesCoordinator.hasQueuedHints(idDual))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `queuedHints prunes completed and evicted prefetch entries without unbounded growth`() {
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
                    maxPreloadUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val previewData = sampleTexture(16, isPreviewMip = true)
            val fullData = sampleTexture(16, isPreviewMip = false)
            val oneTexBytes = TextureEviction.gpuBytes(previewData)
            coordinator.budgetBytes = oneTexBytes * 2L

            val idFullPrefetch = UUID.randomUUID()
            val idEvictedPreview = UUID.randomUUID()
            val idEvictor1 = UUID.randomUUID()
            val idEvictor2 = UUID.randomUUID()
            val _ = pool.putTexture(idFullPrefetch, fullData)
            val _ = pool.putTexture(idEvictedPreview, previewData)
            val _ = pool.putTexture(idEvictor1, fullData)
            val _ = pool.putTexture(idEvictor2, fullData)

            // 1. Full-resolution prefetch via warmPreviewMip(id, hint) prunes queuedHints immediately.
            coordinator.beginFrameBudget()
            assertTrue(coordinator.warmPreviewMip(idFullPrefetch, PredictiveTextureUsageHint.SRGB_COLOR))
            assertFalse("Full-res warmPreviewMip must prune queuedHints", coordinator.hasQueuedHints(idFullPrefetch))

            // 2. Preview-mip prefetch retains hint until evicted, then removes it so queuedHints stays bounded.
            assertTrue(coordinator.warmPreviewMip(idEvictedPreview, PredictiveTextureUsageHint.LINEAR_DATA))
            assertTrue("Preview mip retains hint while awaiting promotion", coordinator.hasQueuedHints(idEvictedPreview))

            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(idEvictor1, colorSpace = TextureColorSpace.SRGB))
            assertNotNull(coordinator.get(idEvictor2, colorSpace = TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(idEvictedPreview, TextureColorSpace.LINEAR))
            assertFalse("Evicted preview mip must prune queuedHints", coordinator.hasQueuedHints(idEvictedPreview))
            assertEquals(0, coordinator.queuedHintCount)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `collectActiveTextureIds is skipped under budget and invoked once per over-budget eviction or protected trim`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val activeSceneTextures = LinkedHashSet<UUID>()
            var collectorInvocations = 0
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    collectActiveTextureIds = {
                        collectorInvocations++
                        activeSceneTextures
                    },
                )

            val texData = sampleTexture(16)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes * 4L

            val primId = UUID.randomUUID()
            val attachmentId = UUID.randomUUID()
            val hudId = UUID.randomUUID()
            val terrainId = UUID.randomUUID()
            val offscreenId = UUID.randomUUID()
            val incomingId = UUID.randomUUID()
            for (id in listOf(primId, attachmentId, hudId, terrainId, offscreenId, incomingId)) {
                pool.putTexture(id, texData)
            }

            // Under-budget uploads must NOT invoke collectActiveTextureIds.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(primId, colorSpace = TextureColorSpace.SRGB))
            assertNotNull(coordinator.get(attachmentId, colorSpace = TextureColorSpace.SRGB))
            assertNotNull(coordinator.get(hudId, colorSpace = TextureColorSpace.LINEAR))
            assertNotNull(coordinator.get(terrainId, colorSpace = TextureColorSpace.LINEAR))
            assertEquals("Steady-state under-budget uploads must not invoke collector", 0, collectorInvocations)

            // Under-budget trimMemory (MODERATE = 3 tex, currently 4 tex -> over target; let's test <= target first).
            coordinator.budgetBytes = oneTexBytes * 8L
            coordinator.trimMemory(MemoryTrimTier.MODERATE, protectActiveFrame = true) // target 6 >= 4
            assertEquals("Trim when already within target must not invoke collector", 0, collectorInvocations)

            // Mark prim, attachment, HUD, and terrain textures as actively bound in scene.
            activeSceneTextures += listOf(primId, attachmentId, hudId, terrainId)

            // Upload an offscreen texture, then advance two frames so none are in usedThisFrame/usedLastFrame.
            coordinator.budgetBytes = oneTexBytes * 5L
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(offscreenId))
            assertEquals(0, collectorInvocations)
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()

            // Over-budget upload: collector invoked once; offscreenId is evicted while bound scene textures survive.
            assertNotNull(coordinator.get(incomingId))
            assertEquals(1, collectorInvocations)
            assertNull(coordinator.peekResident(offscreenId))
            assertNotNull(coordinator.peekResident(primId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(attachmentId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(hudId, TextureColorSpace.LINEAR))
            assertNotNull(coordinator.peekResident(terrainId, TextureColorSpace.LINEAR))
            assertEquals(1, backend.destroyEvents.size)
            assertEquals(offscreenId, backend.destroyEvents.single().id)

            // Foreground AGGRESSIVE trim: collector invoked once; incomingId (after aging out) is evicted,
            // while all 4 bound scene textures survive with zero destroyEvictedTexture callbacks on them.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertEquals(2, collectorInvocations)
            assertNull(coordinator.peekResident(incomingId))
            assertNotNull(coordinator.peekResident(primId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(attachmentId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(hudId, TextureColorSpace.LINEAR))
            assertNotNull(coordinator.peekResident(terrainId, TextureColorSpace.LINEAR))
            assertEquals(oneTexBytes * 4L, coordinator.textureBytesUsed)

            // Stopped/background AGGRESSIVE trim (protectActiveFrame = false):
            // bypasses collector and evicts all textures to 0 bytes.
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertEquals("Background aggressive trim must not invoke collector", 2, collectorInvocations)
            assertEquals(0L, coordinator.textureBytesUsed)
            assertNull(coordinator.peekResident(primId, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(attachmentId, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(hudId, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekResident(terrainId, TextureColorSpace.LINEAR))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `touch on unbind orders eviction by least-recently-unbound`() {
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

            val texData = sampleTexture(16)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes * 2L

            val firstLoadedLastUnbound = UUID.randomUUID()
            val secondLoadedFirstUnbound = UUID.randomUUID()
            val incoming = UUID.randomUUID()
            pool.putTexture(firstLoadedLastUnbound, texData)
            pool.putTexture(secondLoadedFirstUnbound, texData)
            pool.putTexture(incoming, texData)

            // Frame 1: load A (SRGB). Frame 2: load B (LINEAR).
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(firstLoadedLastUnbound, colorSpace = TextureColorSpace.SRGB))
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(secondLoadedFirstUnbound, colorSpace = TextureColorSpace.LINEAR))

            // Frame 5: B leaves the scene first -> touch(B).
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.touch(secondLoadedFirstUnbound)

            // Frame 6: A leaves the scene later -> touch(A) moves A behind B at the LRU tail.
            coordinator.beginFrameBudget()
            coordinator.touch(firstLoadedLastUnbound)

            // Advance past the 2-frame protection window and upload incoming -> B must evict before A.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(incoming))

            assertNull(coordinator.peekResident(secondLoadedFirstUnbound, TextureColorSpace.LINEAR))
            assertNotNull(coordinator.peekResident(firstLoadedLastUnbound, TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(incoming))
            assertEquals(listOf(secondLoadedFirstUnbound), backend.destroyEvents.map { it.id })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `frame start drainPriorityQueue and foreground trim protect previous frame textures without collector`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            // No collectActiveTextureIds (mirrors GlesTextureCache / GlesWorldRenderer).
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val texData = sampleTexture(16)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            coordinator.budgetBytes = oneTexBytes * 2L

            val oldId = UUID.randomUUID()
            val lastFrameId = UUID.randomUUID()
            val queuedId = UUID.randomUUID()
            pool.putTexture(oldId, texData)
            pool.putTexture(lastFrameId, texData)
            pool.putTexture(queuedId, texData)

            // Frame 1: upload oldId.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(oldId))
            // Frame 2: upload lastFrameId.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(lastFrameId))

            // Frame 3 start: beginFrameBudget() moves lastFrameId into usedLastFrame before drain/trim.
            pool.enqueueReadyForGpuIfPooled(queuedId, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 1f, highPriority = false)
            coordinator.beginFrameBudget()
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertNull("Old texture outside 2-frame window should be trimmed", coordinator.peekResident(oldId))
            assertNotNull("Previous frame texture must survive frame-start trim", coordinator.peekResident(lastFrameId))

            // Drain priority queue at frame start: lastFrameId remains protected even if budget is tight.
            coordinator.budgetBytes = oneTexBytes
            assertEquals(setOf(queuedId), coordinator.drainPriorityQueueAndCollectUploaded(maxItems = 8))
            assertNotNull("Previous frame texture must survive frame-start priority drain", coordinator.peekResident(lastFrameId))
            assertNotNull("Incoming texture is still admitted when all residents are protected", coordinator.peekResident(queuedId))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `warmReadyPrefetches with SRGB default uploads unhinted preview mip as SRGB and hits on viewport get without re-upload`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Triple<UUID, TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += Triple(id, colorSpace, allowCompactRgb565)
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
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

            val id = UUID.randomUUID()
            pool.putTexture(id, sampleTexture(32, isPreviewMip = true, targetMaxDimension = 32))
            val _ = pool.enqueueReadyForGpuIfPooled(
                id = id,
                priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                distanceSq = 100f,
                highPriority = false,
            )

            coordinator.beginFrameBudget()
            val warmed = coordinator.warmReadyPrefetches(maxItems = 2, defaultColorSpace = TextureColorSpace.SRGB)
            assertEquals(1, warmed)
            val preloadedHandle = coordinator.peekResident(id, TextureColorSpace.SRGB)
            assertNotNull("Unhinted TIER_PREVIEW_MIP should upload under SRGB default", preloadedHandle)
            assertNull("LINEAR slot must remain empty when defaultColorSpace is SRGB", coordinator.peekResident(id, TextureColorSpace.LINEAR))
            assertEquals(listOf(Triple(id, TextureColorSpace.SRGB, true)), uploads)

            // Object enters viewport and requests SRGB: must hit the resident preview mip with zero second upload.
            val viewportHandle = coordinator.get(id, targetMaxDimension = 32, colorSpace = TextureColorSpace.SRGB)
            assertSame(preloadedHandle, viewportHandle)
            assertEquals("Viewport get(SRGB) must not trigger a second GPU upload", 1, uploads.size)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `linear data prefetch hint uploads as LINEAR with allowCompactRgb565 false even when defaultColorSpace is SRGB`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Triple<UUID, TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += Triple(id, colorSpace, allowCompactRgb565)
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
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

            val normalId = UUID.randomUUID()
            pool.putTexture(normalId, sampleTexture(32, isPreviewMip = true, targetMaxDimension = 32))
            val _ = pool.enqueueReadyForGpuIfPooled(
                id = normalId,
                priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                distanceSq = 64f,
                highPriority = false,
            )

            // Record linear data hint and verify a subsequent permissive hint never relaxes allowCompactRgb565 = false.
            coordinator.recordHint(normalId, TextureColorSpace.LINEAR, allowCompactRgb565 = false)
            coordinator.recordHint(normalId, TextureColorSpace.LINEAR, allowCompactRgb565 = true)

            coordinator.beginFrameBudget()
            val warmed = coordinator.warmReadyPrefetches(maxItems = 2, defaultColorSpace = TextureColorSpace.SRGB)
            assertEquals(1, warmed)
            assertNotNull(coordinator.peekResident(normalId, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekResident(normalId, TextureColorSpace.SRGB))
            assertEquals(listOf(Triple(normalId, TextureColorSpace.LINEAR, false)), uploads)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `warmReadyPrefetches marks preloads evictable same frame and prunes hints on eviction or full promotion`() {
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

            val previewData = sampleTexture(16, isPreviewMip = true, targetMaxDimension = 16)
            val fullData = sampleTexture(16, isPreviewMip = false, targetMaxDimension = 16)
            val oneTexBytes = TextureEviction.gpuBytes(fullData)
            coordinator.budgetBytes = oneTexBytes

            // Case 1: Same-frame eviction under memory pressure prunes the preload hint.
            val evictedPreloadId = UUID.randomUUID()
            val foregroundId = UUID.randomUUID()
            pool.putTexture(evictedPreloadId, previewData)
            pool.putTexture(foregroundId, fullData)
            val _ = pool.enqueueReadyForGpuIfPooled(
                id = evictedPreloadId,
                priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                distanceSq = 100f,
                highPriority = false,
            )

            coordinator.beginFrameBudget()
            coordinator.recordHint(evictedPreloadId, TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertTrue(coordinator.hasQueuedHints(evictedPreloadId))
            assertEquals(1, coordinator.warmReadyPrefetches(maxItems = 2, defaultColorSpace = TextureColorSpace.SRGB))
            assertNotNull(coordinator.peekResident(evictedPreloadId, TextureColorSpace.SRGB))
            assertTrue("Hint should remain while preview mip awaits promotion", coordinator.hasQueuedHints(evictedPreloadId))

            // Foreground upload in the SAME frame must evict the speculative preload (markUsedThisFrame = false) and prune its hint.
            assertNotNull(coordinator.get(foregroundId, colorSpace = TextureColorSpace.SRGB))
            assertNull(
                "Speculative warmReadyPrefetches entry must be evictable in the same frame",
                coordinator.peekResident(evictedPreloadId, TextureColorSpace.SRGB),
            )
            assertFalse("Evicting the last resident variant must prune preload hint", coordinator.hasQueuedHints(evictedPreloadId))

            // Case 2: Full-resolution promotion via get() prunes the preload hint.
            coordinator.budgetBytes = oneTexBytes * 4L
            val promotedPreloadId = UUID.randomUUID()
            pool.putTexture(promotedPreloadId, previewData)
            val _ = pool.enqueueReadyForGpuIfPooled(
                id = promotedPreloadId,
                priorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                distanceSq = 100f,
                highPriority = false,
            )

            coordinator.beginFrameBudget()
            coordinator.recordHint(promotedPreloadId, TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertEquals(1, coordinator.warmReadyPrefetches(maxItems = 2, defaultColorSpace = TextureColorSpace.SRGB))
            assertTrue(coordinator.hasQueuedHints(promotedPreloadId))

            // Full-res arrives and promotes via get(SRGB) -> hint must be pruned.
            pool.putTexture(promotedPreloadId, fullData)
            val promoted = coordinator.get(promotedPreloadId, highPriority = true, colorSpace = TextureColorSpace.SRGB)
            assertNotNull(promoted)
            assertFalse(promoted!!.isPreview)
            assertTrue(coordinator.isResidentFull(promotedPreloadId, TextureColorSpace.SRGB))
            assertFalse("Full-resolution promotion must prune preload hint", coordinator.hasQueuedHints(promotedPreloadId))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `lowered cap evicts stale resident texture and requests compliant decode`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { "https://sim.test/GetTexture" }, maxDimension = 512)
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
            val highRes = sampleTexture(512, isPreviewMip = false, targetMaxDimension = 512)
            val _ = pool.putTexture(id, highRes)

            coordinator.beginFrameBudget()
            val handle512 = coordinator.get(id)
            assertNotNull(handle512)
            assertEquals(512, handle512!!.targetMaxDimension)
            assertTrue(coordinator.isResidentFull(id))

            // Lower the active resolution cap to 256 and reconcile CPU pool.
            fetcher.updateMaxDimension(256)
            val _ = pool.onMaxTextureDimensionChanged(512, 256)

            coordinator.beginFrameBudget()
            assertNull("Oversized resident texture must be evicted while compliant decode is pending", coordinator.get(id))
            assertNull(coordinator.peekResident(id))
            assertFalse(coordinator.isResidentFull(id))
            assertEquals(0L, coordinator.textureBytesUsed)
            assertTrue("Compliant decode must be requested from fetcher", fetcher.hasAny(id))
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("evicted", backend.destroyEvents.single().kind)
            assertSame(handle512, backend.destroyEvents.single().oldHandle)

            // Once a compliant 256px decode arrives in the pool, get() uploads and returns it.
            val lowRes = sampleTexture(256, isPreviewMip = false, targetMaxDimension = 256)
            val _ = pool.putTexture(id, lowRes)
            coordinator.beginFrameBudget()
            val handle256 = coordinator.get(id)
            assertNotNull(handle256)
            assertEquals(256, handle256!!.targetMaxDimension)
            assertTrue(coordinator.isResidentFull(id))
            assertEquals(TextureEviction.gpuBytes(lowRes), coordinator.textureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `raised cap keeps rendering resident texture while requesting upgrade and promotes in place`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { "https://sim.test/GetTexture" }, maxDimension = 256)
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
            val lowRes = sampleTexture(256, isPreviewMip = false, targetMaxDimension = 256)
            val _ = pool.putTexture(id, lowRes)

            coordinator.beginFrameBudget()
            val handle256 = coordinator.get(id)
            assertNotNull(handle256)
            assertEquals(256, handle256!!.targetMaxDimension)
            assertTrue(coordinator.isResidentFull(id))

            // Raise cap to 512: existing texture keeps rendering while higher-res decode is requested.
            fetcher.updateMaxDimension(512)
            val _ = pool.onMaxTextureDimensionChanged(256, 512)

            coordinator.beginFrameBudget()
            val stillRendering = coordinator.get(id)
            assertSame("Existing resident texture must keep rendering until upgrade arrives", handle256, stillRendering)
            assertTrue("No eviction should occur on cap raise", backend.destroyEvents.isEmpty())
            assertTrue("Higher-resolution decode must be requested from fetcher", fetcher.hasAny(id))

            // When 512px decode is ready in the pool, get() promotes in place via destroyPromotedPreview.
            val highRes = sampleTexture(512, isPreviewMip = false, targetMaxDimension = 512)
            val _ = pool.putTexture(id, highRes)
            coordinator.beginFrameBudget()
            val handle512 = coordinator.get(id)
            assertNotNull(handle512)
            assertEquals(512, handle512!!.targetMaxDimension)
            assertFalse(handle512.isPreview)
            assertTrue(coordinator.isResidentFull(id))
            assertEquals(1, coordinator.upgradedOnGpuCount)
            assertEquals(TextureEviction.gpuBytes(highRes), coordinator.textureBytesUsed)
            assertEquals(1, backend.destroyEvents.size)
            val event = backend.destroyEvents.single()
            assertEquals("promoted", event.kind)
            assertEquals(id, event.id)
            assertSame(handle256, event.oldHandle)
            assertSame(handle512, event.replacement)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `no-op cap preserves naturally small resident texture without eviction or re-decode`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { "https://sim.test/GetTexture" }, maxDimension = 512)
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
            // Naturally small 64x64 SL texture decoded under a 512px cap carries targetMaxDimension = 512.
            val smallTexture = sampleTexture(64, isPreviewMip = false, targetMaxDimension = 512)
            val _ = pool.putTexture(id, smallTexture)

            coordinator.beginFrameBudget()
            val handle = coordinator.get(id)
            assertNotNull(handle)
            assertEquals(64, handle!!.width)
            assertEquals(512, handle.targetMaxDimension)

            // No-op cap update must keep the resident texture and avoid re-decode loops.
            fetcher.updateMaxDimension(512)
            coordinator.beginFrameBudget()
            assertSame(handle, coordinator.get(id))
            assertTrue(backend.destroyEvents.isEmpty())
            assertFalse("Naturally small texture matching active cap must not re-decode", fetcher.hasAny(id))
            assertEquals(0, coordinator.upgradedOnGpuCount)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `getResidentMedia returns null without HTTP fetch on miss, returns uploaded handle, and refreshes mediaLastUsed`() {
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
            var nowMs = 1_000L
            val fetcher = TextureFetcher(trackingHttp, scope, { "https://sim.test/GetTexture" })
            val backend = FakeBackend()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                )

            val syntheticMediaId = UUID.randomUUID()
            // Miss before any media frame arrives must return null without touching fetcher or HTTP.
            assertNull(coordinator.getResidentMedia(syntheticMediaId))
            assertFalse("getResidentMedia miss must not enqueue fetcher decode", fetcher.hasAny(syntheticMediaId))
            assertTrue("getResidentMedia miss must not trigger HTTP requests", requestedUrls.isEmpty())

            // Even if a non-media pooled entry existed under the same ID, getResidentMedia must only consult mediaTextures.
            val _ = pool.putTexture(syntheticMediaId, sampleTexture(16))
            assertNull(coordinator.getResidentMedia(syntheticMediaId))
            assertTrue("getResidentMedia must not trigger HTTP requests or upload pooled textures", requestedUrls.isEmpty())
            assertEquals(0L, coordinator.textureBytesUsed)

            // Upload a media frame and verify getResidentMedia returns the handle and refreshes mediaLastUsed.
            assertTrue(coordinator.updateMediaFrame(syntheticMediaId, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            val uploadedHandle = coordinator.peekResident(syntheticMediaId)
            assertNotNull(uploadedHandle)

            // Access via getResidentMedia just before the initial MAX_INACTIVE_MS deadline.
            nowMs = 1_000L + ObjectMediaPlayback.MAX_INACTIVE_MS - 1_000L
            assertSame(uploadedHandle, coordinator.getResidentMedia(syntheticMediaId))

            // Past the original upload timestamp + MAX_INACTIVE_MS, the refreshed last-used timestamp keeps it alive.
            nowMs = 1_000L + ObjectMediaPlayback.MAX_INACTIVE_MS + 5_000L
            coordinator.pruneMediaTextures(nowMs)
            assertSame(uploadedHandle, coordinator.getResidentMedia(syntheticMediaId))

            // Once idle past MAX_INACTIVE_MS from the last getResidentMedia hit, pruning removes it
            // and subsequent getResidentMedia calls return null without issuing any HTTP fetch.
            nowMs += ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
            coordinator.pruneMediaTextures(nowMs)
            assertNull(coordinator.getResidentMedia(syntheticMediaId))
            assertFalse("Post-prune getResidentMedia miss must not enqueue fetcher decode", fetcher.hasAny(syntheticMediaId))
            assertTrue("Post-prune getResidentMedia miss must not trigger HTTP requests", requestedUrls.isEmpty())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `updateMediaFrame evicts LRU asset textures then oldest inactive media textures to stay within budget`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            var nowMs = 1_000L
            val activeIds = HashSet<UUID>()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    clockMs = { nowMs },
                    collectActiveTextureIds = { activeIds.toSet() },
                )

            // 16x16 RGBA8 media texture = 1024 bytes.
            val mediaSize = 16
            val oneMediaBytes = mediaSize.toLong() * mediaSize.toLong() * 4L
            val assetData = sampleTexture(16)
            val oneAssetBytes = TextureEviction.gpuBytes(assetData)

            // Budget holds roughly 2 media textures (or 1 asset + 1 media).
            coordinator.budgetBytes = oneMediaBytes * 2L

            val assetId = UUID.randomUUID()
            val _ = pool.putTexture(assetId, assetData)
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(assetId))
            // Advance 2 frames so assetId is no longer protected by usedThisFrame/usedLastFrame.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            assertEquals(oneAssetBytes, coordinator.textureBytesUsed)

            // Upload media1 (1024 B): asset (1364 B) + media1 (1024 B) = 2388 B > 2048 B -> evicts assetId first.
            val media1 = UUID.randomUUID()
            nowMs = 2_000L
            assertTrue(coordinator.updateMediaFrame(media1, mediaFrame(mediaSize, mediaSize), 0xFF000000.toInt(), clearFirst = true))
            assertNull("Inactive asset texture must be evicted before media textures", coordinator.peekResident(assetId))
            assertNotNull(coordinator.peekResident(media1))
            assertEquals(0L, coordinator.textureBytesUsed)
            assertEquals(oneMediaBytes, coordinator.mediaTextureBytesUsed)
            assertTrue(coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed <= coordinator.budgetBytes)

            // Upload media2 (1024 B): total 2048 B <= 2048 B -> both media1 and media2 fit.
            val media2 = UUID.randomUUID()
            nowMs = 3_000L
            assertTrue(coordinator.updateMediaFrame(media2, mediaFrame(mediaSize, mediaSize), 0xFF000000.toInt(), clearFirst = true))
            assertEquals(oneMediaBytes * 2L, coordinator.mediaTextureBytesUsed)

            // Mark media1 active so media2 (newer but inactive) must be evicted when media3 arrives.
            val _ = activeIds.add(media1)
            val media3 = UUID.randomUUID()
            nowMs = 4_000L
            assertTrue(coordinator.updateMediaFrame(media3, mediaFrame(mediaSize, mediaSize), 0xFF000000.toInt(), clearFirst = true))
            assertNotNull("Active media texture in collectActiveTextureIds must be preserved", coordinator.peekResident(media1))
            assertNull("Inactive media texture must be evicted to fit incoming media texture", coordinator.peekResident(media2))
            assertNotNull(coordinator.peekResident(media3))
            assertEquals(oneMediaBytes * 2L, coordinator.mediaTextureBytesUsed)
            assertTrue(coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed <= coordinator.budgetBytes)

            // Unmark media1 active; uploading media4 must evict oldest inactive media1 (lastUsed = 2000) before media3 (lastUsed = 4000).
            activeIds.clear()
            val media4 = UUID.randomUUID()
            nowMs = 5_000L
            assertTrue(coordinator.updateMediaFrame(media4, mediaFrame(mediaSize, mediaSize), 0xFF000000.toInt(), clearFirst = true))
            assertNull("Oldest inactive media texture must be evicted first", coordinator.peekResident(media1))
            assertNotNull("Newer media texture must survive when oldest eviction suffices", coordinator.peekResident(media3))
            assertNotNull(coordinator.peekResident(media4))
            assertTrue(coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed <= coordinator.budgetBytes)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `updateMediaFrame enforces shared VRAM budget across world and media textures while protecting active IDs`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val nowMs = 1_000L
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            // 16x16 media texture = 1024 bytes; budget holds 2 media textures (2048 bytes).
            val mediaBytes = 16L * 16L * 4L
            coordinator.budgetBytes = mediaBytes * 2L

            val media1 = UUID.randomUUID()
            val media2 = UUID.randomUUID()
            val media3 = UUID.randomUUID()
            val activeIds = HashSet<UUID>()
            coordinator.collectActiveTextureIds = { activeIds }

            // Frame 1: upload media1 (1024 B)
            coordinator.beginFrameBudget()
            assertTrue(coordinator.updateMediaFrame(media1, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            // Frame 2: upload media2 (1024 B) -> total 2048 B == budget
            coordinator.beginFrameBudget()
            assertTrue(coordinator.updateMediaFrame(media2, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            // Frame 3 & 4: advance so media1 and media2 age out of usedThisFrame/usedLastFrame.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()

            // Protect media1 via collectActiveTextureIds; inserting media3 must evict media2 instead.
            val _ = activeIds.add(media1)
            assertTrue(coordinator.updateMediaFrame(media3, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))

            assertTrue(
                "Combined world + media VRAM must stay within budgetBytes",
                coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed <= coordinator.budgetBytes,
            )
            assertNotNull("Active-frame media1 must stay resident", coordinator.peekResident(media1))
            assertNull("Inactive media2 must be evicted to fit media3", coordinator.peekResident(media2))
            assertNotNull("Newly uploaded media3 must be resident", coordinator.peekResident(media3))
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == media2 })

            // Evicted synthetic media ID looked up via getResidentMedia must never trigger network fetches.
            assertNull(coordinator.getResidentMedia(media2))
            assertFalse(fetcher.hasAny(media2))

            // applyBudgetBytes / enforceBudget must evict non-active media textures down to new budget.
            activeIds.clear()
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.applyBudgetBytes(mediaBytes)
            assertEquals(mediaBytes, coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == media1 })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `srgb-capable media backend caches distinct srgb and linear variants across updates, resize, pruning, and teardown`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var nowMs = 1_000L
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val createdColorSpaces = ArrayList<TextureColorSpace>()
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = true

                    override fun createMediaTexture(
                        width: Int,
                        height: Int,
                        backgroundColorArgb: Int,
                        colorSpace: TextureColorSpace,
                    ): FakeHandle {
                        createdColorSpaces += colorSpace
                        return super.createMediaTexture(width, height, backgroundColorArgb)
                    }
                }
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
            assertEquals(listOf(TextureColorSpace.SRGB, TextureColorSpace.LINEAR), createdColorSpaces)

            val srgbHandle = coordinator.get(mediaId, colorSpace = TextureColorSpace.SRGB)
            val linearHandle = coordinator.get(mediaId, colorSpace = TextureColorSpace.LINEAR)
            assertNotNull(srgbHandle)
            assertNotNull(linearHandle)
            assertTrue("SRGB and LINEAR media variants must use distinct handles", srgbHandle !== linearHandle)
            assertSame(srgbHandle, coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR))
            assertSame(srgbHandle, coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertSame(srgbHandle, coordinator.peekAnyResident(mediaId))
            assertTrue(coordinator.isResidentFull(mediaId))
            assertTrue(coordinator.isResidentFull(mediaId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(mediaId, TextureColorSpace.LINEAR))
            assertEquals(2L * 8L * 8L * 4L, coordinator.mediaTextureBytesUsed)
            assertEquals(listOf(srgbHandle, linearHandle), backend.mediaSubRectUploads.map { it.first })

            // Same size without clearFirst reuses both handles and uploads sub-rect to each variant.
            nowMs += 5_000L
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            assertSame(srgbHandle, coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertEquals(4, backend.mediaSubRectUploads.size)
            assertTrue(backend.destroyEvents.isEmpty())

            // Resizing replaces both variants and fires destroyReplacedMedia per variant.
            nowMs += 5_000L
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(16, 16), 0xFF112233.toInt(), clearFirst = false))
            val resizedSrgb = coordinator.peekResident(mediaId, TextureColorSpace.SRGB)
            val resizedLinear = coordinator.peekResident(mediaId, TextureColorSpace.LINEAR)
            assertNotNull(resizedSrgb)
            assertNotNull(resizedLinear)
            assertTrue(resizedSrgb !== srgbHandle)
            assertTrue(resizedLinear !== linearHandle)
            assertTrue(resizedSrgb !== resizedLinear)
            assertEquals(2L * 16L * 16L * 4L, coordinator.mediaTextureBytesUsed)
            assertEquals(2, backend.destroyEvents.size)
            assertEquals("replaced_media", backend.destroyEvents[0].kind)
            assertSame(srgbHandle, backend.destroyEvents[0].oldHandle)
            assertSame(resizedSrgb, backend.destroyEvents[0].replacement)
            assertEquals("replaced_media", backend.destroyEvents[1].kind)
            assertSame(linearHandle, backend.destroyEvents[1].oldHandle)
            assertSame(resizedLinear, backend.destroyEvents[1].replacement)

            // flushCachedTextures preserves active media variants and residency.
            coordinator.flushCachedTextures()
            assertTrue(coordinator.isResidentFull(mediaId))
            assertSame(resizedSrgb, coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertSame(resizedLinear, coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))

            // Idle past MAX_INACTIVE_MS prunes both variants and fires destroyPrunedMedia per variant.
            coordinator.pruneMediaTextures(nowMs + ObjectMediaPlayback.MAX_INACTIVE_MS + 1L)
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertNull(coordinator.peekAnyResident(mediaId))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertFalse(coordinator.isResidentFull(mediaId, TextureColorSpace.SRGB))
            assertFalse(coordinator.isResidentFull(mediaId, TextureColorSpace.LINEAR))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(4, backend.destroyEvents.size)
            assertEquals("pruned_media", backend.destroyEvents[2].kind)
            assertSame(resizedSrgb, backend.destroyEvents[2].oldHandle)
            assertEquals("pruned_media", backend.destroyEvents[3].kind)
            assertSame(resizedLinear, backend.destroyEvents[3].oldHandle)

            // Re-add media variants and verify destroy() tears down both via destroyOnTeardown.
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(4, 4), 0, clearFirst = false))
            val finalSrgb = coordinator.peekResident(mediaId, TextureColorSpace.SRGB)
            val finalLinear = coordinator.peekResident(mediaId, TextureColorSpace.LINEAR)
            coordinator.destroy()
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            val teardownEvents = backend.destroyEvents.filter { it.kind == "teardown" }
            assertEquals(2, teardownEvents.size)
            assertEquals(setOf(finalSrgb, finalLinear), teardownEvents.map { it.oldHandle }.toSet())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `non-srgb media backend preserves srgb decode intent on srgb lookups while sharing one texture`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val createdColorSpaces = ArrayList<TextureColorSpace>()
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = false

                    override fun createMediaTexture(
                        width: Int,
                        height: Int,
                        backgroundColorArgb: Int,
                        colorSpace: TextureColorSpace,
                    ): FakeHandle {
                        createdColorSpaces += colorSpace
                        return super.createMediaTexture(width, height, backgroundColorArgb).copy(
                            requiresShaderSrgbDecode = colorSpace == TextureColorSpace.SRGB,
                        )
                    }

                    override fun resolveMediaTextureView(
                        texture: FakeHandle,
                        colorSpace: TextureColorSpace,
                    ): FakeHandle = if (colorSpace == TextureColorSpace.LINEAR && texture.requiresShaderSrgbDecode) {
                        texture.copy(requiresShaderSrgbDecode = false)
                    } else {
                        texture
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    forceLinearColorSpace = false,
                )

            val mediaId = UUID.randomUUID()
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            assertEquals(listOf(TextureColorSpace.SRGB), createdColorSpaces)
            assertEquals(8L * 8L * 4L, coordinator.mediaTextureBytesUsed)

            val residentSrgb = coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB)
            assertNotNull(residentSrgb)
            assertTrue(residentSrgb!!.requiresShaderSrgbDecode)
            assertTrue(coordinator.get(mediaId, colorSpace = TextureColorSpace.SRGB)!!.requiresShaderSrgbDecode)
            assertTrue(coordinator.peekResident(mediaId, TextureColorSpace.SRGB)!!.requiresShaderSrgbDecode)

            val residentLinear = coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR)
            assertNotNull(residentLinear)
            assertFalse(residentLinear!!.requiresShaderSrgbDecode)
            assertEquals(residentSrgb.handleId, residentLinear.handleId)

            // Resizing replaces the single SRGB-fallback texture and preserves requiresShaderSrgbDecode on replacement.
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(16, 16), 0xFF112233.toInt(), clearFirst = false))
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("replaced_media", backend.destroyEvents[0].kind)
            assertTrue(backend.destroyEvents[0].replacement!!.requiresShaderSrgbDecode)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `applyBudgetBytes, enforceBudget, and foreground AGGRESSIVE trim reclaim unbound media while protecting active media`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            var nowMs = 10_000L
            val activeIds = HashSet<UUID>()
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    clockMs = { nowMs },
                    collectActiveTextureIds = { activeIds.toSet() },
                )

            val oneMediaBytes = 16L * 16L * 4L
            coordinator.budgetBytes = oneMediaBytes * 4L

            val activeMedia = UUID.randomUUID()
            val unboundMedia1 = UUID.randomUUID()
            val unboundMedia2 = UUID.randomUUID()

            nowMs = 10_000L
            assertTrue(coordinator.updateMediaFrame(activeMedia, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            nowMs = 11_000L
            assertTrue(coordinator.updateMediaFrame(unboundMedia1, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            nowMs = 12_000L
            assertTrue(coordinator.updateMediaFrame(unboundMedia2, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            assertEquals(oneMediaBytes * 3L, coordinator.mediaTextureBytesUsed)

            val _ = activeIds.add(activeMedia)

            // applyBudgetBytes lowers budget to 2 media textures -> evicts oldest unbound media (unboundMedia1).
            coordinator.applyBudgetBytes(oneMediaBytes * 2L)
            assertNotNull(coordinator.peekResident(activeMedia))
            assertNull("applyBudgetBytes must evict oldest unbound media texture", coordinator.peekResident(unboundMedia1))
            assertNotNull(coordinator.peekResident(unboundMedia2))
            assertEquals(oneMediaBytes * 2L, coordinator.mediaTextureBytesUsed)

            // Lower budgetBytes directly and call enforceBudget() -> evicts unboundMedia2 while keeping activeMedia.
            coordinator.budgetBytes = oneMediaBytes
            coordinator.enforceBudget()
            assertNotNull(coordinator.peekResident(activeMedia))
            assertNull("enforceBudget must evict remaining unbound media texture", coordinator.peekResident(unboundMedia2))
            assertEquals(oneMediaBytes, coordinator.mediaTextureBytesUsed)

            // Restore budget and add a fresh unbound media texture (age = 100 ms << MAX_INACTIVE_MS).
            coordinator.budgetBytes = oneMediaBytes * 4L
            val freshUnboundMedia = UUID.randomUUID()
            nowMs = 12_500L
            assertTrue(coordinator.updateMediaFrame(freshUnboundMedia, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            nowMs = 12_600L

            // Foreground AGGRESSIVE trim must immediately prune freshUnboundMedia regardless of MAX_INACTIVE_MS,
            // while protecting activeMedia which is present in collectActiveTextureIds.
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertNotNull("Bound media texture in collectActiveTextureIds must survive foreground AGGRESSIVE trim", coordinator.peekResident(activeMedia))
            assertNull("Unbound media texture must be pruned immediately on foreground AGGRESSIVE trim", coordinator.peekResident(freshUnboundMedia))
            assertEquals(oneMediaBytes, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == freshUnboundMedia })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `trimMemory evicts non-active media textures to targetBytes across MODERATE NORMAL and foreground AGGRESSIVE`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val nowMs = 1_000L
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                    clockNs = { 1_000_000L },
                    maxUploadTimeBudgetNs = 0L,
                )

            // 4 fresh media textures (1024 B each = 4096 B total == budgetBytes).
            val oneMediaBytes = 16L * 16L * 4L
            coordinator.budgetBytes = oneMediaBytes * 4L
            val mediaIds = List(4) { UUID.randomUUID() }
            for (id in mediaIds) {
                coordinator.beginFrameBudget()
                assertTrue(coordinator.updateMediaFrame(id, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = true))
            }
            // Advance 2 frames so none are protected by usedThisFrame/usedLastFrame, then protect mediaIds[3] explicitly.
            coordinator.beginFrameBudget()
            coordinator.beginFrameBudget()
            coordinator.collectActiveTextureIds = { setOf(mediaIds[3]) }

            // MODERATE (75% = 3072 B): evicts oldest fresh mediaIds[0] even though it is not 30s stale.
            coordinator.trimMemory(MemoryTrimTier.MODERATE, protectActiveFrame = true)
            assertEquals(oneMediaBytes * 3L, coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed)
            assertNull(coordinator.peekResident(mediaIds[0]))
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == mediaIds[0] })

            // NORMAL (50% = 2048 B): evicts mediaIds[1].
            coordinator.trimMemory(MemoryTrimTier.NORMAL, protectActiveFrame = true)
            assertEquals(oneMediaBytes * 2L, coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed)
            assertNull(coordinator.peekResident(mediaIds[1]))
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == mediaIds[1] })

            // Foreground AGGRESSIVE (0 B target, protectActiveFrame = true): evicts mediaIds[2], preserves active mediaIds[3].
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = true)
            assertEquals(oneMediaBytes, coordinator.textureBytesUsed + coordinator.mediaTextureBytesUsed)
            assertNull(coordinator.peekResident(mediaIds[2]))
            assertNotNull(coordinator.peekResident(mediaIds[3]))
            assertEquals(1, backend.destroyEvents.count { it.kind == "pruned_media" && it.id == mediaIds[2] })
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `partial media variant creation failure destroys sibling handle without corrupting resident state`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            var failOnColorSpace: TextureColorSpace? = TextureColorSpace.LINEAR
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = true

                    override fun createMediaTexture(
                        width: Int,
                        height: Int,
                        backgroundColorArgb: Int,
                        colorSpace: TextureColorSpace,
                    ): FakeHandle {
                        if (colorSpace == failOnColorSpace) {
                            return FakeHandle(0, isPreview = false, width = width, height = height)
                        }
                        return super.createMediaTexture(width, height, backgroundColorArgb)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                )

            val mediaId = UUID.randomUUID()
            // Initial creation: SRGB succeeds, LINEAR fails -> SRGB sibling must be torn down.
            assertFalse(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF000000.toInt(), clearFirst = false))
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertNull(coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertTrue(backend.mediaSubRectUploads.isEmpty())
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("teardown", backend.destroyEvents[0].kind)

            // Allow creation to succeed for 8x8.
            failOnColorSpace = null
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF000000.toInt(), clearFirst = false))
            val origSrgb = coordinator.peekResident(mediaId, TextureColorSpace.SRGB)
            val origLinear = coordinator.peekResident(mediaId, TextureColorSpace.LINEAR)
            assertNotNull(origSrgb)
            assertNotNull(origLinear)
            val expectedBytes = 2L * 8L * 8L * 4L
            assertEquals(expectedBytes, coordinator.mediaTextureBytesUsed)

            // Resize to 16x16 fails on LINEAR -> newly created 16x16 SRGB sibling is torn down,
            // existing 8x8 handles and byte accounting stay intact.
            failOnColorSpace = TextureColorSpace.LINEAR
            assertFalse(coordinator.updateMediaFrame(mediaId, mediaFrame(16, 16), 0xFF000000.toInt(), clearFirst = false))
            assertSame(origSrgb, coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertSame(origLinear, coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertEquals(expectedBytes, coordinator.mediaTextureBytesUsed)
            assertEquals(2, backend.destroyEvents.size)
            assertEquals("teardown", backend.destroyEvents[1].kind)
            assertEquals(16, backend.destroyEvents[1].oldHandle.width)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `forceLinearColorSpace allocates single linear media variant even when backend supports srgb media`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val createdColorSpaces = ArrayList<TextureColorSpace>()
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = true

                    override fun createMediaTexture(
                        width: Int,
                        height: Int,
                        backgroundColorArgb: Int,
                        colorSpace: TextureColorSpace,
                    ): FakeHandle {
                        createdColorSpaces += colorSpace
                        return super.createMediaTexture(width, height, backgroundColorArgb)
                    }
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    forceLinearColorSpace = true,
                )

            val mediaId = UUID.randomUUID()
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            assertEquals(listOf(TextureColorSpace.LINEAR), createdColorSpaces)
            assertEquals(8L * 8L * 4L, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.mediaSubRectUploads.size)

            val fromSrgb = coordinator.get(mediaId, colorSpace = TextureColorSpace.SRGB)
            val fromLinear = coordinator.get(mediaId, colorSpace = TextureColorSpace.LINEAR)
            assertNotNull(fromLinear)
            assertSame(fromLinear, fromSrgb)
            assertSame(fromLinear, coordinator.peekResident(mediaId, TextureColorSpace.SRGB))
            assertSame(fromLinear, coordinator.peekResident(mediaId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(mediaId, TextureColorSpace.SRGB))
            assertTrue(coordinator.isResidentFull(mediaId, TextureColorSpace.LINEAR))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pruneMediaTextures preserves active paused media past MAX_INACTIVE_MS and honors forceAll`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var nowMs = 1_000L
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val activeIds = HashSet<UUID>()
            var collectActiveCalls = 0
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = null,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { nowMs },
                    collectActiveTextureIds = {
                        collectActiveCalls++
                        activeIds.toSet()
                    },
                )

            val mediaId = UUID.randomUUID()
            activeIds += mediaId
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            val handle = coordinator.peekResident(mediaId)
            assertNotNull(handle)

            // Before MAX_INACTIVE_MS elapses, pruneMediaTextures must not invoke collectActiveTextureIds.
            coordinator.pruneMediaTextures(nowMs + 10_000L)
            assertEquals("Active texture query must be skipped when no media entries are stale", 0, collectActiveCalls)
            assertSame(handle, coordinator.peekResident(mediaId))

            // Past MAX_INACTIVE_MS while still active: query once, refresh lastUsed, and keep resident.
            val staleNowMs = nowMs + ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
            coordinator.pruneMediaTextures(staleNowMs)
            assertEquals("Active texture query should run lazily once a media entry becomes stale", 1, collectActiveCalls)
            assertSame(handle, coordinator.peekResident(mediaId))
            assertTrue(coordinator.isResidentFull(mediaId))
            assertEquals(8L * 8L * 4L, coordinator.mediaTextureBytesUsed)
            assertTrue(backend.destroyEvents.isEmpty())

            // Subsequent frame after refresh must not re-query collectActiveTextureIds.
            coordinator.pruneMediaTextures(staleNowMs + 16L)
            assertEquals("Refreshed active media must not re-query active IDs on the next frame", 1, collectActiveCalls)
            assertSame(handle, coordinator.peekResident(mediaId))

            // Once deactivated and idle past MAX_INACTIVE_MS again, the media texture is pruned.
            val _ = activeIds.remove(mediaId)
            val afterDeactivationMs = staleNowMs + ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
            coordinator.pruneMediaTextures(afterDeactivationMs)
            assertEquals(2, collectActiveCalls)
            assertNull(coordinator.peekResident(mediaId))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("pruned_media", backend.destroyEvents[0].kind)
            assertSame(handle, backend.destroyEvents[0].oldHandle)

            // Re-upload and mark active, then forceAll = true must still release it without querying active IDs.
            nowMs = afterDeactivationMs
            activeIds += mediaId
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF112233.toInt(), clearFirst = false))
            val forcedHandle = coordinator.peekResident(mediaId)
            assertNotNull(forcedHandle)
            coordinator.pruneMediaTextures(nowMs, forceAll = true)
            assertEquals("forceAll must bypass collectActiveTextureIds", 2, collectActiveCalls)
            assertNull(coordinator.peekResident(mediaId))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)
            assertEquals(2, backend.destroyEvents.size)
            assertEquals("pruned_media", backend.destroyEvents[1].kind)
            assertSame(forcedHandle, backend.destroyEvents[1].oldHandle)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `forced media clear evicts active sRGB and linear media via destroyPrunedMedia while flushCachedTextures preserves media`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = object : FakeBackend() {
                override fun supportsSrgbMedia(): Boolean = true
            }
            val mediaId = UUID.randomUUID()
            val assetId = UUID.randomUUID()
            val activeIds = mutableSetOf(mediaId, assetId)
            var collectActiveCalls = 0
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockMs = { 5_000L },
                    collectActiveTextureIds = {
                        collectActiveCalls++
                        activeIds.toSet()
                    },
                )

            pool.putTexture(assetId, sampleTexture(16))
            coordinator.beginFrameBudget()
            val assetHandle = coordinator.get(assetId, colorSpace = TextureColorSpace.LINEAR)
            assertNotNull(assetHandle)
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF224466.toInt(), clearFirst = false))
            val srgbHandle = coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB)
            val linearHandle = coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR)
            assertNotNull(srgbHandle)
            assertNotNull(linearHandle)
            assertTrue(coordinator.isResidentFull(mediaId))
            assertTrue(coordinator.mediaTextureBytesUsed > 0L)

            // Standard flushCachedTextures() evicts asset textures but preserves active media textures.
            coordinator.flushCachedTextures()
            assertEquals(1, backend.destroyEvents.size)
            assertEquals("evicted", backend.destroyEvents[0].kind)
            assertSame(assetHandle, backend.destroyEvents[0].oldHandle)
            assertSame(srgbHandle, coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB))
            assertSame(linearHandle, coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(mediaId))

            // Forced media clear (clearMediaTextures -> pruneMediaTextures(nowMs = 0L, forceAll = true))
            // destroys every media variant via destroyPrunedMedia (triggering onBeforeDestroyTexture)
            // and clears residency even while the face is still active.
            backend.destroyEvents.clear()
            coordinator.pruneMediaTextures(nowMs = 0L, forceAll = true)
            assertEquals("Forced media clear must bypass collectActiveTextureIds", 0, collectActiveCalls)
            assertEquals(2, backend.destroyEvents.size)
            assertTrue(backend.destroyEvents.all { it.kind == "pruned_media" && it.replacement == null })
            assertEquals(setOf(srgbHandle, linearHandle), backend.destroyEvents.map { it.oldHandle }.toSet())
            assertNull(coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB))
            assertNull(coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(mediaId))
            assertEquals(0L, coordinator.mediaTextureBytesUsed)

            // Subsequent media frame re-uploads cleanly after forced eviction.
            assertTrue(coordinator.updateMediaFrame(mediaId, mediaFrame(8, 8), 0xFF224466.toInt(), clearFirst = false))
            assertNotNull(coordinator.getResidentMedia(mediaId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.getResidentMedia(mediaId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(mediaId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `non-compact SRGB lookup does not receive resident compact RGB565 entry and preserves compact handle`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Triple<UUID, TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += Triple(id, colorSpace, allowCompactRgb565)
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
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

            val id = UUID.randomUUID()
            pool.putTexture(id, sampleTexture(32))

            coordinator.beginFrameBudget()
            val compactHandle = coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertNotNull(compactHandle)
            assertSame(compactHandle, coordinator.peekResident(id, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertNull(coordinator.peekResident(id, TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertTrue(coordinator.isResidentFull(id, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertFalse(coordinator.isResidentFull(id, TextureColorSpace.SRGB, allowCompactRgb565 = false))

            // Non-compact caller (e.g., terrain detail or spot projector) must not receive the compact entry.
            val fullPrecisionHandle = coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false)
            assertNotNull(fullPrecisionHandle)
            assertFalse("Non-compact caller must receive a distinct full-precision handle", compactHandle === fullPrecisionHandle)
            assertSame(fullPrecisionHandle, coordinator.peekResident(id, TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertSame(fullPrecisionHandle, coordinator.peekResident(id, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertTrue(coordinator.isResidentFull(id, TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertEquals(
                listOf(
                    Triple(id, TextureColorSpace.SRGB, true),
                    Triple(id, TextureColorSpace.SRGB, false),
                ),
                uploads,
            )
            assertTrue("Uploading non-compact variant must not destroy existing compact handle", backend.destroyEvents.isEmpty())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `forceLinearColorSpace isolates GLES non-compact data maps from resident compact diffuse entries`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Pair<UUID, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += id to allowCompactRgb565
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
                    }
                }
            val glesCoordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    forceLinearColorSpace = true,
                )

            val id = UUID.randomUUID()
            pool.putTexture(id, sampleTexture(32))

            glesCoordinator.beginFrameBudget()
            val diffuseHandle = glesCoordinator.get(id, allowCompactRgb565 = true)
            assertNotNull(diffuseHandle)
            assertNull(glesCoordinator.peekResident(id, allowCompactRgb565 = false))

            val mrOrWaterHandle = glesCoordinator.get(id, allowCompactRgb565 = false)
            assertNotNull(mrOrWaterHandle)
            assertFalse("GLES non-compact lookup must not reuse RGB565 diffuse handle", diffuseHandle === mrOrWaterHandle)
            assertSame(mrOrWaterHandle, glesCoordinator.peekResident(id, allowCompactRgb565 = false))
            assertEquals(listOf(id to true, id to false), uploads)
            assertTrue(backend.destroyEvents.isEmpty())
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `compact caller reuses already-resident full-precision entry without duplicate upload`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val uploads = ArrayList<Triple<UUID, TextureColorSpace, Boolean>>()
            val backend =
                object : FakeBackend() {
                    override fun upload(
                        id: UUID,
                        data: TextureData,
                        entry: SharedTextureEntry?,
                        colorSpace: TextureColorSpace,
                        allowCompactRgb565: Boolean,
                    ): FakeHandle {
                        uploads += Triple(id, colorSpace, allowCompactRgb565)
                        return super.upload(id, data, entry, colorSpace, allowCompactRgb565)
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

            val id = UUID.randomUUID()
            pool.putTexture(id, sampleTexture(32))

            coordinator.beginFrameBudget()
            val fullPrecisionHandle = coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false)
            assertNotNull(fullPrecisionHandle)

            val compactLookupHandle = coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertSame("Compact caller must reuse resident full-precision entry", fullPrecisionHandle, compactLookupHandle)
            assertSame(fullPrecisionHandle, coordinator.peekResident(id, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertTrue(coordinator.isResidentFull(id, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertEquals(listOf(Triple(id, TextureColorSpace.SRGB, false)), uploads)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `touch and LRU eviction manage compact and non-compact variants independently and track residentFullIds`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            val backend = FakeBackend()
            val texData = sampleTexture(16)
            val oneTexBytes = TextureEviction.gpuBytes(texData)
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                    initialBudgetBytes = oneTexBytes * 3L,
                )

            val dualId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val incomingId = UUID.randomUUID()
            pool.putTexture(dualId, texData)
            pool.putTexture(otherId, texData)
            pool.putTexture(incomingId, texData)

            // Frame 1: upload compact and non-compact variants of dualId.
            coordinator.beginFrameBudget()
            val compactDual = coordinator.get(dualId, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true)
            val nonCompactDual = coordinator.get(dualId, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false)
            assertNotNull(compactDual)
            assertNotNull(nonCompactDual)
            assertFalse(compactDual === nonCompactDual)
            assertEquals(oneTexBytes * 2L, coordinator.textureBytesUsed)

            // Frame 2: upload otherId, then touch(dualId) so both variants of dualId are newer than otherId.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(otherId, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true))
            coordinator.beginFrameBudget()
            coordinator.touch(dualId)

            // Frame 3: uploading incomingId must evict otherId (not dualId's touched variants).
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(incomingId, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertNull("Untouched otherId should be evicted before touched dualId variants", coordinator.peekAnyResident(otherId))
            assertNotNull(coordinator.peekResident(dualId, TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertTrue(coordinator.isResidentFull(dualId))

            // Shrink budget to 2 textures: evicts oldest of dualId's two variants while keeping the other resident.
            coordinator.beginFrameBudget()
            coordinator.applyBudgetBytes(oneTexBytes * 2L)
            assertTrue("residentFullIds must stay true while one variant of dualId remains resident", coordinator.isResidentFull(dualId))
            assertNotNull(coordinator.peekAnyResident(dualId))

            // Aggressive trim evicts all remaining variants and clears residentFullIds.
            coordinator.trimMemory(MemoryTrimTier.AGGRESSIVE, protectActiveFrame = false)
            assertNull(coordinator.peekAnyResident(dualId))
            assertFalse("residentFullIds must be cleared once all variants are evicted", coordinator.isResidentFull(dualId))
            assertFalse(coordinator.isResidentFull(dualId, TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertFalse(coordinator.isResidentFull(dualId, TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertEquals(0L, coordinator.textureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `pruneCompletedHints retains non-compact hint until non-compact variant is resident full`() {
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
            pool.putTexture(id, sampleTexture(16))

            coordinator.recordHint(id, TextureColorSpace.SRGB, allowCompactRgb565 = false)
            assertTrue(coordinator.hasQueuedHints(id))

            // Uploading compact variant must not prune a queued non-compact hint.
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = true))
            assertTrue("Non-compact hint must remain queued when only compact variant is resident", coordinator.hasQueuedHints(id))

            // Uploading non-compact variant satisfies and prunes the hint.
            assertNotNull(coordinator.get(id, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertFalse("Non-compact hint must be pruned once non-compact variant is resident full", coordinator.hasQueuedHints(id))

            // Conversely, a compact hint is pruned when a non-compact variant becomes resident full.
            val id2 = UUID.randomUUID()
            pool.putTexture(id2, sampleTexture(16))
            coordinator.recordHint(id2, TextureColorSpace.SRGB, allowCompactRgb565 = true)
            assertTrue(coordinator.hasQueuedHints(id2))
            assertNotNull(coordinator.get(id2, colorSpace = TextureColorSpace.SRGB, allowCompactRgb565 = false))
            assertFalse("Compact hint must be pruned when non-compact variant satisfies it", coordinator.hasQueuedHints(id2))
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `evictOversizedMediaTextures evicts active oversized media variants and retains compliant media and world textures`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(dummyHttp(), scope, { null })
            var mediaCap = 1024
            val backend =
                object : FakeBackend() {
                    override fun supportsSrgbMedia(): Boolean = true

                    override fun maxMediaDimension(): Int = mediaCap

                    override fun estimateMediaBytes(
                        texture: FakeHandle,
                        requestedWidth: Int,
                        requestedHeight: Int,
                    ): Long = texture.width.toLong() * texture.height.toLong() * 4L

                    override fun mediaTextureExceedsCap(texture: FakeHandle): Boolean = texture.width > mediaCap || texture.height > mediaCap
                }
            val coordinator =
                SharedTextureCacheCoordinator(
                    fetcher = fetcher,
                    sharedPool = pool,
                    backend = backend,
                    maxUploadsPerFrame = 8,
                    clockNs = { 1_000_000L },
                )

            val oversizedId = UUID.randomUUID()
            val compliantId = UUID.randomUUID()
            val worldAssetId = UUID.randomUUID()
            coordinator.collectActiveTextureIds = { setOf(oversizedId, compliantId, worldAssetId) }

            val worldData = sampleTexture(16)
            val worldBytes = TextureEviction.gpuBytes(worldData)
            pool.putTexture(worldAssetId, worldData)
            coordinator.beginFrameBudget()
            assertNotNull(coordinator.get(worldAssetId))

            assertTrue(coordinator.updateMediaFrame(oversizedId, mediaFrame(512, 256), 0xFF000000.toInt(), clearFirst = true))
            assertTrue(coordinator.updateMediaFrame(compliantId, mediaFrame(256, 256), 0xFF000000.toInt(), clearFirst = true))

            val oversizedBytes = 512L * 256L * 4L * 2L // SRGB + LINEAR variants
            val compliantBytes = 256L * 256L * 4L * 2L // SRGB + LINEAR variants
            assertEquals(oversizedBytes + compliantBytes, coordinator.mediaTextureBytesUsed)
            assertEquals(worldBytes, coordinator.textureBytesUsed)
            assertTrue(coordinator.isResidentFull(oversizedId))
            assertTrue(coordinator.isResidentFull(compliantId))

            // Lower cap to 256px and evict oversized media textures even though they are active/visible.
            mediaCap = 256
            coordinator.evictOversizedMediaTextures()

            assertNull(coordinator.getResidentMedia(oversizedId, TextureColorSpace.SRGB))
            assertNull(coordinator.getResidentMedia(oversizedId, TextureColorSpace.LINEAR))
            assertFalse(coordinator.isResidentFull(oversizedId))

            assertNotNull(coordinator.getResidentMedia(compliantId, TextureColorSpace.SRGB))
            assertNotNull(coordinator.getResidentMedia(compliantId, TextureColorSpace.LINEAR))
            assertTrue(coordinator.isResidentFull(compliantId))
            assertTrue(coordinator.isResidentFull(worldAssetId))

            val prunedEvents = backend.destroyEvents.filter { it.kind == "pruned_media" }
            assertEquals("Both SRGB and LINEAR variants of oversized media must be destroyed", 2, prunedEvents.size)
            assertTrue(prunedEvents.all { it.id == oversizedId && it.replacement == null })
            assertEquals(compliantBytes, coordinator.mediaTextureBytesUsed)
            assertEquals(worldBytes, coordinator.textureBytesUsed)

            // Raising cap and calling evictOversizedMediaTextures again is a no-op.
            mediaCap = 2048
            coordinator.evictOversizedMediaTextures()
            assertEquals(2, backend.destroyEvents.size)
            assertNotNull(coordinator.getResidentMedia(compliantId, TextureColorSpace.SRGB))
            assertEquals(compliantBytes, coordinator.mediaTextureBytesUsed)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }
}
