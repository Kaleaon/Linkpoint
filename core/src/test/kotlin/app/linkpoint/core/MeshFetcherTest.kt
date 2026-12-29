package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.MeshFetcher
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater

/** Minimal binary-LLSD writer for building fixtures (same shape as MeshAndSceneTest's). */
private class MeshB {
    val out = ByteArrayOutputStream()
    fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
    fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
    fun key(k: String) = apply {
        raw('k'.code).i32(k.length)
        out.write(k.toByteArray())
    }
    fun str(s: String) = apply {
        raw('s'.code).i32(s.length)
        out.write(s.toByteArray())
    }
    fun int(v: Int) = apply { raw('i'.code).i32(v) }
    fun real(v: Double) = apply {
        raw('r'.code)
        out.write(ByteBuffer.allocate(8).putDouble(v).array())
    }
    fun bin(b: ByteArray) = apply {
        raw('b'.code).i32(b.size)
        out.write(b)
    }
    fun map(n: Int) = raw('{'.code).i32(n)
    fun endMap() = raw('}'.code)
    fun arr(n: Int) = raw('['.code).i32(n)
    fun endArr() = raw(']'.code)
    fun bytes() = out.toByteArray()
}

/** Pins the MeshFetcher download-once / decode-per-LOD shape (design §6, session 235). */
class MeshFetcherTest {
    private val id = UUID(0L, 42L)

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

    /** One submesh of [tris] triangles over the unit-cube domain. */
    private fun submesh(tris: IntArray): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        return MeshB().arr(1).map(5)
            .key("Position").bin(u16s(*verts))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(u16s(*tris))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
    }

    /** Two LODs in one asset: high = 2 triangles, lowest = 1 triangle. */
    private fun twoLodAsset(): ByteArray {
        val high = deflate(submesh(intArrayOf(0, 1, 2, 1, 3, 2)))
        val low = deflate(submesh(intArrayOf(0, 1, 2)))
        val header = MeshB().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("lowest_lod").map(2).key("offset").int(high.size).key("size").int(low.size).endMap()
            .endMap().bytes()
        return header + high + low
    }

    private fun fetcher(asset: ByteArray = twoLodAsset(), gets: IntArray = intArrayOf(0)): Pair<MeshFetcher, CoroutineScope> {
        val http = FakeHttp { url, _ ->
            if (url.contains("mesh_id=")) {
                gets[0]++
                HttpResponse(200, asset)
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        return MeshFetcher(http, scope, { "http://sim.test/GetMesh2" }) to scope
    }

    @Test fun requestDecodesHighestByDefault() = runBlocking {
        val gets = intArrayOf(0)
        val (f, scope) = fetcher(gets = gets)
        try {
            val d = f.request(id)!!.await().getOrThrow()
            assertEquals("high_lod", d.lod)
            assertEquals(2, d.faces.single().indices.size / 3)
            assertSame(d, f.peek(id))
            assertEquals("one download for the whole asset", 1, gets[0])
        } finally {
            scope.cancel()
        }
    }

    @Test fun peekDecodesTheRequestedLodFromTheSameDownload() = runBlocking {
        val gets = intArrayOf(0)
        val (f, scope) = fetcher(gets = gets)
        try {
            val _ = f.request(id)!!.await().getOrThrow()
            val low = f.peek(id, "lowest_lod")!!
            assertEquals("lowest_lod", low.lod)
            assertEquals(1, low.faces.single().indices.size / 3)
            assertSame("the per-LOD decode is cached", low, f.peek(id, "lowest_lod"))
            assertEquals("no second download for another LOD", 1, gets[0])
            // A LOD the asset does not carry falls back to the highest available.
            assertEquals("high_lod", f.peek(id, "medium_lod")!!.lod)
            assertEquals(1, gets[0])
        } finally {
            scope.cancel()
        }
    }

    @Test fun peekBeforeAnyRequestIsNull() = runBlocking {
        val (f, scope) = fetcher()
        try {
            assertNull(f.peek(id))
            assertNull(f.peek(id, "lowest_lod"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun failedDownloadReportsFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val f = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" })
            assertTrue(f.request(id)!!.await().isFailure)
            assertNull(f.peek(id))
            assertNotNull(f.failure(id))
        } finally {
            scope.cancel()
        }
    }

    @Test fun peekNonBlockingDoesNotBlockBeforeCompletionAndReturnsDecodedLodAfterward() = runBlocking {
        val (f, scope) = fetcher()
        try {
            assertNull(f.peekNonBlocking(id, "lowest_lod"))
            val _ = f.request(id, preferredLod = "lowest_lod", highPriority = true)!!.await().getOrThrow()
            val decoded = f.peekNonBlocking(id, "lowest_lod")
            assertNotNull(decoded)
            assertEquals("lowest_lod", decoded!!.lod)
        } finally {
            scope.cancel()
        }
    }

    @Test fun updateCacheLimitsEvictsExcessRawAndDecodedEntriesImmediately() = runBlocking {
        val asset = twoLodAsset()
        val (f, scope) = fetcher(asset = asset)
        try {
            val ids = List(4) { UUID(10L, it.toLong() + 1L) }
            for (meshId in ids) {
                assertNotNull(f.request(meshId)!!.await().getOrThrow())
            }
            assertEquals(4, f.loadedMeshes().size)

            // Touch ids[0] so ids[1] and ids[2] are oldest in decoded LRU.
            assertNotNull(f.peek(ids[0]))

            // Limit raw cache to 1 asset (keeps newest raw ids[3]) and decoded cache to 2 entries (keeps ids[3] and touched ids[0]).
            val targetRawBytes = asset.size.toLong()
            f.updateCacheLimits(maxRawCacheBytes = targetRawBytes, maxDecodedEntries = 2)

            assertEquals(targetRawBytes, f.maxRawCacheBytes)
            assertEquals(2, f.maxDecodedEntries)
            assertNull("oldest decoded mesh ids[1] must be evicted", f.peek(ids[1]))
            assertNull("second oldest decoded mesh ids[2] must be evicted from raw and decoded caches", f.peek(ids[2]))
            assertNotNull("recently touched ids[0] must stay decoded", f.peek(ids[0]))
            assertNotNull("newest ids[3] must stay decoded", f.peek(ids[3]))
        } finally {
            scope.cancel()
        }
    }

    @Test fun decodedMeshLruEvictsWhenEstimatedBytesExceedCapBelowEntryLimit() = runBlocking {
        val asset = twoLodAsset()
        val http = FakeHttp { url, _ ->
            if (url.contains("mesh_id=")) HttpResponse(200, asset) else HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val probeFetcher = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" })
            val sampleMesh = probeFetcher.request(id)!!.await().getOrThrow()
            val singleMeshBytes = MeshFetcher.estimateDecodedMeshBytes(sampleMesh)
            assertTrue("Estimated decoded mesh bytes must be positive", singleMeshBytes > 96L)

            // Configure byte cap to fit at most 2 decoded meshes while entry limit remains 192.
            val byteCap = singleMeshBytes * 2L + 32L
            val bounded = MeshFetcher(
                http = http,
                scope = scope,
                capability = { "http://sim.test/GetMesh2" },
                maxDecodedEntries = MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES,
                maxDecodedCacheBytes = byteCap,
            )

            val ids = (1L..5L).map { UUID(0L, 100L + it) }
            for (meshId in ids) {
                val _ = bounded.request(meshId)!!.await().getOrThrow()
            }

            assertTrue(
                "Decoded cache bytes (${bounded.decodedCacheBytes}) must stay <= cap ($byteCap)",
                bounded.decodedCacheBytes <= byteCap,
            )
            assertTrue(
                "Decoded cache entry count (${bounded.decodedCacheEntryCount}) must be evicted well below 192",
                bounded.decodedCacheEntryCount <= 2,
            )
            // Most recent mesh remains cached; oldest mesh was evicted by byte cap.
            assertNotNull(bounded.peek(ids.last()))
            assertEquals(2, bounded.decodedCacheEntryCount)
        } finally {
            scope.cancel()
        }
    }

    @Test fun peekTriangleCountCachesDecodedTotalsAndBumpsDecodeCompletionVersion() = runBlocking {
        val gets = intArrayOf(0)
        val (f, scope) = fetcher(gets = gets)
        try {
            assertEquals(0L, f.decodeCompletionVersion)
            assertNull("Before any decode, peekTriangleCount must return null without downloading", f.peekTriangleCount(id))
            assertEquals("peekTriangleCount must never trigger a download", 0, gets[0])

            val _ = f.request(id, preferredLod = "lowest_lod")!!.await().getOrThrow()
            assertEquals(1, f.peekTriangleCount(id))
            val v1 = f.decodeCompletionVersion
            assertTrue("decodeCompletionVersion must advance after first decode", v1 > 0L)

            val _ = f.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            assertEquals(2, f.peekTriangleCount(id))
            val v2 = f.decodeCompletionVersion
            assertTrue("decodeCompletionVersion must advance when higher-detail LOD raises triangle count", v2 > v1)

            // Re-peeking lower LOD must not regress the cached count or spuriously bump version.
            assertNotNull(f.peek(id, "lowest_lod"))
            assertEquals(2, f.peekTriangleCount(id))
            assertEquals(v2, f.decodeCompletionVersion)

            f.clear()
            assertNull("clear() must drop cached triangle counts", f.peekTriangleCount(id))
            assertTrue("clear() must advance decodeCompletionVersion", f.decodeCompletionVersion > v2)
        } finally {
            scope.cancel()
        }
    }

    private fun riggedAsset(
        jointNames: List<String>,
        vertexJointWeights: List<List<Pair<Int, Int>>>,
    ): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        val weightsOut = ByteArrayOutputStream()
        for (v in 0 until 4) {
            val influences = vertexJointWeights[v]
            for ((jointIdx, w16) in influences) {
                weightsOut.write(jointIdx and 0xFF)
                weightsOut.write(w16 and 0xFF)
                weightsOut.write((w16 ushr 8) and 0xFF)
            }
            if (influences.size < 4) {
                weightsOut.write(0xFF)
            }
        }
        val submeshBytes = MeshB().arr(1).map(6)
            .key("Position").bin(u16s(*verts))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(u16s(0, 1, 2, 1, 3, 2))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap()
            .key("Weights").bin(weightsOut.toByteArray())
            .endMap().endArr().bytes()

        val skinBuilder = MeshB().map(2)
            .key("joint_names").arr(jointNames.size)
        for (name in jointNames) {
            skinBuilder.str(name)
        }
        skinBuilder.endArr().key("inverse_bind_matrix").arr(jointNames.size)
        val identity = doubleArrayOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0,
        )
        repeat(jointNames.size) {
            skinBuilder.arr(16)
            for (v in identity) skinBuilder.real(v)
            skinBuilder.endArr()
        }
        val skinBytes = skinBuilder.endArr().endMap().bytes()

        val high = deflate(submeshBytes)
        val skin = deflate(skinBytes)
        val header = MeshB().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("skin").map(2).key("offset").int(high.size).key("size").int(skin.size).endMap()
            .endMap().bytes()
        return header + high + skin
    }

    @Test fun peekIsHeadRiggedCachesRiggedHeadClassificationAndResetsOnClear() = runBlocking {
        val headId = UUID(0L, 101L)
        val bodyId = UUID(0L, 102L)
        val headAsset = riggedAsset(
            jointNames = listOf("mNeck", "mHead", "mFaceJaw"),
            vertexJointWeights = listOf(
                listOf(1 to 65535),
                listOf(2 to 65535),
                listOf(1 to 32768, 2 to 32767),
                listOf(1 to 65535),
            ),
        )
        val bodyAsset = riggedAsset(
            jointNames = listOf("mChest", "mNeck", "mHead"),
            vertexJointWeights = listOf(
                listOf(0 to 65535),
                listOf(0 to 65535),
                listOf(0 to 65535),
                listOf(1 to 55000, 2 to 10535),
            ),
        )
        val gets = intArrayOf(0)
        val http = FakeHttp { url, _ ->
            gets[0]++
            when {
                url.contains(headId.toString()) -> HttpResponse(200, headAsset)
                url.contains(bodyId.toString()) -> HttpResponse(200, bodyAsset)
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" })
        try {
            assertFalse("Before decode, peekIsHeadRigged must return false without downloading", f.peekIsHeadRigged(headId))
            assertFalse(f.peekIsHeadRigged(bodyId))
            assertEquals("peekIsHeadRigged must never trigger a download", 0, gets[0])

            val v0 = f.decodeCompletionVersion
            val decodedHead = f.request(headId)!!.await().getOrThrow()
            assertTrue(decodedHead.isRiggedHeadRegion)
            assertTrue("Decoded head-weighted mesh must report peekIsHeadRigged == true", f.peekIsHeadRigged(headId))
            val v1 = f.decodeCompletionVersion
            assertTrue("decodeCompletionVersion must advance after head mesh decode", v1 > v0)

            val decodedBody = f.request(bodyId)!!.await().getOrThrow()
            assertFalse(decodedBody.isRiggedHeadRegion)
            assertFalse("Mesh body with minor neck-seam mHead weight must report peekIsHeadRigged == false", f.peekIsHeadRigged(bodyId))
            val v2 = f.decodeCompletionVersion
            assertTrue(v2 > v1)

            f.clear()
            assertFalse("clear() must drop cached head-rigged flags", f.peekIsHeadRigged(headId))
            assertTrue("clear() must advance decodeCompletionVersion", f.decodeCompletionVersion > v2)
        } finally {
            scope.cancel()
        }
    }

    @Test fun updateCacheLimitsEnforcesMaxDecodedCacheBytesAndEvictsExcessImmediately() = runBlocking {
        val asset = twoLodAsset()
        val (f, scope) = fetcher(asset = asset)
        try {
            val ids = (1L..4L).map { UUID(20L, it) }
            var singleMeshBytes = 0L
            for (meshId in ids) {
                val decoded = f.request(meshId)!!.await().getOrThrow()
                if (singleMeshBytes == 0L) {
                    singleMeshBytes = MeshFetcher.estimateDecodedMeshBytes(decoded)
                }
            }
            assertEquals(4, f.decodedCacheEntryCount)
            assertTrue(f.decodedCacheBytes >= singleMeshBytes * 4L)

            val byteCap = singleMeshBytes * 2L + 32L
            f.updateCacheLimits(
                maxRawCacheBytes = MeshFetcher.DEFAULT_MAX_RAW_MESH_CACHE_BYTES,
                maxDecodedEntries = MeshFetcher.DEFAULT_MAX_DECODED_MESH_ENTRIES,
                maxDecodedCacheBytes = byteCap,
            )

            assertEquals(byteCap, f.maxDecodedCacheBytes)
            assertTrue(
                "decodedCacheBytes (${f.decodedCacheBytes}) must stay <= $byteCap",
                f.decodedCacheBytes <= byteCap,
            )
            assertTrue(
                "decodedCacheEntryCount (${f.decodedCacheEntryCount}) must shrink to <= 2",
                f.decodedCacheEntryCount <= 2,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test fun requestBeforeCapabilityArrivesWithDiskCacheEnabledDoesNotPoisonMesh() = runBlocking {
        val tempDir = Files.createTempDirectory("mesh-fetcher-cap-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asset = twoLodAsset()
            val gets = intArrayOf(0)
            val capRef = AtomicReference<String?>(null)
            val http = FakeHttp { url, _ ->
                if (url.contains("mesh_id=")) {
                    gets[0]++
                    HttpResponse(200, asset)
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
            val diskCache = DiskByteCache(tempDir, initialMaxBytes = 4L * 1024 * 1024)
            val f = MeshFetcher(http, scope, { capRef.get() }, diskCache = diskCache)

            // Simulate teleporting into a new region: capabilities are temporarily cleared
            // while the renderer runs its first frame with an enabled disk cache.
            // CapabilityAssetCache probes disk off-thread without blocking the render thread,
            // misses, and fails transiently with NoCapabilityException — MeshFetcher must NOT
            // retain that failure in decoded[key].
            val initialAttempt = f.request(id, preferredLod = "high_lod")
            assertNotNull(initialAttempt)
            assertTrue("disk miss with null capability must fail transiently", initialAttempt!!.await().isFailure)
            assertNull(f.peekNonBlocking(id, "high_lod"))
            assertNull("missing capability must not record a permanent failure", f.failure(id))
            assertEquals(0, gets[0])

            // Once GetMesh2 arrives from /seed, the very next render-frame retry must download and decode.
            capRef.set("http://sim.test/GetMesh2")
            val decoded = f.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            assertEquals("high_lod", decoded.lod)
            assertSame(decoded, f.peekNonBlocking(id, "high_lod"))
            assertNull(f.failure(id))
            assertEquals(1, gets[0])

            // Subsequent region with already-disk-cached asset can still be served while capability is null.
            capRef.set(null)
            val f2 = MeshFetcher(http, scope, { capRef.get() }, diskCache = diskCache)
            val cached = f2.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            assertEquals("high_lod", cached.lod)
            assertEquals("disk cache hit must not issue a second HTTP GET", 1, gets[0])

            // Simulate 10 consecutive teleports where each region has a distinct mesh UUID
            // and the renderer attempts a fetch while capabilities are temporarily cleared.
            for (regionIndex in 1..10) {
                val regionMeshId = UUID(0xD0D0D0D0L, regionIndex.toLong())
                capRef.set(null)
                assertTrue(f.request(regionMeshId, preferredLod = "high_lod")!!.await().isFailure)
                assertNull("region $regionIndex must not be poisoned by null capability", f.failure(regionMeshId))

                capRef.set("http://sim.test/GetMesh2?region=$regionIndex")
                val regionDecoded = f.request(regionMeshId, preferredLod = "high_lod")!!.await().getOrThrow()
                assertEquals("high_lod", regionDecoded.lod)
                assertNull(f.failure(regionMeshId))
            }
            assertEquals("all 10 teleported regions must issue distinct /mesh requests", 11, gets[0])
        } finally {
            scope.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test fun telemetrySnapshotTracksRamHitsDiskHitsMissesHttpErrorsAndDecodeLatency() = runBlocking {
        val tempDir = Files.createTempDirectory("mesh-fetcher-telemetry-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val asset = twoLodAsset()
            val errorId = UUID(0xE0E0E0E0L, 99L)
            val gets = intArrayOf(0)
            val http = FakeHttp { url, _ ->
                gets[0]++
                if (url.contains(errorId.toString())) {
                    HttpResponse(500, ByteArray(0))
                } else {
                    HttpResponse(200, asset)
                }
            }
            val diskCache = DiskByteCache(tempDir, initialMaxBytes = 4L * 1024 * 1024)
            val f1 = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" }, diskCache = diskCache)

            val _ = f1.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            val _ = f1.peek(id, "high_lod")
            val _ = f1.request(errorId, preferredLod = "high_lod")!!.await()

            val snap1 = f1.telemetrySnapshot()
            assertTrue("Expected at least 1 RAM hit from peek(), got ${snap1.ramHits}", snap1.ramHits >= 1L)
            assertTrue("Expected at least 2 cache misses, got ${snap1.misses}", snap1.misses >= 2L)
            assertTrue("Expected at least 1 HTTP error for 500 response, got ${snap1.httpErrors}", snap1.httpErrors >= 1L)
            assertEquals("Active HTTP requests must settle to 0", 0, snap1.activeHttpRequests)
            assertTrue("Expected at least 1 mesh decode, got ${snap1.decodeCount}", snap1.decodeCount >= 1L)
            assertTrue("Decode avg ms must be non-negative", snap1.decodeAvgMs >= 0f)
            assertTrue("Decode max ms must be >= avg ms", snap1.decodeMaxMs >= snap1.decodeAvgMs)

            // Second fetcher sharing the same disk cache must record a disk hit with no extra HTTP GET.
            val getsBeforeDiskHit = gets[0]
            val f2 = MeshFetcher(http, scope, { "http://sim.test/GetMesh2" }, diskCache = diskCache)
            val _ = f2.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            assertEquals("Disk cache hit must not issue HTTP GET", getsBeforeDiskHit, gets[0])
            val snap2 = f2.telemetrySnapshot()
            assertTrue("Expected disk hit on second fetcher, got ${snap2.diskHits}", snap2.diskHits >= 1L)

            val pipeline = AssetPipelineTelemetry(meshes = snap1)
            assertTrue(pipeline.hasAnyActivity)
            assertNotNull(pipeline.ramHitRate)
        } finally {
            scope.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }
}
