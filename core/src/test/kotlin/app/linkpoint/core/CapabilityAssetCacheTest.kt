package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.capabilityAssetUrl
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.SculptFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CapabilityAssetCacheTest {
    private data class RecordedGet(
        val url: String,
        val headers: Map<String, String>,
        val timeoutMs: Int,
    )

    private class RecordingHttp(
        private val handler: suspend (RecordedGet) -> HttpResponse,
    ) : Http {
        val gets = CopyOnWriteArrayList<RecordedGet>()

        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            val req = RecordedGet(url, headers, timeoutMs)
            gets += req
            return handler(req)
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

    @Test
    fun raceDeduplicatesDownloadAndCancelsLosingJob() = runBlocking {
        val id = UUID.randomUUID()
        val capBarrier = CountDownLatch(2)
        val enteredHttp = CompletableDeferred<Unit>()
        val releaseHttp = CompletableDeferred<Unit>()
        val httpCalls = AtomicInteger(0)

        val http = RecordingHttp {
            httpCalls.incrementAndGet()
            enteredHttp.complete(Unit)
            releaseHttp.await()
            HttpResponse(200, "mesh-bytes".toByteArray(Charsets.UTF_8))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = {
                    capBarrier.countDown()
                    assertTrue("both callers must reach capability()", capBarrier.await(5, TimeUnit.SECONDS))
                    "https://sim.example/cap/GetMesh2"
                },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            val caller1 = async(Dispatchers.IO) { cache.request(id)!! }
            val caller2 = async(Dispatchers.IO) { cache.request(id)!! }

            val d1 = caller1.await()
            val d2 = caller2.await()
            assertSame("losing putIfAbsent caller must join the winning Deferred", d1, d2)

            withTimeout(5_000) { enteredHttp.await() }
            assertEquals("only the winning job may perform the HTTP download", 1, httpCalls.get())
            assertEquals(1, cache.pending)
            assertEquals(
                "losing race job must be cancelled and detached from parent scope",
                1,
                scope.coroutineContext[Job]!!.children.count(),
            )

            releaseHttp.complete(Unit)
            assertEquals("mesh-bytes", d1.await().getOrThrow())
            assertEquals("mesh-bytes", cache.peek(id))
            assertEquals(0, cache.pending)
            assertEquals(1, httpCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun querySeparatorSelectsQuestionMarkOrAmpersandFromCapabilityUrl() = runBlocking {
        val idPlain = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val idWithQuery = UUID.fromString("22222222-2222-2222-2222-222222222222")

        assertEquals(
            "https://sim.example/cap/GetMesh2?mesh_id=$idPlain",
            capabilityAssetUrl("https://sim.example/cap/GetMesh2", "mesh_id", idPlain),
        )
        assertEquals(
            "https://sim.example/cap/GetMesh2?region=main&mesh_id=$idWithQuery",
            capabilityAssetUrl("https://sim.example/cap/GetMesh2?region=main", "mesh_id", idWithQuery),
        )

        var activeCap = "https://sim.example/cap/ViewerAsset"
        val http = RecordingHttp { HttpResponse(200, byteArrayOf(42)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { activeCap },
                queryParam = "material_id",
                label = "Material",
            ) { it.single().toInt() }

            assertEquals(42, cache.request(idPlain)!!.await().getOrThrow())
            activeCap = "https://sim.example/cap/ViewerAsset?region_id=abc"
            assertEquals(42, cache.request(idWithQuery)!!.await().getOrThrow())

            assertEquals(
                listOf(
                    "https://sim.example/cap/ViewerAsset?material_id=$idPlain",
                    "https://sim.example/cap/ViewerAsset?region_id=abc&material_id=$idWithQuery",
                ),
                http.gets.map { it.url },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherDownloadsWith30SecondTimeoutAndCachesResultsAndFailures() = runBlocking {
        val animId = UUID.randomUUID()
        val failedId = UUID.randomUUID()
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 4,
                duration = 1.5f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 1.5f,
                loop = true,
                easeInDuration = 0.2f,
                easeOutDuration = 0.2f,
                handPose = 1,
                joints = emptyList(),
            ),
        )

        val http = RecordingHttp { req ->
            if (animId.toString() in req.url) {
                HttpResponse(200, animBytes)
            } else {
                HttpResponse(503, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = AnimFetcher(http, scope, { "https://sim.example/ViewerAsset?cap=1" })

            val first = fetcher.request(animId)!!
            val decoded = first.await().getOrThrow()
            assertEquals(1.5f, decoded.duration, 1e-4f)
            assertEquals(4, decoded.basePriority)
            assertSame(decoded, fetcher.peek(animId))
            assertSame(first, fetcher.request(animId))

            val recorded = http.gets.single()
            assertEquals("https://sim.example/ViewerAsset?cap=1&animation_id=$animId", recorded.url)
            assertTrue(recorded.headers.isEmpty())
            assertEquals(30_000, recorded.timeoutMs)

            val failed = fetcher.request(failedId)!!.await()
            assertTrue(failed.isFailure)
            assertNull(fetcher.peek(failedId))
            assertTrue(fetcher.failure(failedId)?.message?.contains("HTTP 503") == true)

            fetcher.clear()
            assertNull(fetcher.peek(animId))
            assertNull(fetcher.failure(failedId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherEnforcesByteLruEvictionAndRefreshesRecencyOnPeek() = runBlocking {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val sampleAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 3,
            duration = 2.0f,
            emoteName = "smile",
            loopInPoint = 0f,
            loopOutPoint = 2.0f,
            loop = true,
            easeInDuration = 0.25f,
            easeOutDuration = 0.25f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 3,
                    rotations = List(16) { i ->
                        KeyframeAnim.RotKey(i * 0.1f, app.linkpoint.core.scene.Quat.IDENTITY)
                    },
                    positions = List(8) { i ->
                        KeyframeAnim.PosKey(i * 0.2f, app.linkpoint.core.scene.Vec3(0f, 0f, 0f))
                    },
                ),
            ),
        )
        val encoded = AnimDecoder.encode(sampleAnim)
        val decodedSample = AnimDecoder.decode(encoded)
        val singleAnimBytes = AnimFetcher.estimateAnimBytes(decodedSample)
        assertTrue("estimateAnimBytes must be positive", singleAnimBytes > 0L)

        val http = RecordingHttp { HttpResponse(200, encoded) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Budget holds two animations, so loading a third evicts the least-recently-used entry.
            val fetcher = AnimFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/ViewerAsset" },
                maxCachedBytes = singleAnimBytes * 2L,
            )

            assertNotNull(fetcher.request(id1)!!.await().getOrThrow())
            assertNotNull(fetcher.request(id2)!!.await().getOrThrow())
            // Refresh id1 so id2 becomes the LRU victim.
            assertNotNull(fetcher.peek(id1))

            assertNotNull(fetcher.request(id3)!!.await().getOrThrow())
            assertNotNull("Most-recently-peeked animation must stay cached", fetcher.peek(id1))
            assertNull("Least-recently-used animation must be evicted when maxCachedBytes is exceeded", fetcher.peek(id2))
            assertNotNull("Newly decoded animation must stay cached", fetcher.peek(id3))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherTrimMemoryDropsCompletedAnimationsButPreservesFailures() = runBlocking {
        val goodId = UUID.randomUUID()
        val badId = UUID.randomUUID()
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 2,
                duration = 1.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 1.0f,
                loop = false,
                easeInDuration = 0.1f,
                easeOutDuration = 0.1f,
                handPose = 0,
                joints = emptyList(),
            ),
        )
        val http = RecordingHttp { req ->
            if (goodId.toString() in req.url) {
                HttpResponse(200, animBytes)
            } else {
                HttpResponse(500, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = AnimFetcher(http, scope, { "https://sim.example/ViewerAsset" })
            assertNotNull(fetcher.request(goodId)!!.await().getOrThrow())
            assertTrue(fetcher.request(badId)!!.await().isFailure)

            assertNotNull(fetcher.peek(goodId))
            assertNotNull(fetcher.failure(badId))

            fetcher.trimMemory()
            assertNull("trimMemory must drop completed animations from heap", fetcher.peek(goodId))
            assertNotNull("trimMemory must preserve cached failure entries", fetcher.failure(badId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sculptFetcherDownscales128PxMapTo64PxUsingSharedJ2kDiscardHelper() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        assertEquals(128 to 128, J2kHeader.size(checker128))
        assertEquals(0, J2kHeader.discardLevelsFor(checker128, 128))
        assertEquals(1, J2kHeader.discardLevelsFor(checker128, 64))
        assertEquals(2, J2kHeader.discardLevelsFor(checker128, 32))
        assertEquals(0, J2kHeader.discardLevelsFor(byteArrayOf(1, 2, 3), 64))

        val sculptId = UUID.randomUUID()
        val http = RecordingHttp { HttpResponse(200, checker128) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = SculptFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.request(sculptId))

            withTimeout(5_000) {
                while (fetcher.peek(sculptId) == null) delay(10)
            }

            val img = fetcher.peek(sculptId)!!
            assertEquals(64, img.width)
            assertEquals(64, img.height)

            val recorded = http.gets.single()
            assertEquals("https://sim.example/GetTexture?texture_id=$sculptId", recorded.url)
            assertEquals(mapOf("Accept" to "image/x-j2c"), recorded.headers)
            assertEquals(60_000, recorded.timeoutMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherReleaseDropsCompletedPixelsButKeepsFailures() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        val goodId = UUID.randomUUID()
        val badId = UUID.randomUUID()
        val http = RecordingHttp { req ->
            if (goodId.toString() in req.url) {
                HttpResponse(200, checker128)
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.request(goodId))
            assertTrue(fetcher.request(badId))

            withTimeout(5_000) {
                while (fetcher.peek(goodId) == null || fetcher.failure(badId) == null) delay(10)
            }

            assertNotNull(fetcher.peek(goodId))
            fetcher.release(goodId)
            assertNull("released texture pixels must be dropped from session heap", fetcher.peek(goodId))

            fetcher.release(badId)
            assertNotNull("failed texture entry must be retained after release", fetcher.failure(badId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherRequestAvatarProgressivePromotesToFullTexture() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        val texId = UUID.randomUUID()
        val http = RecordingHttp { HttpResponse(200, checker128) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.requestAvatarProgressive(texId))
            withTimeout(5_000) {
                while (fetcher.peek(texId) == null) delay(10)
            }
            val full = fetcher.peek(texId)!!
            assertEquals(128, full.width)
            assertEquals(128, full.height)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateMaxCachedBytesEvictsOldestCompletedEntriesWhilePreservingInFlightRequests() = runBlocking {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val id4 = UUID.randomUUID()
        val inFlightId = UUID.randomUUID()
        val enteredInFlight = CompletableDeferred<Unit>()
        val releaseInFlight = CompletableDeferred<Unit>()
        val payload = ByteArray(100) { 7 }

        val http = RecordingHttp { req ->
            if (inFlightId.toString() in req.url) {
                enteredInFlight.complete(Unit)
                releaseInFlight.await()
            }
            HttpResponse(200, payload)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                maxCachedBytes = 1_000L,
                sizeOf = { it.size.toLong() },
            ) { it }

            assertEquals(100, cache.request(id1)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id2)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id3)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id4)!!.await().getOrThrow().size)

            // Touch id1 so id2 and id3 are the oldest entries.
            assertNotNull(cache.peek(id1))

            // Start an in-flight download that must not be cancelled or evicted by lowering the limit.
            val inFlightJob = cache.request(inFlightId)!!
            withTimeout(5_000) { enteredInFlight.await() }
            val versionBefore = cache.completionVersion

            cache.updateMaxCachedBytes(200L)

            assertEquals(200L, cache.maxCachedBytes)
            assertNull("oldest entry id2 must be evicted immediately", cache.peek(id2))
            assertNull("second oldest entry id3 must be evicted immediately", cache.peek(id3))
            assertNotNull("recently touched id1 must stay resident", cache.peek(id1))
            assertNotNull("newest completed id4 must stay resident", cache.peek(id4))
            assertTrue("eviction must bump completionVersion", cache.completionVersion > versionBefore)
            assertEquals("in-flight download must stay active", 1, cache.pending)

            releaseInFlight.complete(Unit)
            assertEquals(100, inFlightJob.await().getOrThrow().size)
            assertNotNull(cache.peek(inFlightId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun requestIsolatesDiskCacheIoOntoIoDispatcherAndDecodesOnComputeDispatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-io-isolation").toFile()
        val computeSeq = AtomicInteger(0)
        val ioSeq = AtomicInteger(0)
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "cap-compute-${computeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "cap-io-${ioSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val callerThread = Thread.currentThread().name
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val diskWriteThreads = CopyOnWriteArrayList<String>()
            val decodeThreads = CopyOnWriteArrayList<String>()

            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }
            disk.backgroundWriter = { _, _, _, _ ->
                diskWriteThreads += Thread.currentThread().name
                false
            }

            val id = UUID.randomUUID()
            val httpCalls = AtomicInteger(0)
            val http = RecordingHttp {
                httpCalls.incrementAndGet()
                HttpResponse(200, "mesh-payload".toByteArray(Charsets.UTF_8))
            }

            val coldCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.toString(Charsets.UTF_8)
            }

            val coldDeferred = coldCache.request(id)!!
            assertFalse(
                "request() must not invoke DiskByteCache on caller thread",
                callerThread in diskReadThreads || callerThread in diskWriteThreads,
            )
            assertEquals("mesh-payload", coldDeferred.await().getOrThrow())
            assertEquals(1, httpCalls.get())
            assertTrue("diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("cap-io-") })
            assertTrue("diskCache.put must run on ioDispatcher: $diskWriteThreads", diskWriteThreads.isNotEmpty() && diskWriteThreads.all { it.startsWith("cap-io-") })
            assertTrue("decode must run on computeDispatcher: $decodeThreads", decodeThreads.isNotEmpty() && decodeThreads.all { it.startsWith("cap-compute-") })

            diskReadThreads.clear()
            diskWriteThreads.clear()
            decodeThreads.clear()

            val warmCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.toString(Charsets.UTF_8)
            }

            val warmDeferred = warmCache.request(id)!!
            assertFalse(
                "warm request() must not invoke DiskByteCache on caller thread",
                callerThread in diskReadThreads,
            )
            assertEquals("mesh-payload", warmDeferred.await().getOrThrow())
            assertEquals("warm cache hit must not perform HTTP download", 1, httpCalls.get())
            assertTrue("warm diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("cap-io-") })
            assertTrue("warm hit must not write to diskCache", diskWriteThreads.isEmpty())
            assertTrue("warm decode must run on computeDispatcher: $decodeThreads", decodeThreads.isNotEmpty() && decodeThreads.all { it.startsWith("cap-compute-") })
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun requestWithNullCapabilityDoesNotProbeDiskOnCallerThreadAndRetriesAfterMiss() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-null-cap").toFile()
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "nullcap-compute").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "nullcap-io").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val callerThread = Thread.currentThread().name
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val disk = DiskByteCache(tempDir, 1024L * 1024L, eagerScan = false)
            val cachedId = UUID.randomUUID()
            val missingId = UUID.randomUUID()
            disk.put("mesh_$cachedId", "cached-mesh".toByteArray(Charsets.UTF_8))

            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }

            val capabilityUrl = AtomicReference<String?>(null)
            val httpCalls = AtomicInteger(0)
            val http = RecordingHttp {
                httpCalls.incrementAndGet()
                HttpResponse(200, "downloaded-mesh".toByteArray(Charsets.UTF_8))
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { capabilityUrl.get() },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            // 1. Warm hit with cap == null loads asynchronously on ioDispatcher without probing caller thread.
            val hitDeferred = cache.request(cachedId)
            assertNotNull("request with enabled diskCache must not return null when cap == null", hitDeferred)
            assertFalse("request must not probe DiskByteCache on caller thread", callerThread in diskReadThreads)
            assertEquals("cached-mesh", hitDeferred!!.await().getOrThrow())
            assertEquals(0, httpCalls.get())
            assertTrue(
                "diskCache.get must run on ioDispatcher: $diskReadThreads",
                diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("nullcap-io") },
            )

            // 2. Disk miss with cap == null fails without poisoning cache[missingId].
            val missDeferred = cache.request(missingId)
            assertNotNull(missDeferred)
            val missResult = missDeferred!!.await()
            assertTrue("disk miss with null capability must fail", missResult.isFailure)
            assertNull("cache[id] must not be poisoned after null-capability disk miss", cache.failure(missingId))
            assertNull(cache.peek(missingId))
            assertEquals(0, httpCalls.get())

            // 3. Once capability arrives, subsequent request downloads normally.
            capabilityUrl.set("https://sim.example/cap/GetMesh2")
            val retryDeferred = cache.request(missingId)
            assertNotNull(retryDeferred)
            assertEquals("downloaded-mesh", retryDeferred!!.await().getOrThrow())
            assertEquals("downloaded-mesh", cache.peek(missingId))
            assertEquals(1, httpCalls.get())

            // 4. When cap == null and diskCache is disabled (or null), request returns null immediately.
            capabilityUrl.set(null)
            disk.enabled = false
            assertNull(cache.request(UUID.randomUUID()))

            val noDiskCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { null },
                queryParam = "mesh_id",
                label = "Mesh",
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = null,
            ) { bytes -> bytes.toString(Charsets.UTF_8) }
            assertNull(noDiskCache.request(UUID.randomUUID()))
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun warmCacheBurstDoesNotStarveBoundedComputeDispatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-starvation").toFile()
        val computeSeq = AtomicInteger(0)
        val ioSeq = AtomicInteger(0)
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "bounded-compute-${computeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(6) { r ->
            Thread(r, "bounded-io-${ioSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val disk = DiskByteCache(tempDir, 2L * 1024L * 1024L)
            val ids = List(12) { UUID.randomUUID() }
            val payload = ByteArray(4096) { 0x2A }
            for (id in ids) {
                disk.put("mesh_$id", payload)
            }

            val ioEntered = CountDownLatch(6)
            val releaseIo = CountDownLatch(1)
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val decodeThreads = CopyOnWriteArrayList<String>()

            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                ioEntered.countDown()
                assertTrue("releaseIo latch timed out", releaseIo.await(5, TimeUnit.SECONDS))
                null
            }

            val http = RecordingHttp { HttpResponse(500, ByteArray(0)) }
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 6,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.size
            }

            val burst = ids.map { id -> cache.request(id)!! }
            assertTrue("all 6 concurrent disk reads should enter ioDispatcher", ioEntered.await(5, TimeUnit.SECONDS))

            // While all 6 disk reads are blocked on ioDispatcher, CPU tasks on the 2-thread compute pool must run freely.
            val cpuResults = withTimeout(5_000) {
                List(8) { index ->
                    scope.async(computeDispatcher) {
                        var acc = index.toLong()
                        for (i in 1..10_000) acc += i
                        acc
                    }
                }.map { it.await() }
            }
            assertEquals(8, cpuResults.size)

            releaseIo.countDown()
            val decodedSizes = withTimeout(5_000) { burst.map { it.await().getOrThrow() } }
            assertEquals(List(12) { 4096 }, decodedSizes)
            assertTrue("all disk reads must run on ioDispatcher: $diskReadThreads", diskReadThreads.all { it.startsWith("bounded-io-") })
            assertTrue("all decodes must run on computeDispatcher: $decodeThreads", decodeThreads.size == 12 && decodeThreads.all { it.startsWith("bounded-compute-") })
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }
}
