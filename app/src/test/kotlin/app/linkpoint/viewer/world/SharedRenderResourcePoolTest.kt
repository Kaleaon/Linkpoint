package app.linkpoint.viewer.world

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.TextureStreamState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.UUID

/**
 * Unit tests for [SharedRenderResourcePool]:
 * - Cross-backend texture LRU pooling, preview-mip promotion without downgrade, and
 *   independent `.duplicate()` direct buffers for Filament top-down uploads.
 * - Cross-backend tessellated geometry + pre-packed OpenGL ES / Filament vertex/index
 *   buffer reuse (`Prim`, `Mesh`, `Sculpt`, `RiggedMesh`), byte-budgeted eviction,
 *   `updateVramBudgetMb`, `trimMemory`, and `clear`.
 * - Engine and lifecycle wiring checks across both renderers and [ViewerHost].
 */
class SharedRenderResourcePoolTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun sampleTexture(
        dim: Int,
        fill: Byte,
        preview: Boolean = false,
    ): TextureData {
        val rgba = ByteArray(dim * dim * 4) { fill }
        return TextureData(
            width = dim,
            height = dim,
            hasAlpha = false,
            levels = listOf(rgba),
            isFullyTransparent = false,
            isPreviewMip = preview,
        )
    }

    private fun sampleTriangleFace(faceIndex: Int = 0): MeshFace = MeshFace(
        faceIndex = faceIndex,
        positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
        normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
        uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
        indices = intArrayOf(0, 1, 2),
        skinJoints = intArrayOf(0, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0),
        skinWeights = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
    )

    @Test
    fun texturePoolProtectsFullResFromPreviewDowngradeAndEvictsAfterGpuUpload() {
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 256 * 1024L,
                maxGeometryPoolBytes = 256 * 1024L,
            )
        val id = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

        assertNull(pool.getTexture(id))
        assertEquals(1L, pool.textureMisses)

        val preview = sampleTexture(dim = 8, fill = 0x11, preview = true)
        pool.putTexture(id, preview)
        val gotPreview = pool.getTexture(id)
        assertNotNull(gotPreview)
        assertSame(preview, gotPreview!!.data)
        assertTrue(gotPreview.data.isPreviewMip)
        assertEquals(1L, pool.textureHits)

        // Full-res replaces preview mip in place.
        val full = sampleTexture(dim = 32, fill = 0x22, preview = false)
        pool.putTexture(id, full)
        val gotFull = pool.getTexture(id)
        assertNotNull(gotFull)
        assertSame(full, gotFull!!.data)
        assertFalse(gotFull.data.isPreviewMip)

        // Subsequent preview mip must NEVER downgrade an existing full-res texture.
        pool.putTexture(id, sampleTexture(dim = 4, fill = 0x33, preview = true))
        assertSame(full, pool.getTexture(id)!!.data)

        // When backend swap pin is active, consumeAfterGpuUpload retains the texture in RAM.
        pool.beginBackendSwapPin()
        assertTrue(pool.isBackendSwapPinned)
        assertFalse(pool.consumeAfterGpuUpload(id))
        assertNotNull("Pinned texture must stay resident across swap", pool.peekTexture(id))
        assertTrue(pool.texturePoolBytes > 0L)

        // Once the swap pin ends, consumeAfterGpuUpload evicts the uploaded CPU copy immediately.
        pool.endBackendSwapPin()
        assertFalse(pool.isBackendSwapPinned)
        assertTrue(pool.consumeAfterGpuUpload(id))
        assertNull("Uploaded texture must be evicted from SharedRenderResourcePool", pool.peekTexture(id))
        assertEquals(0L, pool.texturePoolBytes)
    }

    @Test
    fun texturePoolEvictsLeastRecentlyUsedAndHonorsTrimMemory() {
        // Each 16x16 RGBA texture = 1024 pixel bytes + 128 overhead = 1152 bytes.
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 2500L,
                maxGeometryPoolBytes = 64 * 1024L,
            )
        val idA = UUID.fromString("00000001-0000-0000-0000-000000000001")
        val idB = UUID.fromString("00000002-0000-0000-0000-000000000002")
        val idC = UUID.fromString("00000003-0000-0000-0000-000000000003")

        pool.putTexture(idA, sampleTexture(16, 1))
        pool.putTexture(idB, sampleTexture(16, 2))
        // Touch idA so idB becomes the least recently used entry.
        assertNotNull(pool.getTexture(idA))

        pool.putTexture(idC, sampleTexture(16, 3))
        assertTrue("Pool bytes must stay within budget", pool.texturePoolBytes <= 2500L)
        assertNotNull("Recently used idA must remain cached", pool.peekTexture(idA))
        assertNull("Least recently used idB must be evicted", pool.peekTexture(idB))
        assertNotNull("Newly inserted idC must be cached", pool.peekTexture(idC))

        // Gentle trim targets 50% of budget (1250 bytes -> retains 1 texture).
        pool.trimMemory(aggressive = false)
        assertTrue(pool.texturePoolBytes <= 1250L)
        assertEquals(1, pool.textureCount)

        // Aggressive trim empties all pools cleanly.
        pool.trimMemory(aggressive = true)
        assertEquals(0, pool.textureCount)
        assertEquals(0L, pool.texturePoolBytes)
    }

    @Test
    fun geometryPoolReusesTessellationAndPackedSlabsAcrossBackendSwaps() {
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 1024 * 1024L,
                maxGeometryPoolBytes = 1024 * 1024L,
            )
        val params = PrimParams()
        val key = SharedGeometryKey.Prim(params, mirrorMask = 0)

        // 1. First render in OpenGL ES tessellates PrimVolume once and attaches packed GLES VBO/IBO slabs.
        var buildInvocations = 0
        val faces =
            pool.getOrPutFaces(key) {
                buildInvocations++
                PrimVolume.build(params).faces
            }!!
        assertEquals(1, buildInvocations)
        val glesPacked = faces.mapNotNull { GlesGeometryBuilder.packStatic(it, isEs3 = true) }
        assertTrue(glesPacked.isNotEmpty())
        pool.attachGlesPacked(key, faces, glesPacked)

        // 2. Swap to Filament: CPU PrimVolume.build is skipped completely; Filament attaches its packed buffers.
        val entryForFilament = pool.getGeometry(key)
        assertNotNull(entryForFilament)
        assertSame(faces, entryForFilament!!.faces)
        val fakeFilamentPacked =
            faces.map { f ->
                PackedFilamentMeshFace(
                    faceIndex = f.faceIndex,
                    vertexCount = f.vertexCount,
                    indexCount = f.indices.size,
                    isGpuSkinned = false,
                    useUintIndices = false,
                    vertexBuffer = ByteBuffer.allocateDirect(f.vertexCount * 28).order(ByteOrder.nativeOrder()),
                    skinBuffer = null,
                    indexBuffer = ByteBuffer.allocateDirect(f.indices.size * 2).order(ByteOrder.nativeOrder()),
                    boundsCenter = floatArrayOf(0f, 0f, 0f),
                    boundsHalfExtents = floatArrayOf(0.5f, 0.5f, 0.5f),
                )
            }
        pool.attachFilamentPacked(key, entryForFilament.faces, fakeFilamentPacked)

        // 3. Swap back to OpenGL ES -> Filament -> OpenGL ES: both packed sets remain hot!
        val glesEntryAgain = pool.getGeometry(key)!!
        assertSame(glesPacked, glesEntryAgain.currentGlesPacked())
        pool.recordPackedHit()

        val filamentEntryAgain = pool.getGeometry(key)!!
        assertSame(fakeFilamentPacked, filamentEntryAgain.currentFilamentPacked())
        pool.recordPackedHit()

        // Trying getOrPutFaces again never re-invokes PrimVolume.build.
        pool.getOrPutFaces(key) {
            buildInvocations++
            error("Should not rebuild cached geometry")
        }
        assertEquals(1, buildInvocations)
        assertEquals(2L, pool.stats().packedHits)

        // Rigged attachment key also retains packed GLES buffers cleanly.
        val riggedKey = SharedGeometryKey.RiggedMesh(UUID.randomUUID(), "high_lod", maxBoneIndex = 31)
        val riggedFace = sampleTriangleFace()
        val riggedPacked = listOfNotNull(GlesGeometryBuilder.packRigged(riggedFace, maxBoneIndex = 31, isEs3 = true))
        pool.attachGlesPacked(riggedKey, listOf(riggedFace), riggedPacked)
        val retrievedRigged = pool.getGeometry(riggedKey)?.currentGlesPacked()
        assertNotNull(retrievedRigged)
        assertTrue(retrievedRigged!!.single().isRigged)

        pool.clear()
        assertEquals(0, pool.geometryCount)
        assertEquals(0L, pool.geometryPoolBytes)
    }

    @Test
    fun bothEnginesAndHostWireSharedRenderResourcePoolAcrossSwaps() {
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val probe = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt")
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gpuTex = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/GpuTextures.kt")
        val geometry = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Geometry.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val glesTex = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesTextureCache.kt")
        val glesGeom = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesGeometryCache.kt")

        assertTrue(
            "ViewerHost must own sharedRenderPool",
            host.contains("val sharedRenderPool = SharedRenderResourcePool()"),
        )
        assertTrue(
            "ViewerHost must trim sharedRenderPool on memory pressure",
            host.contains("sharedRenderPool.trimMemory(aggressive)"),
        )
        assertTrue("ViewerHost must clear sharedRenderPool on disconnect", host.contains("sharedRenderPool.clear()"))
        assertTrue(
            "WorldScreen must pass sharedRenderPool to RenderBackendProbe",
            worldScreen.contains("sharedResourcePool = host.sharedRenderPool"),
        )
        assertTrue(
            "RenderBackendProbe must forward sharedPool to both renderers",
            probe.contains("sharedPool = sharedResourcePool"),
        )

        assertTrue(
            "Filament WorldRenderer must accept SharedRenderResourcePool",
            filament.contains("SharedRenderResourcePool"),
        )
        assertTrue(
            "Filament WorldRenderer must release geometry after GPU upload",
            filament.contains("consumeGeometryAfterGpuUpload("),
        )
        assertTrue(
            "Filament GpuTextures must borrow top-down slabs from textureStagingPool",
            gpuTex.contains("sharedPool?.textureStagingPool"),
        )
        assertTrue(
            "Filament GpuTextures must recycle staging slabs via PixelBufferDescriptor callback",
            gpuTex.contains("stagingPool.release(buf)"),
        )
        assertTrue(
            "Filament GpuTextures must evict uploaded full-res textures",
            gpuTex.contains("consumeAfterGpuUpload(id)"),
        )
        assertFalse(
            "Filament GpuTextures must not retain permanent filamentTopDownLevel0 slabs",
            gpuTex.contains("attachFilamentTopDownLevel0"),
        )
        assertTrue(
            "Filament Geometry must expose uploadPacked for pooled slabs",
            geometry.contains("fun uploadPacked("),
        )

        assertTrue("GlesWorldRenderer must accept SharedRenderResourcePool", gles.contains("SharedRenderResourcePool"))
        assertTrue(
            "GlesWorldRenderer must release geometry after GPU upload",
            gles.contains("consumeGeometryAfterGpuUpload("),
        )
        assertTrue(
            "GlesTextureCache must share staging pool and decoded textures",
            glesTex.contains("sharedPool?.textureStagingPool"),
        )
        assertTrue(
            "GlesTextureCache must evict uploaded full-res textures",
            glesTex.contains("consumeAfterGpuUpload(id)"),
        )
        assertTrue(
            "GlesGeometryCache must expose uploadPacked for pooled slabs",
            glesGeom.contains("fun uploadPacked("),
        )

        val streamerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedTextureStreamer.kt")
        assertFalse(
            "SharedTextureStreamer must borrow top-down slabs from textureStagingPool without ByteBuffer.allocateDirect",
            streamerSrc.contains("ByteBuffer.allocateDirect"),
        )
    }

    @Test
    fun asyncTextureStreamingPrioritizesVisibleTexturesAheadOfPrefetchesAndStagesTopDownSlab() {
        val j2kFile =
            listOf(
                File("core/src/test/resources/j2k/rev5.j2k"),
                File("../core/src/test/resources/j2k/rev5.j2k"),
            ).firstOrNull { it.exists() }
                ?: error("Could not locate rev5.j2k fixture from ${File(".").absolutePath}")
        val j2kBytes = j2kFile.readBytes()

        val requestedUrls = Collections.synchronizedList(ArrayList<String>())
        val http =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    requestedUrls += url
                    return HttpResponse(200, j2kBytes)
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
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val fetcher = TextureFetcher(http, scope, { "https://sim.test/GetTexture" }, maxDimension = 128)
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 4L * 1024L * 1024L,
                maxGeometryPoolBytes = 1024L * 1024L,
            )
        try {
            val prefetchId = UUID.fromString("11111111-0000-0000-0000-000000000001")
            val worldNearId = UUID.fromString("22222222-0000-0000-0000-000000000002")
            val selfAvatarId = UUID.fromString("33333333-0000-0000-0000-000000000003")

            // Enqueue outer-frustum prefetch first, then near world, then self avatar.
            assertTrue(
                pool.prefetchTextureMipAsync(fetcher, prefetchId, targetMaxDimension = 32, prepareTopDownSlab = true),
            )
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = worldNearId,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 25f,
                    targetMaxDimension = 64,
                    highPriority = false,
                    prepareTopDownSlab = true,
                ),
            )
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = selfAvatarId,
                    priorityTier = PriorityTextureLoadQueue.TIER_SELF_AVATAR,
                    distanceSq = 1f,
                    targetMaxDimension = 128,
                    highPriority = true,
                    prepareTopDownSlab = true,
                ),
            )
            assertTrue(pool.stats().streamingQueued >= 3)

            // Dispatch step 1: cap maxDispatches = 1 to verify strict priority ordering (self avatar wins).
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 1, prepareTopDownSlab = true))
            assertEquals(TextureStreamState.STREAMING, pool.streamState(selfAvatarId))

            // Dispatch remaining streams (worldNear + prefetch).
            val more = pool.pumpAsyncStreams(fetcher, maxDispatches = 8, prepareTopDownSlab = true)
            assertTrue("Remaining queued textures should dispatch", more >= 2)

            // Wait up to 5s for async decode + off-thread top-down buffer prep to pool all 3.
            runBlocking {
                withTimeout(5_000L) {
                    while (
                        pool.peekTexture(selfAvatarId) == null ||
                        pool.peekTexture(worldNearId) == null ||
                        pool.peekTexture(prefetchId) == null ||
                        pool.stats().readyForGpuCount < 3
                    ) {
                        delay(15L)
                    }
                }
            }

            val selfEntry = pool.peekTexture(selfAvatarId)
            val nearEntry = pool.peekTexture(worldNearId)
            val preEntry = pool.peekTexture(prefetchId)
            assertNotNull("Self avatar texture must be pooled", selfEntry)
            assertNotNull("World near texture must be pooled", nearEntry)
            assertNotNull("Prefetch mip texture must be pooled", preEntry)
            assertFalse(selfEntry!!.data.isPreviewMip)
            assertFalse(nearEntry!!.data.isPreviewMip)
            assertTrue(preEntry!!.data.isPreviewMip)

            // Top-down flip slabs are borrowed transiently from textureStagingPool and recycled
            // strictly inside Filament's PixelBufferDescriptor completion callback.
            val desc = GpuTextures.createTopDownPixelBufferDescriptor(selfEntry.data, pool.textureStagingPool)
            assertEquals(
                "Borrowed slab must remain checked out until Filament callback runs",
                0,
                pool.textureStagingPool.pooledCount,
            )
            assertNotNull("PixelBufferDescriptor must carry a completion callback", desc.callback)
            desc.callback!!.run()
            assertEquals(
                "Slab must recycle into textureStagingPool on callback completion",
                1,
                pool.textureStagingPool.pooledCount,
            )

            // Drain strictly visible tiers first (<= TIER_WORLD_DISTANT); prefetch stays queued!
            val visibleUploadOrder = ArrayList<UUID>()
            val visibleDrained =
                pool.textureStreamer.drainReadyForGpu(
                    maxItems = 8,
                    maxPriorityTier = PriorityTextureLoadQueue.TIER_WORLD_DISTANT,
                    shouldContinue = { true },
                    consumer = { req, _ ->
                        visibleUploadOrder += req.id
                        true
                    },
                )
            assertEquals(2, visibleDrained)
            assertEquals(listOf(selfAvatarId, worldNearId), visibleUploadOrder)
            assertFalse("Prefetch must not preempt visible GPU drain", visibleUploadOrder.contains(prefetchId))
            assertEquals(1, pool.stats().readyForGpuCount)

            // Drain spare-budget prefetch tier afterwards.
            val prefetchOrder = ArrayList<UUID>()
            val preDrained =
                pool.textureStreamer.drainReadyForGpu(
                    maxItems = 4,
                    maxPriorityTier = PriorityTextureLoadQueue.TIER_PREVIEW_MIP,
                    shouldContinue = { true },
                    consumer = { req, _ ->
                        prefetchOrder += req.id
                        true
                    },
                )
            assertEquals(1, preDrained)
            assertEquals(listOf(prefetchId), prefetchOrder)
            assertTrue(pool.stats().asyncStreamsCompleted >= 2L)
            assertEquals(1L, pool.stats().asyncPrefetchesCompleted)
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun bothBackendsUploadVisibleTexturesBeforeDrawCalls() {
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gpuTex = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/GpuTextures.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val glesTex = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesTextureCache.kt")
        val glesEnv = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        val preloadCoordinator =
            readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedPredictivePreloadCoordinator.kt")

        // Filament backend async stream & pre-draw upload wiring
        assertTrue(
            "GpuTextures must pump async streams on beginFrame",
            gpuTex.contains("pumpAsyncStreams(fetcher, prepareTopDownSlab = true)"),
        )
        assertTrue(
            "GpuTextures must route enqueuePriority to shared async streamer",
            gpuTex.contains("requestTextureAsync("),
        )
        assertTrue("GpuTextures must expose spare-budget prefetch warmer", gpuTex.contains("fun warmReadyPrefetches("))
        assertTrue("WorldRenderer must wire shared pool texture-ready callback", filament.contains("onTexturePooled"))
        assertTrue(
            "WorldRenderer must delegate predictive preload to SharedPredictivePreloadCoordinator",
            filament.contains("SharedPredictivePreloadCoordinator("),
        )
        assertTrue(
            "SharedPredictivePreloadCoordinator must prefetch mips via shared streamer",
            preloadCoordinator.contains("prefetchTextureMipAsync("),
        )

        // GLES backend async stream & pre-draw upload ordering before glDrawElements
        assertTrue(
            "GlesTextureCache must pump async streams on beginFrame",
            glesTex.contains("pumpAsyncStreams(fetcher, prepareTopDownSlab = false)"),
        )
        assertTrue(
            "GlesTextureCache must route enqueuePriority to shared async streamer",
            glesTex.contains("requestTextureAsync("),
        )
        assertTrue(
            "GlesTextureCache must expose drainPriorityQueueAndCollectUploaded",
            glesTex.contains("fun drainPriorityQueueAndCollectUploaded("),
        )
        assertTrue(
            "GlesTextureCache must expose spare-budget prefetch warmer",
            glesTex.contains("fun warmReadyPrefetches("),
        )

        val drainPreIdx = gles.indexOf("val preUploaded = tex.drainPriorityQueueAndCollectUploaded")
        val rebuildIdx = gles.indexOf("val buckets = retainedDrawCache.getOrRebuild")
        val drawCallIdx = gles.indexOf("renderWorldViewport(", rebuildIdx)
        assertTrue(
            "GLES must drain ready visible textures before retainedDrawCache.getOrRebuild",
            drainPreIdx in 1 until rebuildIdx,
        )
        assertTrue(
            "GLES must rebuild draw list with uploaded textures before renderWorldViewport",
            rebuildIdx in 1 until drawCallIdx,
        )
        assertTrue(
            "GLES must trigger predictive mip prefetching in syncSceneObjects",
            gles.contains("runPredictiveTexturePreload("),
        )
        assertTrue(
            "GLES must delegate predictive preload to SharedPredictivePreloadCoordinator",
            gles.contains("SharedPredictivePreloadCoordinator("),
        )
        assertTrue(
            "GLES must clear texture callback on destroy",
            gles.contains("sharedPool.textureStreamer.onTexturePooled === sharedTexturePooledListener"),
        )

        val particlePreIdx = glesEnv.indexOf("// Pre-upload particle textures")
        val particleDrawIdx = glesEnv.indexOf("GLES20.glDrawElements(GLES20.GL_TRIANGLES, batchCount * 6")
        assertTrue(
            "GLES particle pass must upload textures before glDrawElements",
            particlePreIdx in 1 until particleDrawIdx,
        )

        val hudPreIdx = glesEnv.indexOf("// Pre-upload HUD textures")
        val hudClearIdx = glesEnv.indexOf("GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)")
        assertTrue("GLES HUD pass must pre-upload HUD textures before drawing", hudPreIdx in 1 until hudClearIdx)
    }

    @Test
    fun uploading200TexturesAnd250StaticMeshesRetainsUnder24MiBInSharedPool() {
        val pool = SharedRenderResourcePool()
        pool.updateVramBudgetMb(512)

        // 1. Upload 200 512x512 RGBA8 textures (200 MiB raw) via staged top-down flips + post-upload eviction.
        val reusablePixels = ByteArray(512 * 512 * 4) { 0x5A }
        for (i in 0 until 200) {
            val id = UUID(0x1000L, i.toLong())
            val tex =
                TextureData(
                    width = 512,
                    height = 512,
                    hasAlpha = false,
                    levels = listOf(reusablePixels),
                    isFullyTransparent = false,
                    isPreviewMip = false,
                )
            pool.putTexture(id, tex)
            val descriptor = GpuTextures.createTopDownPixelBufferDescriptor(tex, pool.textureStagingPool)
            // Simulate Filament completing async GPU upload and firing the release runnable.
            descriptor.callback!!.run()
            assertTrue(pool.consumeAfterGpuUpload(id))
        }

        // 2. Upload 250 static 8,000-vertex meshes and evict CPU + packed slabs after GPU upload.
        val vertexCount = 8_000
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)
        val uvs = FloatArray(vertexCount * 2)
        val indices = IntArray(vertexCount * 3) { it % vertexCount }
        val staticFace =
            MeshFace(
                faceIndex = 0,
                positions = positions,
                normals = normals,
                uvs = uvs,
                indices = indices,
            )
        for (i in 0 until 250) {
            val key = SharedGeometryKey.Mesh(UUID(0x2000L, i.toLong()), "high_lod", mirrorMask = 0)
            val packed = listOfNotNull(GlesGeometryBuilder.packStatic(staticFace, isEs3 = true))
            pool.putGeometry(key, listOf(staticFace), glesPacked = packed)
            assertTrue(pool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = false))
        }

        val totalRetainedBytes =
            pool.texturePoolBytes +
                pool.geometryPoolBytes +
                pool.textureStagingPool.pooledBytes +
                pool.geometryScratchPool.pooledBytes
        assertEquals(0, pool.textureCount)
        assertEquals(0L, pool.texturePoolBytes)
        assertEquals(0, pool.geometryCount)
        assertEquals(0L, pool.geometryPoolBytes)
        assertEquals(
            "200 sequential 1 MiB uploads should recycle the same 1 MiB slab 199 times",
            199L,
            pool.textureStagingPool.hitCount,
        )
        assertTrue(
            "Steady-state retained RAM ($totalRetainedBytes bytes) must be < 24 MiB",
            totalRetainedBytes < 24L * 1024L * 1024L,
        )
    }

    @Test
    fun riggedGeometryRetentionDropsPackedSlabsAndCapsCpuFacesAt24MiB() {
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 64L * 1024L * 1024L,
                maxGeometryPoolBytes = 128L * 1024L * 1024L,
                maxRiggedGeometryPoolBytes = 24L * 1024L * 1024L,
            )

        // Each face is ~6 MiB of CPU arrays (positions + normals + uvs + indices + skinJoints + skinWeights).
        val n = 80_000
        val bigRiggedFace =
            MeshFace(
                faceIndex = 0,
                positions = FloatArray(n * 3),
                normals = FloatArray(n * 3),
                uvs = FloatArray(n * 2),
                indices = IntArray(n * 3) { it % n },
                skinJoints = IntArray(n * 4),
                skinWeights = FloatArray(n * 4) { 0.25f },
            )
        val keys = (0 until 6).map { SharedGeometryKey.RiggedMesh(UUID(0x3000L, it.toLong()), "high_lod", 31) }
        for (key in keys) {
            val packed = listOfNotNull(GlesGeometryBuilder.packRigged(bigRiggedFace, maxBoneIndex = 31, isEs3 = true))
            pool.putGeometry(key, listOf(bigRiggedFace), glesPacked = packed)
            assertTrue(pool.consumeGeometryAfterGpuUpload(key, keepCpuFacesForSkinning = true))
            val retained = pool.getGeometry(key)
            assertNotNull("Most recent rigged CPU face should be kept for CPU fallback skinning", retained)
            assertNull("Duplicate packed GLES slab must be released after GPU upload", retained!!.currentGlesPacked())
            assertNull(
                "Duplicate packed Filament slab must be released after GPU upload",
                retained.currentFilamentPacked(),
            )
        }

        assertTrue(
            "Retained rigged CPU MeshFace bytes (${pool.geometryPoolBytes}) must stay <= 24 MiB",
            pool.geometryPoolBytes <= SharedRenderResourcePool.DEFAULT_MAX_RIGGED_GEOMETRY_POOL_BYTES,
        )

        // Verify backend swap pin retains both packed slabs and CPU faces across swaps.
        val pinnedKey = SharedGeometryKey.Mesh(UUID(0x4000L, 1L), "high_lod", 0)
        val triFace = sampleTriangleFace()
        val triPacked = listOfNotNull(GlesGeometryBuilder.packStatic(triFace, isEs3 = true))
        pool.beginBackendSwapPin()
        pool.putGeometry(pinnedKey, listOf(triFace), glesPacked = triPacked)
        assertFalse(pool.consumeGeometryAfterGpuUpload(pinnedKey, keepCpuFacesForSkinning = false))
        assertNotNull(pool.getGeometry(pinnedKey)?.currentGlesPacked())
        pool.endBackendSwapPin()
        assertTrue(pool.consumeGeometryAfterGpuUpload(pinnedKey, keepCpuFacesForSkinning = false))
        assertNull(pool.getGeometry(pinnedKey))
    }

    @Test
    fun readyForGpuQueueEnforces32MiBCapByEvictingLowestPriorityUnreadTextures() {
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 64L * 1024L * 1024L,
                maxGeometryPoolBytes = 1024L * 1024L,
            )
        // Use a small cap (4 KiB) to verify byte-cap eviction deterministically in milliseconds.
        pool.textureStreamer.maxReadyForGpuBytes = 4096L

        val lowPrioA = UUID.fromString("00000010-0000-0000-0000-000000000001")
        val lowPrioB = UUID.fromString("00000010-0000-0000-0000-000000000002")
        val highPrio = UUID.fromString("00000010-0000-0000-0000-000000000003")

        // Each 24x24 RGBA8 texture is 2304 + 128 = 2432 bytes (> half of 4096).
        pool.putTexture(lowPrioA, sampleTexture(24, 1))
        pool.enqueueReadyForGpuIfPooled(lowPrioA, PriorityTextureLoadQueue.TIER_PREVIEW_MIP, 100f, highPriority = false)
        assertEquals(2432L, pool.textureStreamer.readyForGpuBytes)

        pool.putTexture(lowPrioB, sampleTexture(24, 2))
        pool.enqueueReadyForGpuIfPooled(
            lowPrioB,
            PriorityTextureLoadQueue.TIER_WORLD_DISTANT,
            50f,
            highPriority = false,
        )
        assertTrue(
            "Unread readyForGpuBytes (${pool.textureStreamer.readyForGpuBytes}) must stay <= cap",
            pool.textureStreamer.readyForGpuBytes <= 4096L,
        )
        assertNull("Lowest-priority unread texture must be evicted from pool", pool.peekTexture(lowPrioA))
        assertNotNull("Higher-priority unread texture must remain queued", pool.peekTexture(lowPrioB))

        pool.putTexture(highPrio, sampleTexture(24, 3))
        pool.enqueueReadyForGpuIfPooled(highPrio, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f, highPriority = true)
        assertTrue(pool.textureStreamer.readyForGpuBytes <= 4096L)
        assertNull("Lower-priority unread texture must be evicted for self avatar", pool.peekTexture(lowPrioB))
        assertNotNull("Self avatar texture must stay queued", pool.peekTexture(highPrio))

        // Draining the queue drops readyForGpuBytes back to 0.
        assertNotNull(pool.textureStreamer.pollNextReadyForGpu())
        assertEquals(0L, pool.textureStreamer.readyForGpuBytes)
        pool.shutdown()
    }

    @Test
    fun `effective VRAM budget is capped by heap size`() {
        // Issues #44/#50/#37: 256 MB budget on a 256 MB heap is an OOM by construction.
        val mb = 1024L * 1024L
        assertEquals(
            102,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(256, 256 * mb),
        )
        assertEquals(
            256,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(256, 1024 * mb),
        )
        assertEquals(
            64,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(64, 128 * mb),
        )
        assertEquals(
            1024,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(4096, 8192 * mb),
        )
    }
}
