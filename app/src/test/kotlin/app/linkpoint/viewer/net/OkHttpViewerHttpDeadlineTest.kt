package app.linkpoint.viewer.net

import app.linkpoint.core.net.EndpointPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Verifies that [OkHttpViewerHttp] configures `callTimeout` equal to `timeoutMs` on every request
 * so trickling responses and multi-phase stalls fail within the total request budget.
 */
class OkHttpViewerHttpDeadlineTest {

    @Test
    fun okHttpViewerHttpSetsCallTimeoutEqualToTimeoutMsAndStopsTricklingResponse(): Unit = runBlocking {
        val observedCallTimeoutNanos = AtomicLong(-1L)
        val baseClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                observedCallTimeoutNanos.set(chain.call().timeout().timeoutNanos())
                chain.proceed(chain.request())
            }
            .build()

        val timeoutMs = 300
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    listener.accept().use { sock ->
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 25\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        // Trickle 1 byte every 80ms (~2000ms total): readTimeout alone would keep
                        // resetting, while callTimeout terminates the call at timeoutMs.
                        repeat(25) {
                            Thread.sleep(80L)
                            out.write('b'.code)
                            out.flush()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            try {
                val http = OkHttpViewerHttp(
                    baseClient = baseClient,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                val startedAt = System.nanoTime()
                try {
                    val _ = http.get("http://127.0.0.1:${listener.localPort}/trickle", timeoutMs = timeoutMs)
                    fail("Expected IOException when callTimeout expires on trickling response")
                } catch (_: IOException) {
                    // OkHttp throws InterruptedIOException("timeout") or SocketTimeoutException.
                }
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                assertEquals(
                    "OkHttpViewerHttp must configure callTimeout equal to timeoutMs",
                    TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong()),
                    observedCallTimeoutNanos.get(),
                )
                assertTrue(
                    "Trickling response must fail within callTimeout (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
                    elapsedMs < 1_000L,
                )
            } finally {
                serverJob.cancel()
            }
        }
    }
}
