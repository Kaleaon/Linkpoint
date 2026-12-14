package app.linkpoint.core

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
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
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
        }.apply { isDaemon = true; start() }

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
}
