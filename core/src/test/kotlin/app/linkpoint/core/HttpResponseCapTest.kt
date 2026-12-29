package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.effectiveResponseCap
import app.linkpoint.core.net.readBoundedBytes
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class HttpResponseCapTest {

    private suspend inline fun <reified T : Throwable> assertThrowsSuspend(
        description: String,
        crossinline block: suspend () -> Unit,
    ): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.java.simpleName} for $description, got ${t::class.java.name}: ${t.message}", t)
        }
        fail("Expected ${T::class.java.simpleName} for $description, but call succeeded")
        throw AssertionError("Unreachable")
    }

    @Test
    fun readBoundedBytesRejectsDeclaredLengthAndStreamingOverflow() {
        // Declared length exceeding maxBytes must fail immediately without reading/pre-allocating
        val stream = ByteArrayInputStream(ByteArray(128 * 1024))
        try {
            readBoundedBytes(stream, declaredLength = 100L * 1024 * 1024, maxBytes = 64 * 1024)
            fail("Expected IOException for declaredLength > maxBytes")
        } catch (_: IOException) {
            // expected
        }

        // Streaming overflow with unknown declaredLength aborts early without draining the whole stream
        val totalRead = AtomicInteger(0)
        val countingStream = object : FilterInputStream(ByteArrayInputStream(ByteArray(1024 * 1024))) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) totalRead.addAndGet(n)
                return n
            }
        }
        try {
            readBoundedBytes(countingStream, declaredLength = -1L, maxBytes = 64 * 1024)
            fail("Expected IOException for streaming overflow")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(
            "Expected stream read to abort early near 64 KiB cap, read ${totalRead.get()} bytes",
            totalRead.get() <= 64 * 1024 + 8 * 1024,
        )

        // Exact boundary succeeds
        val exact = ByteArray(16 * 1024) { (it % 251).toByte() }
        assertArrayEquals(exact, readBoundedBytes(ByteArrayInputStream(exact), declaredLength = exact.size.toLong(), maxBytes = exact.size))

        // Spoofed smaller declaredLength still rejects when actual stream exceeds maxBytes
        try {
            readBoundedBytes(ByteArrayInputStream(ByteArray(16 * 1024 + 1)), declaredLength = 1024L, maxBytes = 16 * 1024)
            fail("Expected IOException when actual stream exceeds maxBytes despite small declaredLength")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun effectiveResponseCapCapsErrorsAt64KiB() {
        assertEquals(16 * 1024 * 1024, effectiveResponseCap(200, Http.DEFAULT_MAX_RESPONSE_BYTES))
        assertEquals(64 * 1024, effectiveResponseCap(404, Http.DEFAULT_MAX_RESPONSE_BYTES))
        assertEquals(64 * 1024, effectiveResponseCap(500, Http.DEFAULT_MAX_RESPONSE_BYTES))
        assertEquals(1024, effectiveResponseCap(500, 1024))
    }

    @Test
    fun urlConnectionHttpEnforces200And500Caps() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/ok-fixed") { ex ->
                val payload = ByteArray(40 * 1024) { 0x41 }
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/ok-chunked") { ex ->
                val payload = ByteArray(40 * 1024) { 0x42 }
                ex.sendResponseHeaders(200, 0) // chunked
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/err-big") { ex ->
                val payload = ByteArray(80 * 1024) { 0x45 }
                ex.sendResponseHeaders(500, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.createContext("/err-small") { ex ->
                val payload = "internal error".toByteArray()
                ex.sendResponseHeaders(500, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

            // Within cap succeeds
            val okRes = http.get("$base/ok-fixed", maxResponseBytes = 40 * 1024)
            assertEquals(200, okRes.status)
            assertEquals(40 * 1024, okRes.body.size)

            // Fixed Content-Length exceeding cap throws IOException
            assertThrowsSuspend<IOException>("fixed 200 > maxResponseBytes") {
                http.get("$base/ok-fixed", maxResponseBytes = 32 * 1024)
            }

            // Chunked 200 exceeding cap throws IOException
            assertThrowsSuspend<IOException>("chunked 200 > maxResponseBytes") {
                http.get("$base/ok-chunked", maxResponseBytes = 32 * 1024)
            }

            // HTTP 500 exceeding 64 KiB throws IOException even with 16 MiB cap
            assertThrowsSuspend<IOException>("500 > 64 KiB") {
                http.get("$base/err-big", maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            }

            // HTTP 500 within 64 KiB succeeds
            val smallErr = http.get("$base/err-small", maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            assertEquals(500, smallErr.status)
            assertEquals("internal error", smallErr.text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rawSocketRequestEnforcesBodyHeaderErrorAndChunkedCaps() = runBlocking {
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

        suspend fun withRawServer(rawResponse: ByteArray, block: suspend (String) -> Unit) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val serverJob = launch(Dispatchers.IO) {
                    try {
                        server.accept().use { sock ->
                            // Read request headers so client doesn't hit broken pipe before reading response
                            val inp = sock.getInputStream()
                            val buf = ByteArray(1024)
                            inp.read(buf)
                            sock.getOutputStream().apply {
                                write(rawResponse)
                                flush()
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
                try {
                    block("http://127.0.0.1:${server.localPort}/raw")
                } finally {
                    serverJob.cancel()
                }
            }
        }

        // 1. Oversized Content-Length on HTTP 200
        withRawServer("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n".toByteArray()) { url ->
            assertThrowsSuspend<IOException>("rawSocket Content-Length > maxResponseBytes") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = 32 * 1024)
            }
        }

        // 2. Oversized HTTP 500 body (> 64 KiB) even when maxResponseBytes is 16 MiB
        val bigErrBody = ByteArray(70 * 1024) { 'X'.code.toByte() }
        val bigErrResp = "HTTP/1.1 500 Internal Server Error\r\nContent-Length: ${bigErrBody.size}\r\n\r\n".toByteArray() + bigErrBody
        withRawServer(bigErrResp) { url ->
            assertThrowsSuspend<IOException>("rawSocket 500 > 64 KiB") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            }
        }

        // 3. Oversized headers (> 64 KiB total)
        val giantHeaderValue = "A".repeat(70 * 1024)
        val giantHeaderResp = "HTTP/1.1 200 OK\r\nX-Giant: $giantHeaderValue\r\nContent-Length: 0\r\n\r\n".toByteArray()
        withRawServer(giantHeaderResp) { url ->
            assertThrowsSuspend<IOException>("rawSocket headers > 64 KiB") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = Http.DEFAULT_MAX_RESPONSE_BYTES)
            }
        }

        // 4. Chunked response exceeding maxResponseBytes
        val chunkPayload = "B".repeat(20 * 1024)
        val chunkedTooBig = (
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                "${chunkPayload.length.toString(16)}\r\n$chunkPayload\r\n0\r\n\r\n"
            ).toByteArray()
        withRawServer(chunkedTooBig) { url ->
            assertThrowsSuspend<IOException>("rawSocket chunked > maxResponseBytes") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = 16 * 1024)
            }
        }

        // 5. Negative hex chunk size rejected with IOException
        val negativeChunk = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-10\r\n0\r\n\r\n".toByteArray()
        withRawServer(negativeChunk) { url ->
            assertThrowsSuspend<IOException>("rawSocket negative chunk size") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = 64 * 1024)
            }
        }

        // 6. Overflowed hex chunk size rejected with IOException
        val overflowChunk = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFFFFFFFFFFF\r\n0\r\n\r\n".toByteArray()
        withRawServer(overflowChunk) { url ->
            assertThrowsSuspend<IOException>("rawSocket overflowed chunk size") {
                http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = 64 * 1024)
            }
        }

        // 7. Valid chunked response within cap succeeds
        val validChunked = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n".toByteArray()
        withRawServer(validChunked) { url ->
            val res = http.request("PATCH", url, body = ByteArray(0), maxResponseBytes = 1024)
            assertEquals(200, res.status)
            assertEquals("hello", res.text)
        }
    }

    @Test
    fun cachingHttpForwardsMaxResponseBytesAndGuardsCacheHits(): Unit = runBlocking {
        var lastCap = -1
        val delegate = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                lastCap = maxResponseBytes
                return HttpResponse(200, ByteArray(1024) { 1 })
            }
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, ByteArray(0))
        }
        val tmpDir = Files.createTempDirectory("caching-http-cap-test").toFile()
        try {
            val disk = DiskByteCache(tmpDir, initialMaxBytes = 1024 * 1024)
            val caching = CachingHttp(delegate, disk)

            val res = caching.get("https://example.com/asset/1", maxResponseBytes = 2048)
            assertEquals(200, res.status)
            assertEquals(2048, lastCap)

            // Cached entry of 1024 bytes must be rejected when caller asks for a 512-byte cap
            assertThrowsSuspend<IOException>("cached entry > maxResponseBytes") {
                caching.get("https://example.com/asset/1", maxResponseBytes = 512)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun soundFetcherRejectsOversizedStreamDuringReading() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/asset") { ex ->
                ex.sendResponseHeaders(200, 0) // chunked, unknown length
                ex.responseBody.use { out ->
                    val chunk = ByteArray(16 * 1024) { 0x55 }
                    repeat(32) {
                        try {
                            out.write(chunk)
                            out.flush()
                        } catch (_: IOException) {
                            return@use
                        }
                    }
                }
            }
            server.start()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val capUrl = "http://127.0.0.1:${server.address.port}/asset"
                val fetcher = SoundFetcher(
                    http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                    scope = scope,
                    capability = { capUrl },
                    maxBytesPerSound = 32 * 1024,
                )
                val soundId = UUID.randomUUID()
                fetcher.request(soundId)
                // fetch() joins the in-flight download and suspends on its result
                // Deferred, so the oversized-stream failure itself is the wakeup
                // instead of polling failure(). Same 2_000ms ceiling the
                // 100x20ms loop had, now labelled.
                val failure = try {
                    withTimeout(2_000L) { fetcher.fetch(soundId).exceptionOrNull() }
                } catch (e: TimeoutCancellationException) {
                    throw AssertionError(
                        "oversized sound stream did not fail for $soundId " +
                            "(ready=${fetcher.isReady(soundId)}, failure=${fetcher.failure(soundId)})",
                        e,
                    )
                }
                assertNull(fetcher.peek(soundId))
                assertNotNull("Expected SoundFetcher to fail on oversized stream", failure)
                assertTrue("Expected IOException, got $failure", failure is IOException)
            } finally {
                scope.cancel()
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun oversizedRepliesThrowHttpResponseTooLargeExceptionAndCapsAllowsLargeLlsd(): Unit = runBlocking {
        // Verify readBoundedBytes throws HttpResponseTooLargeException with metadata
        val declaredErr = assertThrowsSuspend<app.linkpoint.core.net.HttpResponseTooLargeException>("declaredLength > maxBytes") {
            readBoundedBytes(ByteArrayInputStream(ByteArray(32)), declaredLength = 200_000L, maxBytes = 64 * 1024)
        }
        assertEquals(64 * 1024, declaredErr.maxBytes)
        assertEquals(200_000L, declaredErr.declaredLength)

        val streamErr = assertThrowsSuspend<app.linkpoint.core.net.HttpResponseTooLargeException>("streaming overflow") {
            readBoundedBytes(ByteArrayInputStream(ByteArray(80 * 1024)), declaredLength = -1L, maxBytes = 64 * 1024)
        }
        assertEquals(64 * 1024, streamErr.maxBytes)

        // Verify Caps.fetchWithFeatures succeeds on a > 1 MiB LLSD capability reply and rejects over cap
        val bigValue = "x".repeat(1_200_000)
        val llsdPayload = (
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><llsd><map>" +
                "<key>EventQueueGet</key><string>http://127.0.0.1/eq</string>" +
                "<key>SimulatorFeatures</key><map><key>LargeBlob</key><string>$bigValue</string></map>" +
                "</map></llsd>"
            ).toByteArray(Charsets.UTF_8)
        assertTrue(llsdPayload.size > 1 * 1024 * 1024)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/seed") { ex ->
                ex.responseHeaders.add("Content-Type", "application/llsd+xml")
                ex.sendResponseHeaders(200, llsdPayload.size.toLong())
                ex.responseBody.use { it.write(llsdPayload) }
            }
            server.start()
            val seedUrl = "http://127.0.0.1:${server.address.port}/seed"
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

            val seedResult = app.linkpoint.core.net.Caps.fetchWithFeatures(
                http = http,
                seedUrl = seedUrl,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            assertEquals("http://127.0.0.1/eq", seedResult.caps["EventQueueGet"])
            assertEquals(bigValue.length, (seedResult.simulatorFeatures?.get("LargeBlob") as? String)?.length)

            assertThrowsSuspend<app.linkpoint.core.net.HttpResponseTooLargeException>("seed > custom cap") {
                app.linkpoint.core.net.Caps.fetchWithFeatures(
                    http = http,
                    seedUrl = seedUrl,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    maxResponseBytes = 512 * 1024,
                )
            }
        } finally {
            server.stop(0)
        }
    }
}
