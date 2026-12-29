package app.linkpoint.core

import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class UrlConnectionHttpDnsRebindingTest {

    @Test
    fun dnsRebindingPublicToLoopbackNeverContactsLoopbackAndResolvesOnce() = runBlocking {
        val loopbackHits = AtomicInteger(0)
        val lookupCount = AtomicInteger(0)

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            val acceptJob = launch(Dispatchers.IO) {
                try {
                    while (true) {
                        listener.accept().use { sock ->
                            loopbackHits.incrementAndGet()
                            sock.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\nPROBE_OK".toByteArray())
                                flush()
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            try {
                val rebindingPolicy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
                    val call = lookupCount.incrementAndGet()
                    if (call == 1) {
                        // TEST-NET-1 (RFC 5737) public address passes PUBLIC_ONLY on lookup 1
                        listOf(InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 1)))
                    } else {
                        // Rebinds to loopback on lookup 2 if transport re-resolves DNS
                        listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                    }
                }
                val http = UrlConnectionHttp(rebindingPolicy)

                try {
                    http.get("http://rebind.example.invalid:${listener.localPort}/probe", timeoutMs = 400)
                    fail("Expected IOException connecting to pinned 192.0.2.1")
                } catch (_: IOException) {
                    // Expected connect timeout or network unreachable to 192.0.2.1
                }

                assertEquals("Expected exactly one DNS lookup for the single hop", 1, lookupCount.get())
                assertEquals("Loopback listener must never be contacted", 0, loopbackHits.get())
            } finally {
                acceptJob.cancel()
            }
        }
    }

    @Test
    fun redirectHopResolvesOncePerHopAndStripsCrossHostSecretsAndConvertsPostToGet() = runBlocking {
        val lookupCounts = mutableMapOf<String, AtomicInteger>()
        val targetReceivedMethod = AtomicReference<String?>(null)
        val targetReceivedAuth = AtomicReference<String?>(null)
        val targetReceivedCookie = AtomicReference<String?>(null)
        val targetReceivedHost = AtomicReference<String?>(null)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val port = server.address.port
            server.createContext("/start-get") { ex ->
                ex.responseHeaders.add("Location", "http://hop2.example.invalid:$port/final")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/start-post") { ex ->
                ex.requestBody.use { val _ = it.readBytes() }
                ex.responseHeaders.add("Location", "http://hop1.example.invalid:$port/final")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/final") { ex ->
                targetReceivedMethod.set(ex.requestMethod)
                targetReceivedAuth.set(ex.requestHeaders.getFirst("Authorization"))
                targetReceivedCookie.set(ex.requestHeaders.getFirst("Cookie"))
                targetReceivedHost.set(ex.requestHeaders.getFirst("Host"))
                val body = "OK:${ex.requestMethod}".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val policy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                val count = lookupCounts.computeIfAbsent(host) { AtomicInteger(0) }.incrementAndGet()
                if (count == 1) {
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                } else {
                    // Would fail if transport ever performed a second lookup for the same hop
                    listOf(InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 99)))
                }
            }
            val http = UrlConnectionHttp(policy)

            // Cross-host GET redirect: 1 lookup for hop1, 1 lookup for hop2, strips Authorization & Cookie
            val getRes = http.get(
                "http://hop1.example.invalid:$port/start-get",
                headers = mapOf("Authorization" to "Bearer secret", "Cookie" to "sid=abc"),
            )
            assertEquals(200, getRes.status)
            assertEquals("OK:GET", getRes.text)
            assertEquals(1, lookupCounts["hop1.example.invalid"]?.get())
            assertEquals(1, lookupCounts["hop2.example.invalid"]?.get())
            assertNull("Cross-host redirect must strip Authorization", targetReceivedAuth.get())
            assertNull("Cross-host redirect must strip Cookie", targetReceivedCookie.get())
            assertEquals("hop2.example.invalid:$port", targetReceivedHost.get())

            // Same-host 302 POST redirect converts method to GET (1 lookup per hop = 2 total)
            val postLookups = AtomicInteger(0)
            val postPolicy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                val count = postLookups.incrementAndGet()
                if (count <= 2) {
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                } else {
                    listOf(InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 99)))
                }
            }
            val postHttp = UrlConnectionHttp(postPolicy)
            val postRes = postHttp.post(
                "http://hop1.example.invalid:$port/start-post",
                "payload".toByteArray(),
                "text/plain",
            )
            assertEquals(200, postRes.status)
            assertEquals("OK:GET", postRes.text)
            assertEquals("GET", targetReceivedMethod.get())
            assertEquals("Expected 1 DNS lookup per hop across 1 redirect", 2, postLookups.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun multiHomedFallbackTriesNextValidatedAddressWithoutRequeryingDns() = runBlocking {
        val lookupCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/multi") { ex ->
                val body = "FALLBACK_OK".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val policy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                lookupCount.incrementAndGet()
                listOf(
                    // First address fails to connect (unroutable TEST-NET-1), second succeeds (127.0.0.1)
                    InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 1)),
                    InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)),
                )
            }
            val http = UrlConnectionHttp(policy)

            val res = http.get("http://multi.example.invalid:${server.address.port}/multi", timeoutMs = 400)
            assertEquals(200, res.status)
            assertEquals("FALLBACK_OK", res.text)
            assertEquals("Multi-homed fallback must not re-query DNS", 1, lookupCount.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun hostHeaderFormattingAndEmptyBodyStatusesWork() = runBlocking {
        assertEquals("example.org", UrlConnectionHttp.formatHostHeader("example.org", 80, isHttps = false))
        assertEquals("example.org", UrlConnectionHttp.formatHostHeader("example.org", 443, isHttps = true))
        assertEquals("example.org:8080", UrlConnectionHttp.formatHostHeader("example.org", 8080, isHttps = false))
        assertEquals("example.org:443", UrlConnectionHttp.formatHostHeader("example.org", 443, isHttps = false))
        assertEquals("[::1]", UrlConnectionHttp.formatHostHeader("[::1]", 80, isHttps = false))
        assertEquals("[::1]", UrlConnectionHttp.formatHostHeader("::1", 443, isHttps = true))
        assertEquals("[::1]:8443", UrlConnectionHttp.formatHostHeader("[::1]", 8443, isHttps = true))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/head") { ex ->
                ex.responseHeaders.add("Content-Length", "12345")
                ex.sendResponseHeaders(200, -1)
                ex.close()
            }
            server.createContext("/no-content") { ex ->
                ex.sendResponseHeaders(204, -1)
                ex.close()
            }
            server.createContext("/not-modified") { ex ->
                ex.sendResponseHeaders(304, -1)
                ex.close()
            }
            server.createContext("/loop") { ex ->
                ex.responseHeaders.add("Location", "/loop")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)

            val headRes = http.request("HEAD", "$base/head")
            assertEquals(200, headRes.status)
            assertTrue(headRes.body.isEmpty())

            val noContentRes = http.get("$base/no-content")
            assertEquals(204, noContentRes.status)
            assertTrue(noContentRes.body.isEmpty())

            val notModifiedRes = http.get("$base/not-modified")
            assertEquals(304, notModifiedRes.status)
            assertTrue(notModifiedRes.body.isEmpty())

            try {
                http.get("$base/loop")
                fail("Expected IOException for exceeding MAX_REDIRECTS")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Too many HTTP redirects"))
            }
        } finally {
            server.stop(0)
        }
    }
}
