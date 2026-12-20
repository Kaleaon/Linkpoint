package app.linkpoint.viewer.net

import app.linkpoint.core.net.EndpointPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * Verifies that [OkHttpViewerHttp] configures `callTimeout` and `readTimeout` equal to `timeoutMs`,
 * caps `connectTimeout` and `writeTimeout`, and evicts idle keep-alive sockets via
 * [OkHttpViewerHttp.evictIdleConnections].
 */
class OkHttpViewerHttpDeadlineTest {

    @Test
    fun okHttpViewerHttpSetsCallTimeoutEqualToTimeoutMsAndStopsTricklingResponse(): Unit = runBlocking {
        val observedCallTimeoutNanos = AtomicLong(-1L)
        val interceptorEnteredAtNanos = AtomicLong(-1L)
        val baseClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                observedCallTimeoutNanos.set(chain.call().timeout().timeoutNanos())
                val _ = interceptorEnteredAtNanos.compareAndSet(-1L, System.nanoTime())
                chain.proceed(chain.request())
            }
            .build()

        val timeoutMs = 300
        val bytesWritten = AtomicInteger(0)
        val serverReady = CountDownLatch(1)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    serverReady.countDown()
                    listener.accept().use { sock ->
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 25\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        // Trickle 1 byte every 80ms (~2000ms total): readTimeout alone would keep
                        // resetting, while callTimeout terminates the call at timeoutMs.
                        repeat(25) {
                            // Cancellable: serverJob.cancel() in finally stops the trickle
                            // immediately instead of leaving an IO thread asleep.
                            delay(80L)
                            out.write('b'.code)
                            out.flush()
                            val _ = bytesWritten.incrementAndGet()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            try {
                assertTrue(
                    "Trickle server did not start accepting in time",
                    serverReady.await(5, TimeUnit.SECONDS),
                )
                val http = OkHttpViewerHttp(
                    baseClient = baseClient,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    val _ = http.get("http://127.0.0.1:${listener.localPort}/trickle", timeoutMs = timeoutMs)
                    fail("Expected IOException when callTimeout expires on trickling response")
                } catch (_: IOException) {
                    // OkHttp throws InterruptedIOException("timeout") or SocketTimeoutException.
                }
                val enteredAt = interceptorEnteredAtNanos.get()
                assertTrue("Interceptor must run before request fails", enteredAt > 0L)
                val elapsedMs = (System.nanoTime() - enteredAt) / 1_000_000L
                assertEquals(
                    "OkHttpViewerHttp must configure callTimeout equal to timeoutMs",
                    TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong()),
                    observedCallTimeoutNanos.get(),
                )
                assertTrue(
                    "Trickling response must stop before all 25 bytes are written (bytesWritten=${bytesWritten.get()})",
                    bytesWritten.get() < 25,
                )
                assertTrue(
                    "Trickling response must fail within generous interceptor-to-failure ceiling (elapsed=${elapsedMs}ms, budget=${timeoutMs}ms)",
                    elapsedMs < 10_000L,
                )
            } finally {
                serverJob.cancel()
            }
        }
    }

    @Test
    fun okHttpViewerHttpEvictsIdleKeepAliveSocketsFromSharedPool(): Unit = runBlocking {
        val pool = ConnectionPool(5, 5, TimeUnit.MINUTES)
        val baseClient = OkHttpClient.Builder()
            .connectionPool(pool)
            .build()
        val acceptedConnections = AtomicInteger(0)

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    while (true) {
                        val sock = listener.accept()
                        val _ = acceptedConnections.incrementAndGet()
                        val _ = launch(Dispatchers.IO) {
                            sock.use { s ->
                                val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                                val out = s.getOutputStream()
                                while (true) {
                                    val requestLine = input.readLine() ?: break
                                    if (requestLine.isEmpty()) continue
                                    while (true) {
                                        val headerLine = input.readLine() ?: break
                                        if (headerLine.isEmpty()) break
                                    }
                                    out.write(
                                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\nok"
                                            .toByteArray(Charsets.ISO_8859_1),
                                    )
                                    out.flush()
                                }
                            }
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
                val url = "http://127.0.0.1:${listener.localPort}/ping"

                val first = http.get(url, timeoutMs = 5_000)
                assertEquals(200, first.status)
                assertEquals(1, acceptedConnections.get())
                assertEquals(
                    "Keep-alive socket should remain pooled before eviction",
                    1,
                    pool.idleConnectionCount(),
                )

                http.evictIdleConnections()
                assertEquals(
                    "evictIdleConnections must drop all idle sockets from the shared ConnectionPool",
                    0,
                    pool.idleConnectionCount(),
                )
                assertEquals(0, pool.connectionCount())

                val second = http.get(url, timeoutMs = 5_000)
                assertEquals(200, second.status)
                assertEquals(
                    "Request after eviction must open a fresh TCP socket",
                    2,
                    acceptedConnections.get(),
                )
            } finally {
                serverJob.cancel()
                pool.evictAll()
            }
        }
    }

    @Test
    fun okHttpViewerHttpCapsConnectAndWriteTimeoutsWhilePreservingCallAndReadTimeouts(): Unit = runBlocking {
        val observedCallTimeoutNanos = AtomicLong(-1L)
        val observedReadTimeoutMs = AtomicInteger(-1)
        val observedConnectTimeoutMs = AtomicInteger(-1)
        val observedWriteTimeoutMs = AtomicInteger(-1)

        val baseClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                observedCallTimeoutNanos.set(chain.call().timeout().timeoutNanos())
                observedReadTimeoutMs.set(chain.readTimeoutMillis())
                observedConnectTimeoutMs.set(chain.connectTimeoutMillis())
                observedWriteTimeoutMs.set(chain.writeTimeoutMillis())
                chain.proceed(chain.request())
            }
            .build()

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    repeat(2) {
                        listener.accept().use { sock ->
                            val input = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val out = sock.getOutputStream()
                            out.write(
                                "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                                    .toByteArray(Charsets.ISO_8859_1),
                            )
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
                val url = "http://127.0.0.1:${listener.localPort}/caps"

                val longPollResp = http.get(url, timeoutMs = 45_000)
                assertEquals(200, longPollResp.status)
                assertEquals(TimeUnit.MILLISECONDS.toNanos(45_000L), observedCallTimeoutNanos.get())
                assertEquals(45_000, observedReadTimeoutMs.get())
                assertEquals(OkHttpViewerHttp.DEFAULT_CONNECT_WRITE_TIMEOUT_MS, observedConnectTimeoutMs.get())
                assertEquals(OkHttpViewerHttp.DEFAULT_CONNECT_WRITE_TIMEOUT_MS, observedWriteTimeoutMs.get())

                val shortResp = http.get(url, timeoutMs = 3_000)
                assertEquals(200, shortResp.status)
                assertEquals(TimeUnit.MILLISECONDS.toNanos(3_000L), observedCallTimeoutNanos.get())
                assertEquals(3_000, observedReadTimeoutMs.get())
                assertEquals(3_000, observedConnectTimeoutMs.get())
                assertEquals(3_000, observedWriteTimeoutMs.get())
            } finally {
                serverJob.cancel()
            }
        }
    }

    @Test
    fun okHttpViewerHttpFailsStalledConnectWithinCappedCeilingEvenWith45sTimeout(): Unit = runBlocking {
        val capMs = 250
        val observedConnectArgMs = AtomicInteger(-1)
        val observedCallTimeoutNanos = AtomicLong(-1L)
        val connectEnteredAtNanos = AtomicLong(-1L)

        val stallingSocketFactory = object : SocketFactory() {
            override fun createSocket(): Socket = object : Socket() {
                private val closed = CountDownLatch(1)

                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    val _ = connectEnteredAtNanos.compareAndSet(-1L, System.nanoTime())
                    observedConnectArgMs.set(timeout)
                    val effectiveWaitMs = if (timeout > 0) timeout.toLong() else 5_000L
                    val _ = closed.await(effectiveWaitMs, TimeUnit.MILLISECONDS)
                    throw SocketTimeoutException("Simulated stalled TCP connect after ${timeout}ms")
                }

                override fun close() {
                    closed.countDown()
                    super.close()
                }
            }

            override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
        }

        val baseClient = OkHttpClient.Builder()
            .socketFactory(stallingSocketFactory)
            .addInterceptor { chain ->
                observedCallTimeoutNanos.set(chain.call().timeout().timeoutNanos())
                chain.proceed(chain.request())
            }
            .build()

        val http = OkHttpViewerHttp(
            baseClient = baseClient,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            connectWriteTimeoutCapMs = capMs,
        )

        try {
            val _ = http.post(
                url = "http://127.0.0.1:9/eq",
                body = ByteArray(0),
                contentType = "application/llsd+xml",
                timeoutMs = 45_000,
            )
            fail("Expected IOException when stalled TCP connect hits capped connectTimeout")
        } catch (_: IOException) {
            // Expected SocketTimeoutException.
        }
        val enteredAt = connectEnteredAtNanos.get()
        assertTrue("Socket.connect must have been entered", enteredAt > 0L)
        val elapsedMs = (System.nanoTime() - enteredAt) / 1_000_000L
        assertEquals(capMs, observedConnectArgMs.get())
        assertEquals(TimeUnit.MILLISECONDS.toNanos(45_000L), observedCallTimeoutNanos.get())
        assertTrue(
            "Stalled connect must fail well below 45s timeout (elapsed=${elapsedMs}ms)",
            elapsedMs < 15_000L,
        )
    }

    @Test
    fun okHttpViewerHttpFailsStalledWriteWithinCappedCeilingEvenWith45sTimeout(): Unit = runBlocking {
        val capMs = 250
        val observedWriteTimeoutMs = AtomicInteger(-1)
        val observedCallTimeoutNanos = AtomicLong(-1L)
        val writeEnteredAtNanos = AtomicLong(-1L)
        val closedByWriteTimeout = AtomicBoolean(false)
        val serverReady = CountDownLatch(1)

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val serverJob = launch(Dispatchers.IO) {
                try {
                    serverReady.countDown()
                    listener.accept().use {
                        // Cancellable hold: identical 10s stall, but serverJob.cancel()
                        // in finally releases it (and the socket) immediately.
                        delay(10_000L)
                    }
                } catch (_: Throwable) {
                }
            }
            val stallingWriteSocketFactory = object : SocketFactory() {
                override fun createSocket(): Socket = object : Socket() {
                    private val closeLatch = CountDownLatch(1)
                    private val closedFlag = AtomicBoolean(false)

                    override fun getOutputStream(): OutputStream {
                        val delegate = super.getOutputStream()
                        return object : FilterOutputStream(delegate) {
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                val _ = writeEnteredAtNanos.compareAndSet(-1L, System.nanoTime())
                                // Block write until OkHttp's writeTimeout AsyncTimeout closes the socket.
                                if (closeLatch.await(10, TimeUnit.SECONDS)) {
                                    closedByWriteTimeout.set(true)
                                }
                                throw IOException("Socket closed on writeTimeout")
                            }

                            override fun write(b: Int) {
                                val _ = writeEnteredAtNanos.compareAndSet(-1L, System.nanoTime())
                                if (closeLatch.await(10, TimeUnit.SECONDS)) {
                                    closedByWriteTimeout.set(true)
                                }
                                throw IOException("Socket closed on writeTimeout")
                            }
                        }
                    }

                    override fun close() {
                        if (closedFlag.compareAndSet(false, true)) {
                            closeLatch.countDown()
                        }
                        super.close()
                    }
                }

                override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
                override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
                override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
                override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
            }

            try {
                assertTrue(
                    "Stalled-write server did not start accepting in time",
                    serverReady.await(5, TimeUnit.SECONDS),
                )
                val baseClient = OkHttpClient.Builder()
                    .socketFactory(stallingWriteSocketFactory)
                    .addInterceptor { chain ->
                        observedWriteTimeoutMs.set(chain.writeTimeoutMillis())
                        observedCallTimeoutNanos.set(chain.call().timeout().timeoutNanos())
                        chain.proceed(chain.request())
                    }
                    .build()

                val http = OkHttpViewerHttp(
                    baseClient = baseClient,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    connectWriteTimeoutCapMs = capMs,
                )

                try {
                    val _ = http.post(
                        url = "http://127.0.0.1:${listener.localPort}/eq",
                        body = ByteArray(1024) { 0x41 },
                        contentType = "application/llsd+xml",
                        timeoutMs = 45_000,
                    )
                    fail("Expected IOException when stalled write hits capped writeTimeout")
                } catch (_: IOException) {
                    // Expected write timeout failure.
                }
                val enteredAt = writeEnteredAtNanos.get()
                assertTrue("Socket OutputStream.write must have been entered", enteredAt > 0L)
                val elapsedMs = (System.nanoTime() - enteredAt) / 1_000_000L
                assertEquals(capMs, observedWriteTimeoutMs.get())
                assertEquals(TimeUnit.MILLISECONDS.toNanos(45_000L), observedCallTimeoutNanos.get())
                assertTrue(
                    "OkHttp writeTimeout must close the stalled socket before the await fallback expires",
                    closedByWriteTimeout.get(),
                )
                assertTrue(
                    "Stalled write must fail well below 45s timeout (elapsed=${elapsedMs}ms)",
                    elapsedMs < 15_000L,
                )
            } finally {
                serverJob.cancel()
            }
        }
    }
}
