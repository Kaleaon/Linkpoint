package app.linkpoint.viewer.net

import com.sun.net.httpserver.HttpServer
import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

class ParcelMediaHttpGuardTest {

    @Test
    fun parcelMediaCleartextScopeAllowsPublicStreamsAndDeniesGridAndPrivate() {
        // Legitimate parcel streams: plain HTTP on arbitrary public hosts plays.
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://peace.str3am.com:8000/stream"))
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://93.184.216.34:8000/stream"))
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaUrl("https://streams.example.org/live"))
        // Cleartext to Linden Lab grid hosts stays denied; HTTPS grid is fine.
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://login.agni.lindenlab.com/stream"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://secondlife.com/stream"))
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaUrl("https://viewer-splash.secondlife.com/x"))
        // Non-public targets stay denied on either scheme.
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://127.0.0.1:8000/stream"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://192.168.1.10/stream"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("http://localhost/stream"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaUrl("ftp://streams.example.org/live"))
        // Redirects: http->https and http->http public hops are fine;
        // https->http downgrade and grid/private targets are not.
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaRedirect("http", "https://cdn.example.org/s"))
        assertTrue(ParcelMediaHttpGuard.isAllowedParcelMediaRedirect("http", "http://cdn.example.org/s"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaRedirect("https", "http://cdn.example.org/s"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaRedirect("http", "http://agni.lindenlab.com/s"))
        assertTrue(!ParcelMediaHttpGuard.isAllowedParcelMediaRedirect("http", "http://10.0.0.5/s"))
    }

    @Test
    fun publicOnlyDnsRejectsLocalHostsAndAllNonPublicAddresses() {
        val fakeRecords = mapOf(
            "loopback4.example" to listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            "loopback6.example" to listOf(InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })),
            "rfc1918-10.example" to listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))),
            "rfc1918-172.example" to listOf(InetAddress.getByAddress(byteArrayOf(172.toByte(), 16, 0, 1))),
            "rfc1918-192.example" to listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))),
            "linklocal4.example" to listOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))),
            "cgnat.example" to listOf(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))),
            "zero-net.example" to listOf(InetAddress.getByAddress(byteArrayOf(0, 1, 2, 3))),
            "multicast4.example" to listOf(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 1))),
            "ula6.example" to listOf(InetAddress.getByAddress(byteArrayOf(0xFD.toByte(), 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))),
            "linklocal6.example" to listOf(InetAddress.getByAddress(byteArrayOf(0xFE.toByte(), 0x80.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))),
            "mixed.example" to listOf(
                InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 0, 5)),
            ),
            "public4.example" to listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))),
            "public6.example" to listOf(
                InetAddress.getByAddress(
                    byteArrayOf(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11),
                ),
            ),
        )
        val dns = ParcelMediaHttpGuard.PublicOnlyDns(
            delegate = Dns { host -> fakeRecords[host] ?: throw UnknownHostException(host) },
        )

        val blockedHosts = listOf(
            "localhost",
            "sub.localhost",
            "printer.local",
            "loopback4.example",
            "loopback6.example",
            "rfc1918-10.example",
            "rfc1918-172.example",
            "rfc1918-192.example",
            "linklocal4.example",
            "cgnat.example",
            "zero-net.example",
            "multicast4.example",
            "ula6.example",
            "linklocal6.example",
            "mixed.example",
        )
        for (host in blockedHosts) {
            try {
                dns.lookup(host)
                fail("Expected UnknownHostException for $host")
            } catch (_: UnknownHostException) {
                // expected
            }
        }

        assertEquals(1, dns.lookup("public4.example").size)
        assertEquals(1, dns.lookup("public6.example").size)
    }

    @Test
    fun mediaClientBlocksDirectLoopbackAndPrivateRedirectsWhileAllowingPublicRedirects() {
        val secretHits = AtomicInteger(0)
        val publicHits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val port = server.address.port
            server.createContext("/secret") { ex ->
                secretHits.incrementAndGet()
                val body = "internal-secret".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/redirect-to-loopback-ip") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:$port/secret")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/redirect-to-private-dns") { ex ->
                ex.responseHeaders.add("Location", "http://rebind.example:$port/secret")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/redirect-to-public") { ex ->
                ex.responseHeaders.add("Location", "http://cdn.example.org:$port/public-audio")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/public-audio") { ex ->
                publicHits.incrementAndGet()
                val body = "audio-stream-ok".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            // 1. Default media OkHttp client (identical to StreamingCacheController.directOkHttpClient & StreamPlayer fallback)
            val defaultClient = ParcelMediaHttpGuard.newMediaOkHttpClientBuilder().build()
            try {
                defaultClient.newCall(Request.Builder().url("http://127.0.0.1:$port/secret").build()).execute().use {
                    fail("Expected IOException for direct loopback URL")
                }
            } catch (_: IOException) {
                // expected
            }
            assertEquals("Loopback server must never be contacted", 0, secretHits.get())

            // 2. End-to-end 302 redirect tests with a fake public DNS + loopback-routing SocketFactory
            val publicIp = InetAddress.getByAddress("public.example", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
            val testDnsDelegate = Dns { host ->
                when (host) {
                    "public.example", "cdn.example.org" -> listOf(publicIp)
                    "rebind.example" -> listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    else -> throw UnknownHostException(host)
                }
            }
            val loopbackRedirectingSocketFactory = object : SocketFactory() {
                private fun route(addr: InetAddress): InetAddress = if (addr.address.contentEquals(publicIp.address)) InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) else addr

                override fun createSocket(): Socket = object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        val rewritten = if (endpoint is InetSocketAddress && endpoint.address != null) {
                            InetSocketAddress(route(endpoint.address), endpoint.port)
                        } else {
                            endpoint
                        }
                        super.connect(rewritten, timeout)
                    }
                }
                override fun createSocket(host: String, p: Int): Socket = Socket(host, p)
                override fun createSocket(host: String, p: Int, localHost: InetAddress, localPort: Int): Socket = Socket(host, p, localHost, localPort)
                override fun createSocket(host: InetAddress, p: Int): Socket = Socket(route(host), p)
                override fun createSocket(address: InetAddress, p: Int, localAddress: InetAddress, localPort: Int): Socket = Socket(route(address), p, localAddress, localPort)
            }

            // Route publicIp to our local HttpServer only at the raw Socket layer so OkHttp's
            // PublicOnlyDns and redirectGuardNetworkInterceptor still inspect the real resolved IPs.
            val client = ParcelMediaHttpGuard.newMediaOkHttpClientBuilder(dnsDelegate = testDnsDelegate)
                .socketFactory(loopbackRedirectingSocketFactory)
                .build()

            // 302 -> http://127.0.0.1:<port>/secret must throw IOException (BlockedMediaTargetException)
            try {
                client.newCall(Request.Builder().url("http://public.example:$port/redirect-to-loopback-ip").build()).execute().use {
                    fail("Expected IOException when public URL redirects to 127.0.0.1")
                }
            } catch (e: IOException) {
                assertTrue("Expected BlockedMediaTargetException, got $e", e is BlockedMediaTargetException)
            }
            assertEquals("Redirect target /secret must never be contacted", 0, secretHits.get())

            // 302 -> http://rebind.example:<port>/secret (resolving to 127.0.0.1) must throw UnknownHostException
            try {
                client.newCall(Request.Builder().url("http://public.example:$port/redirect-to-private-dns").build()).execute().use {
                    fail("Expected UnknownHostException when redirect hostname resolves to 127.0.0.1")
                }
            } catch (_: UnknownHostException) {
                // expected
            }
            assertEquals("DNS-rebound redirect target /secret must never be contacted", 0, secretHits.get())

            // 302 -> http://cdn.example.org:<port>/public-audio (public IP) must succeed
            client.newCall(Request.Builder().url("http://public.example:$port/redirect-to-public").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("audio-stream-ok", resp.body.string())
            }
            assertEquals(1, publicHits.get())
        } finally {
            server.stop(0)
        }
    }
}
