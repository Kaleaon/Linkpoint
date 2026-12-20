package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicCubemap
import app.linkpoint.core.env.RegionEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ReflectionsManagerAsyncTest {

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `async cubemap scheduler dispatches without blocking and drops stale worker results`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val secondDone = CountDownLatch(1)
            var callCount = 0

            val scheduler = AsyncCubemapScheduler(
                executor = executor,
                ownsExecutor = false,
                generator = { sky, state ->
                    val call = ++callCount
                    if (call == 1) {
                        firstStarted.countDown()
                        val _ = releaseFirst.await(5, TimeUnit.SECONDS)
                    }
                    val cube = DynamicCubemap.generate(sky, state, size = 4)
                    if (call == 2) secondDone.countDown()
                    cube
                },
            )

            val sample1 = RegionEnvironment.FALLBACK.sample(3600.0)
            val sample2 = RegionEnvironment.FALLBACK.sample(7200.0)
            val ambient = floatArrayOf(0.4f, 0.4f, 0.4f)

            // Request 1 returns immediately without blocking on generator.
            assertTrue(scheduler.request(1001L, sample1, ambient))
            assertTrue("Worker must start asynchronously", firstStarted.await(5, TimeUnit.SECONDS))
            assertNull("Result must not be ready while worker is running", scheduler.takeReady())

            // Duplicate request for in-flight fingerprint is ignored.
            assertFalse(scheduler.request(1001L, sample1, ambient))

            // Request 2 supersedes request 1 before request 1 completes.
            assertTrue(scheduler.request(2002L, sample2, ambient))
            releaseFirst.countDown()
            assertTrue("Second job must finish", secondDone.await(5, TimeUnit.SECONDS))

            // Drain single-thread executor so pendingResult is published before takeReady().
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val ready = scheduler.takeReady()
            assertNotNull("Latest generation cubemap must be delivered", ready)
            assertEquals("Stale first result must be dropped in favor of latest fingerprint", 2002L, ready!!.fingerprint)
            scheduler.markInstalled(ready.fingerprint)

            // Re-requesting already-installed fingerprint is a no-op.
            assertFalse(scheduler.request(2002L, sample2, ambient))

            // Invalidate drops any pending result.
            assertTrue(scheduler.request(3003L, sample1, ambient))
            scheduler.invalidate()
            assertNull("Invalidated scheduler must drop pending results", scheduler.takeReady())
        } finally {
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `pooled cubemap level uploads allocate zero new direct buffers after initial warmup`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val sample1 = RegionEnvironment.FALLBACK.sample(3600.0)
            val sample2 = RegionEnvironment.FALLBACK.sample(7200.0)
            val ambient = floatArrayOf(0.4f, 0.4f, 0.4f)
            val expectedLevelUploads = DynamicCubemap.levelsFor(DynamicCubemap.BASE_SIZE)
            assertEquals(7, expectedLevelUploads)

            val pool = NativeBufferPool(
                minSlabBytes = NativeBufferPool.DEFAULT_MIN_SLAB_BYTES,
                maxRetainedSlabBytes = ReflectionsManager.DEFAULT_MAX_RETAINED_SLAB_BYTES,
                maxTotalRetainedBytes = 512L * 1024L,
            )
            val scheduler = AsyncCubemapScheduler(
                executor = executor,
                stagingPool = pool,
                ownsExecutor = false,
            )

            fun awaitReady(): AsyncCubemapScheduler.ReadyCubemap {
                executor.submit { }.get(5, TimeUnit.SECONDS)
                return requireNotNull(scheduler.takeReady()) { "Expected worker to publish ReadyCubemap within timeout" }
            }

            // First rebuild warms the 7 per-level slabs (including the 96 KiB level-0 slab).
            assertTrue(scheduler.request(100L, sample1, ambient))
            val warmupReady = awaitReady()
            assertEquals(DynamicCubemap.BASE_SIZE, warmupReady.size)
            assertEquals(expectedLevelUploads, warmupReady.levels)
            assertEquals(expectedLevelUploads, warmupReady.levelBuffers.size)
            val callbacks1 = ArrayList<Runnable>(expectedLevelUploads)
            ReflectionsManager.uploadCubemapLevels(
                warmupReady.size,
                warmupReady.levels,
                warmupReady.levelBuffers,
                pool,
            ) { level, levelSize, buf, onComplete ->
                assertTrue("Upload slab must be direct", buf.isDirect)
                assertEquals(DynamicCubemap.BASE_SIZE shr level, levelSize)
                assertEquals(DynamicCubemap.FACE_COUNT * levelSize * levelSize * 4, buf.remaining())
                callbacks1.add(onComplete)
            }
            assertEquals(expectedLevelUploads, callbacks1.size)
            for (cb in callbacks1) cb.run()
            scheduler.markInstalled(warmupReady.fingerprint)

            val missesAfterWarmup = pool.missCount
            assertEquals("Warmup should allocate once per mip level", expectedLevelUploads.toLong(), missesAfterWarmup)
            assertEquals("96 KiB level-0 slab must not be an oversized allocation", 0L, pool.oversizedAllocations)
            assertEquals(expectedLevelUploads, pool.pooledCount)

            // Subsequent rebuilds must reuse the 7 pooled slabs with zero new direct ByteBuffer allocations.
            for (rebuild in 0 until 3) {
                val sample = if (rebuild % 2 == 0) sample2 else sample1
                val fp = 200L + rebuild
                assertTrue(scheduler.request(fp, sample, ambient))
                val ready = awaitReady()
                val callbacks = ArrayList<Runnable>(expectedLevelUploads)
                ReflectionsManager.uploadCubemapLevels(ready.size, ready.levels, ready.levelBuffers, pool) { _, _, _, onComplete ->
                    callbacks.add(onComplete)
                }
                assertEquals(expectedLevelUploads, callbacks.size)
                for (cb in callbacks) cb.run()
                scheduler.markInstalled(fp)
                assertEquals(
                    "Rebuild #$rebuild must allocate zero new direct ByteBuffers after warmup",
                    missesAfterWarmup,
                    pool.missCount,
                )
            }
            assertEquals((expectedLevelUploads * 3).toLong(), pool.hitCount)
            assertEquals(0L, pool.oversizedAllocations)
            assertEquals(expectedLevelUploads, pool.pooledCount)
        } finally {
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `stale superseded invalidated and failed uploads release pooled slabs cleanly`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pool = NativeBufferPool(
                minSlabBytes = NativeBufferPool.DEFAULT_MIN_SLAB_BYTES,
                maxRetainedSlabBytes = ReflectionsManager.DEFAULT_MAX_RETAINED_SLAB_BYTES,
                maxTotalRetainedBytes = 512L * 1024L,
            )
            val sample1 = RegionEnvironment.FALLBACK.sample(3600.0)
            val sample2 = RegionEnvironment.FALLBACK.sample(7200.0)
            val ambient = floatArrayOf(0.4f, 0.4f, 0.4f)
            val expectedLevels = DynamicCubemap.levelsFor(4)

            val scheduler = AsyncCubemapScheduler(
                executor = executor,
                stagingPool = pool,
                ownsExecutor = false,
                generator = { sky, state -> DynamicCubemap.generate(sky, state, size = 4) },
            )

            // 1. Complete a build, then supersede it before takeReady() -> slabs must return to pool.
            assertTrue(scheduler.request(1L, sample1, ambient))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            assertEquals("Slabs are checked out while pendingResult is held", 0, pool.pooledCount)
            assertTrue(scheduler.request(2L, sample2, ambient))
            executor.submit { }.get(5, TimeUnit.SECONDS)

            // 2. Invalidate while pendingResult is held -> all slabs must return to pool.
            scheduler.invalidate()
            assertEquals("All acquired slabs must be returned after invalidate", pool.missCount.toInt(), pool.pooledCount)
            assertNull(scheduler.takeReady())

            // 3. Partial upload failure releases unsubmitted slabs immediately.
            assertTrue(scheduler.request(3L, sample1, ambient))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val ready = scheduler.takeReady()
            assertNotNull(ready)
            val submittedCallbacks = ArrayList<Runnable>()
            var threw = false
            try {
                ReflectionsManager.uploadCubemapLevels(
                    ready!!.size,
                    ready.levels,
                    ready.levelBuffers,
                    pool,
                ) { level, _, _, onComplete ->
                    if (level == 1) throw IllegalStateException("simulated upload failure")
                    submittedCallbacks.add(onComplete)
                }
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue("uploadCubemapLevels must propagate upload failure", threw)
            assertEquals(1, submittedCallbacks.size)
            assertEquals(
                "Unsubmitted slabs (levels 1..${expectedLevels - 1}) must be released immediately on throw",
                expectedLevels - 1,
                pool.pooledCount,
            )
            submittedCallbacks.forEach { it.run() }
            assertEquals("All slabs must be returned once submitted callback completes", expectedLevels, pool.pooledCount)

            // 4. Shutdown releases any pending result cleanly.
            assertTrue(scheduler.request(4L, sample2, ambient))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            scheduler.shutdown()
            assertEquals("Shutdown must release all pending slabs", expectedLevels, pool.pooledCount)
        } finally {
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `worldRenderer wires async reflections drain, pooled staging, and refraction throttling`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val reflectionsSrc = readWorldFile("ReflectionsManager.kt")

        assertTrue(
            "WorldRenderer passes sharedPool.textureStagingPool to ReflectionsManager",
            worldSrc.contains("ReflectionsManager(") &&
                worldSrc.contains("stagingPool = sharedPool.textureStagingPool"),
        )
        assertTrue(
            "WorldRenderer drains ready reflections atomically on the render thread",
            worldSrc.contains("applyReadyReflections()") &&
                worldSrc.contains("reflections.pollAndInstall("),
        )
        assertTrue(
            "WorldRenderer throttles RefractionPass via FilamentRenderPolicy.shouldRedrawRefractionPass",
            worldSrc.contains("FilamentRenderPolicy.shouldRedrawRefractionPass("),
        )
        assertTrue(
            "ReflectionsManager uses upload completion callbacks for pooled slabs",
            reflectionsSrc.contains("callbackExecutor = DIRECT_CALLBACK_EXECUTOR") &&
                reflectionsSrc.contains("callback = onComplete"),
        )
        assertFalse(
            "ReflectionsManager must not pack faces on the render thread",
            reflectionsSrc.contains("packFaceInto(") || reflectionsSrc.contains("packPixel("),
        )
        assertTrue(
            "ReflectionsManager uploads all 6 faces per mip level in one call",
            reflectionsSrc.contains("0, 0, 0, levelSize, levelSize, DynamicCubemap.FACE_COUNT"),
        )
        assertTrue(
            "ReflectionsManager raises default maxRetainedSlabBytes to 128 KiB",
            reflectionsSrc.contains("DEFAULT_MAX_RETAINED_SLAB_BYTES = 128 * 1024"),
        )
        assertTrue(
            "ReflectionsManager.update supports allowRebuild guard",
            reflectionsSrc.contains("allowRebuild: Boolean = true") &&
                reflectionsSrc.contains("if (!allowRebuild) return false"),
        )
        assertTrue(
            "WorldRenderer gates dynamic IBL cubemap rebuilds and async installs on allowDynamicIblRebuilds",
            worldSrc.contains("allowDynamicIblRebuilds"),
        )
    }

    @Test
    fun `async cubemap scheduler pauses rebuilds when allowRebuild is false and resumes cleanly`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            var generateCalls = 0
            val scheduler = AsyncCubemapScheduler(
                executor = executor,
                ownsExecutor = false,
                generator = { sky, state ->
                    generateCalls++
                    DynamicCubemap.generate(sky, state, size = 4)
                },
            )
            val sample1 = RegionEnvironment.FALLBACK.sample(3600.0)
            val sample2 = RegionEnvironment.FALLBACK.sample(7200.0)
            val ambient = floatArrayOf(0.4f, 0.4f, 0.4f)

            // Initial build succeeds when rebuilds are allowed.
            assertTrue(scheduler.request(101L, sample1, ambient, allowRebuild = true))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val initial = scheduler.takeReady()
            assertNotNull(initial)
            scheduler.markInstalled(initial!!.fingerprint)
            assertEquals(1, generateCalls)

            // Under Battery Saver / CONSERVE / thermal / GPU overload, allowRebuild = false freezes rebuilds.
            assertFalse(scheduler.request(202L, sample2, ambient, allowRebuild = false))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            assertNull(scheduler.takeReady())
            assertEquals("Frozen scheduler must not invoke DynamicCubemap.generate", 1, generateCalls)

            // Restoring headroom (allowRebuild = true) resumes rebuilds for the moved sky fingerprint.
            assertTrue(scheduler.request(202L, sample2, ambient, allowRebuild = true))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val resumed = scheduler.takeReady()
            assertNotNull(resumed)
            assertEquals(202L, resumed!!.fingerprint)
            assertEquals(2, generateCalls)
        } finally {
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `level0Only mode packs a single 96 KiB slab, defers outside render pass, and falls back to 7-level CPU cleanly`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pool = NativeBufferPool(
                minSlabBytes = NativeBufferPool.DEFAULT_MIN_SLAB_BYTES,
                maxRetainedSlabBytes = ReflectionsManager.DEFAULT_MAX_RETAINED_SLAB_BYTES,
                maxTotalRetainedBytes = 512L * 1024L,
            )
            val scheduler = AsyncCubemapScheduler(
                executor = executor,
                stagingPool = pool,
                ownsExecutor = false,
            )
            val sample1 = RegionEnvironment.FALLBACK.sample(3600.0)
            val sample2 = RegionEnvironment.FALLBACK.sample(7200.0)
            val ambient = floatArrayOf(0.4f, 0.4f, 0.4f)

            // 1. Request level-0-only build -> packs only 1 slab (96 KiB).
            assertTrue(scheduler.request(501L, sample1, ambient, level0Only = true))
            executor.submit { }.get(5, TimeUnit.SECONDS)

            // Non-render-pass poll must leave level-0-only result queued without leaking slabs.
            assertNull(scheduler.takeReady(allowLevel0Only = false))

            val readyL0 = scheduler.takeReady(allowLevel0Only = true)
            assertNotNull(readyL0)
            assertTrue(readyL0!!.level0Only)
            assertEquals(DynamicCubemap.BASE_SIZE, readyL0.size)
            assertEquals(1, readyL0.levels)
            assertEquals(1, readyL0.levelBuffers.size)
            assertEquals(96 * 1024, readyL0.levelBuffers[0].remaining())

            // Upload level 0 and release slab via completion callback.
            val callbacks = ArrayList<Runnable>(1)
            ReflectionsManager.uploadCubemapLevels(readyL0.size, 1, readyL0.levelBuffers, pool) { level, levelSize, _, onComplete ->
                assertEquals(0, level)
                assertEquals(DynamicCubemap.BASE_SIZE, levelSize)
                callbacks.add(onComplete)
            }
            assertEquals(1, callbacks.size)
            callbacks[0].run()
            scheduler.markInstalled(readyL0.fingerprint)
            assertEquals(1L, pool.missCount)
            assertEquals(1, pool.pooledCount)

            // 2. Second level-0-only build reuses the single 96 KiB slab with zero new allocations.
            assertTrue(scheduler.request(502L, sample2, ambient, level0Only = true))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val failedGpuReady = scheduler.takeReady(allowLevel0Only = true)
            assertNotNull(failedGpuReady)
            assertEquals(1L, pool.missCount)

            // Simulate GPU prefilter failure: release slab, clear request, and fall back to 7-level CPU.
            failedGpuReady!!.releaseBuffers(pool)
            scheduler.clearRequestedOnFailure(failedGpuReady.fingerprint)
            assertEquals(1, pool.pooledCount)

            assertTrue(scheduler.request(502L, sample2, ambient, level0Only = false))
            executor.submit { }.get(5, TimeUnit.SECONDS)
            val cpuFallbackReady = scheduler.takeReady(allowLevel0Only = false)
            assertNotNull(cpuFallbackReady)
            assertFalse(cpuFallbackReady!!.level0Only)
            assertEquals(7, cpuFallbackReady.levels)
            assertEquals(7, cpuFallbackReady.levelBuffers.size)
            cpuFallbackReady.releaseBuffers(pool)
            assertEquals(7, pool.pooledCount)
        } finally {
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `shouldUseGpuPrefilter disables GPU cubemap prefiltering when allowGpuPrefilter is false`() {
        assertFalse(
            "Software OpenGL ES must bypass GPU cubemap mipmap + 42-pass GGX prefilter even when format is mipmappable",
            ReflectionsManager.shouldUseGpuPrefilter(
                allowGpuPrefilter = false,
                gpuPrefilterFailed = false,
                formatMipmappable = true,
                passAvailable = true,
            ),
        )
        assertTrue(
            "Hardware GPUs and Vulkan keep GPU cubemap GGX prefiltering when supported and available",
            ReflectionsManager.shouldUseGpuPrefilter(
                allowGpuPrefilter = true,
                gpuPrefilterFailed = false,
                formatMipmappable = true,
                passAvailable = true,
            ),
        )
        assertFalse(
            "GPU prefilter stays disabled after a runtime failure",
            ReflectionsManager.shouldUseGpuPrefilter(
                allowGpuPrefilter = true,
                gpuPrefilterFailed = true,
                formatMipmappable = true,
                passAvailable = true,
            ),
        )
        assertFalse(
            "GPU prefilter stays disabled when format is not mipmappable",
            ReflectionsManager.shouldUseGpuPrefilter(
                allowGpuPrefilter = true,
                gpuPrefilterFailed = false,
                formatMipmappable = false,
                passAvailable = true,
            ),
        )
        assertFalse(
            "GPU prefilter stays disabled when prefilter pass is unavailable",
            ReflectionsManager.shouldUseGpuPrefilter(
                allowGpuPrefilter = true,
                gpuPrefilterFailed = false,
                formatMipmappable = true,
                passAvailable = false,
            ),
        )
    }

    @Test
    fun `shutdownWorkerOnly shuts down owned worker executor without touching Filament handles`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val manager = ReflectionsManager(
                initialSkybox = null,
                workerExecutor = executor,
                allowGpuPrefilter = false,
            )
            manager.shutdownWorkerOnly()
            assertNull(manager.activeSkybox)
            assertNull(manager.reflections)
            assertFalse(manager.installed)
            assertFalse("External executor must not be shut down by ReflectionsManager", executor.isShutdown)
        } finally {
            val _ = executor.shutdownNow()
        }
    }
}
