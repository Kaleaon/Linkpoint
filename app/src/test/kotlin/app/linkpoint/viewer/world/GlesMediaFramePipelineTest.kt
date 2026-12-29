package app.linkpoint.viewer.world

import android.opengl.GLES20
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrameEvent
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaImplState
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlaybackState
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.effectiveSlotTexture
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesHudDrawPlanner
import app.linkpoint.viewer.world.gles.GlesHudFaceCandidate
import app.linkpoint.viewer.world.gles.GlesTexture
import app.linkpoint.viewer.world.gles.GlesTextureCache
import app.linkpoint.viewer.world.gles.GlesTextureGlOps
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.drainAndUploadGlesMediaFrames
import app.linkpoint.viewer.world.gles.fillMediaClearBuffer
import app.linkpoint.viewer.world.gles.fillRgbaClearBuffer
import app.linkpoint.viewer.world.gles.mediaSubRectFitsTexture
import app.linkpoint.viewer.world.gles.resolveGlesFaceBaseTexture
import app.linkpoint.viewer.world.gles.resolveGlesFaceSlotTexture
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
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
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM behavioral unit tests for the OpenGL ES Media-on-a-Prim frame draining, upload,
 * top-down orientation tracking, dirty-rect bounds validation, cache invalidation, and
 * synthetic media UUID fetch-skipping pipeline.
 */
class GlesMediaFramePipelineTest {
    private val identityMatrix = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun recordingHttp(requestedUrls: MutableList<String>): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            val _ = requestedUrls.add(url)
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

    private fun mediaImpl(
        objectId: UUID,
        faceIndex: Int,
        mediaTextureId: UUID,
        needsNewTexture: Boolean = true,
        width: Int = 64,
        height: Int = 64,
    ): MediaImplState = MediaImplState(
        objectId = objectId,
        faceIndex = faceIndex,
        mediaTextureId = mediaTextureId,
        homeUrl = "https://example.invalid/moap",
        currentUrl = "https://example.invalid/moap",
        state = MediaPlaybackState.PLAYING,
        autoLoop = false,
        widthPx = width,
        heightPx = height,
        textureWidth = width,
        textureHeight = height,
        needsNewTexture = needsNewTexture,
    )

    private fun mediaFrame(
        textureWidth: Int,
        textureHeight: Int,
        dirtyX: Int = 0,
        dirtyY: Int = 0,
        dirtyWidth: Int = textureWidth,
        dirtyHeight: Int = textureHeight,
    ): MediaFrame = MediaFrame(
        textureWidth = textureWidth,
        textureHeight = textureHeight,
        dirtyX = dirtyX,
        dirtyY = dirtyY,
        dirtyWidth = dirtyWidth,
        dirtyHeight = dirtyHeight,
        rgba = ByteArray(dirtyWidth * dirtyHeight * 4) { 0x7F },
    )

    private fun warmDrawCache(cache: RetainedGlesDrawCache<String>, glId: Int) {
        val _ = cache.getOrRebuild(
            sceneVersion = 1L,
            glowOn = true,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            hasPendingTextures = false,
        ) {
            listOf(
                GlesDrawItem(
                    localId = 1L,
                    mesh = "media-prim",
                    modelMatrix = identityMatrix,
                    textureGlId = glId,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                ),
            )
        }
        assertFalse("Cache should be clean immediately after build", cache.isDirty)
    }

    @Test
    fun drainAndUploadDrainsFramesMarksCreatedMarksTopDownAndInvalidatesCacheOnCreationAndReplacement() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val nextGlId = AtomicInteger(500)
            val uploadedRects = ArrayList<Pair<Int, MediaFrame>>()
            val deletedGlIds = ArrayList<Int>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                deleteOverride = { deletedGlIds += it },
                createMediaTextureIdOverride = { _, _, _ -> nextGlId.getAndIncrement() },
                uploadMediaSubRectOverride = { tex, frame -> uploadedRects += tex.glId to frame },
            )

            val objectId = UUID.randomUUID()
            val mediaTexId = UUID.randomUUID()
            var impl = mediaImpl(objectId, faceIndex = 0, mediaTextureId = mediaTexId, needsNewTexture = true)
            val markedCreated = ArrayList<Pair<UUID, Int>>()
            val queue = ArrayDeque<MediaFrameEvent>()

            val drawCache = RetainedGlesDrawCache<String>()
            warmDrawCache(drawCache, glId = 1)

            // Frame 1: first media frame creates a new GL texture -> marks created and invalidates draw cache.
            val firstFrame = mediaFrame(textureWidth = 64, textureHeight = 64)
            queue.addLast(MediaFrameEvent(objectId, 0, firstFrame))

            val createdFirst = drainAndUploadGlesMediaFrames(
                drainFrames = {
                    val drained = queue.toList()
                    queue.clear()
                    drained
                },
                mediaImplFor = { id, face -> if (id == objectId && face == 0) impl else null },
                markMediaTextureCreated = { id, face ->
                    markedCreated += id to face
                    impl = ObjectMediaPlayback.onTextureCreated(impl)
                },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 1_000L,
            )

            assertTrue("First media frame must report texture creation", createdFirst)
            assertTrue("Pending media queue must be drained", queue.isEmpty())
            assertEquals(listOf(objectId to 0), markedCreated)
            assertTrue("Retained draw cache must be invalidated on new media texture creation", drawCache.isDirty)
            assertFalse("markMediaTextureCreated must clear needsNewTexture", impl.needsNewTexture)

            val createdTex = textures.peekResident(mediaTexId)
            assertNotNull("Media texture must be resident after upload", createdTex)
            assertEquals(500, createdTex!!.glId)
            assertTrue("Media texture must be flagged as top-down", createdTex.isTopDown)
            assertTrue("topDownGlIds must track newly created media texture", textures.isTopDownGlId(500))
            assertEquals(1, uploadedRects.size)
            assertEquals(500, uploadedRects[0].first)

            // Frame 2: steady-state dirty-rect update reuses GL texture 500 -> does NOT invalidate draw cache.
            warmDrawCache(drawCache, glId = 500)
            val subRectFrame = mediaFrame(
                textureWidth = 64,
                textureHeight = 64,
                dirtyX = 8,
                dirtyY = 12,
                dirtyWidth = 16,
                dirtyHeight = 16,
            )
            queue.addLast(MediaFrameEvent(objectId, 0, subRectFrame))

            val createdSecond = drainAndUploadGlesMediaFrames(
                drainFrames = {
                    val drained = queue.toList()
                    queue.clear()
                    drained
                },
                mediaImplFor = { id, face -> if (id == objectId && face == 0) impl else null },
                markMediaTextureCreated = { id, face ->
                    markedCreated += id to face
                    impl = ObjectMediaPlayback.onTextureCreated(impl)
                },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 2_000L,
            )

            assertFalse("Steady-state dirty-rect update must not report texture replacement", createdSecond)
            assertFalse("Steady-state update must not needlessly invalidate draw cache", drawCache.isDirty)
            assertEquals(2, markedCreated.size)
            assertEquals(2, uploadedRects.size)
            assertEquals(500, uploadedRects[1].first)
            assertTrue(deletedGlIds.isEmpty())

            // Frame 3: resized media frame replaces GL texture 500 -> 501, updates topDownGlIds, invalidates draw cache.
            val resizedFrame = mediaFrame(textureWidth = 128, textureHeight = 128)
            queue.addLast(MediaFrameEvent(objectId, 0, resizedFrame))

            val createdThird = drainAndUploadGlesMediaFrames(
                drainFrames = {
                    val drained = queue.toList()
                    queue.clear()
                    drained
                },
                mediaImplFor = { id, face -> if (id == objectId && face == 0) impl else null },
                markMediaTextureCreated = { id, face ->
                    markedCreated += id to face
                    impl = ObjectMediaPlayback.onTextureCreated(impl)
                },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 3_000L,
            )

            assertTrue("Resized media frame must report texture replacement", createdThird)
            assertTrue("Retained draw cache must be invalidated on media texture replacement", drawCache.isDirty)
            assertEquals(listOf(500), deletedGlIds)
            assertFalse("Replaced GL texture ID must be removed from topDownGlIds", textures.isTopDownGlId(500))
            assertTrue("Replacement GL texture ID must be tracked in topDownGlIds", textures.isTopDownGlId(501))
            assertEquals(501, textures.peekResident(mediaTexId)?.glId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun drainAndUploadPrunesStaleMediaTexturesAndHandlesMissingImplOrAllocationFailure() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            var nowNs = 1_000_000_000L // 1000 ms
            var allocateId = 700
            val deletedGlIds = ArrayList<Int>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = false,
                deleteOverride = { deletedGlIds += it },
                clockNs = { nowNs },
                createMediaTextureIdOverride = { _, _, _ -> allocateId },
                uploadMediaSubRectOverride = { _, _ -> },
            )
            val drawCache = RetainedGlesDrawCache<String>()
            warmDrawCache(drawCache, glId = 1)

            val objectId = UUID.randomUUID()
            val mediaTexId = UUID.randomUUID()
            val impl = mediaImpl(objectId, faceIndex = 0, mediaTextureId = mediaTexId, needsNewTexture = true)
            val markedCreated = ArrayList<Pair<UUID, Int>>()

            // Allocation failure (glId == 0): must not mark created or invalidate cache.
            allocateId = 0
            val failed = drainAndUploadGlesMediaFrames(
                drainFrames = { listOf(MediaFrameEvent(objectId, 0, mediaFrame(32, 32))) },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { id, face -> markedCreated += id to face },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 1_000L,
            )
            assertFalse(failed)
            assertTrue(markedCreated.isEmpty())
            assertFalse(drawCache.isDirty)
            assertNull(textures.peekResident(mediaTexId))

            // Missing impl: skipped cleanly.
            allocateId = 700
            val skipped = drainAndUploadGlesMediaFrames(
                drainFrames = { listOf(MediaFrameEvent(objectId, 0, mediaFrame(32, 32))) },
                mediaImplFor = { _, _ -> null },
                markMediaTextureCreated = { id, face -> markedCreated += id to face },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 1_000L,
            )
            assertFalse(skipped)
            assertTrue(markedCreated.isEmpty())
            assertFalse(drawCache.isDirty)

            // Valid upload at t = 1_000ms.
            val ok = drainAndUploadGlesMediaFrames(
                drainFrames = { listOf(MediaFrameEvent(objectId, 0, mediaFrame(32, 32))) },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { id, face -> markedCreated += id to face },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = 1_000L,
            )
            assertTrue(ok)
            assertTrue(textures.isTopDownGlId(700))

            // Advance past ObjectMediaPlayback.MAX_INACTIVE_MS with no frames -> pruned and removed from topDownGlIds.
            val staleNowMs = System.currentTimeMillis() + ObjectMediaPlayback.MAX_INACTIVE_MS + 60_000L
            nowNs = staleNowMs * 1_000_000L
            val afterPrune = drainAndUploadGlesMediaFrames(
                drainFrames = { emptyList() },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { _, _ -> },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = staleNowMs,
            )
            assertFalse(afterPrune)
            assertNull("Inactive media texture must be pruned", textures.peekResident(mediaTexId))
            assertEquals(listOf(700), deletedGlIds)
            assertFalse("Pruned GL texture ID must be removed from topDownGlIds", textures.isTopDownGlId(700))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun uploadMediaSubRectRejectsDirtyRectsExceedingClampedTextureDimensions() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val uploadedRects = ArrayList<Pair<GlesTexture, MediaFrame>>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = false,
                maxTextureSize = 256,
                createMediaTextureIdOverride = { _, _, _ -> 901 },
                uploadMediaSubRectOverride = { tex, frame -> uploadedRects += tex to frame },
            )
            val mediaId = UUID.randomUUID()

            // Frame claims 512x512 with full dirty rect, but GL texture is clamped to maxTextureSize (256x256).
            val oversizedFrame = mediaFrame(
                textureWidth = 512,
                textureHeight = 512,
                dirtyX = 0,
                dirtyY = 0,
                dirtyWidth = 512,
                dirtyHeight = 512,
            )
            assertFalse(mediaSubRectFitsTexture(256, 256, oversizedFrame))

            val _ = textures.updateMediaFrame(mediaId, oversizedFrame, 0xFF000000.toInt(), clearFirst = true)
            val allocated = textures.peekResident(mediaId)
            assertNotNull(allocated)
            assertEquals(256, allocated!!.width)
            assertEquals(256, allocated.height)
            assertTrue(allocated.isTopDown)
            assertTrue(textures.isTopDownGlId(901))
            assertTrue("Oversized dirty rect exceeding clamped GL texture must be rejected before glTexSubImage2D", uploadedRects.isEmpty())

            // Dirty rect with offset pushing right edge past clamped width (200 + 64 = 264 > 256) is also rejected.
            val edgeOverflowFrame = mediaFrame(
                textureWidth = 512,
                textureHeight = 512,
                dirtyX = 200,
                dirtyY = 0,
                dirtyWidth = 64,
                dirtyHeight = 64,
            )
            assertFalse(mediaSubRectFitsTexture(256, 256, edgeOverflowFrame))
            val _ = textures.updateMediaFrame(mediaId, edgeOverflowFrame, 0xFF000000.toInt(), clearFirst = false)
            assertTrue("Offset dirty rect overflowing clamped width must be rejected", uploadedRects.isEmpty())

            // In-bounds dirty rect within 256x256 uploads cleanly.
            val validSubRectFrame = mediaFrame(
                textureWidth = 512,
                textureHeight = 512,
                dirtyX = 128,
                dirtyY = 64,
                dirtyWidth = 128,
                dirtyHeight = 128,
            )
            assertTrue(mediaSubRectFitsTexture(256, 256, validSubRectFrame))
            val _ = textures.updateMediaFrame(mediaId, validSubRectFrame, 0xFF000000.toInt(), clearFirst = false)
            assertEquals(1, uploadedRects.size)
            assertEquals(901, uploadedRects[0].first.glId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun syntheticMediaUuidsNeverEnqueuePriorityFetchesOnWorldPrimsOrHuds() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val requestedUrls = CopyOnWriteArrayList<String>()
            val fetcher = TextureFetcher(
                http = recordingHttp(requestedUrls),
                capability = { "https://caps.invalid/texture" },
                scope = scope,
            )
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                createMediaTextureIdOverride = { _, _, _ -> 808 },
                uploadMediaSubRectOverride = { _, _ -> },
            )
            val syntheticMediaId = UUID.randomUUID()
            val normalFaceTexId = UUID.randomUUID()
            var pendingCalls = 0

            // World prim face with synthetic media UUID before any frame arrives: must not enqueue or fetch.
            val missingMediaTex = resolveGlesFaceBaseTexture(
                textures = textures,
                effectiveTexId = syntheticMediaId,
                mediaId = syntheticMediaId,
                isJelly = false,
                isInvisibleTex = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNull(missingMediaTex)
            assertEquals("Synthetic media miss must not mark pending texture", 0, pendingCalls)
            assertTrue("Synthetic media UUID must never trigger HTTP texture fetch", requestedUrls.isEmpty())

            // HUD preload helper must skip enqueueing synthetic media UUIDs, while allowing regular face textures.
            val faceApp = FaceAppearance(
                textureId = normalFaceTexId,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            )
            assertFalse(GlesHudDrawPlanner.shouldEnqueuePreload(syntheticMediaId, syntheticMediaId))
            assertTrue(GlesHudDrawPlanner.shouldEnqueuePreload(normalFaceTexId, null))
            assertTrue(GlesHudDrawPlanner.shouldEnqueuePreload(normalFaceTexId, FaceAppearance.NULL_ID))
            assertNull(textures.getResidentMedia(syntheticMediaId))
            assertTrue("getResidentMedia on missing media must not trigger HTTP fetch", requestedUrls.isEmpty())

            // Once a media frame is uploaded, both world prims and HUDs resolve the resident top-down media texture.
            assertTrue(textures.updateMediaFrame(syntheticMediaId, mediaFrame(64, 64), 0xFFFFFFFF.toInt(), clearFirst = true))
            val residentWorldTex = resolveGlesFaceBaseTexture(
                textures = textures,
                effectiveTexId = syntheticMediaId,
                mediaId = syntheticMediaId,
                isJelly = false,
                isInvisibleTex = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNotNull(residentWorldTex)
            assertEquals(808, residentWorldTex!!.glId)
            assertTrue(residentWorldTex.isTopDown)
            assertEquals(0, pendingCalls)

            val hudPlan = GlesHudDrawPlanner.plan(
                candidates = listOf(
                    GlesHudFaceCandidate(
                        orderIndex = 0,
                        viewZ = 0f,
                        modelMatrix = identityMatrix,
                        mesh = "web-hud",
                        appearance = faceApp,
                        mediaTextureId = syntheticMediaId,
                    ),
                ),
                whiteTextureId = 1,
                resolveTexture = { id -> textures.getResidentMedia(id) },
            )
            assertEquals(1, hudPlan.blended.size)
            assertEquals(808, hudPlan.blended[0].glTextureId)
            assertTrue("HUD media command must set textureFlipY from top-down media texture", hudPlan.blended[0].textureFlipY)
            assertTrue("No HTTP texture fetch should have been issued for synthetic media UUID", requestedUrls.isEmpty())

            // Ordinary non-media face texture still enqueues priority fetch on miss.
            val missingNormalTex = resolveGlesFaceBaseTexture(
                textures = textures,
                effectiveTexId = normalFaceTexId,
                mediaId = null,
                isJelly = false,
                isInvisibleTex = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNull(missingNormalTex)
            assertEquals("Ordinary face texture miss must still mark pending texture", 1, pendingCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun constrainedTierCapsMediaTextureDimensionsEvenWhenHardwareMaxIsLargerAndPreservesHighEnd() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val createdSizes = ArrayList<Pair<Int, Int>>()
            val uploadedRects = ArrayList<Pair<GlesTexture, MediaFrame>>()
            val constrainedCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                maxTextureSize = 4096,
                deviceTier = DeviceTier.CONSTRAINED,
                createMediaTextureIdOverride = { w, h, _ ->
                    createdSizes += w to h
                    1001
                },
                uploadMediaSubRectOverride = { tex, frame -> uploadedRects += tex to frame },
            )
            assertEquals(DeviceTierDefaults.CONSTRAINED.maxTextureDimension, constrainedCache.effectiveMediaMaxDimension)

            val mediaId = UUID.randomUUID()
            val oversized = mediaFrame(textureWidth = 1024, textureHeight = 512)
            assertTrue(constrainedCache.updateMediaFrame(mediaId, oversized, 0xFF224466.toInt(), clearFirst = true))
            assertEquals(listOf(256 to 256), createdSizes)
            val allocated = constrainedCache.peekResident(mediaId)
            assertNotNull(allocated)
            assertEquals(256, allocated!!.width)
            assertEquals(256, allocated.height)
            assertEquals(256L * 256L * 4L, constrainedCache.mediaTextureBytesUsed)
            assertTrue("Out-of-bounds dirty rect after CONSTRAINED clamping must be rejected", uploadedRects.isEmpty())

            // In-bounds dirty rect within the clamped 256x256 surface succeeds.
            val inBounds = mediaFrame(textureWidth = 256, textureHeight = 256, dirtyX = 0, dirtyY = 0, dirtyWidth = 128, dirtyHeight = 128)
            assertTrue(constrainedCache.updateMediaFrame(mediaId, inBounds, 0xFF224466.toInt(), clearFirst = false))
            assertEquals(1, uploadedRects.size)

            // HIGH_END tier preserves up to ObjectMediaPlayback.MAX_TEXTURE_SIZE (2048 px).
            val highEndCreatedSizes = ArrayList<Pair<Int, Int>>()
            val highEndCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                maxTextureSize = 4096,
                deviceTier = DeviceTier.HIGH_END,
                createMediaTextureIdOverride = { w, h, _ ->
                    highEndCreatedSizes += w to h
                    1002
                },
                uploadMediaSubRectOverride = { _, _ -> },
            )
            assertEquals(ObjectMediaPlayback.MAX_TEXTURE_SIZE, highEndCache.effectiveMediaMaxDimension)
            val highEndMediaId = UUID.randomUUID()
            assertTrue(highEndCache.updateMediaFrame(highEndMediaId, mediaFrame(2048, 1024, dirtyX = 0, dirtyY = 0, dirtyWidth = 64, dirtyHeight = 64), 0xFF000000.toInt(), clearFirst = true))
            assertEquals(listOf(2048 to 1024), highEndCreatedSizes)

            // Dynamic tier downgrade to CONSTRAINED immediately tightens effectiveMediaMaxDimension
            // and evicts oversized resident media textures.
            highEndCache.updateDeviceTier(DeviceTier.CONSTRAINED)
            assertEquals(256, highEndCache.effectiveMediaMaxDimension)
            assertNull(highEndCache.peekResident(highEndMediaId))
            assertEquals(0L, highEndCache.mediaTextureBytesUsed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun glesMediaTextureClampsToDeviceTierAndEvictsViaOnBeforeDestroyTexture() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val nextGlId = AtomicInteger(100)
            val createdSizes = ArrayList<Pair<Int, Int>>()
            val deletedGlIds = ArrayList<Int>()
            val beforeDestroyEvents = ArrayList<Triple<UUID, Int, Int?>>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                maxTextureSize = 2048,
                deleteOverride = { deletedGlIds += it },
                createMediaTextureIdOverride = { w, h, _ ->
                    createdSizes += w to h
                    nextGlId.incrementAndGet()
                },
                uploadMediaSubRectOverride = { _, _ -> },
                deviceTier = DeviceTier.CONSTRAINED,
            )
            textures.onBeforeDestroyTexture = { id, oldGlId, replacementGlId ->
                beforeDestroyEvents += Triple(id, oldGlId, replacementGlId)
            }
            // Budget holds exactly 1 constrained 256x256 RGBA8 media texture (262,144 bytes).
            val oneConstrainedMediaBytes = 256L * 256L * 4L
            textures.budgetBytes = oneConstrainedMediaBytes

            val media1 = UUID.randomUUID()
            val media2 = UUID.randomUUID()

            // Frame requests 1024x1024, but CONSTRAINED tier clamps allocation to 256x256.
            textures.beginFrame()
            assertTrue(textures.updateMediaFrame(media1, mediaFrame(1024, 1024), 0xFF112233.toInt(), clearFirst = true))
            assertEquals(listOf(256 to 256), createdSizes)
            assertEquals(oneConstrainedMediaBytes, textures.mediaTextureBytesUsed)

            // Advance 2 frames so media1 is eligible for LRU eviction when media2 arrives.
            textures.beginFrame()
            textures.beginFrame()
            assertTrue(textures.updateMediaFrame(media2, mediaFrame(512, 512), 0xFF112233.toInt(), clearFirst = true))
            assertEquals(listOf(256 to 256, 256 to 256), createdSizes)
            assertEquals(oneConstrainedMediaBytes, textures.textureBytesUsed + textures.mediaTextureBytesUsed)
            assertNull("media1 must be evicted to stay within tier VRAM budget", textures.peekResident(media1))
            assertNotNull("media2 must remain resident", textures.peekResident(media2))
            assertEquals(1, beforeDestroyEvents.size)
            assertEquals(media1, beforeDestroyEvents[0].first)
            assertEquals(101, beforeDestroyEvents[0].second)
            assertNull(beforeDestroyEvents[0].third)
            assertEquals(listOf(101), deletedGlIds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fillMediaClearBufferPopulatesDirectByteBufferDirectlyWithRgbaBytes() {
        val direct = ByteBuffer.allocateDirect(4 * 2 * 4)
        val argb = 0x80112233.toInt() // A=0x80, R=0x11, G=0x22, B=0x33
        fillMediaClearBuffer(direct, width = 4, height = 2, backgroundColorArgb = argb)

        assertTrue("Buffer must remain direct", direct.isDirect)
        assertEquals(0, direct.position())
        assertEquals(4 * 2 * 4, direct.limit())
        for (pixel in 0 until 8) {
            assertEquals(0x11.toByte(), direct.get())
            assertEquals(0x22.toByte(), direct.get())
            assertEquals(0x33.toByte(), direct.get())
            assertEquals(0x80.toByte(), direct.get())
        }
        assertFalse(direct.hasRemaining())
    }

    @Test
    fun fillRgbaClearBufferWritesArgbPixelsDirectlyIntoDirectByteBuffer() {
        val buf = ByteBuffer.allocateDirect(2 * 2 * 4)
        fillRgbaClearBuffer(buf, width = 2, height = 2, backgroundColorArgb = 0xAA112233.toInt())
        assertEquals(0, buf.position())
        assertEquals(16, buf.limit())
        for (pixel in 0 until 4) {
            assertEquals(0x11.toByte(), buf.get())
            assertEquals(0x22.toByte(), buf.get())
            assertEquals(0x33.toByte(), buf.get())
            assertEquals(0xAA.toByte(), buf.get())
        }
    }

    @Test
    fun drainAndUploadPreservesActivePausedMediaPastMaxInactiveAndPrunesAfterDeactivation() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val deletedGlIds = ArrayList<Int>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                deleteOverride = { deletedGlIds += it },
                createMediaTextureIdOverride = { _, _, _ -> 712 },
                uploadMediaSubRectOverride = { _, _ -> },
            )
            val drawCache = RetainedGlesDrawCache<String>()
            val objectId = UUID.randomUUID()
            val mediaTexId = UUID.randomUUID()
            val impl = mediaImpl(objectId, faceIndex = 0, mediaTextureId = mediaTexId, needsNewTexture = true)
            val activeIds = mutableSetOf(mediaTexId)
            textures.collectActiveTextureIds = { activeIds.toSet() }

            // Upload an initial media frame, then freeze the scene (retained draw cache stays clean).
            val uploaded = drainAndUploadGlesMediaFrames(
                drainFrames = { listOf(MediaFrameEvent(objectId, 0, mediaFrame(64, 64))) },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { _, _ -> },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = System.currentTimeMillis(),
            )
            assertTrue(uploaded)
            warmDrawCache(drawCache, glId = 712)

            // Advance past MAX_INACTIVE_MS with no new frames while mediaTexId remains active.
            val staleNowMs = System.currentTimeMillis() + ObjectMediaPlayback.MAX_INACTIVE_MS + 60_000L
            val afterStillScene = drainAndUploadGlesMediaFrames(
                drainFrames = { emptyList() },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { _, _ -> },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = staleNowMs,
            )
            assertFalse(afterStillScene)
            assertNotNull("Visible paused media texture must stay resident while active", textures.peekResident(mediaTexId))
            assertEquals(712, textures.peekResident(mediaTexId)?.glId)
            assertTrue("Active paused media GL texture must not be deleted", deletedGlIds.isEmpty())
            assertTrue("Active paused media GL texture must remain tracked as top-down", textures.isTopDownGlId(712))
            assertFalse("Retained draw cache must remain clean on still scene", drawCache.isDirty)

            // Remove mediaTexId from the active set and advance past MAX_INACTIVE_MS -> pruned cleanly.
            val _ = activeIds.remove(mediaTexId)
            val afterDeactivationMs = staleNowMs + ObjectMediaPlayback.MAX_INACTIVE_MS + 1L
            val afterDeactivation = drainAndUploadGlesMediaFrames(
                drainFrames = { emptyList() },
                mediaImplFor = { _, _ -> impl },
                markMediaTextureCreated = { _, _ -> },
                textures = textures,
                retainedDrawCache = drawCache,
                nowMs = afterDeactivationMs,
            )
            assertFalse(afterDeactivation)
            assertNull("Deactivated media texture must be pruned once idle", textures.peekResident(mediaTexId))
            assertEquals(listOf(712), deletedGlIds)
            assertFalse("Pruned GL texture ID must be removed from topDownGlIds", textures.isTopDownGlId(712))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pbrEmissiveSyntheticMediaUsesResidentLookupWithoutQueueingFetches() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val requestedUrls = CopyOnWriteArrayList<String>()
            val fetcher = TextureFetcher(
                http = recordingHttp(requestedUrls),
                capability = { "https://caps.invalid/texture" },
                scope = scope,
            )
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                createMediaTextureIdOverride = { _, _, _ -> 815 },
                uploadMediaSubRectOverride = { _, _ -> },
            )
            val syntheticMediaId = UUID.randomUUID()
            val ordinaryEmissiveId = UUID.randomUUID()
            val pbr = ResolvedPbr.resolve(
                GltfMaterial(textures = mapOf(TextureSlot.EMISSIVE to ordinaryEmissiveId)),
                override = null,
            )
            var pendingCalls = 0

            // PBR emissive slot overridden by synthetic media UUID before any frame arrives:
            // must use resident-only lookup without queueing priority fetches or HTTP requests.
            val mediaEmissiveId = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, syntheticMediaId)
            assertEquals(syntheticMediaId, mediaEmissiveId)
            val missingEmissive = resolveGlesFaceSlotTexture(
                textures = textures,
                slotTexId = mediaEmissiveId,
                mediaId = syntheticMediaId,
                isJelly = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNull(missingEmissive)
            assertEquals("Synthetic media emissive miss must not mark pending texture", 0, pendingCalls)
            assertTrue("Synthetic media emissive UUID must never trigger HTTP texture fetch", requestedUrls.isEmpty())

            // Once a media frame is uploaded, PBR emissive resolves the resident top-down media texture.
            assertTrue(textures.updateMediaFrame(syntheticMediaId, mediaFrame(64, 64), 0xFFFFFFFF.toInt(), clearFirst = true))
            val residentEmissive = resolveGlesFaceSlotTexture(
                textures = textures,
                slotTexId = mediaEmissiveId,
                mediaId = syntheticMediaId,
                isJelly = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNotNull(residentEmissive)
            assertEquals(815, residentEmissive!!.glId)
            assertTrue(residentEmissive.isTopDown)
            assertEquals(0, pendingCalls)
            assertTrue("Resident synthetic media emissive lookup must never trigger HTTP fetch", requestedUrls.isEmpty())

            // FaceAppearance.NULL_ID must never be treated as a valid media UUID.
            val nullIdResult = resolveGlesFaceSlotTexture(
                textures = textures,
                slotTexId = FaceAppearance.NULL_ID,
                mediaId = FaceAppearance.NULL_ID,
                isJelly = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNull(nullIdResult)
            assertEquals("FaceAppearance.NULL_ID must not bypass standard slot lookup", 1, pendingCalls)

            // Ordinary non-media PBR emissive texture still enqueues priority fetch on miss.
            val resolvedOrdinaryEmissive = effectiveSlotTexture(pbr, TextureSlot.EMISSIVE, null)
            assertEquals(ordinaryEmissiveId, resolvedOrdinaryEmissive)
            val missingOrdinaryEmissive = resolveGlesFaceSlotTexture(
                textures = textures,
                slotTexId = resolvedOrdinaryEmissive,
                mediaId = null,
                isJelly = false,
                priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                distanceSq = 4f,
                targetMaxDimension = 512,
                highPriority = false,
                onPendingTexture = { pendingCalls++ },
            )
            assertNull(missingOrdinaryEmissive)
            assertEquals("Ordinary PBR emissive miss must still mark pending texture", 2, pendingCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateDeviceTierDowngradeEvictsOversizedMediaAndRetainsCompliantMedia() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            val nextGlId = AtomicInteger(100)
            val deletedGlIds = ArrayList<Int>()
            val beforeDestroyEvents = ArrayList<Triple<UUID, Int, Int?>>()
            val cache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                maxTextureSize = 4096,
                deleteOverride = { deletedGlIds += it },
                createMediaTextureIdOverride = { _, _, _ -> nextGlId.incrementAndGet() },
                uploadMediaSubRectOverride = { _, _ -> },
                deviceTier = DeviceTier.HIGH_END,
            )
            cache.onBeforeDestroyTexture = { id, oldGlId, replacementGlId ->
                beforeDestroyEvents += Triple(id, oldGlId, replacementGlId)
            }

            val oversizedWideId = UUID.randomUUID()
            val oversizedTallId = UUID.randomUUID()
            val compliantId = UUID.randomUUID()
            val veryLargeId = UUID.randomUUID()
            cache.collectActiveTextureIds = { setOf(oversizedWideId, oversizedTallId, compliantId, veryLargeId) }

            assertTrue(cache.updateMediaFrame(oversizedWideId, mediaFrame(1024, 256), 0xFF000000.toInt(), clearFirst = true))
            assertTrue(cache.updateMediaFrame(oversizedTallId, mediaFrame(256, 512), 0xFF000000.toInt(), clearFirst = true))
            assertTrue(cache.updateMediaFrame(compliantId, mediaFrame(256, 256), 0xFF000000.toInt(), clearFirst = true))

            val wideGlId = cache.peekResident(oversizedWideId)!!.glId
            val tallGlId = cache.peekResident(oversizedTallId)!!.glId
            val compliantGlId = cache.peekResident(compliantId)!!.glId

            // Downgrade HIGH_END (2048) -> STANDARD (1024): all three are <= 1024, so none are evicted.
            cache.updateDeviceTier(DeviceTier.STANDARD)
            assertEquals(1024, cache.effectiveMediaMaxDimension)
            assertTrue(beforeDestroyEvents.isEmpty())
            assertTrue(deletedGlIds.isEmpty())
            assertNotNull(cache.peekResident(oversizedWideId))
            assertNotNull(cache.peekResident(oversizedTallId))
            assertNotNull(cache.peekResident(compliantId))

            // Add a 1024x1024 media texture at STANDARD tier.
            assertTrue(cache.updateMediaFrame(veryLargeId, mediaFrame(2048, 1024), 0xFF000000.toInt(), clearFirst = true))
            val veryLargeGlId = cache.peekResident(veryLargeId)!!.glId

            // Downgrade STANDARD (1024) -> CONSTRAINED (256): oversized media textures are evicted immediately,
            // even while actively visible; compliant 256x256 media stays resident.
            cache.updateDeviceTier(DeviceTier.CONSTRAINED)
            assertEquals(256, cache.effectiveMediaMaxDimension)
            assertNull(cache.peekResident(oversizedWideId))
            assertNull(cache.peekResident(oversizedTallId))
            assertNull(cache.peekResident(veryLargeId))
            assertEquals(compliantGlId, cache.peekResident(compliantId)?.glId)

            val expectedCompliantBytes = 256L * 256L * 4L
            assertEquals(expectedCompliantBytes, cache.mediaTextureBytesUsed)
            assertEquals(0L, cache.textureBytesUsed)
            assertEquals(
                setOf(
                    Triple(oversizedWideId, wideGlId, null),
                    Triple(oversizedTallId, tallGlId, null),
                    Triple(veryLargeId, veryLargeGlId, null),
                ),
                beforeDestroyEvents.toSet(),
            )
            assertEquals(setOf(wideGlId, tallGlId, veryLargeGlId), deletedGlIds.toSet())

            // Upgrade CONSTRAINED -> HIGH_END must not evict resident media textures.
            cache.updateDeviceTier(DeviceTier.HIGH_END)
            assertEquals(ObjectMediaPlayback.MAX_TEXTURE_SIZE, cache.effectiveMediaMaxDimension)
            assertEquals(compliantGlId, cache.peekResident(compliantId)?.glId)
            assertEquals(3, beforeDestroyEvents.size)
            assertEquals(3, deletedGlIds.size)
            assertEquals(expectedCompliantBytes, cache.mediaTextureBytesUsed)

            // Hardware-clamped cache where effectiveMediaMaxDimension does not decrease keeps media intact.
            val clampedDeletes = ArrayList<Int>()
            val clampedCache = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                maxTextureSize = 256,
                deleteOverride = { clampedDeletes += it },
                createMediaTextureIdOverride = { _, _, _ -> nextGlId.incrementAndGet() },
                uploadMediaSubRectOverride = { _, _ -> },
                deviceTier = DeviceTier.HIGH_END,
            )
            val clampedMediaId = UUID.randomUUID()
            assertTrue(clampedCache.updateMediaFrame(clampedMediaId, mediaFrame(256, 256), 0xFF000000.toInt(), clearFirst = true))
            clampedCache.updateDeviceTier(DeviceTier.CONSTRAINED)
            assertEquals(256, clampedCache.effectiveMediaMaxDimension)
            assertNotNull(clampedCache.peekResident(clampedMediaId))
            assertTrue(clampedDeletes.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unownedBomSentinelsResolveToNullAndNeverEnqueuePriorityOrInvokeOnPendingTexture() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val requestedUrls = CopyOnWriteArrayList<String>()
            val fetcher = TextureFetcher(
                http = recordingHttp(requestedUrls),
                capability = { "https://example.invalid/cap/texture" },
                scope = scope,
            )
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                deleteOverride = {},
            )
            var pendingCalls = 0

            for (channel in AvatarTextureSlots.BOM_CHANNELS) {
                val resolvedBase = AvatarAppearanceResolver.resolveFaceTexture(
                    id = channel.sentinelUuid,
                    hasOwnerAvatar = false,
                )
                assertNull(resolvedBase.textureId)
                assertFalse(resolvedBase.isBom)
                assertFalse(resolvedBase.isInvisible)

                val baseTex = resolveGlesFaceBaseTexture(
                    textures = textures,
                    effectiveTexId = resolvedBase.textureId,
                    mediaId = null,
                    isJelly = false,
                    isInvisibleTex = resolvedBase.isInvisible,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 4f,
                    targetMaxDimension = 512,
                    highPriority = false,
                    onPendingTexture = { pendingCalls++ },
                )
                assertNull(baseTex)

                val resolvedSlot = AvatarAppearanceResolver.resolveSecondaryTexture(
                    id = channel.sentinelUuid,
                    hasOwnerAvatar = false,
                )
                assertNull(resolvedSlot)

                val slotTex = resolveGlesFaceSlotTexture(
                    textures = textures,
                    slotTexId = resolvedSlot,
                    mediaId = null,
                    isJelly = false,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 4f,
                    targetMaxDimension = 512,
                    highPriority = false,
                    onPendingTexture = { pendingCalls++ },
                )
                assertNull(slotTex)
            }

            assertEquals("Filtered unowned BoM sentinels must never invoke onPendingTexture", 0, pendingCalls)
            assertEquals("Filtered unowned BoM sentinels must never enqueue priority loads", 0, textures.drainPriorityQueue())
            assertTrue("Filtered unowned BoM sentinels must never issue HTTP texture requests", requestedUrls.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun createGlMediaTextureFailureDeletesHandleSkipsTopDownAndAbortsReplacementCleanly() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fetcher = TextureFetcher(
                http = recordingHttp(CopyOnWriteArrayList()),
                capability = { null },
                scope = scope,
            )
            var nextHandle = 401
            val deletedGlIds = ArrayList<Int>()
            val staleErrors = ArrayDeque<Int>()
            var boundTextureId = -1
            var texImageError = GLES20.GL_NO_ERROR
            var pendingError = GLES20.GL_NO_ERROR
            val glOps = object : GlesTextureGlOps {
                override fun glGenTexture(): Int = nextHandle++
                override fun glDeleteTexture(glId: Int) {
                    deletedGlIds += glId
                }

                override fun glActiveTexture(texture: Int) = Unit
                override fun glBindTexture(target: Int, texture: Int) {
                    if (target == GLES20.GL_TEXTURE_2D) boundTextureId = texture
                }

                override fun glTexParameteri(target: Int, pname: Int, param: Int) = Unit
                override fun glPixelStorei(pname: Int, param: Int) = Unit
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
                    if (texImageError != GLES20.GL_NO_ERROR && pendingError == GLES20.GL_NO_ERROR) {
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

                override fun glGenerateMipmap(target: Int) = Unit
                override fun glGetError(): Int {
                    if (staleErrors.isNotEmpty()) return staleErrors.removeFirst()
                    val err = pendingError
                    pendingError = GLES20.GL_NO_ERROR
                    return err
                }
            }

            val uploadedRects = ArrayList<Pair<Int, MediaFrame>>()
            val textures = GlesTextureCache(
                fetcher = fetcher,
                isEs3 = true,
                uploadMediaSubRectOverride = { tex, frame -> uploadedRects += tex.glId to frame },
                glOps = glOps,
            )
            val mediaId = UUID.randomUUID()

            // 1. Initial media texture glTexImage2D fails with GL_OUT_OF_MEMORY -> handle deleted, not resident.
            texImageError = GLES20.GL_OUT_OF_MEMORY
            assertFalse(textures.updateMediaFrame(mediaId, mediaFrame(64, 64), 0xFF000000.toInt(), clearFirst = true))
            assertEquals(listOf(401), deletedGlIds)
            assertEquals(0, boundTextureId)
            assertFalse(textures.isTopDownGlId(401))
            assertNull(textures.peekResident(mediaId))
            assertEquals(0L, textures.mediaTextureBytesUsed)
            assertTrue(uploadedRects.isEmpty())

            // 2. Stale pre-existing errors are drained before glTexImage2D; retry succeeds cleanly.
            texImageError = GLES20.GL_NO_ERROR
            staleErrors.addLast(GLES20.GL_INVALID_OPERATION)
            staleErrors.addLast(GLES20.GL_INVALID_VALUE)
            assertTrue(textures.updateMediaFrame(mediaId, mediaFrame(64, 64), 0xFF000000.toInt(), clearFirst = true))
            assertTrue(staleErrors.isEmpty())
            assertEquals(0, boundTextureId)
            assertEquals(402, textures.peekResident(mediaId)?.glId)
            assertTrue(textures.isTopDownGlId(402))
            assertEquals(1, uploadedRects.size)
            assertEquals(402, uploadedRects[0].first)

            // 3. Replacement allocation fails on resize -> failed handle deleted, prior resident texture preserved.
            texImageError = GLES20.GL_OUT_OF_MEMORY
            assertFalse(textures.updateMediaFrame(mediaId, mediaFrame(128, 128), 0xFF000000.toInt(), clearFirst = true))
            assertEquals(listOf(401, 403), deletedGlIds)
            assertEquals(0, boundTextureId)
            assertFalse(textures.isTopDownGlId(403))
            assertEquals(402, textures.peekResident(mediaId)?.glId)
            assertTrue(textures.isTopDownGlId(402))
            assertEquals(1, uploadedRects.size)
        } finally {
            scope.cancel()
        }
    }
}
