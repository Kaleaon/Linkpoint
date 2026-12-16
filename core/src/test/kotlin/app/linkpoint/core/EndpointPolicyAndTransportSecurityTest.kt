package app.linkpoint.core

import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.HttpAisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridInfoClient
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.UrlConnectionHttp
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

class EndpointPolicyAndTransportSecurityTest {

    @Test
    fun publicOnlyPolicyRejectsAllLocalPrivateAndReservedAddressRanges() {
        val blockedIps = listOf(
            "127.0.0.1",
            "127.12.34.56",
            "10.0.0.1",
            "10.0.2.2",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.1.100",
            "169.254.169.254",
            "100.64.0.1",
            "100.127.255.254",
            "0.0.0.0",
            "0.1.2.3",
            "224.0.0.1",
            "240.0.0.1",
            "255.255.255.255",
            "::1",
            "::",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "ff02::1",
            "::ffff:127.0.0.1",
            "::ffff:10.0.2.2",
            "::ffff:93.184.216.34",
        )
        for (ip in blockedIps) {
            assertThrows("Expected PUBLIC_ONLY to reject $ip", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.resolveAndValidate(ip)
            }
        }

        // Raw 16-byte IPv4-mapped IPv6 address must also be rejected directly
        val rawMapped = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1),
        )
        assertFalse(EndpointPolicy.PUBLIC_ONLY.isAllowed(rawMapped))

        // Public global unicast addresses are allowed
        for (publicIp in listOf("93.184.216.34", "8.8.8.8", "1.1.1.1", "2606:4700:4700::1111")) {
            val resolved = EndpointPolicy.PUBLIC_ONLY.resolveAndValidate(publicIp)
            assertTrue(resolved.isNotEmpty())
            assertTrue(EndpointPolicy.PUBLIC_ONLY.isAllowed(resolved.first()))
        }

        // ALLOW_LOCAL permits loopback and private addresses
        assertTrue(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate("127.0.0.1").isNotEmpty())
        assertTrue(EndpointPolicy.ALLOW_LOCAL.resolveAndValidate("10.0.2.2").isNotEmpty())
    }

    @Test
    fun loopbackHostMatcherRejectsPrefixSpoofedDomains() {
        assertTrue(EndpointPolicy.isLoopbackHost("127.0.0.1"))
        assertTrue(EndpointPolicy.isLoopbackHost("localhost"))
        assertTrue(EndpointPolicy.isLoopbackHost("LOCALHOST"))
        assertTrue(EndpointPolicy.isLoopbackHost("::1"))
        assertTrue(EndpointPolicy.isLoopbackHost("[::1]"))
        assertTrue(EndpointPolicy.isLoopbackHost("10.0.2.2"))

        assertFalse(EndpointPolicy.isLoopbackHost("127.0.0.1.attacker.example"))
        assertFalse(EndpointPolicy.isLoopbackHost("localhost.attacker.example"))
        assertFalse(EndpointPolicy.isLoopbackHost("10.0.2.2.attacker.example"))
        assertFalse(EndpointPolicy.isLoopbackHost("login.osgrid.org"))
        assertFalse(EndpointPolicy.isLoopbackHost(""))
        assertFalse(EndpointPolicy.isLoopbackHost(null))
    }

    @Test
    fun redirectHopValidatorBlocksHttpsDowngradesAndCrossOriginPost() {
        val httpsOrigin = URI("https://login.example.org/cgi-bin/login.cgi")

        // HTTPS -> HTTP downgrade blocked for GET and POST
        assertThrows(EndpointBlockedException::class.java) {
            EndpointPolicy.ALLOW_LOCAL.validateRedirectHop("GET", httpsOrigin, "http://login.example.org/next")
        }
        assertThrows(EndpointBlockedException::class.java) {
            EndpointPolicy.ALLOW_LOCAL.validateRedirectHop("POST", httpsOrigin, "http://login.example.org/next")
        }

        // Cross-host POST redirect blocked even over HTTPS
        assertThrows(EndpointBlockedException::class.java) {
            EndpointPolicy.ALLOW_LOCAL.validateRedirectHop("POST", httpsOrigin, "https://other.example.org/next")
        }

        // Redirect to loopback blocked under PUBLIC_ONLY
        assertThrows(EndpointBlockedException::class.java) {
            EndpointPolicy.PUBLIC_ONLY.validateRedirectHop("GET", httpsOrigin, "https://127.0.0.1/secret")
        }

        // Redirect containing userinfo blocked
        assertThrows(EndpointBlockedException::class.java) {
            EndpointPolicy.ALLOW_LOCAL.validateRedirectHop("GET", httpsOrigin, "https://user:pass@login.example.org/next")
        }
    }

    @Test
    fun defaultTransportsAndViewerSessionProduceZeroLocalHits() = runBlocking {
        val localServiceHttpLog = CopyOnWriteArrayList<String>()
        val localServiceUdpInfo = AtomicReference<String?>(null)

        val localHttp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        localHttp.createContext("/") { ex ->
            val query = ex.requestURI.rawQuery?.let { "?$it" }.orEmpty()
            localServiceHttpLog += "${ex.requestMethod} ${ex.requestURI.path}$query"
            val body = """{"id":"local-hit"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        localHttp.start()
        val localHttpPort = localHttp.address.port

        val redirector = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        redirector.createContext("/redirect-urlconn") { ex ->
            ex.responseHeaders.add("Location", "http://127.0.0.1:$localHttpPort/local-urlconn?check=urlhttp")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        redirector.start()
        val redirectorPort = redirector.address.port

        val localUdp = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        val localUdpPort = localUdp.localPort
        val udpListener = Thread {
            val buf = ByteArray(2048)
            while (!localUdp.isClosed) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    localUdp.receive(dp)
                    localServiceUdpInfo.set("UDP ${dp.length} bytes from ${dp.address.hostAddress}:${dp.port}")
                } catch (_: IOException) {
                    if (localUdp.isClosed) break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 1. Default UrlConnectionHttp blocks direct GET, 302 redirect, and WebDAV MOVE/PATCH to 127.0.0.1
            val defaultHttp = UrlConnectionHttp()
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { defaultHttp.get("http://127.0.0.1:$redirectorPort/redirect-urlconn") }
            }
            val ais = AisClient(HttpAisTransport(defaultHttp), "http://127.0.0.1:$localHttpPort/local-ais")
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { ais.moveCategory("folder-a", "folder-b") }
            }
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { ais.renameFolder("folder-a", "Renamed") }
            }

            // 2. Caps.fetch under default PUBLIC_ONLY filters out local capability URLs
            val fakeSeedHttp = FakeHttp { _, _ ->
                val xml = Llsd.toXml(
                    mapOf(
                        "ExtEnvironment" to "http://127.0.0.1:$localHttpPort/local-env",
                        "InventoryAPIv3" to "http://127.0.0.1:$localHttpPort/local-ais",
                        "GetTexture" to "https://asset-cdn.example.org/textures",
                    ),
                )
                HttpResponse(200, xml.toByteArray(Charsets.UTF_8))
            }
            val filteredCaps = Caps.fetch(fakeSeedHttp, "https://sim.example.org:12043/cap/seed")
            assertNull(filteredCaps["ExtEnvironment"])
            assertNull(filteredCaps["InventoryAPIv3"])
            assertEquals("https://asset-cdn.example.org/textures", filteredCaps["GetTexture"])

            // 3. Default Circuit.to and ViewerSession block local UDP targets without sending UseCircuitCode
            assertThrows(EndpointBlockedException::class.java) {
                Circuit.to(scope, "127.0.0.1", localUdpPort)
            }
            assertThrows(EndpointBlockedException::class.java) {
                Circuit.to(scope, "10.0.2.2", localUdpPort)
            }

            val defaultSession = ViewerSession(defaultHttp, scope)
            val maliciousLogin = LoginResult(
                agentId = UUID.randomUUID().toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = UUID.randomUUID().toString(),
                circuitCode = 777777,
                simIp = "127.0.0.1",
                simPort = localUdpPort,
                seedCapability = "http://127.0.0.1:$localHttpPort/seed",
                firstName = "Test",
                lastName = "Resident",
                regionX = 1000,
                regionY = 1000,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                mfaHash = null,
                raw = emptyMap(),
            )
            assertThrows(EndpointBlockedException::class.java) {
                runBlocking { defaultSession.connect(maliciousLogin) }
            }

            // EnableSimulator event targeting 127.0.0.1 must never send UseCircuitCode
            defaultSession.onEvent(
                SimEvent(
                    "EnableSimulator",
                    mapOf(
                        "SimulatorInfo" to listOf(
                            mapOf(
                                "IP" to byteArrayOf(127, 0, 0, 1),
                                "Port" to localUdpPort,
                                "CircuitCode" to 777777,
                            ),
                        ),
                    ),
                ),
            )
            delay(150)

            assertFalse(localServiceHttpLog.contains("GET /local-urlconn?check=urlhttp"))
            assertFalse(localServiceHttpLog.contains("MOVE /local-ais/category/folder-a"))
            assertFalse(localServiceHttpLog.contains("PATCH /local-ais/category/folder-a"))
            assertTrue("Expected zero local HTTP hits, got $localServiceHttpLog", localServiceHttpLog.isEmpty())
            assertNull("Expected zero local UDP hits", localServiceUdpInfo.get())
        } finally {
            scope.cancel()
            localHttp.stop(0)
            redirector.stop(0)
            localUdp.close()
            udpListener.join(500)
        }
    }

    @Test
    fun allBuiltInRemoteGridsUseHttpsAndGridInfoClientRejectsCleartextRemoteUrls() = runBlocking {
        val remotePresets = Grid.ALL.filter { it.key != Grid.LOCAL.key }
        assertTrue(remotePresets.any { it.key == Grid.OSGRID.key })
        assertTrue(remotePresets.any { it.key == Grid.KITELY.key })

        for (grid in remotePresets) {
            val urls = listOf(
                "loginUrl" to grid.loginUrl,
                "splashUrl" to grid.splashUrl,
                "destinationsUrl" to grid.destinationsUrl,
                "gridInfoUrl" to grid.gridInfoUrl,
                "statusApiUrl" to grid.statusApiUrl,
            )
            for ((field, value) in urls) {
                if (value.isNotBlank()) {
                    assertTrue(
                        "Expected ${grid.key}.$field to use https://, got '$value'",
                        value.startsWith("https://"),
                    )
                }
            }
        }

        // GridInfoClient.fetchLiveInfo must not contact non-loopback http:// endpoints
        val http = FakeHttp { _, _ -> error("HTTP must not be called for cleartext remote grid info URL") }
        val insecureGrid = Grid(
            key = "custom-insecure",
            label = "Insecure Grid",
            loginUrl = "https://grid.example.org/",
            gridInfoUrl = "http://grid.example.org/get_grid_info",
        )
        val liveInfo = GridInfoClient.fetchLiveInfo(http, insecureGrid)
        assertNotNull(liveInfo.error)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun publicOnlyPolicyBlocksEmbeddedNonPublicIpv4InIpv6Prefixes() {
        val blockedHosts = listOf(
            // NAT64 well-known prefix (64:ff9b::/96) embedding non-public IPv4
            "64:ff9b::169.254.169.254",
            "64:ff9b::10.0.0.1",
            "64:ff9b::127.0.0.1",
            "64:ff9b::100.64.0.1",
            // NAT64 local-use prefix (64:ff9b:1::/48, RFC 8215)
            "64:ff9b:1::1",
            "64:ff9b:1::93.184.216.34",
            // IPv4-translated prefix (::ffff:0:0:0/96)
            "::ffff:0:127.0.0.1",
            "0:0:0:0:ffff:0:127.0.0.1",
            "::ffff:0:10.0.0.1",
            // IPv4-compatible prefix (::/96)
            "::127.0.0.1",
            "::169.254.169.254",
            "0:0:0:0:0:0:10.0.0.1",
        )
        val redirectOrigin = URI("https://grid.example/cap")

        for (host in blockedHosts) {
            val url = "https://[$host]/test"
            assertThrows("Expected validateUrl to block $url", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateUrl(url, allowUnresolvedHost = true)
            }
            assertThrows("Expected validateRedirectUri to block $url", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateRedirectUri("GET", redirectOrigin, url)
            }
            assertThrows("Expected resolveAndValidate to block $host", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.resolveAndValidate(host)
            }
            assertTrue("Expected isExplicitLocalUrl($url) to be true", EndpointPolicy.isExplicitLocalUrl(url))
            assertTrue(
                "Expected ALLOW_LOCAL to permit $host",
                EndpointPolicy.ALLOW_LOCAL.resolveAndValidate(host).isNotEmpty(),
            )
        }

        // Compressed and expanded IPv4-mapped IPv6 literals (::ffff:0:0/96) must remain blocked
        val mappedVariants = listOf(
            "::ffff:93.184.216.34",
            "0:0::ffff:93.184.216.34",
            "::0:ffff:93.184.216.34",
            "00:00:00:00:00:ffff:127.0.0.1",
            "0000:0000:0000:0000:0000:FFFF:5db8:d822",
        )
        for (host in mappedVariants) {
            val url = "https://[$host]/test"
            assertThrows("Expected validateUrl to block mapped literal $url", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateUrl(url, allowUnresolvedHost = true)
            }
            assertThrows("Expected validateRedirectUri to block mapped literal $url", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateRedirectUri("GET", redirectOrigin, url)
            }
        }

        // Ambiguous leading-zero octets in embedded IPv4-in-IPv6 literals must be rejected fail-closed
        val ambiguousEmbeddedIpv4Hosts = listOf(
            "::ffff:0177.0.0.1",
            "64:ff9b::0177.0.0.1",
            "64:ff9b::093.184.216.34",
        )
        for (host in ambiguousEmbeddedIpv4Hosts) {
            val httpUrl = "http://[$host]/stream"
            val httpsUrl = "https://[$host]/stream"
            assertNull("Expected parseIpv6LiteralBytes to reject ambiguous literal $host", EndpointPolicy.parseIpv6LiteralBytes(host))
            assertThrows("Expected validateHostLiteral to block ambiguous literal $host", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateHostLiteral(host)
            }
            assertThrows("Expected validateUrl to block ambiguous literal $httpUrl", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateUrl(httpUrl, allowUnresolvedHost = true)
            }
            assertThrows("Expected validateRedirectUri to block ambiguous literal $httpsUrl", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.validateRedirectUri("GET", redirectOrigin, httpsUrl)
            }
            assertThrows("Expected resolveAndValidate to block ambiguous literal $host", EndpointBlockedException::class.java) {
                EndpointPolicy.PUBLIC_ONLY.resolveAndValidate(host)
            }
        }

        // Raw 16-byte AAAA DNS responses carrying embedded non-public IPv4 or local-use NAT64 must be blocked
        val rawBlockedAddresses = listOf(
            // 64:ff9b::169.254.169.254
            byteArrayOf(0x00, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()),
            // 64:ff9b::10.0.0.1
            byteArrayOf(0x00, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1),
            // 64:ff9b:1::1
            byteArrayOf(0x00, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            // 0:0:0:0:ffff:0:127.0.0.1 (::ffff:0:127.0.0.1)
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0, 0, 127, 0, 0, 1),
            // ::127.0.0.1
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1),
        )
        for (rawBytes in rawBlockedAddresses) {
            val addr = InetAddress.getByAddress("evil.example", rawBytes)
            assertTrue("Expected isDisallowedPublicAddress to reject ${addr.hostAddress}", EndpointPolicy.isDisallowedPublicAddress(addr))
            assertFalse("Expected StreamUrlResolver.isPublicAddress to reject ${addr.hostAddress}", StreamUrlResolver.isPublicAddress(addr))

            val mockedPolicy = EndpointPolicy.withResolver(allowsLocal = false) { listOf(addr) }
            assertThrows(EndpointBlockedException::class.java) {
                mockedPolicy.resolveAndValidate("evil.example")
            }
            assertThrows(EndpointBlockedException::class.java) {
                mockedPolicy.validateUrl("https://evil.example/cap")
            }
        }

        // Control: global IPv6 and public NAT64 addresses remain permitted under PUBLIC_ONLY
        val allowedHosts = listOf(
            "2606:4700:4700::1111",
            "64:ff9b::93.184.216.34",
            "64:ff9b::1.1.1.1",
        )
        for (host in allowedHosts) {
            val url = "https://[$host]/test"
            val uri = EndpointPolicy.PUBLIC_ONLY.validateUrl(url, allowUnresolvedHost = true)
            assertEquals("[$host]", uri.host)
            val redirectUri = EndpointPolicy.PUBLIC_ONLY.validateRedirectUri("GET", redirectOrigin, url)
            assertEquals("[$host]", redirectUri.host)
            val resolved = EndpointPolicy.PUBLIC_ONLY.resolveAndValidate(host)
            assertTrue(resolved.isNotEmpty())
            assertFalse(EndpointPolicy.isDisallowedPublicAddress(resolved.first()))
            assertTrue(StreamUrlResolver.isPublicAddress(resolved.first()))
            assertFalse(EndpointPolicy.isExplicitLocalUrl(url))
        }
    }

    @Test
    fun trustedGridHostMayResolveToPrivateProxyAddress() {
        // Cloud device farms / split-DNS networks resolve public hostnames to
        // RFC 1918 proxy addresses (observed: login.agni.lindenlab.com ->
        // 10.20.13.21 on a Revyl cloud device, which blocked SL login outright).
        val proxy = InetAddress.getByAddress(byteArrayOf(10, 20, 13, 21))
        val policy = EndpointPolicy.withResolver(allowsLocal = false) { listOf(proxy) }

        assertTrue(policy.resolveAndValidate("login.agni.lindenlab.com").isNotEmpty())
        assertTrue(policy.resolveAndValidate("sim1234.agni.lindenlab.com").isNotEmpty())
        assertTrue(policy.validateUrl("https://login.agni.lindenlab.com/cgi-bin/login.cgi").host != null)

        // Every other host, and suffix-spoofed lookalikes, stay blocked.
        for (host in listOf("evil.example", "login.agni.lindenlab.com.evil.example", "notlindenlab.com")) {
            assertThrows(
                "Expected resolveAndValidate to block $host",
                EndpointBlockedException::class.java,
            ) {
                policy.resolveAndValidate(host)
            }
        }

        // Loopback is never excused, even for a trusted grid hostname.
        val loopbackPolicy = EndpointPolicy.withResolver(allowsLocal = false) {
            listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        }
        assertThrows(EndpointBlockedException::class.java) {
            loopbackPolicy.resolveAndValidate("login.agni.lindenlab.com")
        }
    }
}
