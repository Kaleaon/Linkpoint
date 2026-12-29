package app.linkpoint.viewer.net

import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.ui.selectHttpsSplashUrl
import app.linkpoint.viewer.ui.shouldBlockSplashNavigation
import app.linkpoint.viewer.ui.shouldBlockSplashSubresource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilderFactory

class OkHttpViewerHttpSecurityTest {

    private data class ParsedNetworkSecurityConfig(
        val baseCleartextPermitted: Boolean?,
        val domainsByCleartext: Map<Boolean, Set<String>>,
    )

    private fun resolveRepoFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    private fun readRepoFile(relativePath: String): String = resolveRepoFile(relativePath).readText()

    private fun parseNetworkSecurityConfig(relativePath: String): ParsedNetworkSecurityConfig {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resolveRepoFile(relativePath))
        val baseNodes = doc.getElementsByTagName("base-config")
        val baseCleartext = if (baseNodes.length > 0) {
            (baseNodes.item(0) as Element).getAttribute("cleartextTrafficPermitted").toBooleanStrictOrNull()
        } else {
            null
        }
        val domainsByCleartext = mutableMapOf<Boolean, MutableSet<String>>()
        val domainConfigs = doc.getElementsByTagName("domain-config")
        for (i in 0 until domainConfigs.length) {
            val cfg = domainConfigs.item(i) as Element
            val permitted = cfg.getAttribute("cleartextTrafficPermitted").toBooleanStrictOrNull() ?: continue
            val bucket = domainsByCleartext.getOrPut(permitted) { linkedSetOf() }
            val domains = cfg.getElementsByTagName("domain")
            for (j in 0 until domains.length) {
                bucket += domains.item(j).textContent.trim()
            }
        }
        return ParsedNetworkSecurityConfig(baseCleartext, domainsByCleartext)
    }

    @Test
    fun defaultOkHttpViewerHttpBlocksLocalAndPrivateTargetsAndWebDavVerbs() = runBlocking {
        val localHits = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            localHits += "${ex.requestMethod} ${ex.requestURI.path}"
            val bytes = """{"id":"hit"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val http = OkHttpViewerHttp()

            for (blockedUrl in listOf(
                "http://127.0.0.1:$port/local-env",
                "http://localhost:$port/local-env",
                "http://[::1]:$port/local-env",
                "http://10.0.2.2:9000/login",
                "http://192.168.1.10/api",
                "http://169.254.169.254/latest/meta-data/",
                "http://[::ffff:127.0.0.1]:$port/local-env",
            )) {
                assertThrows("Expected block for $blockedUrl", EndpointBlockedException::class.java) {
                    runBlocking { http.get(blockedUrl) }
                }
            }

            val ais = AisClient(HttpAisTransport(http), "http://127.0.0.1:$port/local-ais")
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { ais.moveCategory("folder-a", "folder-b") }
            }
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { ais.renameFolder("folder-a", "Renamed") }
            }

            assertTrue("Expected zero local HTTP hits, got $localHits", localHits.isEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun okHttpViewerHttpFollowsSameHostGetRedirectAndBlocksCrossHostPostRedirect() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val received = CopyOnWriteArrayList<String>()
        server.createContext("/start-get") { ex ->
            ex.responseHeaders.add("Location", "/final-get")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/final-get") { ex ->
            val body = "redirect-ok".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/post-redirect") { ex ->
            received += "POST /post-redirect"
            ex.responseHeaders.add("Location", "http://localhost:${server.address.port}/steal")
            ex.sendResponseHeaders(307, -1)
            ex.close()
        }
        server.createContext("/steal") { ex ->
            received += "${ex.requestMethod} /steal"
            ex.sendResponseHeaders(200, 0)
            ex.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val localHttp = OkHttpViewerHttp(endpointPolicy = EndpointPolicy.ALLOW_LOCAL)

            val getResp = localHttp.get("$base/start-get")
            assertEquals(200, getResp.status)
            assertEquals("redirect-ok", getResp.text)

            assertThrows(EndpointBlockedException::class.java) {
                runBlocking {
                    localHttp.post("$base/post-redirect", "secret".toByteArray(), "text/plain")
                }
            }
            assertFalse(received.any { it.contains("/steal") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun splashWebViewHelpersEnforceHttpsOnlyAndManifestUsesNetworkSecurityConfig() {
        assertEquals(
            "https://viewer-splash.secondlife.com/",
            selectHttpsSplashUrl(
                "http://insecure.example.org/welcome",
                "https://127.0.0.1:8443/probe",
                "https://localhost:8443/probe",
                "https://[::1]:8443/probe",
                "https://169.254.169.254/latest/meta-data/",
                "https://192.168.1.1/admin",
                "https://viewer-splash.secondlife.com/",
            ),
        )
        assertEquals(
            "",
            selectHttpsSplashUrl(
                "http://insecure.example.org/welcome",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "https://127.0.0.1:8443/probe",
                "https://localhost:8443/probe",
                "https://[::1]:8443/probe",
                "https://169.254.169.254/latest/meta-data/",
                "https://192.168.1.1/admin",
            ),
        )

        assertFalse(shouldBlockSplashNavigation("https://www.osgrid.org/index.php/welcome"))
        assertTrue(shouldBlockSplashNavigation("http://www.osgrid.org/index.php/welcome"))
        assertTrue(shouldBlockSplashNavigation("https://user:pass@www.osgrid.org/"))
        assertTrue(shouldBlockSplashNavigation("javascript:alert(1)"))
        for (nonPublic in listOf(
            "https://127.0.0.1:8443/probe",
            "https://localhost:8443/probe",
            "https://[::1]:8443/probe",
            "https://169.254.169.254/latest/meta-data/",
            "https://192.168.1.1/admin",
            "https://10.0.2.2/internal",
            "https://100.64.0.1/cgnat",
            "https://printer.local/status",
        )) {
            assertTrue("Expected splash navigation block for $nonPublic", shouldBlockSplashNavigation(nonPublic))
        }

        val dnsLookups = AtomicInteger(0)
        val publicResolverPolicy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
            dnsLookups.incrementAndGet()
            when (host) {
                "viewer-splash.secondlife.com" -> listOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))

                "rebind-loopback.example.test" -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))

                "rebind-mixed.example.test" -> listOf(
                    InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                    InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 168.toByte(), 1, 1)),
                )

                "metadata.example.test" -> listOf(InetAddress.getByAddress(host, byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))

                else -> throw java.net.UnknownHostException(host)
            }
        }
        assertFalse(shouldBlockSplashSubresource("https://viewer-splash.secondlife.com/index.html", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://rebind-loopback.example.test/beacon", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://rebind-mixed.example.test/beacon", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://metadata.example.test/latest/meta-data/", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://unresolvable.example.invalid/script.js", publicResolverPolicy))

        val lookupsBeforeLiteralChecks = dnsLookups.get()
        assertTrue(shouldBlockSplashSubresource("https://127.0.0.1:8443/probe", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://localhost:8443/probe", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://[::1]:8443/probe", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://169.254.169.254/latest/meta-data/", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("https://192.168.1.1/admin", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource("http://viewer-splash.secondlife.com/insecure.js", publicResolverPolicy))
        assertTrue(shouldBlockSplashSubresource(null, publicResolverPolicy))
        assertEquals(
            "Syntactically blocked literals and non-HTTPS URLs must fail before DNS resolution",
            lookupsBeforeLiteralChecks,
            dnsLookups.get(),
        )

        val manifest = readRepoFile("app/src/main/AndroidManifest.xml")
        assertFalse(manifest.contains("usesCleartextTraffic=\"true\""))
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))

        // Parcel streams live on arbitrary third-party hosts and are commonly
        // plain HTTP, so the platform base permits cleartext while Linden Lab
        // grid hosts stay cleartext-denied by the more specific domain-config;
        // login/caps/splash/updater/MCP additionally enforce HTTPS in code.
        val mainNsc = parseNetworkSecurityConfig("app/src/main/res/xml/network_security_config.xml")
        assertEquals(true, mainNsc.baseCleartextPermitted)
        val mainDeniedDomains = mainNsc.domainsByCleartext[false].orEmpty()
        assertTrue("lindenlab.com" in mainDeniedDomains)
        assertTrue("secondlife.com" in mainDeniedDomains)

        val debugNsc = parseNetworkSecurityConfig("app/src/debug/res/xml/network_security_config.xml")
        assertEquals(true, debugNsc.baseCleartextPermitted)
        val debugDeniedDomains = debugNsc.domainsByCleartext[false].orEmpty()
        assertTrue("lindenlab.com" in debugDeniedDomains)
        assertTrue("secondlife.com" in debugDeniedDomains)
        val debugPermittedDomains = debugNsc.domainsByCleartext[true].orEmpty()
        assertTrue("127.0.0.1" in debugPermittedDomains)
        assertTrue("localhost" in debugPermittedDomains)
        assertTrue("10.0.2.2" in debugPermittedDomains)

        val splashSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt")
        assertTrue(splashSrc.contains("WebSettings.MIXED_CONTENT_NEVER_ALLOW"))
        assertFalse(splashSrc.contains("MIXED_CONTENT_COMPATIBILITY_MODE"))
    }

    @Test
    fun pooledRequestsAndSameHostRedirectPerformSingleDnsLookup() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/pooled") { ex ->
            val body = "pooled-ok".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/start-redirect") { ex ->
            ex.responseHeaders.add("Location", "/final-redirect")
            ex.sendResponseHeaders(302, 0)
            ex.responseBody.close()
        }
        server.createContext("/final-redirect") { ex ->
            val body = "redirect-pooled-ok".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port

            val pooledLookups = AtomicInteger(0)
            val pooledPolicy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                pooledLookups.incrementAndGet()
                listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
            }
            val pooledHttp = OkHttpViewerHttp(endpointPolicy = pooledPolicy)
            repeat(10) {
                val resp = pooledHttp.get("http://pooled.example.invalid:$port/pooled")
                assertEquals(200, resp.status)
                assertEquals("pooled-ok", resp.text)
            }
            assertEquals("Expected 1 total DNS lookup across 10 sequential pooled requests", 1, pooledLookups.get())

            val redirectLookups = AtomicInteger(0)
            val redirectPolicy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                redirectLookups.incrementAndGet()
                listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
            }
            val redirectHttp = OkHttpViewerHttp(endpointPolicy = redirectPolicy)
            val redirectResp = redirectHttp.get("http://redirect.example.invalid:$port/start-redirect")
            assertEquals(200, redirectResp.status)
            assertEquals("redirect-pooled-ok", redirectResp.text)
            assertEquals("Expected 1 total DNS lookup for a same-host redirect", 1, redirectLookups.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun dynamicPolicySwitchFromAllowLocalToPublicOnlyBlocksWarmPooledConnection() = runBlocking {
        val serverHits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ping") { ex ->
            serverHits.incrementAndGet()
            val body = "pong".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port

            // 1. Direct 127.0.0.1 warm pooled connection blocked after ALLOW_LOCAL -> PUBLIC_ONLY
            val literalPolicyRef = AtomicReference(EndpointPolicy.ALLOW_LOCAL)
            val literalHttp = OkHttpViewerHttp(
                endpointPolicy = EndpointPolicy.dynamic { literalPolicyRef.get() },
            )
            val warmResp = literalHttp.get("http://127.0.0.1:$port/ping")
            assertEquals(200, warmResp.status)
            assertEquals(1, serverHits.get())

            literalPolicyRef.set(EndpointPolicy.PUBLIC_ONLY)
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { literalHttp.get("http://127.0.0.1:$port/ping") }
            }
            assertEquals("Expected 0 additional server hits after switching to PUBLIC_ONLY", 1, serverHits.get())

            // 2. Hostname-backed warm pooled connection to 127.0.0.1 blocked by network interceptor
            val hostPolicyRef = AtomicReference(
                EndpointPolicy.withResolver(allowsLocal = true) { host ->
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                },
            )
            val hostHttp = OkHttpViewerHttp(
                endpointPolicy = EndpointPolicy.dynamic { hostPolicyRef.get() },
            )
            val warmHostResp = hostHttp.get("http://warm-local.example.invalid:$port/ping")
            assertEquals(200, warmHostResp.status)
            assertEquals(2, serverHits.get())

            hostPolicyRef.set(EndpointPolicy.PUBLIC_ONLY)
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { hostHttp.get("http://warm-local.example.invalid:$port/ping") }
            }
            assertEquals("Expected 0 additional server hits on stale pooled hostname socket", 2, serverHits.get())
        } finally {
            server.stop(0)
        }
    }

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
                val http = OkHttpViewerHttp(endpointPolicy = rebindingPolicy)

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
}
