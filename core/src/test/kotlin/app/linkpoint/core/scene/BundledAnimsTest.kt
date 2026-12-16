package app.linkpoint.core.scene

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class BundledAnimsTest {

    private class CountingHttp(
        private val responder: (String) -> HttpResponse,
    ) : Http {
        val requestedUrls = CopyOnWriteArrayList<String>()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            requestedUrls += url
            return responder(url)
        }

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(501, ByteArray(0))
    }

    @Test
    fun `AnimFetcher resolves all bundled built-in UUIDs locally with zero HTTP requests`() = runBlocking {
        val http = CountingHttp { HttpResponse(404, ByteArray(0)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Even with null ViewerAsset capability, every bundled built-in UUID must decode locally.
            val fetcher = AnimFetcher(http, scope, capability = { null })
            assertTrue("Expected bundled animation manifest to be non-empty", BundledAnims.MANIFEST.isNotEmpty())

            for ((uuid, fileName) in BundledAnims.MANIFEST) {
                val deferred = fetcher.request(uuid)
                assertNotNull("Expected non-null Deferred for bundled $fileName ($uuid)", deferred)
                val anim = deferred!!.await().getOrThrow()
                assertEquals("Expected v1 .anim for $fileName", 1, anim.version)
                assertTrue("Expected positive duration for $fileName", anim.duration > 0f)
                assertTrue("Expected non-empty joint tracks for $fileName", anim.joints.isNotEmpty())
                assertSame("peek($uuid) should return cached bundled clip", anim, fetcher.peek(uuid))
                assertNull("failure($uuid) must be null for bundled clip", fetcher.failure(uuid))
            }

            assertTrue(
                "Bundled built-in animations must never issue ViewerAsset HTTP requests, got ${http.requestedUrls}",
                http.requestedUrls.isEmpty(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AnimFetcher still fetches unknown custom UUIDs from ViewerAsset capability`() = runBlocking {
        val customId = UUID.randomUUID()
        val customAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1.25f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1.25f,
            loop = true,
            easeInDuration = 0.2f,
            easeOutDuration = 0.2f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)),
                    positions = emptyList(),
                ),
            ),
        )
        val encoded = AnimDecoder.encode(customAnim)
        val http = CountingHttp { HttpResponse(200, encoded) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = AnimFetcher(http, scope, capability = { "https://sim.example/ViewerAsset" })
            val decoded = fetcher.request(customId)!!.await().getOrThrow()
            assertEquals(1.25f, decoded.duration, 1e-4f)
            assertEquals(1, http.requestedUrls.size)
            assertEquals("https://sim.example/ViewerAsset?animation_id=$customId", http.requestedUrls.single())
        } finally {
            scope.cancel()
        }
    }
}
