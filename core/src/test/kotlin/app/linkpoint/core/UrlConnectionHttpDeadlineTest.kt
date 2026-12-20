package app.linkpoint.core

import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * Verifies that [UrlConnectionHttp] enforces a single monotonic request deadline across
 * multi-IP connect attempts, TLS handshake, and response reads instead of multiplying
 * `timeoutMs` per phase.
 */
class UrlConnectionHttpDeadlineTest {

    @Test
    fun remainingTimeoutMsThrowsWhenExpiredAndNeverReturnsZeroForFiniteDeadline() {
        assertEquals(0, UrlConnectionHttp.remainingTimeoutMs(Long.MAX_VALUE, "read"))

        val justAboveZero = System.nanoTime() + 100_000L // 0.1ms remaining
        val remaining = UrlConnectionHttp.remainingTimeoutMs(justAboveZero, "read")
        assertTrue("Finite deadline must never round down to 0 (infinite), got $remaining", remaining >= 1)

        val expired = System.nanoTime() - 1_000_000L
        try {
            val _ = UrlConnectionHttp.remainingTimeoutMs(expired, "connect")
            fail("Expected SocketTimeoutException for expired deadline")
        } catch (_: SocketTimeoutException) {
            // expected
        }
    }

    @Test
    fun multiIpConnectStallFailsWithinSingleTimeoutBudget(): Unit = runBlocking {
        // Three unroutable TEST-NET-1 addresses; without a shared deadline, stalling on all 3
        // would take 3 * timeoutMs (900ms+). With a single monotonic deadline, the request must
        // fail within one timeoutMs budget.
        val timeoutMs = 300
        val policy = EndpointPolicy.withResolver(allowsLocal = false) { host ->
            listOf(
                InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 1)),
                InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 2)),
                InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 0, 2, 3)),
            )
        }
        val http = UrlConnectionHttp(policy)
        val startedAt = System.nanoTime()
        try {
            val _ = http.get("http://multi-stall.example.invalid:81/probe", timeoutMs = timeoutMs)
            fail("Expected IOException for unroutable multi-IP target")
        } catch (_: IOException) {
            // Either SocketTimeoutException (blackholed SYN) or immediate ENETUNREACH on some hosts.
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue(
            "Multi-IP connect must not multiply timeoutMs across addresses (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
            elapsedMs < timeoutMs * 2L,
        )
    }

    @Test
    fun slowTlsHandshakeFailsWithSocketTimeoutWithinBudget(): Unit = runBlocking {
        // Budget is 1s with a 2x ceiling, not 300ms with 3x: scheduling/GC pauses
        // on a loaded CI runner are absolute, not proportional to timeoutMs
        // (Publish #622 overshot a 300ms budget by ~0.7s), so a larger budget
        // with a tighter multiple keeps the relative assertion while giving the
        // ceiling slack that can absorb one pause. The 3s server hold below
        // still exceeds the ceiling, so passing proves the client timed out
        // rather than the server closing first.
        val timeoutMs = 1_000
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val acceptJob = launch(Dispatchers.IO) {
                try {
                    val sock = listener.accept()
                    // Hold the TCP socket open without replying to TLS ClientHello.
                    // Cancellable delay: the finally-cancel below stops the hold
                    // immediately instead of leaving the IO thread asleep for 3s.
                    delay(3_000L)
                    sock.close()
                } catch (_: Throwable) {
                }
            }
            try {
                val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
                val startedAt = System.nanoTime()
                try {
                    val _ = http.get("https://127.0.0.1:${listener.localPort}/slow-tls", timeoutMs = timeoutMs)
                    fail("Expected SocketTimeoutException on stalled TLS handshake")
                } catch (_: SocketTimeoutException) {
                    // expected
                }
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                // Lower bound is load-proof (pauses only inflate elapsed) and
                // proves the failure waited for the deadline instead of an
                // unrelated instant error surfacing as a timeout.
                assertTrue(
                    "Stalled TLS handshake must wait for the deadline (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
                    elapsedMs >= timeoutMs / 2L,
                )
                assertTrue(
                    "Stalled TLS handshake must fail within timeoutMs (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
                    elapsedMs < timeoutMs * 2L,
                )
            } finally {
                acceptJob.cancel()
            }
        }
    }

    @Test
    fun tricklingResponseBodyFailsWithSocketTimeoutWithinBudget(): Unit = runBlocking {
        val timeoutMs = 300
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    listener.accept().use { sock ->
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 25\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        // Trickle 1 byte every 80ms (~2000ms total): per-read soTimeout alone would
                        // never fire, so only a monotonic deadline stops this within timeoutMs.
                        repeat(25) {
                            delay(80L)
                            out.write('a'.code)
                            out.flush()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            try {
                val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
                val startedAt = System.nanoTime()
                try {
                    val _ = http.get("http://127.0.0.1:${listener.localPort}/trickle", timeoutMs = timeoutMs)
                    fail("Expected SocketTimeoutException on trickling response body")
                } catch (_: SocketTimeoutException) {
                    // expected
                }
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                assertTrue(
                    "Trickling response must fail within total deadline (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
                    elapsedMs < 1_000L,
                )
            } finally {
                serverJob.cancel()
            }
        }
    }
}
