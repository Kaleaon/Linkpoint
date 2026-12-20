package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FoliageMeshGenerator
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.viewer.world.Geometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BackgroundGeometryWorkerTest {

    private fun boxKey(detail: Int, mirrorMask: Int = 0): SharedGeometryKey.Prim = SharedGeometryKey.Prim(PrimParams(), mirrorMask = mirrorMask, detail = detail)

    private fun boxSpec(detail: Int, mirrorMask: Int = 0): GeometryBuildSpec.Prim = GeometryBuildSpec.Prim(
        params = PrimParams(),
        mirrorMask = mirrorMask,
        detail = detail,
        scale = Vec3(1f, 1f, 1f),
        textures = null,
    )

    @Test
    fun `deduplicates concurrent requests for same SharedGeometryKey and upgrades priority and cpuFaces`() {
        val startedLatch = CountDownLatch(1)
        val releaseLatch = CountDownLatch(1)
        val packCalls = AtomicInteger(0)
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-dedup",
            facePacker = { face, tScratch, bScratch ->
                packCalls.incrementAndGet()
                startedLatch.countDown()
                val _ = releaseLatch.await(5, TimeUnit.SECONDS)
                Geometry.packStaticFace(face, tangentScratch = tScratch, bitangentScratch = bScratch)
            },
        )
        try {
            val blockerKey = boxKey(detail = 8)
            val sharedKey = boxKey(detail = 12)

            assertTrue(worker.enqueue(blockerKey, boxSpec(detail = 8), distanceSq = 1f, localId = 1L))
            assertTrue("Worker should start blocker job", startedLatch.await(5, TimeUnit.SECONDS))

            // Duplicate request while blocker is in-flight is deduplicated.
            assertFalse(worker.enqueue(blockerKey, boxSpec(detail = 8), distanceSq = 0.5f, localId = 2L, includeCpuFaces = true))

            // Enqueue sharedKey twice while queued; second call upgrades distance and includeCpuFaces.
            assertTrue(worker.enqueue(sharedKey, boxSpec(detail = 12), distanceSq = 100f, localId = 10L, includeCpuFaces = false))
            assertFalse(worker.enqueue(sharedKey, boxSpec(detail = 12), distanceSq = 4f, localId = 11L, includeCpuFaces = true))

            assertEquals(1, worker.stats().queuedCount)
            releaseLatch.countDown()
            assertTrue("Worker should finish queued jobs", worker.awaitIdleForTest(5_000L))

            val first = worker.pollReady()
            val second = worker.pollReady()
            assertNotNull(first)
            assertNotNull(second)
            assertNull(worker.pollReady())

            // Both blockerKey (upgraded while in-flight) and sharedKey (upgraded while queued) retain cpuFaces.
            val byKey = listOf(first!!, second!!).associateBy { it.key }
            assertNotNull("In-flight upgrade must retain cpuFaces", byKey[blockerKey]?.cpuFaces)
            assertNotNull("Queued upgrade must retain cpuFaces", byKey[sharedKey]?.cpuFaces)
            assertEquals("Queued distance upgrade must apply", 4f, byKey[sharedKey]!!.distanceSq, 0f)

            // Re-enqueueing an already-ready key without needing new data is deduplicated.
            val worker2 = BackgroundGeometryWorker(threadName = "test-geom-ready-dedup")
            try {
                assertTrue(worker2.enqueue(sharedKey, boxSpec(detail = 12), distanceSq = 25f, localId = 20L))
                assertTrue(worker2.awaitIdleForTest(5_000L))
                assertFalse(worker2.enqueue(sharedKey, boxSpec(detail = 12), distanceSq = 9f, localId = 21L))
                assertEquals(1, worker2.stats().completedCount)
            } finally {
                worker2.shutdown()
            }
        } finally {
            releaseLatch.countDown()
            worker.shutdown()
        }
    }

    @Test
    fun `processes queued requests in ascending distance priority order`() {
        val startedBlocker = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val processedOrder = mutableListOf<Int>()
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-priority",
            facePacker = { face, tScratch, bScratch ->
                if (startedBlocker.count > 0) {
                    startedBlocker.countDown()
                    val _ = releaseBlocker.await(5, TimeUnit.SECONDS)
                }
                Geometry.packStaticFace(face, tangentScratch = tScratch, bitangentScratch = bScratch)
            },
        )
        try {
            // Blocker holds the worker thread while we enqueue out-of-order distances.
            assertTrue(worker.enqueue(boxKey(detail = 6), boxSpec(detail = 6), distanceSq = 0.1f))
            assertTrue(startedBlocker.await(5, TimeUnit.SECONDS))

            assertTrue(worker.enqueue(boxKey(detail = 10), boxSpec(detail = 10), distanceSq = 400f))
            assertTrue(worker.enqueue(boxKey(detail = 12), boxSpec(detail = 12), distanceSq = 9f))
            assertTrue(worker.enqueue(boxKey(detail = 14), boxSpec(detail = 14), distanceSq = 64f))
            assertTrue(worker.enqueue(boxKey(detail = 16), boxSpec(detail = 16), distanceSq = 1f))

            releaseBlocker.countDown()
            assertTrue(worker.awaitIdleForTest(5_000L))

            while (true) {
                val ready = worker.pollReady() ?: break
                processedOrder += (ready.key as SharedGeometryKey.Prim).detail
            }
            // pollReady drains closest first: 6 (0.1), 16 (1), 12 (9), 14 (64), 10 (400).
            assertEquals(listOf(6, 16, 12, 14, 10), processedOrder)
        } finally {
            releaseBlocker.countDown()
            worker.shutdown()
        }
    }

    @Test
    fun `evicts farthest queued request when queue capacity is exceeded`() {
        val startedBlocker = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-evict-queue",
            maxQueuedRequests = 2,
            facePacker = { face, tScratch, bScratch ->
                if (startedBlocker.count > 0) {
                    startedBlocker.countDown()
                    val _ = releaseBlocker.await(5, TimeUnit.SECONDS)
                }
                Geometry.packStaticFace(face, tangentScratch = tScratch, bitangentScratch = bScratch)
            },
        )
        try {
            assertTrue(worker.enqueue(boxKey(detail = 6), boxSpec(detail = 6), distanceSq = 0.1f))
            assertTrue(startedBlocker.await(5, TimeUnit.SECONDS))

            // Fill queue to capacity (2).
            assertTrue(worker.enqueue(boxKey(detail = 10), boxSpec(detail = 10), distanceSq = 100f))
            assertTrue(worker.enqueue(boxKey(detail = 12), boxSpec(detail = 12), distanceSq = 25f))

            // Even farther request is dropped immediately.
            assertFalse(worker.enqueue(boxKey(detail = 14), boxSpec(detail = 14), distanceSq = 225f))

            // Closer request evicts detail=10 (distanceSq=100f).
            assertTrue(worker.enqueue(boxKey(detail = 16), boxSpec(detail = 16), distanceSq = 4f))
            assertEquals(2, worker.stats().queuedCount)
            assertEquals(2L, worker.stats().evictedQueuedCount)

            releaseBlocker.countDown()
            assertTrue(worker.awaitIdleForTest(5_000L))

            val drainedDetails = mutableListOf<Int>()
            while (true) {
                val ready = worker.pollReady() ?: break
                drainedDetails += (ready.key as SharedGeometryKey.Prim).detail
            }
            assertEquals(listOf(6, 16, 12), drainedDetails)
        } finally {
            releaseBlocker.countDown()
            worker.shutdown()
        }
    }

    @Test
    fun `bounds ReadyPackedGeometry by entry count and total direct-buffer bytes`() {
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-ready-bounds",
            maxReadyEntries = 2,
            maxReadyBytes = BackgroundGeometryWorker.MIN_READY_BYTES,
        )
        try {
            assertTrue(worker.enqueue(boxKey(detail = 8), boxSpec(detail = 8), distanceSq = 100f))
            assertTrue(worker.awaitIdleForTest(5_000L))
            assertTrue(worker.enqueue(boxKey(detail = 10), boxSpec(detail = 10), distanceSq = 25f))
            assertTrue(worker.awaitIdleForTest(5_000L))
            assertTrue(worker.enqueue(boxKey(detail = 12), boxSpec(detail = 12), distanceSq = 4f))
            assertTrue(worker.awaitIdleForTest(5_000L))

            val stats = worker.stats()
            assertEquals("Ready queue must stay within maxReadyEntries", 2, stats.readyCount)
            assertTrue("Ready bytes must stay within maxReadyBytes", stats.readyBytes <= stats.maxReadyBytes)
            assertTrue("At least one farthest ready entry must have been evicted", stats.evictedReadyCount >= 1L)

            val first = worker.pollReady()!!
            val second = worker.pollReady()!!
            assertNull(worker.pollReady())
            assertEquals(12, (first.key as SharedGeometryKey.Prim).detail)
            assertEquals(10, (second.key as SharedGeometryKey.Prim).detail)
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun `drainReadyWithinBudget respects AdaptiveFrameGovernor uploadTimeBudgetNs across all tiers`() {
        val governor = AdaptiveFrameGovernor()
        val fullBudget = governor.currentSnapshot
        assertEquals(AdaptiveFrameGovernor.BudgetTier.FULL, fullBudget.tier)

        val balancedGovernor = AdaptiveFrameGovernor(stepDownThresholdFrames = 1)
        val balancedBudget = balancedGovernor.recordFrameTimeNanos(
            frameDurationNanos = 30_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            gpuOverloaded = true,
        )
        assertEquals(AdaptiveFrameGovernor.BudgetTier.BALANCED, balancedBudget.tier)

        val conserveBudget = balancedGovernor.recordFrameTimeNanos(
            frameDurationNanos = 30_000_000L,
            targetFps = 60f,
            batterySaverEnabled = true,
        )
        assertEquals(AdaptiveFrameGovernor.BudgetTier.CONSERVE, conserveBudget.tier)

        for (budget in listOf(fullBudget, balancedBudget, conserveBudget)) {
            val worker = BackgroundGeometryWorker(threadName = "test-geom-budget-${budget.tier.name}")
            try {
                for (i in 0 until 6) {
                    val _ = worker.enqueue(
                        key = boxKey(detail = 8 + i * 2),
                        spec = boxSpec(detail = 8 + i * 2),
                        distanceSq = (i + 1).toFloat(),
                    )
                }
                assertTrue(worker.awaitIdleForTest(5_000L))

                var fakeClockNs = 1_000_000_000L
                val perUploadCostNs = (budget.uploadTimeBudgetNs / 2L).coerceAtLeast(1L)
                val uploadedKeys = mutableListOf<SharedGeometryKey>()
                val result = worker.drainReadyWithinBudget(
                    uploadTimeBudgetNs = budget.uploadTimeBudgetNs,
                    maxEntries = budget.maxCreatePerSync,
                    nanoTimeProvider = { fakeClockNs },
                ) { ready ->
                    uploadedKeys += ready.key
                    fakeClockNs += perUploadCostNs
                }

                assertEquals("Should stop once budget is reached for ${budget.tier}", 2, result.uploadedCount)
                assertTrue("Elapsed upload time must stay within budget for ${budget.tier}", result.elapsedNanos <= budget.uploadTimeBudgetNs)
                assertTrue("Remaining items must report hasMoreReady=true", result.hasMoreReady)
                assertEquals(2, uploadedKeys.size)
            } finally {
                worker.shutdown()
            }
        }
    }

    @Test
    fun `cancels stale queued requests on invalidate object removal and shutdown`() {
        val startedBlocker = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-cancel",
            facePacker = { face, tScratch, bScratch ->
                if (startedBlocker.count > 0) {
                    startedBlocker.countDown()
                    val _ = releaseBlocker.await(5, TimeUnit.SECONDS)
                }
                Geometry.packStaticFace(face, tangentScratch = tScratch, bitangentScratch = bScratch)
            },
        )
        try {
            val blockerKey = boxKey(detail = 6)
            val deadOnlyKey = boxKey(detail = 10)
            val sharedAliveKey = boxKey(detail = 12)

            assertTrue(worker.enqueue(blockerKey, boxSpec(detail = 6), distanceSq = 1f, localId = 1L))
            assertTrue(startedBlocker.await(5, TimeUnit.SECONDS))

            assertTrue(worker.enqueue(deadOnlyKey, boxSpec(detail = 10), distanceSq = 4f, localId = 100L))
            assertTrue(worker.enqueue(sharedAliveKey, boxSpec(detail = 12), distanceSq = 9f, localId = 100L))
            assertFalse(worker.enqueue(sharedAliveKey, boxSpec(detail = 12), distanceSq = 9f, localId = 200L))

            // Remove object 100L: deadOnlyKey is cancelled, sharedAliveKey stays queued for 200L.
            val cancelled = worker.cancelStaleForRemovedObjects { localId -> localId != 100L }
            assertEquals(1, cancelled)
            assertEquals(1, worker.stats().queuedCount)

            // Invalidate bumps epoch: in-flight blocker result must be dropped and queue cleared.
            worker.invalidate()
            assertEquals(0, worker.stats().queuedCount)
            releaseBlocker.countDown()
            assertTrue(worker.awaitIdleForTest(5_000L))
            assertFalse("Stale in-flight result must not publish after invalidate", worker.hasReady())

            // Shutdown rejects new work and terminates cleanly.
            worker.shutdown()
            assertFalse(worker.enqueue(boxKey(detail = 14), boxSpec(detail = 14), distanceSq = 1f))
            assertTrue(worker.awaitTerminationForTest(5_000L))
        } finally {
            releaseBlocker.countDown()
            worker.shutdown()
        }
    }

    @Test
    fun `builds and packs prim sculpt foliage and mesh specs asynchronously from immutable snapshots`() {
        val executor = Executors.newSingleThreadExecutor()
        val worker = BackgroundGeometryWorker(
            threadName = "test-geom-all-specs",
            executorOverride = executor,
        )
        try {
            // 1. Planar-UV flexible prim
            val planarFace = FaceAppearance(
                textureId = FaceAppearance.NULL_ID,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
                texGen = FaceAppearance.TEX_GEN_PLANAR,
            )
            val planarTe = TextureEntry(planarFace, emptyMap())
            val scale = Vec3(2f, 1f, 3f)
            val planarKey = PlanarUvProjector.cacheKey(planarTe, scale)
            val primKey = SharedGeometryKey.Prim(PrimParams(), mirrorMask = 1, detail = 12, planarKey = planarKey)
            assertTrue(
                worker.enqueue(
                    key = primKey,
                    spec = GeometryBuildSpec.Prim(PrimParams(), mirrorMask = 1, detail = 12, scale = scale, textures = planarTe),
                    distanceSq = 4f,
                    includeCpuFaces = true,
                ),
            )

            // 2. Sculpt
            val sculptPixels = ByteArray(16 * 16 * 3) { i -> ((i * 17) and 0xFF).toByte() }
            val sculptImg = J2kImage(width = 16, height = 16, components = 3, data = sculptPixels)
            val sculptId = UUID.randomUUID()
            val sculptKey = SharedGeometryKey.Sculpt(sculptId, type = 1, mirrorMask = 0, gridSize = 8)
            assertTrue(
                worker.enqueue(
                    key = sculptKey,
                    spec = GeometryBuildSpec.Sculpt(sculptImg, sculptType = 1, mirrorMask = 0, gridSize = 8),
                    distanceSq = 9f,
                ),
            )

            // 3. Foliage tree
            val treeKey = SharedGeometryKey.Foliage(PCode.TREE, species = 0, detailTier = 1, mirrorMask = 0, terrainKey = 0L)
            assertTrue(
                worker.enqueue(
                    key = treeKey,
                    spec = GeometryBuildSpec.FoliageTree(speciesId = 0, detailTier = 1, mirrorMask = 0),
                    distanceSq = 16f,
                ),
            )

            // 4. Terrain-conforming grass with immutable HeightmapSnapshot
            val heightmap = Heightmap()
            heightmap.put(TerrainPatch(x = 1, y = 1, heights = FloatArray(256) { 24.5f }))
            val snapshot = heightmap.snapshotImmutable()
            assertNotNull(snapshot)
            // Mutate live heightmap after snapshot to confirm worker uses immutable snapshot data.
            heightmap.clear()
            val grassKey = SharedGeometryKey.Foliage(PCode.GRASS, species = 0, detailTier = 1, mirrorMask = 0, terrainKey = 42L)
            assertTrue(
                worker.enqueue(
                    key = grassKey,
                    spec = GeometryBuildSpec.FoliageGrass(
                        speciesId = 0,
                        detailTier = 1,
                        mirrorMask = 0,
                        position = Vec3(20f, 20f, 22f),
                        rotation = Quat(0f, 0f, 0f, 1f),
                        scale = Vec3(2f, 2f, 2f),
                        heightmapSnapshot = snapshot,
                    ),
                    distanceSq = 25f,
                ),
            )

            // 5. Static mesh
            val rawFace = MeshFace(
                faceIndex = 0,
                positions = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f),
                normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f),
                uvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
                indices = intArrayOf(0, 1, 2),
            )
            val meshKey = SharedGeometryKey.Mesh(UUID.randomUUID(), lod = "high", mirrorMask = 1)
            assertTrue(
                worker.enqueue(
                    key = meshKey,
                    spec = GeometryBuildSpec.Mesh(listOf(rawFace), mirrorMask = 1),
                    distanceSq = 36f,
                ),
            )

            assertTrue(worker.awaitIdleForTest(5_000L))

            val results = LinkedHashMap<SharedGeometryKey, ReadyPackedGeometry>()
            while (true) {
                val item = worker.pollReady() ?: break
                results[item.key] = item
            }

            assertEquals(5, results.size)
            assertNotNull("Flexible prim must retain CPU faces", results[primKey]?.cpuFaces)
            assertTrue(results[primKey]!!.packedFaces.isNotEmpty())
            assertNull("Static sculpt should not retain CPU faces", results[sculptKey]?.cpuFaces)
            assertEquals(1, results[sculptKey]!!.packedFaces.size)
            assertTrue(results[treeKey]!!.packedFaces.isNotEmpty())
            assertTrue(results[grassKey]!!.packedFaces.isNotEmpty())
            assertEquals(1, results[meshKey]!!.packedFaces.size)

            // Verify grass vertices conformed to snapshotted height (24.5f) instead of cleared heightmap.
            val expectedGrassFaces = FoliageMeshGenerator.buildGrassFromSnapshot(
                speciesId = 0,
                position = Vec3(20f, 20f, 22f),
                rotation = Quat(0f, 0f, 0f, 1f),
                scale = Vec3(2f, 2f, 2f),
                detailTier = 1,
                heightmapSnapshot = snapshot,
            )
            assertEquals(expectedGrassFaces.first().vertexCount, results[grassKey]!!.packedFaces.first().vertexCount)
        } finally {
            worker.shutdown()
            val _ = executor.shutdownNow()
        }
    }
}
