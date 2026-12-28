package app.linkpoint.viewer.net

import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.effectiveResponseCap
import app.linkpoint.core.net.readBoundedBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Android [Http] implementation backed by [OkHttpClient].
 *
 * Supports HTTP/2, connection pooling, and arbitrary AISv3 / WebDAV verbs (`POST`, `DELETE`,
 * `PATCH`, `MOVE`, `COPY`) across all supported Android API levels (API 26+).
 *
 * Enforces [endpointPolicy] via a custom pinning [Dns] and explicit bounded redirect validation
 * that blocks `https` -> `http` downgrades, cross-origin `POST` redirects, and disallowed
 * loopback/private targets.
 */
class OkHttpViewerHttp @JvmOverloads constructor(
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    private val connectWriteTimeoutCapMs: Int = DEFAULT_CONNECT_WRITE_TIMEOUT_MS,
) : Http {
    init {
        require(connectWriteTimeoutCapMs > 0) {
            "connectWriteTimeoutCapMs must be positive: $connectWriteTimeoutCapMs"
        }
    }

    private val policyDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = endpointPolicy.resolveAndValidate(hostname)
    }

    private val httpsPolicyDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = endpointPolicy.resolveAndValidate(
            hostname,
            allowTrustedGridPrivateProxy = true,
        )
    }

    private val peerIpInterceptor = Interceptor { chain ->
        val peerAddress = chain.connection()?.route()?.socketAddress?.address
            ?: throw EndpointBlockedException("Missing peer socket address for ${chain.request().url.host}")
        endpointPolicy.validateAddress(
            peerAddress,
            chain.request().url.host,
            allowTrustedGridPrivateProxy = chain.request().url.isHttps,
        )
        chain.proceed(chain.request())
    }

    private val policyClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(policyDns)
        .addNetworkInterceptor(peerIpInterceptor)
        .build()

    private val httpsPolicyClient: OkHttpClient = policyClient.newBuilder()
        .dns(httpsPolicyDns)
        .build()

    private fun clientFor(isHttps: Boolean, timeoutMs: Int, connectWriteTimeoutMs: Int): OkHttpClient {
        val base = if (isHttps) httpsPolicyClient else policyClient
        return if (
            base.callTimeoutMillis == timeoutMs &&
            base.connectTimeoutMillis == connectWriteTimeoutMs &&
            base.readTimeoutMillis == timeoutMs &&
            base.writeTimeoutMillis == connectWriteTimeoutMs
        ) {
            base
        } else {
            base.newBuilder()
                .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .connectTimeout(connectWriteTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .writeTimeout(connectWriteTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
        }
    }

    override fun evictIdleConnections() {
        policyClient.connectionPool.evictAll()
    }

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

    override suspend fun put(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = request("PUT", url, body, contentType, headers, timeoutMs, maxResponseBytes)

    override suspend fun delete(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = request("DELETE", url, null, null, headers, timeoutMs, maxResponseBytes)

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = withContext(Dispatchers.IO) {
        require(maxResponseBytes >= 0) { "maxResponseBytes must be non-negative: $maxResponseBytes" }
        var currentUri: URI = EndpointPolicy.parseHttpUri(url)
        var currentMethod = method.uppercase()
        var currentBody = body
        var currentContentType = contentType
        var currentHeaders = headers
        var redirects = 0

        val connectWriteTimeoutMs = minOf(timeoutMs, connectWriteTimeoutCapMs)

        var finalResponse: HttpResponse? = null
        while (finalResponse == null) {
            endpointPolicy.validateHostLiteral(currentUri.host)
            val client = clientFor(
                isHttps = currentUri.scheme.equals("https", ignoreCase = true),
                timeoutMs = timeoutMs,
                connectWriteTimeoutMs = connectWriteTimeoutMs,
            )
            val mediaType = currentContentType?.toMediaTypeOrNull()
            val requiresBody = currentMethod == "POST" || currentMethod == "PUT" || currentMethod == "PATCH"
            val requestBody = when {
                currentBody != null -> currentBody.toRequestBody(mediaType)
                requiresBody -> ByteArray(0).toRequestBody(mediaType)
                else -> null
            }

            val reqBuilder = Request.Builder()
                .url(currentUri.toASCIIString())
                .method(currentMethod, requestBody)
            for ((k, v) in currentHeaders) {
                reqBuilder.header(k, v)
            }
            if (currentBody != null && currentContentType != null && currentHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                reqBuilder.header("Content-Type", currentContentType)
            }

            val call = client.newCall(reqBuilder.build())
            val hopResult = suspendCancellableCoroutine<HopResult> { cont ->
                cont.invokeOnCancellation {
                    call.cancel()
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val result = response.use { resp ->
                                val location = resp.header("Location")
                                if (resp.code in REDIRECT_STATUSES && !location.isNullOrBlank()) {
                                    HopResult.Redirect(resp.code, location)
                                } else {
                                    val effectiveCap = effectiveResponseCap(resp.code, maxResponseBytes)
                                    val respBody = resp.body
                                    val bytes = respBody.byteStream().use { stream ->
                                        readBoundedBytes(stream, respBody.contentLength(), effectiveCap)
                                    }
                                    val respHeaders = LinkedHashMap<String, String>()
                                    for (i in 0 until resp.headers.size) {
                                        respHeaders[resp.headers.name(i).lowercase()] = resp.headers.value(i)
                                    }
                                    HopResult.Final(HttpResponse(resp.code, bytes, respHeaders))
                                }
                            }
                            if (cont.isActive) cont.resume(result)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                })
            }

            when (hopResult) {
                is HopResult.Final -> finalResponse = hopResult.response

                is HopResult.Redirect -> {
                    if (redirects >= MAX_REDIRECTS) {
                        throw IOException("Too many HTTP redirects (max $MAX_REDIRECTS)")
                    }
                    val nextUri = endpointPolicy.validateRedirectUri(
                        currentMethod,
                        currentUri,
                        hopResult.location,
                    )
                    if (!nextUri.host.equals(currentUri.host, ignoreCase = true)) {
                        currentHeaders = currentHeaders.filterKeys { k ->
                            !k.equals("Authorization", ignoreCase = true) && !k.equals("Cookie", ignoreCase = true)
                        }
                    }
                    if (hopResult.status == 303 || ((hopResult.status == 301 || hopResult.status == 302) && currentMethod == "POST")) {
                        currentMethod = "GET"
                        currentBody = null
                        currentContentType = null
                    }
                    currentUri = nextUri
                    redirects++
                }
            }
        }
        finalResponse
    }

    private sealed class HopResult {
        class Final(val response: HttpResponse) : HopResult()
        class Redirect(val status: Int, val location: String) : HopResult()
    }

    companion object {
        const val DEFAULT_CONNECT_WRITE_TIMEOUT_MS: Int = 10_000
        private const val MAX_REDIRECTS: Int = 5
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}
