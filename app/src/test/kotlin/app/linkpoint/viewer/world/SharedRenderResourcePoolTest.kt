package app.linkpoint.viewer.world

import app.linkpoint.core.TestSignal
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.shared.DeviceMemoryProfile
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.RenderMemoryBudget
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureStreamer
import app.linkpoint.viewer.world.shared.TextureStreamState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
        val pooledSignal = TestSignal()
        pool.textureStreamer.onTexturePooled = { _, _ -> pooledSignal.signal() }
        try {
            val prefetchId = UUID.fromString("11111111-0000-0000-0000-000000000001")
            val worldNearId = UUID.fromString("22222222-0000-0000-0000-000000000002")
            val selfAvatarId = UUID.fromString("33333333-0000-0000-0000-000000000003")

            // Enqueue outer-frustum prefetch first, then near world, then self avatar.
            assertTrue(
                pool.prefetchTextureMipAsync(fetcher, prefetchId, targetMaxDimension = 32),
            )
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = worldNearId,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 25f,
                    targetMaxDimension = 64,
                    highPriority = false,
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
                ),
            )
            assertTrue(pool.stats().streamingQueued >= 3)

            // Dispatch step 1: cap maxDispatches = 1 to verify strict priority ordering (self avatar wins).
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 1))
            assertEquals(TextureStreamState.STREAMING, pool.streamState(selfAvatarId))

            // Dispatch remaining streams (worldNear + prefetch).
            val more = pool.pumpAsyncStreams(fetcher, maxDispatches = 8)
            assertTrue("Remaining queued textures should dispatch", more >= 2)

            // Wait up to 5s for async decode + off-thread top-down buffer prep to pool all 3.
            pooledSignal.awaitConditionBlocking(
                timeoutMs = 5_000L,
                what = "async texture pool completion for all 3 priorities",
            ) {
                pool.peekTexture(selfAvatarId) != null &&
                    pool.peekTexture(worldNearId) != null &&
                    pool.peekTexture(prefetchId) != null &&
                    pool.stats().readyForGpuCount >= 3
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
            gpuTex.contains("pumpAsyncStreams(fetcher)"),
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
            glesTex.contains("pumpAsyncStreams(fetcher)"),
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

        // The particle draw now goes through the packer's dispatch sink,
        // whose drawParticleBatch issues the glDrawElements call.
        assertTrue(
            "GLES particle pass must upload textures before glDrawElements",
            Regex(
                "// Pre-upload particle textures[\\s\\S]*?" +
                    "packer\\.dispatch\\(data, particleDrawSink\\)",
            ).containsMatchIn(glesEnv) &&
                glesEnv.contains(
                    "GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indexByteOffset)",
                ),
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

    @Test
    fun `onMaxTextureDimensionChanged purges mismatched pooled textures on cap lower and raise`() {
        val pool = SharedRenderResourcePool()
        val id128 = UUID.randomUUID()
        val id512 = UUID.randomUUID()
        val id1024 = UUID.randomUUID()

        val _ = pool.putTexture(id128, sampleTexture(128, 1))
        val _ = pool.putTexture(id512, sampleTexture(512, 2))
        val _ = pool.putTexture(id1024, sampleTexture(1024, 3))

        // Lowering cap from 1024 -> 256 evicts 512px and 1024px entries while keeping 128px.
        val purgedOnLower = pool.onMaxTextureDimensionChanged(previousMaxDimension = 1024, newMaxDimension = 256)
        assertEquals(2, purgedOnLower)
        assertNotNull(pool.peekTexture(id128))
        assertNull(pool.peekTexture(id512))
        assertNull(pool.peekTexture(id1024))

        // Raising cap from 256 -> 1024 evicts under-capped 128px entry so it can upgrade cleanly.
        val purgedOnRaise = pool.onMaxTextureDimensionChanged(previousMaxDimension = 256, newMaxDimension = 1024)
        assertEquals(1, purgedOnRaise)
        assertNull(pool.peekTexture(id128))
        pool.shutdown()
    }

    @Test
    fun `effective VRAM budget enforces physical RAM caps on 2 GB to 4 GB and low-RAM devices even with large heap`() {
        val mb = 1024L * 1024L
        val gib = 1024L * mb
        // Simulate android:largeHeap="true" granting a 1024 MB Java heap.
        val largeHeap = 1024L * mb

        // 2 GB + isLowRamDevice caps at 96 MB
        assertEquals(
            96,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 512, maxHeapBytes = largeHeap, totalMemBytes = 2 * gib, isLowRamDevice = true),
        )

        // 4 GB + isLowRamDevice caps at 128 MB
        assertEquals(
            128,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 512, maxHeapBytes = largeHeap, totalMemBytes = 4 * gib, isLowRamDevice = true),
        )

        // 2 GB physical RAM caps at 128 MB
        assertEquals(
            128,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 256, maxHeapBytes = largeHeap, totalMemBytes = 2 * gib, isLowRamDevice = false),
        )

        // 3 GB physical RAM caps at 192 MB
        assertEquals(
            192,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 256, maxHeapBytes = largeHeap, totalMemBytes = 3 * gib, isLowRamDevice = false),
        )

        // 4 GB physical RAM caps at 256 MB
        assertEquals(
            256,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 512, maxHeapBytes = largeHeap, totalMemBytes = 4 * gib, isLowRamDevice = false),
        )

        // 6 GB physical RAM caps at 768 MB (allows High 512 MB, caps Ultra 1024 MB to 768 MB)
        assertEquals(
            512,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 512, maxHeapBytes = largeHeap, totalMemBytes = 6 * gib, isLowRamDevice = false),
        )
        assertEquals(
            768,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 1024, maxHeapBytes = largeHeap, totalMemBytes = 6 * gib, isLowRamDevice = false),
        )

        // 8 GB physical RAM allows full High (512 MB) and Ultra (1024 MB) budgets
        assertEquals(
            512,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 512, maxHeapBytes = largeHeap, totalMemBytes = 8 * gib, isLowRamDevice = false),
        )
        assertEquals(
            1024,
            app.linkpoint.viewer.world.shared
                .effectiveVramBudgetMb(requestedMb = 1024, maxHeapBytes = largeHeap, totalMemBytes = 8 * gib, isLowRamDevice = false),
        )
    }

    @Test
    fun sharedGeometryKeysIsolatePrimDetailAndSculptGridSizeWithoutCollisions() {
        val pool = SharedRenderResourcePool(maxGeometryPoolBytes = 4L * 1024L * 1024L)
        val params = PrimParams(profileCurve = 0)
        val primDefault = SharedGeometryKey.Prim(params, mirrorMask = 0)
        val prim24 = SharedGeometryKey.Prim(params, mirrorMask = 0, detail = 24)
        val prim16 = SharedGeometryKey.Prim(params, mirrorMask = 0, detail = 16)
        val prim6 = SharedGeometryKey.Prim(params, mirrorMask = 0, detail = 6)

        assertEquals(primDefault, prim24)
        assertTrue(prim24 != prim16)
        assertTrue(prim16 != prim6)

        val faces24 = PrimVolume.build(params, detail = 24).faces
        val faces6 = PrimVolume.build(params, detail = 6).faces
        pool.putGeometry(prim24, faces24)
        pool.putGeometry(prim6, faces6)

        assertEquals(faces24.sumOf { it.indices.size }, pool.getGeometry(primDefault)!!.faces.sumOf { it.indices.size })
        assertEquals(faces6.sumOf { it.indices.size }, pool.getGeometry(prim6)!!.faces.sumOf { it.indices.size })
        assertNull(pool.getGeometry(prim16))

        val sculptId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val sculptDefault = SharedGeometryKey.Sculpt(sculptId, type = 1, mirrorMask = 0)
        val sculpt32 = SharedGeometryKey.Sculpt(sculptId, type = 1, mirrorMask = 0, gridSize = 32)
        val sculpt8 = SharedGeometryKey.Sculpt(sculptId, type = 1, mirrorMask = 0, gridSize = 8)
        assertEquals(sculptDefault, sculpt32)
        assertTrue(sculpt32 != sculpt8)

        val faceA = listOf(sampleTriangleFace(faceIndex = 0))
        val faceB = listOf(sampleTriangleFace(faceIndex = 1))
        pool.putGeometry(sculpt32, faceA)
        pool.putGeometry(sculpt8, faceB)
        assertEquals(0, pool.getGeometry(sculptDefault)!!.faces.single().faceIndex)
        assertEquals(1, pool.getGeometry(sculpt8)!!.faces.single().faceIndex)
        pool.shutdown()
    }

    @Test
    fun `updateVramBudgetMb and applyBudgetProfile resize maxReadyForGpuBytes below 32 MiB and trim excess ready entries`() {
        val mib = 1024L * 1024L
        val gib = 1024L * mib
        val pool = SharedRenderResourcePool(maxTexturePoolBytes = 64L * mib)
        try {
            assertEquals(SharedTextureStreamer.DEFAULT_MAX_READY_FOR_GPU_BYTES, pool.textureStreamer.maxReadyForGpuBytes)

            // Queue 12 MiB of ready textures (3 x 1024x1024 RGBA8 = ~4 MiB each).
            val ids = (1L..3L).map { UUID(42L, it) }
            for ((index, id) in ids.withIndex()) {
                val _ = pool.putTexture(id, sampleTexture(1024, (index + 1).toByte()))
                val _ = pool.enqueueReadyForGpuIfPooled(
                    id = id,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR + (index % 2),
                    distanceSq = (index + 1) * 10f,
                    highPriority = false,
                )
            }
            assertTrue("readyForGpuBytes must exceed 10 MiB before shrink", pool.textureStreamer.readyForGpuBytes > 10L * mib)

            // Shrink via updateVramBudgetMb using a constrained 192 MiB / 3 GB profile.
            pool.updateVramBudgetMb(
                vramBudgetMb = 256,
                memoryProfile = DeviceMemoryProfile(
                    totalPhysicalRamBytes = 3L * gib,
                    isLowRamDevice = false,
                    maxJavaHeapBytes = 192L * mib,
                ),
            )
            val expectedCapFromBudget = minOf(
                SharedTextureStreamer.DEFAULT_MAX_READY_FOR_GPU_BYTES,
                pool.maxTexturePoolBytes / 2L,
            )
            assertTrue(
                "maxReadyForGpuBytes (${pool.textureStreamer.maxReadyForGpuBytes}) must drop below 32 MiB",
                pool.textureStreamer.maxReadyForGpuBytes < SharedTextureStreamer.DEFAULT_MAX_READY_FOR_GPU_BYTES,
            )
            assertEquals(expectedCapFromBudget, pool.textureStreamer.maxReadyForGpuBytes)
            assertTrue(
                "readyForGpuBytes (${pool.textureStreamer.readyForGpuBytes}) must be trimmed <= cap (${pool.textureStreamer.maxReadyForGpuBytes})",
                pool.textureStreamer.readyForGpuBytes <= pool.textureStreamer.maxReadyForGpuBytes,
            )

            // Shrink further via applyBudgetProfile on a 128 MiB / 2 GB profile.
            val smallerProfile = MemoryBudgetProfile.forDevice(
                maxHeapBytes = 128L * mib,
                totalDeviceRamBytes = 2L * gib,
                vramBudgetMb = 64,
                isLowRamDevice = true,
            )
            pool.applyBudgetProfile(smallerProfile)
            assertEquals(
                minOf(SharedTextureStreamer.DEFAULT_MAX_READY_FOR_GPU_BYTES, pool.maxTexturePoolBytes / 2L),
                pool.textureStreamer.maxReadyForGpuBytes,
            )
            assertTrue(pool.textureStreamer.readyForGpuBytes <= pool.textureStreamer.maxReadyForGpuBytes)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `pool evictions via putTexture applyBudgetProfile and trimMemory keep readyForGpuBytes accurate and unblock pumpAsyncStreams`() {
        val mib = 1024L * 1024L
        // 32x32 RGBA8 texture = 4096 + 128 = 4224 bytes.
        val texBytes = 32 * 32 * 4 + 128L
        val pool = SharedRenderResourcePool(maxTexturePoolBytes = texBytes * 2L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Allow both textures in readyForGpuQueue so putTexture eviction is exercised.
            pool.textureStreamer.maxReadyForGpuBytes = texBytes * 2L

            val id1 = UUID(55L, 1L)
            val id2 = UUID(55L, 2L)
            val id3 = UUID(55L, 3L)

            val _ = pool.putTexture(id1, sampleTexture(32, 1))
            val _ = pool.enqueueReadyForGpuIfPooled(id1, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 1f)
            val _ = pool.putTexture(id2, sampleTexture(32, 2))
            val _ = pool.enqueueReadyForGpuIfPooled(id2, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 2f)
            assertEquals(texBytes * 2L, pool.textureStreamer.readyForGpuBytes)

            // At cap: pumpAsyncStreams is currently paused.
            val dummyHttp = object : Http {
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
            val fetcher = TextureFetcher(dummyHttp, scope, { "http://sim.test/GetTexture" })
            val queuedId = UUID(55L, 99L)
            val _ = pool.requestTextureAsync(fetcher, queuedId, PriorityTextureLoadQueue.TIER_SELF_AVATAR, 1f)
            assertEquals(0, pool.pumpAsyncStreams(fetcher, maxDispatches = 4))

            // 1. putTexture evicts id1 from pool -> readyForGpuBytes drops by texBytes (no stall).
            val _ = pool.putTexture(id3, sampleTexture(32, 3))
            assertNull("id1 must be evicted by putTexture", pool.peekTexture(id1))
            assertEquals(texBytes, pool.textureStreamer.readyForGpuBytes)

            // Now readyForGpuBytes < maxReadyForGpuBytes, so pumpAsyncStreams resumes dispatching.
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 4))

            // 2. Non-aggressive trimMemory halves pool budget -> evicts id2 and drops readyForGpuBytes to 0.
            pool.trimMemory(aggressive = false)
            assertNull("id2 must be evicted by non-aggressive trimMemory", pool.peekTexture(id2))
            assertEquals(0L, pool.textureStreamer.readyForGpuBytes)

            // 3. applyBudgetProfile shrink evicts pooled textures and updates readyForGpuBytes to exact remaining sum.
            val bigPool = SharedRenderResourcePool(maxTexturePoolBytes = 64L * mib)
            try {
                val bigA = UUID(56L, 1L)
                val bigB = UUID(56L, 2L)
                val _ = bigPool.putTexture(bigA, sampleTexture(1024, 10))
                val _ = bigPool.enqueueReadyForGpuIfPooled(bigA, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 1f)
                val _ = bigPool.putTexture(bigB, sampleTexture(1024, 11))
                val _ = bigPool.enqueueReadyForGpuIfPooled(bigB, PriorityTextureLoadQueue.TIER_WORLD_NEAR, 2f)
                val shrinkProfile = MemoryBudgetProfile.forDevice(
                    maxHeapBytes = 128L * mib,
                    totalDeviceRamBytes = 2L * 1024L * mib,
                    vramBudgetMb = 64,
                    isLowRamDevice = true,
                )
                bigPool.applyBudgetProfile(shrinkProfile)
                var remainingBytes = 0L
                while (true) {
                    val req = bigPool.textureStreamer.pollNextReadyForGpu() ?: break
                    val entry = bigPool.peekTexture(req.id)
                    assertNotNull("Every remaining ready queue entry must still be present in pool", entry)
                    remainingBytes += entry!!.totalBytes
                }
                assertEquals(0L, bigPool.textureStreamer.readyForGpuBytes)
                assertTrue(remainingBytes <= bigPool.textureStreamer.maxReadyForGpuBytes)
            } finally {
                bigPool.shutdown()
            }
        } finally {
            pool.shutdown()
            scope.cancel()
        }
    }

    private class ManualExecutorService : AbstractExecutorService() {
        private val tasks = ConcurrentLinkedQueue<Runnable>()
        private val shutdownFlag = AtomicBoolean(false)
        val taskSubmitted = TestSignal()

        val pendingCount: Int
            get() = tasks.size

        override fun execute(command: Runnable) {
            if (!shutdownFlag.get()) {
                val _ = tasks.add(command)
                taskSubmitted.signal()
            }
        }

        fun runAll(): Int {
            var count = 0
            while (true) {
                val next = tasks.poll() ?: break
                next.run()
                count++
            }
            return count
        }

        override fun shutdown() {
            shutdownFlag.set(true)
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdownFlag.set(true)
            val drained = ArrayList<Runnable>()
            while (true) {
                val next = tasks.poll() ?: break
                drained += next
            }
            return drained
        }

        override fun isShutdown(): Boolean = shutdownFlag.get()

        override fun isTerminated(): Boolean = shutdownFlag.get() && tasks.isEmpty()

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated
    }

    private fun loadRev5J2kFixture(): ByteArray {
        val j2kFile =
            listOf(
                File("core/src/test/resources/j2k/rev5.j2k"),
                File("../core/src/test/resources/j2k/rev5.j2k"),
            ).firstOrNull { it.exists() }
                ?: error("Could not locate rev5.j2k fixture from ${File(".").absolutePath}")
        return j2kFile.readBytes()
    }

    @Test
    fun staleDecodedReadyWorkerTaskIsDroppedAfterPoolClearAndStreamerClear() {
        val j2kBytes = loadRev5J2kFixture()
        val http =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, j2kBytes)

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
        val manualExecutor = ManualExecutorService()
        val pool =
            SharedRenderResourcePool(
                maxTexturePoolBytes = 4L * 1024L * 1024L,
                maxGeometryPoolBytes = 1024L * 1024L,
                streamerWorkerExecutor = manualExecutor,
            )
        val pooledCallbacks = AtomicInteger(0)
        pool.textureStreamer.onTexturePooled = { _, _ ->
            val _ = pooledCallbacks.incrementAndGet()
        }
        try {
            // Case 1: pool.clear() fences queued onDecodedReady worker task.
            val idA = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001")
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = idA,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 4f,
                    targetMaxDimension = 128,
                    highPriority = false,
                ),
            )
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 4))
            manualExecutor.taskSubmitted.awaitConditionBlocking(
                timeoutMs = 5_000L,
                what = "manual executor task queued before pool.clear()",
            ) { manualExecutor.pendingCount > 0 }
            val epochBeforeClear = pool.currentTextureEpoch()
            pool.clear()
            assertTrue("pool.clear() must advance texture epoch", pool.currentTextureEpoch() > epochBeforeClear)

            val ranAfterPoolClear = manualExecutor.runAll()
            assertTrue("Expected queued worker task to run", ranAfterPoolClear >= 1)
            assertNull("Stale decoded texture must not enter textureLru", pool.peekTexture(idA))
            assertEquals(0, pool.stats().readyForGpuCount)
            assertEquals(0L, pool.stats().asyncStreamsCompleted)
            assertEquals(0, pooledCallbacks.get())
            assertNotNull("Stale worker task must not release fetcher entry", fetcher.peek(idA))

            // Case 2: direct textureStreamer.clear() also fences queued worker tasks.
            val idB = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002")
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = idB,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 4f,
                    targetMaxDimension = 128,
                    highPriority = false,
                ),
            )
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 4))
            manualExecutor.taskSubmitted.awaitConditionBlocking(
                timeoutMs = 5_000L,
                what = "manual executor task queued before textureStreamer.clear()",
            ) { manualExecutor.pendingCount > 0 }
            pool.textureStreamer.clear()
            assertTrue(manualExecutor.runAll() >= 1)
            assertNull("Direct textureStreamer.clear() must fence stale pool writes", pool.peekTexture(idB))
            assertEquals(0, pool.stats().readyForGpuCount)
            assertEquals(0, pooledCallbacks.get())

            // Case 3: aggressive trimMemory(true) also fences queued worker tasks.
            val idC = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000003")
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcher,
                    id = idC,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 4f,
                    targetMaxDimension = 128,
                    highPriority = false,
                ),
            )
            assertEquals(1, pool.pumpAsyncStreams(fetcher, maxDispatches = 4))
            manualExecutor.taskSubmitted.awaitConditionBlocking(
                timeoutMs = 5_000L,
                what = "manual executor task queued before trimMemory(aggressive = true)",
            ) { manualExecutor.pendingCount > 0 }
            pool.trimMemory(aggressive = true)
            assertTrue(manualExecutor.runAll() >= 1)
            assertNull("trimMemory(aggressive = true) must fence stale pool writes", pool.peekTexture(idC))
            assertEquals(0, pool.stats().readyForGpuCount)
            assertEquals(0, pooledCallbacks.get())
        } finally {
            pool.shutdown()
            manualExecutor.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun lateStreamFailedCallbackFromPriorGridDoesNotCorruptReEnqueuedUuid() {
        val gateA = CompletableDeferred<HttpResponse>()
        val gateB = CompletableDeferred<HttpResponse>()
        val httpA =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = gateA.await()

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
        val httpB =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = gateB.await()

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
        val fetcherA = TextureFetcher(httpA, scope, { "https://grid-a.test/GetTexture" }, maxDimension = 128)
        val fetcherB = TextureFetcher(httpB, scope, { "https://grid-b.test/GetTexture" }, maxDimension = 128)
        val pool = SharedRenderResourcePool(maxTexturePoolBytes = 4L * 1024L * 1024L)
        try {
            val sharedId = UUID.fromString("cccccccc-0000-0000-0000-000000000001")

            // Grid A dispatches an in-flight download for sharedId.
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcherA,
                    id = sharedId,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 10f,
                    targetMaxDimension = 128,
                    highPriority = false,
                ),
            )
            assertEquals(1, pool.pumpAsyncStreams(fetcherA, maxDispatches = 4))
            assertEquals(TextureStreamState.STREAMING, pool.streamState(sharedId))

            // Grid switch clears the shared pool, then Grid B re-enqueues the same UUID.
            pool.clear()
            assertNull(
                pool.requestTextureAsync(
                    fetcher = fetcherB,
                    id = sharedId,
                    priorityTier = PriorityTextureLoadQueue.TIER_WORLD_NEAR,
                    distanceSq = 5f,
                    targetMaxDimension = 128,
                    highPriority = false,
                ),
            )
            assertEquals(TextureStreamState.QUEUED, pool.streamState(sharedId))

            // Late TextureFetcher.clear() on Grid A cancels the prior deferred and fires onFailed.
            fetcherA.clear()
            runBlocking { delay(50L) }

            assertEquals(
                "Late cancellation from Grid A must not mark Grid B's track as FAILED",
                TextureStreamState.QUEUED,
                pool.streamState(sharedId),
            )
            assertEquals(
                "Late cancellation from Grid A must not increment failedStreams",
                0L,
                pool.stats().failedStreams,
            )

            // Grid B can proceed to STREAMING cleanly.
            assertEquals(1, pool.pumpAsyncStreams(fetcherB, maxDispatches = 4))
            assertEquals(TextureStreamState.STREAMING, pool.streamState(sharedId))
            assertEquals(0L, pool.stats().failedStreams)
        } finally {
            fetcherA.clear()
            fetcherB.clear()
            pool.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun concurrentClearAndPutTextureIfEpochMatchesNeverLeaksStaleEntry() {
        val pool = SharedRenderResourcePool(maxTexturePoolBytes = 4L * 1024L * 1024L)
        val sharedId = UUID.fromString("dddddddd-0000-0000-0000-000000000001")
        val staleTex = sampleTexture(dim = 16, fill = 0x42, preview = false)
        val writerCount = 4
        val executor = Executors.newFixedThreadPool(writerCount + 1)
        try {
            repeat(200) {
                val priorEpoch = pool.currentTextureEpoch()
                val barrier = CyclicBarrier(writerCount + 1)
                val futures = ArrayList<java.util.concurrent.Future<*>>(writerCount + 1)

                repeat(writerCount) {
                    futures += executor.submit {
                        val _ = barrier.await(5, TimeUnit.SECONDS)
                        repeat(20) {
                            val _ = pool.putTextureIfEpochMatches(sharedId, staleTex, priorEpoch)
                        }
                    }
                }
                futures += executor.submit {
                    val _ = barrier.await(5, TimeUnit.SECONDS)
                    pool.clear()
                }
                for (f in futures) {
                    val _ = f.get(10, TimeUnit.SECONDS)
                }

                assertTrue("clear() must advance texture epoch", pool.currentTextureEpoch() > priorEpoch)
                assertNull("No stale entry from prior epoch may remain in textureLru after clear()", pool.peekTexture(sharedId))
                assertEquals(0, pool.textureCount)
                assertEquals(0L, pool.texturePoolBytes)
            }
        } finally {
            val _ = executor.shutdownNow()
            pool.shutdown()
        }
    }
}
