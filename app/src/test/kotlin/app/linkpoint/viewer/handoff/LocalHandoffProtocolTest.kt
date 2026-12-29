package app.linkpoint.viewer.handoff

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LocalHandoffProtocolTest {
    private class FakeAdvertiser : LocalHandoffServiceAdvertiser {
        var registeredName: String? = null
        var registeredType: String? = null
        var registeredPort: Int = -1
        val unregisterCount = AtomicInteger(0)

        override fun register(serviceName: String, serviceType: String, port: Int) {
            registeredName = serviceName
            registeredType = serviceType
            registeredPort = port
        }

        override fun unregister() {
            val _ = unregisterCount.incrementAndGet()
        }
    }

    @Test
    fun `valid local handoff release awaits graceful logout and shuts down listener immediately`() = runBlocking {
        val advertiser = FakeAdvertiser()
        val logoutCompleted = AtomicBoolean(false)
        val logoutInvocations = AtomicInteger(0)

        val server = LocalHandoffSourceServer(
            advertiser = advertiser,
            onReleaseRequested = {
                val _ = logoutInvocations.incrementAndGet()
                delay(75)
                logoutCompleted.set(true)
                true
            },
        )
        val token = server.start()
        try {
            assertEquals(token.serviceId, advertiser.registeredName)
            assertEquals(LocalHandoffSourceServer.SERVICE_TYPE, advertiser.registeredType)
            assertEquals(token.port, advertiser.registeredPort)

            val coordinator = LocalHandoffCoordinator(
                discoverer = object : LocalHandoffServiceDiscoverer {
                    override suspend fun discover(
                        serviceType: String,
                        serviceName: String,
                        timeoutMs: Long,
                    ): ResolvedLocalHandoffEndpoint? {
                        if (serviceType == LocalHandoffSourceServer.SERVICE_TYPE && serviceName == token.serviceId) {
                            return ResolvedLocalHandoffEndpoint(InetAddress.getLoopbackAddress(), token.port)
                        }
                        return null
                    }
                },
            )

            val result = coordinator.requestSessionRelease(token.serviceId, token.nonce)
            assertEquals(LocalHandoffReleaseResult.Released, result)
            assertTrue("Source logout must complete before coordinator returns Released", logoutCompleted.get())
            assertEquals(1, logoutInvocations.get())
            assertTrue("Source server must shut down immediately after one valid release", awaitServerClosed(server))
            assertTrue("Advertiser must be unregistered on release", advertiser.unregisterCount.get() >= 1)

            // Replayed request with the same nonce must fail and must not invoke logout again.
            val replayResult = coordinator.requestSessionRelease(token.serviceId, token.nonce)
            assertTrue(
                "Expected replay to be rejected or fail after shutdown, got $replayResult",
                replayResult is LocalHandoffReleaseResult.Failed || replayResult is LocalHandoffReleaseResult.Rejected,
            )
            assertEquals(1, logoutInvocations.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `shutdown invoked mid-logout by source host does not cancel release acknowledgment`() = runBlocking {
        val logoutCompleted = AtomicBoolean(false)
        lateinit var server: LocalHandoffSourceServer
        server = LocalHandoffSourceServer(
            advertiser = NoOpLocalHandoffServiceAdvertiser,
            onReleaseRequested = {
                // Mirrors ViewerHost.logout() -> clearSessionTransientState() -> shutdownLocalHandoffSourceServer()
                server.shutdown()
                delay(75)
                logoutCompleted.set(true)
                true
            },
        )
        val token = server.start()
        try {
            val coordinator = LocalHandoffCoordinator(
                discoverer = object : LocalHandoffServiceDiscoverer {
                    override suspend fun discover(
                        serviceType: String,
                        serviceName: String,
                        timeoutMs: Long,
                    ): ResolvedLocalHandoffEndpoint = ResolvedLocalHandoffEndpoint(
                        InetAddress.getLoopbackAddress(),
                        token.port,
                    )
                },
            )
            val result = coordinator.requestSessionRelease(token.serviceId, token.nonce)
            assertEquals(LocalHandoffReleaseResult.Released, result)
            assertTrue("Logout must complete before OK RELEASED is returned", logoutCompleted.get())
            assertTrue(awaitServerClosed(server))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `missing, malformed, and invalid nonces are rejected without disconnecting source session`() = runBlocking {
        val logoutInvocations = AtomicInteger(0)
        val server = LocalHandoffSourceServer(
            advertiser = NoOpLocalHandoffServiceAdvertiser,
            onReleaseRequested = {
                val _ = logoutInvocations.incrementAndGet()
                true
            },
        )
        val token = server.start()
        try {
            // Malformed / missing nonce
            val badReqResponse = sendRawLine(token.port, "RELEASE ${token.serviceId}\n")
            assertEquals(LocalHandoffSourceServer.RESPONSE_ERR_BAD_REQUEST, badReqResponse)
            assertEquals(0, logoutInvocations.get())
            assertFalse(server.isClosed)

            // Invalid nonce
            val wrongNonceResponse = sendRawLine(token.port, "RELEASE ${token.serviceId} wrong-nonce-value\n")
            assertEquals(LocalHandoffSourceServer.RESPONSE_ERR_INVALID_NONCE, wrongNonceResponse)
            assertEquals(0, logoutInvocations.get())
            assertFalse(server.isClosed)

            // Wrong service ID with valid nonce
            val wrongServiceResponse = sendRawLine(token.port, "RELEASE lp-ho-deadbeef ${token.nonce}\n")
            assertEquals(LocalHandoffSourceServer.RESPONSE_ERR_INVALID_NONCE, wrongServiceResponse)
            assertEquals(0, logoutInvocations.get())
            assertFalse(server.isClosed)

            // Legitimate request still succeeds afterward
            val validResponse = sendRawLine(token.port, "RELEASE ${token.serviceId} ${token.nonce}\n")
            assertEquals(LocalHandoffSourceServer.RESPONSE_OK_RELEASED, validResponse)
            assertEquals(1, logoutInvocations.get())
            assertTrue("Expected server to shut down immediately after valid release", awaitServerClosed(server))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `expired nonce is rejected and unused server shuts down automatically after TTL`() = runBlocking {
        val nowMs = AtomicLong(1_000_000L)
        val logoutInvocations = AtomicInteger(0)
        val server = LocalHandoffSourceServer(
            advertiser = NoOpLocalHandoffServiceAdvertiser,
            onReleaseRequested = {
                val _ = logoutInvocations.incrementAndGet()
                true
            },
            ttlMs = LocalHandoffSourceServer.DEFAULT_TTL_MS,
            clock = { nowMs.get() },
        )
        val token = server.start()
        try {
            assertNotNull(server.activeToken())
            // Advance clock past 60s expiration
            nowMs.addAndGet(LocalHandoffSourceServer.DEFAULT_TTL_MS + 1L)
            assertNull(server.activeToken())

            val expiredResponse = sendRawLine(token.port, "RELEASE ${token.serviceId} ${token.nonce}\n")
            assertEquals(LocalHandoffSourceServer.RESPONSE_ERR_EXPIRED, expiredResponse)
            assertEquals(0, logoutInvocations.get())
            assertTrue(awaitServerClosed(server))
        } finally {
            server.shutdown()
        }

        // Also verify automatic timer shutdown when unused.
        val autoAdvertiser = FakeAdvertiser()
        val shortLivedServer = LocalHandoffSourceServer(
            advertiser = autoAdvertiser,
            onReleaseRequested = { true },
            ttlMs = 150L,
        )
        val _ = shortLivedServer.start()
        try {
            delay(400L)
            assertTrue("Unused server should shut down automatically after TTL", shortLivedServer.isClosed)
            assertTrue(autoAdvertiser.unregisterCount.get() >= 1)
        } finally {
            shortLivedServer.shutdown()
        }
    }

    @Test
    fun `coordinator falls back with TimedOut when discovery is blocked or peer stalls`() = runBlocking {
        // Case 1: Client isolation / different network blocks NSD discovery
        val blockedCoordinator = LocalHandoffCoordinator(
            discoverer = object : LocalHandoffServiceDiscoverer {
                override suspend fun discover(
                    serviceType: String,
                    serviceName: String,
                    timeoutMs: Long,
                ): ResolvedLocalHandoffEndpoint? {
                    delay(timeoutMs + 500L)
                    return null
                }
            },
            discoveryTimeoutMs = 200L,
        )
        val startMs = System.currentTimeMillis()
        val blockedResult = blockedCoordinator.requestSessionRelease("lp-ho-12345678", "nonce-abc")
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals(LocalHandoffReleaseResult.TimedOut, blockedResult)
        assertTrue("Expected bounded timeout fallback, took ${elapsedMs}ms", elapsedMs < 1_500L)

        // Case 2: Peer accepts connection but stalls without sending release ack
        ServerSocket(0).use { silentPeer ->
            val stallingCoordinator = LocalHandoffCoordinator(
                discoverer = object : LocalHandoffServiceDiscoverer {
                    override suspend fun discover(
                        serviceType: String,
                        serviceName: String,
                        timeoutMs: Long,
                    ): ResolvedLocalHandoffEndpoint = ResolvedLocalHandoffEndpoint(
                        InetAddress.getLoopbackAddress(),
                        silentPeer.localPort,
                    )
                },
                discoveryTimeoutMs = 500L,
                connectTimeoutMs = 500,
                releaseAckTimeoutMs = 200,
            )
            val stallResult = stallingCoordinator.requestSessionRelease("lp-ho-12345678", "nonce-abc")
            assertEquals(LocalHandoffReleaseResult.TimedOut, stallResult)
        }
    }

    @Test
    fun `coordinator bounds untrusted response lines to prevent OOM DoS`() = runBlocking {
        ServerSocket(0).use { maliciousPeer ->
            val peerThread = Thread {
                val _ = runCatching {
                    maliciousPeer.accept().use { client ->
                        client.soTimeout = 2_000
                        // Consume request line then stream an unbounded payload with no newline.
                        val chunk = ByteArray(4096) { 'A'.code.toByte() }
                        val out = client.getOutputStream()
                        repeat(16) {
                            out.write(chunk)
                        }
                        out.flush()
                    }
                }
            }.apply { start() }

            val coordinator = LocalHandoffCoordinator(
                discoverer = object : LocalHandoffServiceDiscoverer {
                    override suspend fun discover(
                        serviceType: String,
                        serviceName: String,
                        timeoutMs: Long,
                    ): ResolvedLocalHandoffEndpoint = ResolvedLocalHandoffEndpoint(
                        InetAddress.getLoopbackAddress(),
                        maliciousPeer.localPort,
                    )
                },
                discoveryTimeoutMs = 500L,
                connectTimeoutMs = 500,
                releaseAckTimeoutMs = 1_000,
            )
            val result = coordinator.requestSessionRelease("lp-ho-12345678", "nonce-abc")
            assertTrue("Expected bounded failure on oversized untrusted line, got $result", result is LocalHandoffReleaseResult.Failed)
            val reason = (result as LocalHandoffReleaseResult.Failed).reason
            assertTrue(
                "Response must be capped at MAX_RESPONSE_LINE_BYTES",
                reason.length <= LocalHandoffCoordinator.MAX_RESPONSE_LINE_BYTES + 64,
            )
            peerThread.join(1_000L)
        }
    }

    @Test
    fun `server closes excess concurrent idle sockets immediately while preserving bounded capacity`() = runBlocking {
        val server = LocalHandoffSourceServer(
            advertiser = NoOpLocalHandoffServiceAdvertiser,
            onReleaseRequested = { true },
        )
        val token = server.start()
        val idleSockets = mutableListOf<Socket>()
        try {
            repeat(LocalHandoffSourceServer.MAX_CONCURRENT_CLIENTS) {
                idleSockets += Socket(InetAddress.getLoopbackAddress(), token.port)
            }
            // Give accept loop a moment to admit the initial idle sockets.
            delay(100L)
            Socket(InetAddress.getLoopbackAddress(), token.port).use { excess ->
                excess.soTimeout = 500
                val readResult = runCatching { excess.getInputStream().read() }.getOrDefault(-1)
                assertEquals("Excess socket beyond concurrency limit should be closed immediately", -1, readResult)
            }
        } finally {
            idleSockets.forEach { sock -> val _ = runCatching { sock.close() } }
            server.shutdown()
        }
    }

    private suspend fun awaitServerClosed(
        server: LocalHandoffSourceServer,
        timeoutMs: Long = 1_000L,
    ): Boolean = withTimeoutOrNull(timeoutMs) {
        server.awaitClosed()
        true
    } ?: false

    private fun sendRawLine(port: Int, line: String): String {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write(line.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            return reader.readLine()?.trim().orEmpty()
        }
    }
}
