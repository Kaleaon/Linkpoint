package app.linkpoint.viewer.net

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Before-and-after JVM microbenchmark comparing redundant per-request/per-capability DNS
 * resolution against pinned OkHttp connection pooling and deduplicated capability host checks.
 */
class TransportDnsPinningBenchmarkTest {

    private data class LatencyStats(
        val calls: Int,
        val totalMs: Double,
        val medianMs: Double,
        val p95Ms: Double,
    )

    private fun computeStats(calls: Int, totalNs: Long, sampleNs: List<Long>): LatencyStats {
        val sorted = sampleNs.sorted()
        val median = sorted[sorted.size / 2] / 1_000_000.0
        val p95Index = ((sorted.size * 95) / 100).coerceAtMost(sorted.lastIndex)
        val p95 = sorted[p95Index] / 1_000_000.0
        return LatencyStats(
            calls = calls,
            totalMs = totalNs / 1_000_000.0,
            medianMs = median,
            p95Ms = p95,
        )
    }

    @Test
    fun benchmarkPooledHttpAndCapsFetchShowsOver80PercentReduction() = runBlocking {
        val resolverDelayMs = 15L
        val pooledRequestCount = 50
        val okResponse = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Length: 11\r\n" +
                "Connection: keep-alive\r\n" +
                "\r\n" +
                "asset-bytes"
            ).toByteArray(Charsets.ISO_8859_1)

        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val openSockets = CopyOnWriteArrayList<Socket>()
        val acceptThread = Thread {
            try {
                while (!serverSocket.isClosed) {
                    val socket = serverSocket.accept()
                    socket.tcpNoDelay = true
                    openSockets.add(socket)
                    Thread {
                        try {
                            socket.use { s ->
                                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                                val out = s.getOutputStream()
                                while (!s.isClosed) {
                                    val requestLine = reader.readLine() ?: break
                                    if (requestLine.isEmpty()) break
                                    while (true) {
                                        val headerLine = reader.readLine() ?: return@use
                                        if (headerLine.isEmpty()) break
                                    }
                                    out.write(okResponse)
                                    out.flush()
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }.apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val port = serverSocket.localPort
            val assetUrl = "http://bench-sim.example.invalid:$port/asset"
            val seedUrl = "https://bench-sim.example.invalid:12043/cap/seed"

            val capMap = LinkedHashMap<String, String>()
            val distinctNames = Caps.WANTED.distinct()
            for ((idx, name) in distinctNames.withIndex()) {
                val host = if (idx % 2 == 0) "bench-sim.example.invalid" else "bench-cdn.example.invalid"
                capMap[name] = "https://$host:12043/cap/$name"
            }
            while (capMap.size < 35) {
                val extra = "ExtraCap${capMap.size}"
                capMap[extra] = "https://bench-cdn.example.invalid:12043/cap/$extra"
            }
            val seedXmlBytes = Llsd.toXml(capMap).toByteArray(Charsets.UTF_8)
            val seedHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, seedXmlBytes)
            }

            // BEFORE baseline: simulates previous un-deduplicated pre-call resolveAndValidate + per-cap isUrlAllowed
            val beforeLookups = AtomicInteger(0)
            val beforePolicy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                beforeLookups.incrementAndGet()
                Thread.sleep(resolverDelayMs)
                listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
            }
            val beforeHttp = OkHttpViewerHttp(endpointPolicy = beforePolicy)
            val beforeSamples = ArrayList<Long>(pooledRequestCount + 1)
            val beforeStart = System.nanoTime()
            repeat(pooledRequestCount) {
                val t0 = System.nanoTime()
                val _ = beforePolicy.resolveAndValidate("bench-sim.example.invalid")
                val resp = beforeHttp.get(assetUrl)
                assertEquals(200, resp.status)
                beforeSamples.add(System.nanoTime() - t0)
            }
            val beforeCapsStart = System.nanoTime()
            val _ = beforePolicy.validateUrl(seedUrl, allowUnresolvedHost = true)
            for (capUrl in capMap.values) {
                assertTrue(beforePolicy.isUrlAllowed(capUrl))
            }
            beforeSamples.add(System.nanoTime() - beforeCapsStart)
            val beforeTotalNs = System.nanoTime() - beforeStart
            val beforeStats = computeStats(beforeLookups.get(), beforeTotalNs, beforeSamples)

            // AFTER implementation: pinned OkHttpViewerHttp + deduplicated Caps.fetchWithFeatures across 5 rounds
            val totalRounds = 5
            val afterSamples = ArrayList<Long>(totalRounds * (pooledRequestCount + 1))
            val afterTotalSamplesNs = LongArray(totalRounds)
            var lastAfterCalls = 0
            for (round in 0 until totalRounds) {
                val afterLookups = AtomicInteger(0)
                val afterPolicy = EndpointPolicy.withResolver(allowsLocal = true) { host ->
                    afterLookups.incrementAndGet()
                    Thread.sleep(resolverDelayMs)
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                }
                val afterHttp = OkHttpViewerHttp(endpointPolicy = afterPolicy)
                val afterStart = System.nanoTime()
                repeat(pooledRequestCount) {
                    val t0 = System.nanoTime()
                    val resp = afterHttp.get(assetUrl)
                    assertEquals(200, resp.status)
                    afterSamples.add(System.nanoTime() - t0)
                }
                val afterCapsStart = System.nanoTime()
                val seedResult = Caps.fetchWithFeatures(
                    http = seedHttp,
                    seedUrl = seedUrl,
                    endpointPolicy = afterPolicy,
                )
                assertEquals(capMap.size, seedResult.caps.size)
                afterSamples.add(System.nanoTime() - afterCapsStart)
                afterTotalSamplesNs[round] = System.nanoTime() - afterStart
                lastAfterCalls = afterLookups.get()
                assertEquals("Expected 3 total DNS lookups after optimization (1 HTTP + 2 Caps)", 3, lastAfterCalls)
            }
            val medianAfterTotalNs = afterTotalSamplesNs.sorted()[totalRounds / 2]
            val afterStats = computeStats(lastAfterCalls, medianAfterTotalNs, afterSamples)

            val callReductionPct = (1.0 - afterStats.calls.toDouble() / beforeStats.calls.toDouble()) * 100.0
            val timeReductionPct = (1.0 - afterStats.totalMs / beforeStats.totalMs) * 100.0

            BenchmarkReporter.recordNanos(
                suite = "TransportDnsPinningBenchmarkTest",
                metric = "pooled_http_and_caps_request_latency",
                samplesNanos = afterSamples,
                unit = "ms",
            )
            BenchmarkReporter.recordNanos(
                suite = "TransportDnsPinningBenchmarkTest",
                metric = "pooled_http_and_caps_total_latency",
                samplesNanos = afterTotalSamplesNs,
                unit = "ms",
            )

            assertTrue("Expected >= 80%% DNS call reduction, got %.1f%%".format(callReductionPct), callReductionPct >= 80.0)
            assertTrue("Expected >= 80%% elapsed time reduction, got %.1f%%".format(timeReductionPct), timeReductionPct >= 80.0)
        } finally {
            val _ = runCatching { serverSocket.close() }
            for (s in openSockets) {
                val _ = runCatching { s.close() }
            }
            acceptThread.join(500)
        }
    }
}
