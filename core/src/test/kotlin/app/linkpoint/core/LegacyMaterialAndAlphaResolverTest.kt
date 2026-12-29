package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.AlphaResolver
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.LegacyMaterialCodec
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.ResolvedAlphaKind
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class LegacyMaterialAndAlphaResolverTest {

    // ---- TextureEntry trailing 16-byte legacy materialId round-trip ----

    @Test
    fun `TextureEntry parse and serialize round-trip default and per-face legacy materialId hashes`() {
        val defaultMat = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val face1Mat = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val face3Mat = UUID.fromString("99999999-8888-7777-6666-555555555555")
        val texId = UUID.fromString("12345678-1234-5678-9abc-def012345678")

        val defFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0.1f,
            materialId = defaultMat,
        )
        val face1 = defFace.copy(materialId = face1Mat)
        val face3 = defFace.copy(materialId = face3Mat)
        val face5 = defFace.copy(materialId = face1Mat) // shares bitfield bucket with face 1

        val original = TextureEntry(defFace, mapOf(1 to face1, 3 to face3, 5 to face5))
        val encoded = original.serialize()
        val parsed = TextureEntry.parse(encoded)!!

        assertEquals(defaultMat, parsed.default.materialId)
        assertEquals(defaultMat, parsed.face(0).materialId)
        assertEquals(face1Mat, parsed.face(1).materialId)
        assertEquals(face3Mat, parsed.face(3).materialId)
        assertEquals(face1Mat, parsed.face(5).materialId)
        assertEquals(defaultMat, parsed.face(7).materialId)
    }

    @Test
    fun `TextureEntry parse stays backward compatible when trailing materialId section is omitted`() {
        val texId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val defFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(0.8f, 0.6f, 0.4f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0f,
            materialId = FaceAppearance.NULL_ID,
        )
        val te = TextureEntry(defFace, emptyMap())
        val bytesWithoutMaterialSection = te.serialize()
        val parsed = TextureEntry.parse(bytesWithoutMaterialSection)!!

        assertEquals(texId, parsed.default.textureId)
        assertEquals(FaceAppearance.NULL_ID, parsed.default.materialId)
        assertEquals(FaceAppearance.NULL_ID, parsed.face(0).materialId)
    }

    @Test
    fun `TextureEntry preserves materialId alongside bumpiness shininess planar mapping and shared media during tint edit`() {
        val texId = UUID.fromString("33333333-4444-5555-6666-777777777777")
        val defaultMat = UUID.fromString("aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb")
        val face2Mat = UUID.fromString("cccccccc-4444-5555-6666-dddddddddddd")

        val defFace = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            fullbright = false,
            materialId = defaultMat,
            bumpiness = 4, // Bark
            shininess = 1, // Low
            texGen = FaceAppearance.TEX_GEN_PLANAR,
            hasMedia = false,
            mediaReservedFlags = 0x80,
        )
        val face2 = defFace.copy(
            materialId = face2Mat,
            bumpiness = 9, // Cutstone
            shininess = 3, // High
            fullbright = true,
            hasMedia = true,
            mediaReservedFlags = 0x18,
        )

        val original = TextureEntry(defFace, mapOf(2 to face2))
        val parsed = TextureEntry.parse(original.serialize())!!

        // Simulate editing only tint & glow on face 2
        val editedFace2 = parsed.face(2).copy(
            color = floatArrayOf(0.4f, 0.6f, 0.8f, 1f),
            glow = 0.35f,
        )
        val reserialized = TextureEntry.parse(parsed.withFace(2, editedFace2).serialize())!!

        assertEquals(defaultMat, reserialized.default.materialId)
        assertEquals(4, reserialized.default.bumpiness)
        assertEquals(1, reserialized.default.shininess)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, reserialized.default.texGen)
        assertFalse(reserialized.default.hasMedia)
        assertEquals(0x80, reserialized.default.mediaReservedFlags)

        val afterFace2 = reserialized.face(2)
        assertEquals(face2Mat, afterFace2.materialId)
        assertEquals(9, afterFace2.bumpiness)
        assertEquals(3, afterFace2.shininess)
        assertTrue(afterFace2.fullbright)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, afterFace2.texGen)
        assertTrue(afterFace2.hasMedia)
        assertEquals(0x18, afterFace2.mediaReservedFlags)
        assertEquals(0.4f, afterFace2.color[0], 0.01f)
        assertEquals(0.35f, afterFace2.glow, 0.01f)
    }

    // ---- LegacyMaterialCodec ----

    private fun buildZippedRenderMaterialsXml(entries: List<Pair<UUID, Map<String, Any>>>): ByteArray {
        val llsdEntries = entries.map { (id, mat) ->
            mapOf("ID" to LegacyMaterialCodec.uuidToBytes(id), "Material" to mat)
        }
        val zipped = LegacyMaterialCodec.zlibCompress(LlsdBinary.encode(llsdEntries))
        return Llsd.toXml(mapOf("Zipped" to zipped)).toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `LegacyMaterialCodec decodes all DiffuseAlphaMode values and AlphaMaskCutoff from Zipped LLSD XML`() {
        val idNone = UUID.fromString("00000001-0000-0000-0000-000000000001")
        val idBlend = UUID.fromString("00000002-0000-0000-0000-000000000002")
        val idMask = UUID.fromString("00000003-0000-0000-0000-000000000003")
        val idEmissive = UUID.fromString("00000004-0000-0000-0000-000000000004")

        val payload = buildZippedRenderMaterialsXml(
            listOf(
                idNone to mapOf("DiffuseAlphaMode" to 0, "AlphaMaskCutoff" to 0),
                idBlend to mapOf("DiffuseAlphaMode" to 1, "AlphaMaskCutoff" to 128),
                idMask to mapOf("DiffuseAlphaMode" to 2, "AlphaMaskCutoff" to 102),
                idEmissive to mapOf("DiffuseAlphaMode" to 3, "AlphaMaskCutoff" to 255),
            ),
        )
        val decoded = LegacyMaterialCodec.decodeResponse(payload)
        assertEquals(4, decoded.size)

        assertEquals(LegacyAlphaMode.NONE, decoded[idNone]!!.diffuseAlphaMode)
        assertEquals(0, decoded[idNone]!!.alphaMaskCutoff)
        assertEquals(0f, decoded[idNone]!!.normalizedAlphaCutoff, 1e-6f)

        assertEquals(LegacyAlphaMode.BLEND, decoded[idBlend]!!.diffuseAlphaMode)
        assertEquals(128, decoded[idBlend]!!.alphaMaskCutoff)

        assertEquals(LegacyAlphaMode.MASK, decoded[idMask]!!.diffuseAlphaMode)
        assertEquals(102, decoded[idMask]!!.alphaMaskCutoff)
        assertEquals(102f / 255f, decoded[idMask]!!.normalizedAlphaCutoff, 1e-6f)

        assertEquals(LegacyAlphaMode.EMISSIVE, decoded[idEmissive]!!.diffuseAlphaMode)
        assertEquals(255, decoded[idEmissive]!!.alphaMaskCutoff)
        assertEquals(1f, decoded[idEmissive]!!.normalizedAlphaCutoff, 1e-6f)
    }

    @Test
    fun `LegacyMaterialCodec encodes RenderMaterials POST request with Zipped binary UUIDs`() {
        val id1 = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val id2 = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val body = LegacyMaterialCodec.encodeRequest(listOf(id1, id2))
        val parsedRoot = Llsd.parseXml(body) as Map<*, *>
        val zipped = parsedRoot["Zipped"] as ByteArray
        val unzipped = LlsdBinary.parse(LegacyMaterialCodec.zlibDecompress(zipped)).value as List<*>
        assertEquals(2, unzipped.size)
        assertEquals(id1, LegacyMaterialCodec.bytesToUuid(unzipped[0] as ByteArray))
        assertEquals(id2, LegacyMaterialCodec.bytesToUuid(unzipped[1] as ByteArray))
    }

    // ---- LegacyMaterialFetcher ----

    @Test
    fun `LegacyMaterialFetcher deduplicates in-flight requests, batches, and bounds cache size`() = runBlocking {
        val id1 = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val id2 = UUID.fromString("10000000-0000-0000-0000-000000000002")
        val id3 = UUID.fromString("10000000-0000-0000-0000-000000000003")
        val postCalls = AtomicInteger(0)

        val http = FakeHttp { _, reqBody ->
            postCalls.incrementAndGet()
            val root = Llsd.parseXml(reqBody) as Map<*, *>
            val zipped = root["Zipped"] as ByteArray
            val ids = (LlsdBinary.parse(LegacyMaterialCodec.zlibDecompress(zipped)).value as List<*>)
                .mapNotNull { LegacyMaterialCodec.bytesToUuid(it as ByteArray) }
            val respEntries = ids.map { id ->
                id to mapOf("DiffuseAlphaMode" to 2, "AlphaMaskCutoff" to 64)
            }
            HttpResponse(200, buildZippedRenderMaterialsXml(respEntries))
        }

        val fetcher = LegacyMaterialFetcher(
            http = http,
            scope = CoroutineScope(Dispatchers.Default),
            capability = { "https://sim.example/cap/render_materials" },
            maxEntries = 2,
            batchDelayMs = 15L,
        )

        // Request id1 twice and id2 once within the same batch window -> single deduplicated POST.
        fetcher.request(id1)
        fetcher.request(id1)
        fetcher.request(id2)

        val _ = fetcher.completionVersionFlow.awaitState(timeoutMs = 5_000L, what = "first batch cached") {
            fetcher.peek(id1) != null && fetcher.peek(id2) != null
        }
        assertEquals(1, postCalls.get())
        assertEquals(LegacyMaterial(LegacyAlphaMode.MASK, 64), fetcher.peek(id1))
        assertEquals(LegacyMaterial(LegacyAlphaMode.MASK, 64), fetcher.peek(id2))
        assertEquals(2, fetcher.cachedCount)

        // Requesting a 3rd entry evicts the least-recently-used entry to honor maxEntries = 2.
        fetcher.request(id3)
        val _ = fetcher.completionVersionFlow.awaitState(timeoutMs = 5_000L, what = "third entry cached") {
            fetcher.peek(id3) != null
        }
        assertNotNull(fetcher.peek(id3))
        assertEquals(2, fetcher.cachedCount)
    }

    @Test
    fun `LegacyMaterialFetcher ignores requests when capability is null`() {
        val calls = AtomicInteger(0)
        val http = FakeHttp { _, _ ->
            calls.incrementAndGet()
            HttpResponse(200, ByteArray(0))
        }
        val fetcher = LegacyMaterialFetcher(http, CoroutineScope(Dispatchers.Default), { null })
        val id = UUID.randomUUID()
        fetcher.request(id)
        assertNull(fetcher.peek(id))
        assertFalse(fetcher.isPending(id))
        assertEquals(0, calls.get())
    }

    @Test
    fun `LegacyMaterialFetcher dispatches up to maxConcurrent batches in parallel and caches all 512 materials`() = runBlocking {
        for (maxConcurrent in listOf(2, 4)) {
            val batchCount = 8
            val batchSize = 64
            val totalMaterials = batchCount * batchSize
            val ids = List(totalMaterials) { idx -> UUID(0x2000_0000_0000_0000L, idx.toLong() + 1L) }

            val inFlightPosts = AtomicInteger(0)
            val peakInFlightPosts = AtomicInteger(0)
            val completedPosts = AtomicInteger(0)
            val allPostsDone = CompletableDeferred<Unit>()

            val http = FakeHttp { _, reqBody ->
                val current = inFlightPosts.incrementAndGet()
                peakInFlightPosts.accumulateAndGet(current, Math::max)
                try {
                    delay(50L)
                    val root = Llsd.parseXml(reqBody) as Map<*, *>
                    val zipped = root["Zipped"] as ByteArray
                    val reqIds = (LlsdBinary.parse(LegacyMaterialCodec.zlibDecompress(zipped)).value as List<*>)
                        .mapNotNull { LegacyMaterialCodec.bytesToUuid(it as ByteArray) }
                    val respEntries = reqIds.map { id ->
                        id to mapOf("DiffuseAlphaMode" to 2, "AlphaMaskCutoff" to 96)
                    }
                    HttpResponse(200, buildZippedRenderMaterialsXml(respEntries))
                } finally {
                    inFlightPosts.decrementAndGet()
                    if (completedPosts.incrementAndGet() == batchCount) {
                        allPostsDone.complete(Unit)
                    }
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val fetcher = LegacyMaterialFetcher(
                    http = http,
                    scope = scope,
                    capability = { "https://sim.example/cap/render_materials" },
                    maxEntries = totalMaterials,
                    maxConcurrent = maxConcurrent,
                    batchDelayMs = 16L,
                    maxBatchSize = batchSize,
                )

                val startNs = System.nanoTime()
                for (id in ids) {
                    fetcher.request(id)
                }

                withTimeout(5_000L) {
                    allPostsDone.await()
                }
                val _ = fetcher.completionVersionFlow.awaitState(
                    timeoutMs = 5_000L,
                    what = "all $totalMaterials materials cached",
                ) {
                    fetcher.cachedCount == totalMaterials && ids.none { fetcher.isPending(it) }
                }
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                assertEquals(
                    "Expected $batchCount batched POSTs for maxConcurrent=$maxConcurrent",
                    batchCount,
                    completedPosts.get(),
                )
                assertEquals(
                    "Peak in-flight POSTs should equal maxConcurrent=$maxConcurrent",
                    maxConcurrent,
                    peakInFlightPosts.get(),
                )
                assertEquals(totalMaterials, fetcher.cachedCount)
                for (id in ids) {
                    assertFalse("Material $id should no longer be pending", fetcher.isPending(id))
                    assertEquals(LegacyMaterial(LegacyAlphaMode.MASK, 96), fetcher.peek(id))
                }
                assertTrue(
                    "Expected concurrent drain (maxConcurrent=$maxConcurrent) to beat 512ms serial baseline, took ${elapsedMs}ms",
                    elapsedMs < 450L,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `LegacyMaterialFetcher clear cancels all active concurrent workers without negative-caching`() = runBlocking {
        val maxConcurrent = 3
        val totalMaterials = 64 * 6
        val ids = List(totalMaterials) { idx -> UUID(0x3000_0000_0000_0000L, idx.toLong() + 1L) }

        val activeWorkers = AtomicInteger(0)
        val cancelledWorkers = AtomicInteger(0)
        val allWorkersActive = CompletableDeferred<Unit>()
        val allWorkersCancelled = CompletableDeferred<Unit>()
        val holdInFlight = CompletableDeferred<Unit>()
        val postClearId = UUID(0x3000_0000_0000_0001L, 1L)

        val http = FakeHttp { _, reqBody ->
            val root = Llsd.parseXml(reqBody) as Map<*, *>
            val zipped = root["Zipped"] as ByteArray
            val reqIds = (LlsdBinary.parse(LegacyMaterialCodec.zlibDecompress(zipped)).value as List<*>)
                .mapNotNull { LegacyMaterialCodec.bytesToUuid(it as ByteArray) }

            if (reqIds.contains(postClearId)) {
                val respEntries = reqIds.map { id ->
                    id to mapOf("DiffuseAlphaMode" to 1, "AlphaMaskCutoff" to 128)
                }
                return@FakeHttp HttpResponse(200, buildZippedRenderMaterialsXml(respEntries))
            }

            if (activeWorkers.incrementAndGet() == maxConcurrent) {
                allWorkersActive.complete(Unit)
            }
            try {
                holdInFlight.await()
                HttpResponse(200, buildZippedRenderMaterialsXml(emptyList()))
            } catch (e: CancellationException) {
                if (cancelledWorkers.incrementAndGet() == maxConcurrent) {
                    allWorkersCancelled.complete(Unit)
                }
                throw e
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = LegacyMaterialFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/render_materials" },
                maxEntries = totalMaterials,
                maxConcurrent = maxConcurrent,
                batchDelayMs = 16L,
                maxBatchSize = 64,
            )

            for (id in ids) {
                fetcher.request(id)
            }

            withTimeout(5_000L) {
                allWorkersActive.await()
            }

            fetcher.clear()

            withTimeout(5_000L) {
                allWorkersCancelled.await()
            }

            assertEquals(maxConcurrent, cancelledWorkers.get())
            assertEquals(0, fetcher.cachedCount)
            assertTrue(ids.none { fetcher.isPending(it) })
            assertNull(fetcher.peek(ids.first()))

            // Verify fetcher remains healthy and semaphore permits were released after cancellation.
            fetcher.request(postClearId)
            val _ = fetcher.completionVersionFlow.awaitState(timeoutMs = 5_000L, what = "postClearId cached") {
                fetcher.peek(postClearId) != null
            }
            assertEquals(LegacyMaterial(LegacyAlphaMode.BLEND, 128), fetcher.peek(postClearId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `LegacyMaterialFetcher clamps non-positive maxConcurrent to 1`() = runBlocking {
        val id = UUID.fromString("40000000-0000-0000-0000-000000000001")
        val http = FakeHttp { _, _ ->
            HttpResponse(200, buildZippedRenderMaterialsXml(listOf(id to mapOf("DiffuseAlphaMode" to 0, "AlphaMaskCutoff" to 0))))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = LegacyMaterialFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/render_materials" },
                maxConcurrent = 0,
                batchDelayMs = 0L,
            )
            fetcher.request(id)
            val _ = fetcher.completionVersionFlow.awaitState(timeoutMs = 5_000L, what = "clamped maxConcurrent fetch") {
                fetcher.peek(id) != null
            }
            assertEquals(LegacyMaterial(LegacyAlphaMode.NONE, 0), fetcher.peek(id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `LegacyMaterialFetcher tracks completionVersion and pending across success, HTTP failure, null capability, and clear`() = kotlinx.coroutines.test.runTest {
        val idOk1 = UUID.fromString("50000000-0000-0000-0000-000000000001")
        val idOk2 = UUID.fromString("50000000-0000-0000-0000-000000000002")
        val idFail = UUID.fromString("50000000-0000-0000-0000-000000000003")
        val idNullCap = UUID.fromString("50000000-0000-0000-0000-000000000004")

        val releaseFirstBatch = CompletableDeferred<Unit>()
        val firstBatchStarted = CompletableDeferred<Unit>()
        var failNext = false
        var capUrl: String? = "https://sim.example/cap/render_materials"

        val http = FakeHttp { _, reqBody ->
            val root = Llsd.parseXml(reqBody) as Map<*, *>
            val zipped = root["Zipped"] as ByteArray
            val reqIds = (LlsdBinary.parse(LegacyMaterialCodec.zlibDecompress(zipped)).value as List<*>)
                .mapNotNull { LegacyMaterialCodec.bytesToUuid(it as ByteArray) }
            if (reqIds.contains(idOk1)) {
                firstBatchStarted.complete(Unit)
                releaseFirstBatch.await()
            }
            if (failNext) {
                HttpResponse(503, ByteArray(0))
            } else {
                val entries = reqIds.map { id -> id to mapOf("DiffuseAlphaMode" to 2, "AlphaMaskCutoff" to 80) }
                HttpResponse(200, buildZippedRenderMaterialsXml(entries))
            }
        }

        val fetcher = LegacyMaterialFetcher(
            http = http,
            scope = this,
            capability = { capUrl },
            batchDelayMs = 10L,
        )

        assertEquals(0L, fetcher.completionVersion)
        assertEquals(0, fetcher.pending)

        // Queue two materials in one batch; pending reflects both while queued/in-flight.
        fetcher.request(idOk1)
        fetcher.request(idOk2)
        assertEquals(2, fetcher.pending)
        assertEquals(0L, fetcher.completionVersion)

        testScheduler.advanceUntilIdle()
        assertTrue(firstBatchStarted.isCompleted)
        assertEquals(2, fetcher.pending)
        assertEquals(0L, fetcher.completionVersion)

        releaseFirstBatch.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(1L, fetcher.completionVersion)
        assertEquals(0, fetcher.pending)
        assertEquals(LegacyMaterial(LegacyAlphaMode.MASK, 80), fetcher.peek(idOk1))
        assertEquals(LegacyMaterial(LegacyAlphaMode.MASK, 80), fetcher.peek(idOk2))

        // Negative-cached HTTP failure still increments completionVersion and clears pending.
        failNext = true
        fetcher.request(idFail)
        assertEquals(1, fetcher.pending)
        testScheduler.advanceUntilIdle()
        assertEquals(2L, fetcher.completionVersion)
        assertEquals(0, fetcher.pending)
        assertNull(fetcher.peek(idFail))
        assertFalse(fetcher.isPending(idFail))

        // Null capability URL produces no extra pending entries or completionVersion bumps.
        capUrl = null
        fetcher.request(idNullCap)
        assertEquals(0, fetcher.pending)
        assertEquals(2L, fetcher.completionVersion)

        // clear() increments completionVersion and resets pending/cache.
        fetcher.clear()
        assertEquals(3L, fetcher.completionVersion)
        assertEquals(0, fetcher.pending)
        assertEquals(0, fetcher.cachedCount)
    }

    @Test
    fun `LegacyMaterialFetcher stale batch cancelled by clear does not increment completionVersion`() = runBlocking {
        val staleId = UUID.fromString("60000000-0000-0000-0000-000000000001")
        val workerEntered = CompletableDeferred<Unit>()
        val releaseWorker = CompletableDeferred<Unit>()

        val http = FakeHttp { _, _ ->
            workerEntered.complete(Unit)
            // Ignore cancellation here so the worker returns a response after clear() incremented generation.
            try {
                releaseWorker.await()
            } catch (_: CancellationException) {
                // Simulate a non-cooperative HTTP response returning after generation changed.
            }
            HttpResponse(
                200,
                buildZippedRenderMaterialsXml(listOf(staleId to mapOf("DiffuseAlphaMode" to 1, "AlphaMaskCutoff" to 0))),
            )
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = LegacyMaterialFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/render_materials" },
                batchDelayMs = 0L,
            )

            fetcher.request(staleId)
            assertEquals(1, fetcher.pending)
            withTimeout(5_000L) { workerEntered.await() }

            fetcher.clear()
            val versionAfterClear = fetcher.completionVersion
            assertEquals(1L, versionAfterClear)
            assertEquals(0, fetcher.pending)

            releaseWorker.complete(Unit)
            delay(50L)

            assertEquals(versionAfterClear, fetcher.completionVersion)
            assertEquals(0, fetcher.cachedCount)
            assertNull(fetcher.peek(staleId))
        } finally {
            scope.cancel()
        }
    }

    // ---- AlphaResolver ----

    @Test
    fun `AlphaResolver enforces strict precedence PBR over Legacy over BoM fallback`() {
        // PBR OPAQUE wins over legacy MASK and BoM alpha texture.
        val pbrOpaqueOverLegacyMask = AlphaResolver.resolve(
            isBom = true,
            faceAlpha = 0.5f,
            textureHasAlpha = true,
            textureFullyTransparent = true,
            pbrAlphaMode = AlphaMode.OPAQUE,
            pbrAlphaCutoff = 0.5f,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = 0.7f,
        )
        assertEquals(ResolvedAlphaKind.OPAQUE, pbrOpaqueOverLegacyMask.kind)
        assertEquals(0f, pbrOpaqueOverLegacyMask.alphaCutoff, 1e-6f)

        // PBR MASK wins over legacy BLEND with exact pbrAlphaCutoff.
        val pbrMaskOverLegacyBlend = AlphaResolver.resolve(
            isBom = true,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 0.33f,
            legacyAlphaMode = LegacyAlphaMode.BLEND,
            legacyAlphaCutoff = 0.8f,
        )
        assertEquals(ResolvedAlphaKind.MASK, pbrMaskOverLegacyBlend.kind)
        assertEquals(0.33f, pbrMaskOverLegacyBlend.alphaCutoff, 1e-6f)

        // PBR BLEND wins over legacy NONE.
        val pbrBlendOverLegacyNone = AlphaResolver.resolve(
            isBom = true,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.BLEND,
            legacyAlphaMode = LegacyAlphaMode.NONE,
        )
        assertEquals(ResolvedAlphaKind.BLEND, pbrBlendOverLegacyNone.kind)

        // Legacy MASK wins over BoM fallback with exact decoded cutoff / 255.
        val legacyMaskOnBom = AlphaResolver.resolve(
            isBom = true,
            textureHasAlpha = true,
            textureFullyTransparent = false,
            pbrAlphaMode = null,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = 128f / 255f,
        )
        assertEquals(ResolvedAlphaKind.MASK, legacyMaskOnBom.kind)
        assertEquals(128f / 255f, legacyMaskOnBom.alphaCutoff, 1e-6f)

        // Legacy NONE and EMISSIVE ignore texture alpha on both BoM and non-BoM faces.
        for (mode in listOf(LegacyAlphaMode.NONE, LegacyAlphaMode.EMISSIVE)) {
            for (isBom in listOf(false, true)) {
                val r = AlphaResolver.resolve(
                    isBom = isBom,
                    faceAlpha = 1f,
                    textureHasAlpha = true,
                    textureFullyTransparent = true,
                    pbrAlphaMode = null,
                    legacyAlphaMode = mode,
                )
                assertEquals("Expected OPAQUE for $mode (isBom=$isBom)", ResolvedAlphaKind.OPAQUE, r.kind)
            }
        }
    }

    @Test
    fun `AlphaResolver preserves clear-alpha BoM skin rule and blends partial-alpha BoM without forced mask`() {
        // Classic alpha wearable clears alpha to 0 while RGB still holds skin -> OPAQUE on BoM.
        for (legacyMode in listOf(null, LegacyAlphaMode.BLEND)) {
            val clearBom = AlphaResolver.resolve(
                isBom = true,
                faceAlpha = 1f,
                textureHasAlpha = true,
                textureFullyTransparent = true,
                pbrAlphaMode = null,
                legacyAlphaMode = legacyMode,
            )
            assertEquals("Clear-alpha BoM skin must stay OPAQUE for legacy=$legacyMode", ResolvedAlphaKind.OPAQUE, clearBom.kind)
        }

        // Feathered BoM eyelashes / sheer makeup (partial alpha, not fully transparent) -> BLEND, not MASK.
        for (legacyMode in listOf(null, LegacyAlphaMode.BLEND)) {
            val featheredBom = AlphaResolver.resolve(
                isBom = true,
                faceAlpha = 1f,
                textureHasAlpha = true,
                textureFullyTransparent = false,
                pbrAlphaMode = null,
                legacyAlphaMode = legacyMode,
            )
            assertEquals("Partial-alpha BoM must BLEND for legacy=$legacyMode", ResolvedAlphaKind.BLEND, featheredBom.kind)
            assertEquals(0f, featheredBom.alphaCutoff, 1e-6f)
        }

        // Non-BoM fully transparent texture still hides when no PBR OPAQUE or Legacy NONE/EMISSIVE overrides it.
        val hiddenPrim = AlphaResolver.resolve(
            isBom = false,
            faceAlpha = 1f,
            textureHasAlpha = true,
            textureFullyTransparent = true,
            pbrAlphaMode = null,
            legacyAlphaMode = null,
        )
        assertTrue(hiddenPrim.isHidden)
    }

    @Test
    fun `AlphaResolver honors PBR alpha modes on HUD faces while preserving invisible click-catchers`() {
        // Explicit PBR OPAQUE stays OPAQUE even with alpha texture or low faceAlpha.
        val hudOpaque = AlphaResolver.resolve(
            hud = true,
            isInvisibleTexture = false,
            faceAlpha = 0.4f,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.OPAQUE,
            pbrAlphaCutoff = 0.5f,
        )
        assertEquals(ResolvedAlphaKind.OPAQUE, hudOpaque.kind)
        assertEquals(0f, hudOpaque.alphaCutoff, 1e-6f)

        // Explicit PBR MASK preserves cutoff (clamped to [0, 1]).
        val hudMask = AlphaResolver.resolve(
            hud = true,
            isInvisibleTexture = false,
            faceAlpha = 1f,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 0.37f,
        )
        assertEquals(ResolvedAlphaKind.MASK, hudMask.kind)
        assertEquals(0.37f, hudMask.alphaCutoff, 1e-6f)

        val hudMaskClamped = AlphaResolver.resolve(
            hud = true,
            isInvisibleTexture = false,
            faceAlpha = 1f,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 1.75f,
        )
        assertEquals(ResolvedAlphaKind.MASK, hudMaskClamped.kind)
        assertEquals(1f, hudMaskClamped.alphaCutoff, 1e-6f)

        // Explicit PBR BLEND routes to BLEND even with opaque face color and non-alpha texture.
        val hudBlend = AlphaResolver.resolve(
            hud = true,
            isInvisibleTexture = false,
            faceAlpha = 1f,
            textureHasAlpha = false,
            pbrAlphaMode = AlphaMode.BLEND,
        )
        assertEquals(ResolvedAlphaKind.BLEND, hudBlend.kind)

        // Explicit PBR OPAQUE takes precedence over legacy invisible sentinel textures on HUDs and in world.
        val hudInvisibleOpaque = AlphaResolver.resolve(
            hud = true,
            isInvisibleTexture = true,
            faceAlpha = 1f,
            textureHasAlpha = false,
            pbrAlphaMode = AlphaMode.OPAQUE,
        )
        assertEquals(ResolvedAlphaKind.OPAQUE, hudInvisibleOpaque.kind)
        assertEquals(
            ResolvedAlphaKind.OPAQUE,
            AlphaResolver.resolve(
                hud = false,
                isInvisibleTexture = true,
                faceAlpha = 0f,
                textureHasAlpha = true,
                textureFullyTransparent = true,
                pbrAlphaMode = AlphaMode.OPAQUE,
            ).kind,
        )

        // Invisible sentinel textures stay BLEND on HUDs (preserving click-catchers) and HIDDEN in world
        // for legacy non-PBR, PBR BLEND, and PBR MASK faces.
        for (mode in listOf(null, AlphaMode.BLEND, AlphaMode.MASK)) {
            assertEquals(
                ResolvedAlphaKind.BLEND,
                AlphaResolver.resolve(
                    hud = true,
                    isInvisibleTexture = true,
                    faceAlpha = 1f,
                    textureHasAlpha = false,
                    pbrAlphaMode = mode,
                ).kind,
            )
            assertEquals(
                ResolvedAlphaKind.HIDDEN,
                AlphaResolver.resolve(
                    hud = false,
                    isInvisibleTexture = true,
                    faceAlpha = 1f,
                    textureHasAlpha = false,
                    pbrAlphaMode = mode,
                ).kind,
            )
        }

        // Legacy non-PBR HUD behavior remains unchanged.
        assertEquals(
            ResolvedAlphaKind.OPAQUE,
            AlphaResolver.resolve(hud = true, faceAlpha = 1f, textureHasAlpha = false, pbrAlphaMode = null).kind,
        )
        assertEquals(
            ResolvedAlphaKind.BLEND,
            AlphaResolver.resolve(hud = true, faceAlpha = 0.5f, textureHasAlpha = false, pbrAlphaMode = null).kind,
        )
        assertEquals(
            ResolvedAlphaKind.BLEND,
            AlphaResolver.resolve(hud = true, faceAlpha = 1f, textureHasAlpha = true, pbrAlphaMode = null).kind,
        )
    }

    @Test
    fun `AlphaResolver honors legacy RenderMaterials alpha modes on HUD faces with PBR precedence and click-catchers`() {
        // Legacy NONE and EMISSIVE stay OPAQUE on opaque HUD faces even when diffuse texture has alpha or is fully transparent.
        for (mode in listOf(LegacyAlphaMode.NONE, LegacyAlphaMode.EMISSIVE)) {
            val opaque = AlphaResolver.resolve(
                hud = true,
                faceAlpha = 1f,
                textureHasAlpha = true,
                textureFullyTransparent = true,
                legacyAlphaMode = mode,
            )
            assertEquals(ResolvedAlphaKind.OPAQUE, opaque.kind)
            assertEquals(0f, opaque.alphaCutoff, 1e-6f)

            // Face alpha < 0.99 still blends for NONE / EMISSIVE (matching non-HUD semantics).
            val faded = AlphaResolver.resolve(
                hud = true,
                faceAlpha = 0.6f,
                textureHasAlpha = false,
                legacyAlphaMode = mode,
            )
            assertEquals(ResolvedAlphaKind.BLEND, faded.kind)
        }

        // Legacy MASK routes to MASK with clamped legacyAlphaCutoff.
        val masked = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = 0.42f,
        )
        assertEquals(ResolvedAlphaKind.MASK, masked.kind)
        assertEquals(0.42f, masked.alphaCutoff, 1e-6f)

        val maskedClampedHigh = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = 1.5f,
        )
        assertEquals(ResolvedAlphaKind.MASK, maskedClampedHigh.kind)
        assertEquals(1f, maskedClampedHigh.alphaCutoff, 1e-6f)

        val maskedClampedLow = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = -0.25f,
        )
        assertEquals(ResolvedAlphaKind.MASK, maskedClampedLow.kind)
        assertEquals(0f, maskedClampedLow.alphaCutoff, 1e-6f)

        // Legacy BLEND falls back to face alpha or texture alpha.
        assertEquals(
            ResolvedAlphaKind.OPAQUE,
            AlphaResolver.resolve(
                hud = true,
                faceAlpha = 1f,
                textureHasAlpha = false,
                legacyAlphaMode = LegacyAlphaMode.BLEND,
            ).kind,
        )
        assertEquals(
            ResolvedAlphaKind.BLEND,
            AlphaResolver.resolve(
                hud = true,
                faceAlpha = 1f,
                textureHasAlpha = true,
                legacyAlphaMode = LegacyAlphaMode.BLEND,
            ).kind,
        )
        assertEquals(
            ResolvedAlphaKind.BLEND,
            AlphaResolver.resolve(
                hud = true,
                faceAlpha = 0.5f,
                textureHasAlpha = false,
                legacyAlphaMode = LegacyAlphaMode.BLEND,
            ).kind,
        )

        // Explicit glTF PBR alphaMode takes strict precedence over legacyAlphaMode on HUD faces.
        val pbrBlendOverLegacyNone = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = false,
            pbrAlphaMode = AlphaMode.BLEND,
            legacyAlphaMode = LegacyAlphaMode.NONE,
        )
        assertEquals(ResolvedAlphaKind.BLEND, pbrBlendOverLegacyNone.kind)

        val pbrOpaqueOverLegacyMask = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 0.5f,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.OPAQUE,
            legacyAlphaMode = LegacyAlphaMode.MASK,
            legacyAlphaCutoff = 0.5f,
        )
        assertEquals(ResolvedAlphaKind.OPAQUE, pbrOpaqueOverLegacyMask.kind)

        val pbrMaskOverLegacyNone = AlphaResolver.resolve(
            hud = true,
            faceAlpha = 1f,
            textureHasAlpha = true,
            pbrAlphaMode = AlphaMode.MASK,
            pbrAlphaCutoff = 0.7f,
            legacyAlphaMode = LegacyAlphaMode.NONE,
            legacyAlphaCutoff = 0.2f,
        )
        assertEquals(ResolvedAlphaKind.MASK, pbrMaskOverLegacyNone.kind)
        assertEquals(0.7f, pbrMaskOverLegacyNone.alphaCutoff, 1e-6f)

        // Invisible sentinel textures remain BLEND click-catchers on HUDs for all legacy modes unless PBR OPAQUE overrides.
        for (mode in LegacyAlphaMode.entries) {
            assertEquals(
                ResolvedAlphaKind.BLEND,
                AlphaResolver.resolve(
                    hud = true,
                    isInvisibleTexture = true,
                    faceAlpha = 1f,
                    textureHasAlpha = false,
                    pbrAlphaMode = null,
                    legacyAlphaMode = mode,
                    legacyAlphaCutoff = 0.5f,
                ).kind,
            )
            assertEquals(
                ResolvedAlphaKind.OPAQUE,
                AlphaResolver.resolve(
                    hud = true,
                    isInvisibleTexture = true,
                    faceAlpha = 1f,
                    textureHasAlpha = false,
                    pbrAlphaMode = AlphaMode.OPAQUE,
                    legacyAlphaMode = mode,
                ).kind,
            )
        }
    }

    // ---- LegacyMaterial Blinn-Phong channel decoding, fingerprint, and dielectric PBR conversion ----

    @Test
    fun `LegacyMaterialCodec decodes NormMap, SpecMap, SpecColor, SpecExp, EnvIntensity, and UV transforms`() {
        val matId = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val normUuid = UUID.fromString("11111111-aaaa-bbbb-cccc-222222222222")
        val specUuid = UUID.fromString("33333333-dddd-eeee-ffff-444444444444")

        val payload = buildZippedRenderMaterialsXml(
            listOf(
                matId to mapOf(
                    "DiffuseAlphaMode" to 3,
                    "AlphaMaskCutoff" to 0,
                    "NormMap" to normUuid,
                    "NormOffsetX" to 2500,
                    "NormOffsetY" to -5000,
                    "NormRepeatX" to 20000,
                    "NormRepeatY" to 15000,
                    "NormRotation" to 15708,
                    "SpecMap" to specUuid,
                    "SpecOffsetX" to -1000,
                    "SpecOffsetY" to 3000,
                    "SpecRepeatX" to 30000,
                    "SpecRepeatY" to 5000,
                    "SpecRotation" to -7854,
                    "SpecColor" to listOf(255, 128, 64, 200),
                    "SpecExp" to 180,
                    "EnvIntensity" to 96,
                ),
            ),
        )
        val decoded = LegacyMaterialCodec.decodeResponse(payload)[matId]
        assertNotNull(decoded)
        decoded!!

        assertEquals(LegacyAlphaMode.EMISSIVE, decoded.diffuseAlphaMode)
        assertTrue(decoded.isEmissiveMask)
        assertEquals(normUuid, decoded.normMap)
        assertEquals(TextureTransform(0.25f, -0.5f, 2.0f, 1.5f, 1.5708f), decoded.normTransform)
        assertEquals(specUuid, decoded.specMap)
        assertEquals(TextureTransform(-0.1f, 0.3f, 3.0f, 0.5f, -0.7854f), decoded.specTransform)
        assertEquals(1.0f, decoded.specColorR, 1e-4f)
        assertEquals(128f / 255f, decoded.specColorG, 1e-4f)
        assertEquals(64f / 255f, decoded.specColorB, 1e-4f)
        assertEquals(200f / 255f, decoded.specColorA, 1e-4f)
        assertEquals(180, decoded.specExp)
        assertEquals(96, decoded.envIntensity)

        // Null UUIDs normalize to null.
        val nullMaps = LegacyMaterialCodec.decodeMaterialMap(
            mapOf(
                "NormMap" to FaceAppearance.NULL_ID,
                "SpecMap" to FaceAppearance.NULL_ID.toString(),
                "SpecColor" to listOf(0.5, 0.25, 0.75, 1.0),
                "NormOffsetX" to 0.5,
                "NormRepeatX" to 2.0,
            ),
        )
        assertNull(nullMaps.normMap)
        assertNull(nullMaps.specMap)
        assertEquals(0.5f, nullMaps.normTransform.offsetU, 1e-6f)
        assertEquals(2.0f, nullMaps.normTransform.scaleU, 1e-6f)
        assertEquals(0.5f, nullMaps.specColorR, 1e-6f)
        assertEquals(0.25f, nullMaps.specColorG, 1e-6f)
        assertEquals(0.75f, nullMaps.specColorB, 1e-6f)
    }

    @Test
    fun `LegacyMaterial fingerprint is stable, non-zero, and sensitive to every decoded channel`() {
        val base = LegacyMaterial()
        assertNotEquals(0, base.fingerprint())
        assertEquals(base.fingerprint(), LegacyMaterial().fingerprint())

        val normUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val specUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val variants = listOf(
            base.copy(diffuseAlphaMode = LegacyAlphaMode.EMISSIVE),
            base.copy(alphaMaskCutoff = 128),
            base.copy(normMap = normUuid),
            base.copy(normTransform = TextureTransform(offsetU = 0.2f)),
            base.copy(specMap = specUuid),
            base.copy(specTransform = TextureTransform(scaleV = 2.0f)),
            base.copy(specColorR = 0.5f),
            base.copy(specExp = 200),
            base.copy(envIntensity = 120),
        )
        for (variant in variants) {
            assertNotEquals("Fingerprint must change for $variant", base.fingerprint(), variant.fingerprint())
            assertNotEquals(0, variant.fingerprint())
        }
    }

    @Test
    fun `LegacyMaterial toDielectricPbr maps NormMap, bounds roughness, keeps metallic 0, and preserves EMISSIVE`() {
        val normUuid = UUID.fromString("55555555-6666-7777-8888-999999999999")
        val normXform = TextureTransform(offsetU = 0.1f, offsetV = -0.2f, scaleU = 2f, scaleV = 3f, rotation = 0.5f)

        val matte = LegacyMaterial(
            diffuseAlphaMode = LegacyAlphaMode.EMISSIVE,
            normMap = normUuid,
            normTransform = normXform,
            specExp = 0,
            envIntensity = 0,
        )
        val glossy = matte.copy(specExp = 200, envIntensity = 0)
        val envGlossy = matte.copy(specExp = 128, envIntensity = 200)
        val maxGlossy = matte.copy(specExp = 255, envIntensity = 255)

        val pbrMatte = matte.toDielectricPbr()
        val pbrGlossy = glossy.toDielectricPbr()
        val pbrEnvGlossy = envGlossy.toDielectricPbr()
        val pbrMax = maxGlossy.toDielectricPbr()

        for (pbr in listOf(pbrMatte, pbrGlossy, pbrEnvGlossy, pbrMax)) {
            assertEquals("Legacy material must always be dielectric", 0.0f, pbr.metallic, 0f)
            assertTrue("Roughness must be in [0, 1]", pbr.roughness in 0.0f..1.0f)
            assertEquals(normUuid, pbr.textures[TextureSlot.NORMAL])
            assertEquals(normXform, pbr.transforms[TextureSlot.NORMAL])
            assertEquals("EMISSIVE keeps face opaque in PBR alphaMode", AlphaMode.OPAQUE, pbr.alphaMode)
        }
        assertTrue("Higher SpecExp must lower roughness", pbrGlossy.roughness < pbrMatte.roughness)
        assertTrue("Higher EnvIntensity must lower roughness", pbrEnvGlossy.roughness < pbrMatte.roughness)
        assertTrue("Max glossiness must respect mobile roughness floor", pbrMax.roughness >= LegacyMaterial.MIN_DIELECTRIC_ROUGHNESS)

        // ResolvedPbr.resolve(null, null) stays at glTF 2.0 spec default metallic = 1.0f.
        val gltfDefault = ResolvedPbr.resolve(null, null)
        assertEquals(1.0f, gltfDefault.metallic, 0f)
        assertEquals(1.0f, gltfDefault.roughness, 0f)
        assertNull(gltfDefault.legacySpecular)
    }

    @Test
    fun `LegacyMaterial toDielectricPbr preserves SpecMap, SpecTransform, SpecColor, SpecExp, and EnvIntensity`() {
        val specUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val specXform = TextureTransform(offsetU = -0.15f, offsetV = 0.35f, scaleU = 4f, scaleV = 2f, rotation = -0.75f)
        val legacy = LegacyMaterial(
            diffuseAlphaMode = LegacyAlphaMode.NONE,
            specMap = specUuid,
            specTransform = specXform,
            specColorR = 0.9f,
            specColorG = 0.6f,
            specColorB = 0.3f,
            specColorA = 1.0f,
            specExp = 192,
            envIntensity = 128,
        )

        val pbr = legacy.toDielectricPbr()
        val legacySpec = pbr.legacySpecular
        assertNotNull("toDielectricPbr must preserve legacySpecular parameters", legacySpec)
        legacySpec!!
        assertEquals(specUuid, legacySpec.specMap)
        assertEquals(specXform, legacySpec.specTransform)
        assertEquals(0.9f, legacySpec.specColorR, 1e-6f)
        assertEquals(0.6f, legacySpec.specColorG, 1e-6f)
        assertEquals(0.3f, legacySpec.specColorB, 1e-6f)
        assertEquals(192, legacySpec.specExp)
        assertEquals(128, legacySpec.envIntensity)
        assertEquals(192f / 255f, legacySpec.normalizedSpecExp, 1e-6f)
        assertEquals(128f / 255f, legacySpec.normalizedEnvIntensity, 1e-6f)
        assertEquals(0.0f, pbr.metallic, 0f)
        assertTrue(
            "Fallback dielectric roughness must respect MIN_DIELECTRIC_ROUGHNESS",
            pbr.roughness in LegacyMaterial.MIN_DIELECTRIC_ROUGHNESS..1.0f,
        )

        // Changing any legacy specular field changes ResolvedPbr.fingerprint().
        val baseFp = pbr.fingerprint()
        val mutated = listOf(
            legacy.copy(specMap = UUID.fromString("11111111-2222-3333-4444-555555555555")),
            legacy.copy(specTransform = TextureTransform(scaleU = 8f)),
            legacy.copy(specColorR = 0.2f),
            legacy.copy(specExp = 64),
            legacy.copy(envIntensity = 240),
        )
        for (variant in mutated) {
            assertNotEquals("ResolvedPbr fingerprint must detect legacySpecular change", baseFp, variant.toDielectricPbr().fingerprint())
        }

        // Out-of-range inputs are clamped cleanly.
        val clamped = LegacyMaterial(
            specColorR = 2.0f,
            specColorG = -0.5f,
            specColorB = 0.5f,
            specExp = 999,
            envIntensity = -10,
        ).toDielectricPbr()
        val clampedSpec = clamped.legacySpecular!!
        assertEquals(1.0f, clampedSpec.specColorR, 0f)
        assertEquals(0.0f, clampedSpec.specColorG, 0f)
        assertEquals(0.5f, clampedSpec.specColorB, 0f)
        assertEquals(255, clampedSpec.specExp)
        assertEquals(0, clampedSpec.envIntensity)
        assertTrue(clamped.roughness >= LegacyMaterial.MIN_DIELECTRIC_ROUGHNESS)
    }
}
