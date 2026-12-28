package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater

/**
 * Deterministic concurrency and clear-interleaving regression tests for post-insert generation
 * guards, lock-guarded publication, and [CancellationException] propagation across [SoundFetcher],
 * [CapabilityAssetCache], [TextureFetcher], and [MeshFetcher].
 *
 * Stress workers are cooperative and bounded: they yield every iteration, honour cancellation,
 * and stop after [MAX_STRESS_WORKER_ITERATIONS] even if the clearer thread is starved. An
 * unbounded non-suspending spin here previously ignored the join timeout (runBlocking waits for
 * non-cooperative children), hung its Gradle fork, and failed `:core:test` on the whole-task
 * 5-minute timeout with ~1,465 queued tests never run (Publish #622/#623).
 */
class FetcherGenerationGuardTest {
    private val rev5Bytes: ByteArray =
        File(javaClass.getResource("/j2k/rev5.j2k")!!.toURI()).readBytes()
    private val checker128Bytes: ByteArray =
        javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()

    // ---- SoundFetcher ---------------------------------------------------------------------------

    @Test
    fun soundFetcherClearDuringHttpAndCapabilityNeverHangsFetchOrCachesCancellation() = runBlocking {
        val id = UUID.randomUUID()
        val activeCap = AtomicReference("https://grid-a.example/ViewerAsset")
        val oggGridA = minimalOggVorbisBytes(44100)
        val oggGridB = minimalOggVorbisBytes(22050)
        val httpEntered = CompletableDeferred<Unit>()
        val releaseGridA = CompletableDeferred<Unit>()
        val clearInCapOnce = AtomicBoolean(false)
        lateinit var fetcher: SoundFetcher

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url.startsWith("https://grid-a.example/")) {
                    val _ = httpEntered.complete(Unit)
                    releaseGridA.await()
                    return HttpResponse(200, oggGridA)
                }
                return HttpResponse(200, oggGridB)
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
        try {
            fetcher = SoundFetcher(
                http = http,
                scope = scope,
                capability = {
                    val cap = activeCap.get()
                    if (clearInCapOnce.compareAndSet(true, false)) {
                        fetcher.clear()
                    }
                    cap
                },
            )

            // Case 1: clear() while HTTP request is in flight.
            val fetchA = async(Dispatchers.IO) {
                runCatching { fetcher.fetch(id) }
            }
            withTimeout(5_000) { httpEntered.await() }
            fetcher.clear()
            activeCap.set("https://grid-b.example/ViewerAsset")
            val _ = releaseGridA.complete(Unit)

            val outcomeA = withTimeout(5_000) { fetchA.await() }
            assertTrue(
                "Cancelled pre-clear fetch must propagate CancellationException instead of hanging or poisoning",
                outcomeA.exceptionOrNull() is CancellationException,
            )
            assertNull("Pre-clear sound must not be cached", fetcher.peek(id))
            assertNull("CancellationException must not be cached as failure", fetcher.failure(id))

            // Case 2: clear() interleaved right inside capability() before requestEntry acquires lock.
            clearInCapOnce.set(true)
            val soundB = withTimeout(5_000) { fetcher.fetch(id).getOrThrow() }
            assertEquals("Post-clear fetch must load Grid B sound", 22050, soundB.info.sampleRate)
            assertEquals(22050, fetcher.peek(id)?.info?.sampleRate)
        } finally {
            val _ = releaseGridA.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun soundFetcherConcurrentRequestFetchAndClearStressNeverHangsOrPoisons() = runBlocking {
        val ids = List(6) { UUID.randomUUID() }
        val activeCap = AtomicReference("https://grid-a.example/ViewerAsset")
        val oggGridA = minimalOggVorbisBytes(44100)
        val oggGridB = minimalOggVorbisBytes(22050)

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url.startsWith("https://grid-a.example/")) {
                HttpResponse(200, oggGridA)
            } else {
                HttpResponse(200, oggGridB)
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
        try {
            val fetcher = SoundFetcher(http = http, scope = scope, capability = { activeCap.get() })
            val stop = AtomicBoolean(false)

            val workers = List(4) { workerIdx ->
                launch(Dispatchers.Default) {
                    var iter = 0
                    while (!stop.get() && isActive && iter < MAX_STRESS_WORKER_ITERATIONS) {
                        val id = ids[(workerIdx + iter) % ids.size]
                        if (iter % 2 == 0) {
                            fetcher.request(id)
                        } else {
                            try {
                                val _ = fetcher.fetch(id)
                            } catch (_: CancellationException) {
                                // Expected when clear() interleaves.
                            }
                        }
                        val _ = fetcher.peek(id)
                        yield()
                        iter++
                    }
                }
            }
            val clearer = launch(Dispatchers.IO) {
                repeat(40) {
                    fetcher.clear()
                    yield()
                }
                stop.set(true)
            }

            try {
                withTimeout(10_000) {
                    clearer.join()
                    workers.joinAll()
                }
            } finally {
                stop.set(true)
            }

            // Switch to Grid B and clear once; every ID must cleanly load Grid B with no hangs or stale failures.
            activeCap.set("https://grid-b.example/ViewerAsset")
            fetcher.clear()
            for (id in ids) {
                assertNull("No CancellationException may remain cached for $id", fetcher.failure(id))
                val sound = withTimeout(5_000) { fetcher.fetch(id).getOrThrow() }
                assertEquals(22050, sound.info.sampleRate)
            }
        } finally {
            scope.cancel()
        }
    }

    // ---- CapabilityAssetCache -------------------------------------------------------------------

    @Test
    fun capabilityAssetCacheClearDuringCapabilityAndHttpNeverCachesCancelledOrFailedJobs() = runBlocking {
        val id = UUID.randomUUID()
        val activeCap = AtomicReference("https://grid-a.example/ViewerAsset")
        val clearInCapOnce = AtomicBoolean(true)
        val httpEntered = CompletableDeferred<Unit>()
        val releaseGridA = CompletableDeferred<Unit>()
        lateinit var cache: CapabilityAssetCache<String>

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url.startsWith("https://grid-a.example/")) {
                    val _ = httpEntered.complete(Unit)
                    releaseGridA.await()
                    return HttpResponse(200, "grid-a".toByteArray(Charsets.UTF_8))
                }
                return HttpResponse(200, "grid-b".toByteArray(Charsets.UTF_8))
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
        try {
            cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = {
                    val cap = activeCap.get()
                    if (clearInCapOnce.compareAndSet(true, false)) {
                        // Simulate clear() racing right before putIfAbsent().
                        cache.clear()
                    }
                    cap
                },
                queryParam = "material_id",
                label = "Material",
                maxCachedBytes = 1024L * 1024L,
                sizeOf = { it.length.toLong() },
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            // Trigger request while clear() fires inside capability().
            val first = cache.request(id)!!
            withTimeout(5_000) { httpEntered.await() }

            // Now clear() while HTTP is in flight and switch to Grid B.
            cache.clear()
            activeCap.set("https://grid-b.example/ViewerAsset")
            val _ = releaseGridA.complete(Unit)

            val firstOutcome = runCatching { withTimeout(5_000) { first.await() } }
            assertTrue(
                "Cancelled pre-clear Deferred must throw CancellationException, not return Result.failure",
                firstOutcome.exceptionOrNull() is CancellationException,
            )
            assertNull("No stale Grid A value may remain in cache", cache.peek(id))
            assertNull("No CancellationException may be cached as failure", cache.failure(id))
            assertEquals(0, cache.pending)

            // Subsequent request must fetch fresh Grid B asset.
            val second = withTimeout(5_000) { cache.request(id)!!.await().getOrThrow() }
            assertEquals("grid-b", second)
            assertEquals("grid-b", cache.peek(id))
        } finally {
            val _ = releaseGridA.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun capabilityAssetCacheConcurrentRequestAndClearStressNeverRetainsCancelledJobs() = runBlocking {
        val ids = List(8) { UUID.randomUUID() }
        val activeCap = AtomicReference("https://grid-a.example/ViewerAsset")

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val payload = if (url.startsWith("https://grid-a.example/")) "grid-a" else "grid-b"
                return HttpResponse(200, payload.toByteArray(Charsets.UTF_8))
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
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { activeCap.get() },
                queryParam = "material_id",
                label = "Material",
                maxCachedBytes = 1024L * 1024L,
                sizeOf = { it.length.toLong() },
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            val stop = AtomicBoolean(false)
            val workers = List(4) { workerIdx ->
                launch(Dispatchers.Default) {
                    var iter = 0
                    while (!stop.get() && isActive && iter < MAX_STRESS_WORKER_ITERATIONS) {
                        val id = ids[(workerIdx + iter) % ids.size]
                        val deferred = cache.request(id)
                        if (deferred != null) {
                            try {
                                val _ = deferred.await()
                            } catch (_: CancellationException) {
                                // Expected on concurrent clear().
                            }
                        }
                        yield()
                        iter++
                    }
                }
            }
            val clearer = launch(Dispatchers.IO) {
                repeat(50) {
                    cache.clear()
                    yield()
                }
                stop.set(true)
            }

            try {
                withTimeout(10_000) {
                    clearer.join()
                    workers.joinAll()
                }
            } finally {
                stop.set(true)
            }

            activeCap.set("https://grid-b.example/ViewerAsset")
            cache.clear()
            for (id in ids) {
                assertNull("No stale failure for $id", cache.failure(id))
                val value = withTimeout(5_000) { cache.request(id)!!.await().getOrThrow() }
                assertEquals("grid-b", value)
            }
        } finally {
            scope.cancel()
        }
    }

    // ---- TextureFetcher -------------------------------------------------------------------------

    @Test
    fun textureFetcherClearDuringRequestForDistanceNeverCachesCancellationFailureAndReloadsNewGrid() = runBlocking {
        val id = UUID.randomUUID()
        val activeCap = AtomicReference("https://grid-a.example/GetTexture")
        val httpEntered = CompletableDeferred<Unit>()
        val releaseGridA = CompletableDeferred<Unit>()
        val gridBRequests = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url.startsWith("https://grid-a.example/")) {
                    val _ = httpEntered.complete(Unit)
                    releaseGridA.await()
                    return HttpResponse(200, rev5Bytes) // 61x61
                }
                val _ = gridBRequests.incrementAndGet()
                return HttpResponse(200, checker128Bytes) // 128x128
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
        try {
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { activeCap.get() },
            )

            assertTrue(fetcher.requestAvatarProgressive(id))
            withTimeout(5_000) { httpEntered.await() }

            fetcher.clear()
            activeCap.set("https://grid-b.example/GetTexture")
            val _ = releaseGridA.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "Grid A texture job cancelled")

            assertNull("Pre-clear texture must not be cached", fetcher.peekBest(id))
            assertNull("CancellationException must not be stored as failure", fetcher.failure(id))
            assertNull("requestedTargets must be cleared", fetcher.requestedTargetDimension(id))
            assertEquals(0L, fetcher.decodedFullBytes)

            // Subsequent request must load Grid B's 128x128 texture without requiring another clear.
            assertTrue(fetcher.request(id))
            scope.awaitIdle(timeoutMs = 5_000L, what = "Grid B texture decoded")

            val gridB = fetcher.peek(id)
            assertNotNull("Grid B texture must decode cleanly after clear", gridB)
            assertEquals(128, gridB!!.width)
            assertTrue(gridBRequests.get() >= 1)
        } finally {
            val _ = releaseGridA.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherRequestMipClearNeverPromotesPreClearTextureToFullCacheOrRawMemLru() = runBlocking {
        val smallId = UUID.randomUUID()
        val largeId = UUID.randomUUID()
        val activeCap = AtomicReference<String?>("https://grid-a.example/GetTexture")
        val smallEntered = CompletableDeferred<Unit>()
        val largeEntered = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                smallId.toString() in url -> {
                    val _ = smallEntered.complete(Unit)
                    releaseAll.await()
                    HttpResponse(200, rev5Bytes) // 61x61 <= 64 -> promotion path
                }

                largeId.toString() in url -> {
                    val _ = largeEntered.complete(Unit)
                    releaseAll.await()
                    HttpResponse(200, checker128Bytes) // 128x128 -> preview + rawMemLru path
                }

                else -> HttpResponse(404, ByteArray(0))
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
        try {
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { activeCap.get() },
                diskCache = null,
            )

            assertTrue(fetcher.requestMip(smallId, targetMaxDimension = 64))
            assertTrue(fetcher.requestMip(largeId, targetMaxDimension = 32))
            withTimeout(5_000) {
                smallEntered.await()
                largeEntered.await()
            }

            fetcher.clear()
            activeCap.set(null)
            val _ = releaseAll.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "pre-clear mip jobs settled")

            assertNull("Pre-clear small mip must not promote to fullCache", fetcher.peek(smallId))
            assertNull("Pre-clear small mip must not remain in mipCache", fetcher.peekMip(smallId))
            assertNull("Pre-clear requestedTargets must not remain", fetcher.requestedTargetDimension(smallId))
            assertNull("Pre-clear large mip must not remain in mipCache", fetcher.peekMip(largeId))
            assertNull("No CancellationException may be cached", fetcher.failure(smallId))
            assertNull("No CancellationException may be cached", fetcher.failure(largeId))
            assertEquals(0L, fetcher.decodedFullBytes)
            assertEquals(0L, fetcher.decodedMipBytes)
            assertFalse(
                "Pre-clear raw bytes must not leak into rawMemLru (request with null capability must return false)",
                fetcher.request(largeId),
            )
        } finally {
            val _ = releaseAll.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherConcurrentRequestAndClearStressNeverPoisonsOrBleeds() = runBlocking {
        val ids = List(6) { UUID.randomUUID() }
        val activeCap = AtomicReference("https://grid-a.example/GetTexture")

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url.startsWith("https://grid-a.example/")) {
                HttpResponse(200, rev5Bytes) // 61x61
            } else {
                HttpResponse(200, checker128Bytes) // 128x128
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
        try {
            val fetcher = TextureFetcher(http = http, scope = scope, capability = { activeCap.get() })
            val stop = AtomicBoolean(false)

            val workers = List(4) { workerIdx ->
                launch(Dispatchers.Default) {
                    var iter = 0
                    while (!stop.get() && isActive && iter < MAX_STRESS_WORKER_ITERATIONS) {
                        val id = ids[(workerIdx + iter) % ids.size]
                        when (iter % 3) {
                            0 -> {
                                val _ = fetcher.requestForDistance(id, targetMaxDimension = 128)
                            }

                            1 -> {
                                val _ = fetcher.requestMip(id, targetMaxDimension = 64)
                            }

                            else -> {
                                val _ = fetcher.peekBest(id)
                            }
                        }
                        yield()
                        iter++
                    }
                }
            }
            val clearer = launch(Dispatchers.IO) {
                repeat(40) {
                    fetcher.clear()
                    yield()
                }
                stop.set(true)
            }

            try {
                withTimeout(10_000) {
                    clearer.join()
                    workers.joinAll()
                }
            } finally {
                stop.set(true)
            }
            scope.awaitIdle(timeoutMs = 5_000L, what = "stress texture jobs settled")

            activeCap.set("https://grid-b.example/GetTexture")
            fetcher.clear()
            scope.awaitIdle(timeoutMs = 5_000L, what = "post-clear texture jobs settled")

            for (id in ids) {
                assertNull("No stale failure for $id", fetcher.failure(id))
                assertTrue(fetcher.request(id))
            }
            scope.awaitIdle(timeoutMs = 5_000L, what = "Grid B textures decoded")

            for (id in ids) {
                val tex = fetcher.peek(id)
                assertNotNull("Grid B texture $id must load cleanly", tex)
                assertEquals("Grid B texture must be 128x128, not stale Grid A 61x61", 128, tex!!.width)
            }
        } finally {
            scope.cancel()
        }
    }

    // ---- MeshFetcher ----------------------------------------------------------------------------

    @Test
    fun meshFetcherPeekAndLoadedMeshesNeverLeakPreClearMeshWhenClearRacesDecode() = runBlocking {
        val id = UUID.randomUUID()
        val meshGridA = twoLodMeshAsset(highTris = 2, lowTris = 1)
        val meshGridB = twoLodMeshAsset(highTris = 3, lowTris = 1)
        val activeCap = AtomicReference("https://grid-a.example/GetMesh2")

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url.startsWith("https://grid-a.example/")) {
                HttpResponse(200, meshGridA)
            } else {
                HttpResponse(200, meshGridB)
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
        try {
            val fetcher = MeshFetcher(http = http, scope = scope, capability = { activeCap.get() })

            // Download Grid A mesh raw bytes and decode high_lod so downloads.peek(id) is populated.
            val initial = withTimeout(5_000) { fetcher.request(id, preferredLod = "high_lod")!!.await().getOrThrow() }
            assertEquals("high_lod", initial.lod)

            // Inject a clear() mid-decode during synchronous peek(id, "lowest_lod").
            val clearOnPeek = AtomicBoolean(true)
            fetcher.meshDecoder = { bytes, lod, maxBytes ->
                val decoded = LlMesh.decode(bytes, lod, maxBytes)
                if (lod == "lowest_lod" && clearOnPeek.compareAndSet(true, false)) {
                    fetcher.clear()
                }
                decoded
            }

            val peeked = fetcher.peek(id, "lowest_lod")
            assertNull("peek() must return null when clear() raced synchronous decode", peeked)
            assertNull("Pre-clear mesh must not populate decoded cache", fetcher.peek(id, "lowest_lod"))
            assertNull("Pre-clear mesh must not populate triangleCounts", fetcher.peekTriangleCount(id))
            assertEquals("Pre-clear mesh must not populate decodedLru", 0, fetcher.decodedCacheEntryCount)
            assertEquals(0L, fetcher.decodedCacheBytes)

            // Re-populate raw bytes on Grid A, then clear() mid-decode during loadedMeshes().
            fetcher.meshDecoder = LlMesh::decode
            val _ = withTimeout(5_000) { fetcher.request(id, preferredLod = "lowest_lod")!!.await().getOrThrow() }
            // Trim decoded so loadedMeshes() takes the downloads.completedEntries() synchronous decode branch.
            fetcher.trimMemory()
            // Re-download raw bytes only via request(lowest_lod) then clear decoded via a fresh fetcher with only raw bytes:
            // Better: request high_lod on a fresh id2, then test loadedMeshes() by hooking meshDecoder before loadedMeshes().
            val id2 = UUID.randomUUID()
            val _ = withTimeout(5_000) { fetcher.request(id2, preferredLod = "lowest_lod")!!.await().getOrThrow() }
            // Evict id2's decoded entry while keeping raw bytes by lowering decoded entries to 1 and requesting id3.
            val id3 = UUID.randomUUID()
            fetcher.updateCacheLimits(maxRawCacheBytes = 1024L * 1024L, maxDecodedEntries = 1)
            val _ = withTimeout(5_000) { fetcher.request(id3, preferredLod = "high_lod")!!.await().getOrThrow() }
            assertEquals("Only id3 should remain in decoded LRU while id2 raw bytes stay cached", 1, fetcher.decodedCacheEntryCount)

            val clearOnLoaded = AtomicBoolean(true)
            fetcher.meshDecoder = { bytes, lod, maxBytes ->
                val decoded = LlMesh.decode(bytes, lod, maxBytes)
                if (lod == null && clearOnLoaded.compareAndSet(true, false)) {
                    fetcher.clear()
                }
                decoded
            }
            val snapshot = fetcher.loadedMeshes()
            assertTrue("loadedMeshes() must return empty when clear() raced decode", snapshot.isEmpty())
            assertNull("Pre-clear mesh must not leak into triangleCounts after loadedMeshes()", fetcher.peekTriangleCount(id2))
            assertEquals(0, fetcher.decodedCacheEntryCount)
            assertEquals(0L, fetcher.decodedCacheBytes)

            // Switch to Grid B and confirm clean load.
            fetcher.meshDecoder = LlMesh::decode
            activeCap.set("https://grid-b.example/GetMesh2")
            val gridBMesh = withTimeout(5_000) { fetcher.request(id)!!.await().getOrThrow() }
            assertEquals(3, gridBMesh.faces.single().indices.size / 3)
            assertEquals(3, fetcher.peekTriangleCount(id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun meshFetcherPeekNonBlockingAndRequestClearNeverRetainCancelledDeferred() = runBlocking {
        val id = UUID.randomUUID()
        val meshGridA = twoLodMeshAsset(highTris = 2, lowTris = 1)
        val meshGridB = twoLodMeshAsset(highTris = 3, lowTris = 1)
        val activeCap = AtomicReference("https://grid-a.example/GetMesh2")
        val decodeStarted = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url.startsWith("https://grid-a.example/")) {
                HttpResponse(200, meshGridA)
            } else {
                HttpResponse(200, meshGridB)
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
        try {
            val fetcher = MeshFetcher(http = http, scope = scope, capability = { activeCap.get() })

            // Download Grid A high_lod so raw bytes are cached.
            val _ = withTimeout(5_000) { fetcher.request(id, preferredLod = "high_lod")!!.await().getOrThrow() }

            // Block async decode of lowest_lod triggered by peekNonBlocking().
            fetcher.meshDecoder = { bytes, lod, maxBytes ->
                if (lod == "lowest_lod") {
                    decodeStarted.countDown()
                    val _ = releaseDecode.await(5, TimeUnit.SECONDS)
                }
                LlMesh.decode(bytes, lod, maxBytes)
            }

            assertNull(fetcher.peekNonBlocking(id, "lowest_lod"))
            assertTrue("peekNonBlocking decode must start", decodeStarted.await(5, TimeUnit.SECONDS))

            fetcher.clear()
            activeCap.set("https://grid-b.example/GetMesh2")
            releaseDecode.countDown()
            scope.awaitIdle(timeoutMs = 5_000L, what = "cancelled peekNonBlocking decode settled")

            assertNull("No stale mesh may remain", fetcher.peek(id, "lowest_lod"))
            assertNull("No CancellationException failure may remain", fetcher.failure(id))
            assertNull("No stale triangleCount may remain", fetcher.peekTriangleCount(id))
            assertEquals(0, fetcher.decodedCacheEntryCount)

            fetcher.meshDecoder = LlMesh::decode
            val fresh = withTimeout(5_000) { fetcher.request(id)!!.await().getOrThrow() }
            assertEquals(3, fresh.faces.single().indices.size / 3)
        } finally {
            releaseDecode.countDown()
            scope.cancel()
        }
    }

    @Test
    fun meshFetcherConcurrentRequestPeekAndClearStressNeverBleedsAcrossGridSwitch() = runBlocking {
        val ids = List(6) { UUID.randomUUID() }
        val meshGridA = twoLodMeshAsset(highTris = 2, lowTris = 1)
        val meshGridB = twoLodMeshAsset(highTris = 3, lowTris = 1)
        val activeCap = AtomicReference("https://grid-a.example/GetMesh2")

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = if (url.startsWith("https://grid-a.example/")) {
                HttpResponse(200, meshGridA)
            } else {
                HttpResponse(200, meshGridB)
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
        try {
            val fetcher = MeshFetcher(http = http, scope = scope, capability = { activeCap.get() })
            val stop = AtomicBoolean(false)

            val workers = List(4) { workerIdx ->
                launch(Dispatchers.Default) {
                    var iter = 0
                    while (!stop.get() && isActive && iter < MAX_STRESS_WORKER_ITERATIONS) {
                        val id = ids[(workerIdx + iter) % ids.size]
                        when (iter % 4) {
                            0 -> {
                                val d = fetcher.request(id)
                                if (d != null) {
                                    try {
                                        val _ = d.await()
                                    } catch (_: CancellationException) {
                                        // Expected on clear().
                                    }
                                }
                            }

                            1 -> {
                                val _ = fetcher.peek(id, "lowest_lod")
                            }

                            2 -> {
                                val _ = fetcher.peekNonBlocking(id, "lowest_lod")
                            }

                            else -> {
                                val _ = fetcher.loadedMeshes()
                            }
                        }
                        yield()
                        iter++
                    }
                }
            }
            val clearer = launch(Dispatchers.IO) {
                repeat(40) {
                    fetcher.clear()
                    yield()
                }
                stop.set(true)
            }

            try {
                withTimeout(10_000) {
                    clearer.join()
                    workers.joinAll()
                }
            } finally {
                stop.set(true)
            }
            scope.awaitIdle(timeoutMs = 5_000L, what = "stress mesh jobs settled")

            activeCap.set("https://grid-b.example/GetMesh2")
            fetcher.clear()
            scope.awaitIdle(timeoutMs = 5_000L, what = "post-clear mesh jobs settled")

            val results = withTimeout(5_000) {
                ids.map { id ->
                    assertNull("No stale failure for $id", fetcher.failure(id))
                    async { fetcher.request(id)!!.await().getOrThrow() }
                }.awaitAll()
            }
            for (mesh in results) {
                assertEquals("Grid B mesh must have 3 triangles, not stale Grid A 2", 3, mesh.faces.single().indices.size / 3)
            }
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        /**
         * Hard bound per stress worker. The clearer normally sets `stop` after 40-50 clears,
         * long before this cap; the cap only guarantees termination if the clearer is starved
         * by the workers it is racing.
         */
        const val MAX_STRESS_WORKER_ITERATIONS = 5_000
    }

    // ---- Fixture Builders -----------------------------------------------------------------------

    private fun minimalOggVorbisBytes(sampleRate: Int): ByteArray {
        val vorbisId = ByteArray(30)
        vorbisId[0] = 1
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(vorbisId, 1)
        vorbisId[11] = 1
        vorbisId[12] = (sampleRate and 0xFF).toByte()
        vorbisId[13] = ((sampleRate ushr 8) and 0xFF).toByte()
        vorbisId[14] = ((sampleRate ushr 16) and 0xFF).toByte()
        vorbisId[15] = ((sampleRate ushr 24) and 0xFF).toByte()

        val page = ByteArrayOutputStream()
        page.write("OggS".toByteArray(Charsets.US_ASCII))
        page.write(0)
        page.write(2)
        page.write(ByteArray(8))
        page.write(ByteArray(4))
        page.write(ByteArray(4))
        page.write(ByteArray(4))
        page.write(1)
        page.write(vorbisId.size)
        page.write(vorbisId)
        return page.toByteArray()
    }

    private fun twoLodMeshAsset(highTris: Int, lowTris: Int): ByteArray {
        val highIndices = IntArray(highTris * 3) { i ->
            when (i % 3) {
                0 -> 0
                1 -> 1
                else -> if ((i / 3) % 2 == 0) 2 else 3
            }
        }
        val lowIndices = IntArray(lowTris * 3) { i -> i % 3 }
        val high = deflate(submesh(highIndices))
        val low = deflate(submesh(lowIndices))
        val header = BinaryLlsdBuilder().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("lowest_lod").map(2).key("offset").int(high.size).key("size").int(low.size).endMap()
            .endMap().bytes()
        return header + high + low
    }

    private fun submesh(tris: IntArray): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        return BinaryLlsdBuilder().arr(1).map(5)
            .key("Position").bin(u16s(*verts))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(u16s(*tris))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
    }

    private fun u16s(vararg v: Int): ByteArray {
        val o = ByteArrayOutputStream()
        for (x in v) {
            o.write(x and 0xFF)
            o.write(x ushr 8)
        }
        return o.toByteArray()
    }

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater()
        d.setInput(b)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private class BinaryLlsdBuilder {
        val out = ByteArrayOutputStream()
        fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
        fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
        fun key(k: String) = apply {
            val _ = raw('k'.code).i32(k.length)
            out.write(k.toByteArray())
        }
        fun int(v: Int) = apply { val _ = raw('i'.code).i32(v) }
        fun real(v: Double) = apply {
            val _ = raw('r'.code)
            out.write(ByteBuffer.allocate(8).putDouble(v).array())
        }
        fun bin(b: ByteArray) = apply {
            val _ = raw('b'.code).i32(b.size)
            out.write(b)
        }
        fun map(n: Int) = raw('{'.code).i32(n)
        fun endMap() = raw('}'.code)
        fun arr(n: Int) = raw('['.code).i32(n)
        fun endArr() = raw(']'.code)
        fun bytes() = out.toByteArray()
    }
}
