package app.linkpoint.core.scene

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MaterialFetcherCacheTest {

    private class FakeMaterialHttp(private val payloadForId: (UUID) -> ByteArray) : Http {
        var requestCount = 0

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            requestCount++
            val idStr = url.substringAfter("material_id=").substringBefore('&')
            return HttpResponse(200, payloadForId(UUID.fromString(idStr)))
        }

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(405, ByteArray(0))
    }

    private fun materialEnvelope(metallic: Float, withTextures: Boolean = false): ByteArray {
        val baseUuid = UUID(1L, 1L)
        val mrUuid = UUID(2L, 2L)
        val gltf = if (withTextures) {
            """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"metallicFactor":$metallic,"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0.1,0.2],"scale":[2.0,2.0]}}},"metallicRoughnessTexture":{"index":1}}}],"textures":[{"source":0},{"source":1}],"images":[{"uri":"$baseUuid"},{"uri":"$mrUuid"}]}"""
        } else {
            """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"metallicFactor":$metallic}}]}"""
        }
        return "{'version':'1.1','type':'GLTF 2.0','data':'$gltf'}".toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `default cap is 4 MiB and estimateMaterialBytes is deterministic`() {
        assertEquals(4L * 1024 * 1024, MaterialFetcher.DEFAULT_MAX_MATERIAL_CACHE_BYTES)

        val bare = GltfMaterial()
        val rich = GltfMaterial(
            textures = mapOf(
                TextureSlot.BASE_COLOR to UUID(1L, 1L),
                TextureSlot.NORMAL to UUID(2L, 2L),
            ),
            transforms = mapOf(
                TextureSlot.BASE_COLOR to TextureTransform(offsetU = 0.25f, scaleU = 2f),
            ),
        )

        val bareBytes = MaterialFetcher.estimateMaterialBytes(bare)
        val richBytes = MaterialFetcher.estimateMaterialBytes(rich)
        assertEquals(bareBytes, MaterialFetcher.estimateMaterialBytes(bare))
        assertTrue("Base material estimate must be positive", bareBytes > 0L)
        assertTrue("Material with textures and transforms must weigh more than bare material", richBytes > bareBytes)
    }

    @Test
    fun `materialFetcher enforces maxCachedBytes and evicts least-recently-used entries`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val parsedSize = MaterialFetcher.estimateMaterialBytes(
                GltfMaterial.parseAsset(materialEnvelope(metallic = 0.5f)),
            )
            // Allow exactly 2 parsed materials in RAM.
            val capBytes = parsedSize * 2L
            val http = FakeMaterialHttp { materialEnvelope(metallic = 0.5f) }
            val fetcher = MaterialFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example.test/cap/asset" },
                maxCachedBytes = capBytes,
            )

            val id1 = UUID(0L, 1L)
            val id2 = UUID(0L, 2L)
            val id3 = UUID(0L, 3L)

            assertTrue(fetcher.request(id1)!!.await().isSuccess)
            assertTrue(fetcher.request(id2)!!.await().isSuccess)

            // Touch id1 via peek so id2 becomes the least-recently-used entry.
            assertNotNull(fetcher.peek(id1))

            // Fetching id3 pushes total bytes over capBytes -> id2 must be evicted while id1 & id3 stay.
            assertTrue(fetcher.request(id3)!!.await().isSuccess)

            assertNotNull("Recently accessed id1 must remain cached", fetcher.peek(id1))
            assertNull("Least-recently-used id2 must be evicted", fetcher.peek(id2))
            assertNotNull("Newly fetched id3 must remain cached", fetcher.peek(id3))

            // trimMemory clears remaining entries cleanly.
            fetcher.trimMemory()
            assertNull(fetcher.peek(id1))
            assertNull(fetcher.peek(id3))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `materialFetcher pending reflects in-flight downloads and clears on completion`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val blockingHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                started.complete(Unit)
                gate.await()
                return HttpResponse(200, materialEnvelope(metallic = 0.25f))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(405, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = MaterialFetcher(
                http = blockingHttp,
                scope = scope,
                capability = { "https://sim.example.test/cap/asset" },
            )
            assertEquals(0, fetcher.pending)
            val versionBefore = fetcher.completionVersion
            val id = UUID(0L, 42L)
            val deferred = fetcher.request(id)
            assertNotNull(deferred)
            started.await()
            assertEquals(1, fetcher.pending)
            gate.complete(Unit)
            assertTrue(deferred!!.await().isSuccess)
            assertEquals(0, fetcher.pending)
            assertTrue(
                "completionVersion must advance after material download finishes",
                fetcher.completionVersion > versionBefore,
            )
        } finally {
            scope.cancel()
        }
    }
}
