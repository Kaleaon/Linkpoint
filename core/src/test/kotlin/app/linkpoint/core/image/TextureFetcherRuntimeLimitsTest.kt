package app.linkpoint.core.image

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TextureFetcherRuntimeLimitsTest {

    private fun solidJ2k(size: Int, r: Byte = 0x30, g: Byte = 0x60, b: Byte = 0x90.toByte()): ByteArray {
        val rgb = ByteArray(size * size * 3)
        for (i in 0 until size * size) {
            rgb[i * 3] = r
            rgb[i * 3 + 1] = g
            rgb[i * 3 + 2] = b
        }
        return J2kEncoder.encodeCodestream(rgb, size, size, components = 3)
    }

    @Test
    fun updateTierLimitsToConstrainedClampsCapsEvictsOversizedEntriesAndPreservesDiskCache() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "tex-tier-limits-${UUID.randomUUID()}")
        try {
            val j2k512 = solidJ2k(512)
            val j2k128 = solidJ2k(128)
            val idLarge = UUID.randomUUID()
            val idSmall = UUID.randomUUID()
            val httpCalls = AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    httpCalls.incrementAndGet()
                    val body = if (url.contains(idLarge.toString())) j2k512 else j2k128
                    return HttpResponse(200, body)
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
            val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 8L * 1024 * 1024)
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 1024,
                diskCache = diskCache,
                generateCpuMipChain = false,
            )

            assertEquals(TextureFetcher.MAX_SUPPORTED_DIMENSION, fetcher.tierMaxDimension)
            assertEquals(1024, fetcher.maxDimension)
            assertEquals(TextureMemoryTier.STANDARD.maxConcurrent, fetcher.maxConcurrent)
            assertEquals(TextureMemoryTier.STANDARD.maxAvatarConcurrent, fetcher.maxAvatarConcurrent)
            assertEquals(TextureMemoryTier.STANDARD.maxPreloadConcurrent, fetcher.maxPreloadConcurrent)
            assertEquals(TextureMemoryTier.STANDARD.maxHttpConcurrent, fetcher.httpConcurrencyLimit)

            // Decode one 512px texture at 1024 cap and one 128px texture at 128 cap while STANDARD.
            val _ = fetcher.request(idLarge)
            val _ = fetcher.requestForDistance(idSmall, targetMaxDimension = 128)
            scope.awaitIdle(timeoutMs = 5_000L, what = "standard decodes")
            assertEquals(512, fetcher.peek(idLarge)!!.width)
            assertEquals(128, fetcher.peek(idSmall)!!.width)
            assertEquals(2, httpCalls.get())

            // Re-applying STANDARD is a no-op and preserves existing decoded entries.
            fetcher.updateTierLimits(TextureMemoryTier.STANDARD)
            assertEquals(1024, fetcher.maxDimension)
            assertNotNull(fetcher.peek(idLarge))

            // Runtime reclassification to CONSTRAINED lowers ceilings and evicts oversized entries.
            fetcher.updateTierLimits(TextureMemoryTier.CONSTRAINED)
            assertEquals(256, fetcher.tierMaxDimension)
            assertEquals(256, fetcher.maxDimension)
            assertEquals(TextureMemoryTier.CONSTRAINED.maxResponseBytes, fetcher.maxResponseBytes)
            assertEquals(TextureMemoryTier.CONSTRAINED.maxSourcePixels, fetcher.maxSourcePixels)
            assertEquals(2, fetcher.maxConcurrent)
            assertEquals(2, fetcher.maxAvatarConcurrent)
            assertEquals(1, fetcher.maxPreloadConcurrent)
            assertEquals(5, fetcher.httpConcurrencyLimit)
            assertNull("Oversized 512px entry must be evicted on CONSTRAINED downgrade", fetcher.peek(idLarge))
            assertNotNull("128px entry fits within 256px ceiling and stays cached", fetcher.peek(idSmall))

            // On-disk raw J2K cache was NOT cleared: re-requesting decodes at 256px with zero extra HTTP calls.
            assertTrue(diskCache.contains("tex_$idLarge"))
            val _ = fetcher.request(idLarge)
            scope.awaitIdle(timeoutMs = 5_000L, what = "constrained re-decode from disk")
            val redecoded = fetcher.peek(idLarge)!!
            assertTrue("Expected re-decoded width <= 256, got ${redecoded.width}", redecoded.width <= 256)
            assertTrue("Expected re-decoded height <= 256, got ${redecoded.height}", redecoded.height <= 256)
            assertEquals("Re-decoding after downgrade must reuse disk cache without extra HTTP fetch", 2, httpCalls.get())
        } finally {
            scope.cancel()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun updateCacheLimitsShrinksCapsAndImmediatelyTrimsExcessLruEntries() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k128 = solidJ2k(128)
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, j2k128)

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 256,
                generateCpuMipChain = false,
            )

            // Populate 3 full decoded textures (each 128x128 RGBA = 65,536 bytes).
            val fullIds = List(3) { UUID.randomUUID() }
            for (id in fullIds) {
                val _ = fetcher.request(id)
                scope.awaitIdle(timeoutMs = 5_000L, what = "full decode $id")
            }
            val singleEntryBytes = TextureEviction.gpuBytes(fetcher.peek(fullIds.last())!!)
            assertTrue(singleEntryBytes > 0L)

            // Shrink decoded cache cap to fit at most 1 full entry + smaller staged raw cap.
            val newStagedCap = 2L * 1024 * 1024
            fetcher.updateCacheLimits(
                maxDecodedCacheBytes = singleEntryBytes,
                maxStagedRawBytes = newStagedCap,
            )

            assertEquals(singleEntryBytes, fetcher.maxDecodedCacheBytes)
            assertEquals(newStagedCap, fetcher.maxStagedRawBytesLimit)
            assertEquals(
                "Expected excess full LRU entries to be trimmed immediately",
                1,
                fullIds.count { fetcher.peek(it) != null },
            )
            assertNotNull("Most-recently-used full entry should survive trim", fetcher.peek(fullIds.last()))

            // Populate 3 mip preview entries and shrink mip cache cap to fit at most 1 mip entry.
            val mipIds = List(3) { UUID.randomUUID() }
            for (id in mipIds) {
                val _ = fetcher.requestMip(id, targetMaxDimension = 64)
                scope.awaitIdle(timeoutMs = 5_000L, what = "mip decode $id")
            }
            val singleMipBytes = TextureEviction.gpuBytes(fetcher.peekMip(mipIds.last())!!)
            assertTrue(singleMipBytes > 0L)

            fetcher.updateCacheLimits(
                maxMipCacheBytes = singleMipBytes,
            )

            assertEquals(singleMipBytes, fetcher.maxMipCacheBytes)
            assertEquals(
                "Expected excess mip LRU entries to be trimmed immediately",
                1,
                mipIds.count { fetcher.peekMip(it) != null },
            )
            assertNotNull("Most-recently-used mip entry should survive trim", fetcher.peekMip(mipIds.last()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateTierLimitsResizesHttpAndPreloadGatesLiveWithoutCancellingInFlight() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val j2k32 = solidJ2k(32)
        val initialIds = List(8) { UUID.randomUUID() }.toSet()
        val postWorldIds = List(10) { UUID.randomUUID() }.toSet()
        val postPreloadIds = List(4) { UUID.randomUUID() }.toSet()

        val initialEntered = CountDownLatch(8)
        val releaseInitial = CompletableDeferred<Unit>()

        val activeWorldHttp = AtomicInteger(0)
        val peakWorldHttp = AtomicInteger(0)
        val postWorldFiveEntered = CountDownLatch(5)
        val postWorldEightEntered = CountDownLatch(8)
        val releasePostWorld = CompletableDeferred<Unit>()

        val activePreloadHttp = AtomicInteger(0)
        val peakPreloadHttp = AtomicInteger(0)
        val postPreloadOneEntered = CountDownLatch(1)
        val postPreloadTwoEntered = CountDownLatch(2)
        val releasePostPreload = CompletableDeferred<Unit>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                initialIds.any { it.toString() in url } -> {
                    initialEntered.countDown()
                    releaseInitial.await()
                    HttpResponse(200, j2k32)
                }

                postWorldIds.any { it.toString() in url } -> {
                    val cur = activeWorldHttp.incrementAndGet()
                    peakWorldHttp.accumulateAndGet(cur, ::maxOf)
                    try {
                        postWorldFiveEntered.countDown()
                        postWorldEightEntered.countDown()
                        releasePostWorld.await()
                        HttpResponse(200, j2k32)
                    } finally {
                        activeWorldHttp.decrementAndGet()
                    }
                }

                else -> {
                    val cur = activePreloadHttp.incrementAndGet()
                    peakPreloadHttp.accumulateAndGet(cur, ::maxOf)
                    try {
                        postPreloadOneEntered.countDown()
                        postPreloadTwoEntered.countDown()
                        releasePostPreload.await()
                        HttpResponse(200, j2k32)
                    } finally {
                        activePreloadHttp.decrementAndGet()
                    }
                }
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

        try {
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
            )

            // 1. Saturate all 8 STANDARD HTTP slots, then downgrade live to CONSTRAINED.
            initialIds.forEach { assertTrue(fetcher.request(it)) }
            assertTrue("All 8 STANDARD HTTP requests must enter http.get", initialEntered.await(5, TimeUnit.SECONDS))

            fetcher.updateTierLimits(TextureMemoryTier.CONSTRAINED)
            assertEquals(2, fetcher.maxConcurrent)
            assertEquals(2, fetcher.maxAvatarConcurrent)
            assertEquals(1, fetcher.maxPreloadConcurrent)
            assertEquals(5, fetcher.httpConcurrencyLimit)

            // All 8 in-flight requests must finish cleanly without cancellation or deadlock.
            val _ = releaseInitial.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "in-flight STANDARD HTTP batch")
            initialIds.forEach { id ->
                assertNotNull("In-flight request $id must succeed after downgrade", fetcher.peek(id))
            }

            // 2. Under CONSTRAINED, world HTTP concurrency must settle at <= 5.
            postWorldIds.forEach { assertTrue(fetcher.request(it)) }
            assertTrue("5 CONSTRAINED HTTP requests must enter http.get", postWorldFiveEntered.await(5, TimeUnit.SECONDS))
            delay(50)
            assertEquals("CONSTRAINED httpGate must bound active HTTP downloads to 5", 5, activeWorldHttp.get())
            assertEquals("CONSTRAINED httpGate peak must stay at 5 before upgrade", 5, peakWorldHttp.get())

            // 3. Live upgrade back to STANDARD must immediately wake queued waiters up to 8.
            fetcher.updateTierLimits(TextureMemoryTier.STANDARD)
            assertEquals(3, fetcher.maxConcurrent)
            assertEquals(3, fetcher.maxAvatarConcurrent)
            assertEquals(2, fetcher.maxPreloadConcurrent)
            assertEquals(8, fetcher.httpConcurrencyLimit)
            assertTrue(
                "Upgrading to STANDARD must wake 3 queued HTTP waiters to reach 8 concurrent",
                postWorldEightEntered.await(5, TimeUnit.SECONDS),
            )
            assertEquals(8, peakWorldHttp.get())
            val _ = releasePostWorld.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "upgraded world HTTP batch")
            postWorldIds.forEach { id ->
                assertNotNull("World texture $id must complete after upgrade", fetcher.peek(id))
            }

            // 4. Downgrade to CONSTRAINED again and verify preloadHttpGate caps at 1, then wakes to 2 on upgrade.
            fetcher.updateTierLimits(TextureMemoryTier.CONSTRAINED)
            assertEquals(1, fetcher.maxPreloadConcurrent)
            postPreloadIds.forEach { assertTrue(fetcher.requestMip(it, targetMaxDimension = 32)) }
            assertTrue("1 CONSTRAINED preload must enter http.get", postPreloadOneEntered.await(5, TimeUnit.SECONDS))
            delay(50)
            assertEquals("CONSTRAINED preloadHttpGate must bound active preloads to 1", 1, activePreloadHttp.get())
            assertEquals("CONSTRAINED preloadHttpGate peak must stay at 1 before upgrade", 1, peakPreloadHttp.get())

            fetcher.updateTierLimits(TextureMemoryTier.STANDARD)
            assertEquals(2, fetcher.maxPreloadConcurrent)
            assertTrue(
                "Upgrading to STANDARD must wake a queued preload waiter to reach 2 concurrent",
                postPreloadTwoEntered.await(5, TimeUnit.SECONDS),
            )
            val _ = releasePostPreload.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "upgraded preload HTTP batch")
            assertEquals(2, peakPreloadHttp.get())
            postPreloadIds.forEach { id ->
                assertNotNull("Preload mip $id must complete after upgrade", fetcher.peekMip(id))
            }
        } finally {
            val _ = releaseInitial.complete(Unit)
            val _ = releasePostWorld.complete(Unit)
            val _ = releasePostPreload.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun updateTierLimitsResizesWorldAndAvatarDecodeGatesLiveWithoutCancellingInFlight() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val j2k32 = solidJ2k(32)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, j2k32)

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        val standardParallelTarget = minOf(3, Runtime.getRuntime().availableProcessors()).coerceAtLeast(2)

        suspend fun verifyDecodeLane(highPriority: Boolean) {
            val activeDecodes = AtomicInteger(0)
            val peakDecodes = AtomicInteger(0)
            val phase = AtomicInteger(0)
            val initialEntered = CountDownLatch(standardParallelTarget)
            val releaseInitial = CountDownLatch(1)
            val constrainedTwoEntered = CountDownLatch(2)
            val upgradedThreeEntered = CountDownLatch(standardParallelTarget)
            val releasePost = CountDownLatch(1)

            val compressor = TextureBlockCompressor { _, _, _, _, _ ->
                val cur = activeDecodes.incrementAndGet()
                peakDecodes.accumulateAndGet(cur, ::maxOf)
                try {
                    if (phase.get() == 0) {
                        initialEntered.countDown()
                        val _ = releaseInitial.await(5, TimeUnit.SECONDS)
                    } else {
                        constrainedTwoEntered.countDown()
                        upgradedThreeEntered.countDown()
                        val _ = releasePost.await(5, TimeUnit.SECONDS)
                    }
                    null
                } finally {
                    activeDecodes.decrementAndGet()
                }
            }

            val laneScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val fetcher = TextureFetcher.forMemoryTier(
                    tier = TextureMemoryTier.STANDARD,
                    http = http,
                    scope = laneScope,
                    capability = { "https://sim.example/GetTexture" },
                    generateCpuMipChain = false,
                    blockCompressor = compressor,
                    initialCompressionProfile = TextureCompressionProfile(
                        opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                        alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
                    ),
                )

                // Phase 0: Downgrade while STANDARD decodes are actively holding permits.
                val initialIds = List(standardParallelTarget) { UUID.randomUUID() }
                initialIds.forEach { assertTrue(fetcher.request(it, highPriority = highPriority)) }
                assertTrue(
                    "Initial decodes must enter decodeGate before downgrade",
                    initialEntered.await(5, TimeUnit.SECONDS),
                )

                fetcher.updateTierLimits(TextureMemoryTier.CONSTRAINED)
                assertEquals(2, if (highPriority) fetcher.maxAvatarConcurrent else fetcher.maxConcurrent)

                releaseInitial.countDown()
                laneScope.awaitIdle(timeoutMs = 5_000L, what = "in-flight decode batch (highPriority=$highPriority)")
                initialIds.forEach { id ->
                    assertNotNull("In-flight decode $id must complete after downgrade", fetcher.peek(id))
                }

                // Phase 1: Post-downgrade decodes must cap at 2, then wake queued waiters on upgrade to STANDARD.
                phase.set(1)
                peakDecodes.set(0)
                val postIds = List(4) { UUID.randomUUID() }
                postIds.forEach { assertTrue(fetcher.request(it, highPriority = highPriority)) }
                assertTrue(
                    "2 CONSTRAINED decodes must enter decodeGate",
                    constrainedTwoEntered.await(5, TimeUnit.SECONDS),
                )
                delay(50)
                assertEquals(
                    "CONSTRAINED decode gate must bound active decodes to 2 (highPriority=$highPriority)",
                    2,
                    activeDecodes.get(),
                )
                assertEquals(
                    "CONSTRAINED decode gate peak must stay at 2 before upgrade (highPriority=$highPriority)",
                    2,
                    peakDecodes.get(),
                )

                fetcher.updateTierLimits(TextureMemoryTier.STANDARD)
                assertEquals(3, if (highPriority) fetcher.maxAvatarConcurrent else fetcher.maxConcurrent)
                if (standardParallelTarget >= 3) {
                    assertTrue(
                        "Upgrading to STANDARD must wake a queued decode waiter to reach 3 (highPriority=$highPriority)",
                        upgradedThreeEntered.await(5, TimeUnit.SECONDS),
                    )
                    assertEquals(3, peakDecodes.get())
                }
                releasePost.countDown()
                laneScope.awaitIdle(timeoutMs = 5_000L, what = "post-upgrade decode batch (highPriority=$highPriority)")
                postIds.forEach { id ->
                    assertNotNull("Post-downgrade decode $id must complete", fetcher.peek(id))
                }
            } finally {
                releaseInitial.countDown()
                releasePost.countDown()
                laneScope.cancel()
            }
        }

        try {
            verifyDecodeLane(highPriority = false)
            verifyDecodeLane(highPriority = true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellingPreloadHoldingNestedHttpPermitsReleasesBothGates() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val j2k32 = solidJ2k(32)
        val cancelledPreloadId = UUID.randomUUID()
        val preloadEntered = CompletableDeferred<Unit>()
        val holdCancelledPreload = CompletableDeferred<Unit>()
        val postWorldEntered = CountDownLatch(5)
        val releasePostWorld = CompletableDeferred<Unit>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (cancelledPreloadId.toString() in url) {
                    val _ = preloadEntered.complete(Unit)
                    holdCancelledPreload.await()
                    return HttpResponse(200, j2k32)
                }
                postWorldEntered.countDown()
                releasePostWorld.await()
                return HttpResponse(200, j2k32)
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

        try {
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
            )

            // Hold both preloadHttpGate (1/1) and httpGate (1/5), then cancel via clear().
            assertTrue(fetcher.requestMip(cancelledPreloadId, targetMaxDimension = 32))
            withTimeout(5_000) { preloadEntered.await() }
            fetcher.clear()
            scope.awaitIdle(timeoutMs = 5_000L, what = "cancelled preload cleanup")

            // All 5 httpGate permits must be available again (no leaked httpGate permit).
            val worldIds = List(5) { UUID.randomUUID() }
            worldIds.forEach { assertTrue(fetcher.request(it)) }
            assertTrue(
                "All 5 CONSTRAINED httpGate slots must be available after preload cancellation",
                postWorldEntered.await(5, TimeUnit.SECONDS),
            )
            val _ = releasePostWorld.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "post-cancel world batch")

            // preloadHttpGate (1/1) must also be available again (no leaked preloadHttpGate permit).
            val freshPreloadId = UUID.randomUUID()
            assertTrue(fetcher.requestMip(freshPreloadId, targetMaxDimension = 32))
            scope.awaitIdle(timeoutMs = 5_000L, what = "post-cancel preload")
            assertNotNull("Fresh preload must succeed without deadlock", fetcher.peekMip(freshPreloadId))
        } finally {
            val _ = holdCancelledPreload.complete(Unit)
            val _ = releasePostWorld.complete(Unit)
            scope.cancel()
        }
    }
}
