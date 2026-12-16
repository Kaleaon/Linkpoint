package app.linkpoint.core.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Computes the effective response body byte cap for an HTTP [status] and caller [maxResponseBytes].
 * Error responses (`status >= 400`) are capped at [Http.MAX_ERROR_RESPONSE_BYTES] (64 KiB) so
 * diagnostic error bodies from untrusted servers cannot exhaust memory.
 */
fun effectiveResponseCap(status: Int, maxResponseBytes: Int): Int {
    require(maxResponseBytes >= 0) { "maxResponseBytes must be non-negative: $maxResponseBytes" }
    return if (status >= 400) minOf(maxResponseBytes, Http.MAX_ERROR_RESPONSE_BYTES) else maxResponseBytes
}

/**
 * Reads at most [maxBytes] bytes from [stream] in 8 KiB chunks without pre-allocating untrusted
 * [declaredLength] buffers. Throws [HttpResponseTooLargeException] if [declaredLength] or the
 * streamed byte count exceeds [maxBytes].
 */
fun readBoundedBytes(
    stream: InputStream,
    declaredLength: Long = -1L,
    maxBytes: Int,
): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative: $maxBytes" }
    if (declaredLength > maxBytes.toLong()) {
        throw HttpResponseTooLargeException(maxBytes = maxBytes, declaredLength = declaredLength)
    }
    val initialCapacity = if (declaredLength > 0L) {
        minOf(declaredLength, 65_536L).toInt()
    } else {
        minOf(maxBytes, 8_192)
    }
    val out = ByteArrayOutputStream(initialCapacity)
    val buf = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        val read = stream.read(buf)
        if (read == -1) break
        total += read
        if (total > maxBytes.toLong()) {
            throw HttpResponseTooLargeException(maxBytes = maxBytes)
        }
        out.write(buf, 0, read)
    }
    return out.toByteArray()
}

class HttpResponse(
    val status: Int,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    val text: String get() = body.toString(Charsets.UTF_8)
    val ok: Boolean get() = status in 200..299

    /** Case-insensitive header lookup. */
    fun header(name: String): String? = headers[name] ?: headers[name.lowercase()] ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** HTTP failure carrying the server status code so callers can distinguish permanent 4xx from transient errors. */
class HttpStatusException(val status: Int, message: String) : IOException(message) {
    /** True for 4xx statuses that will not succeed on blind retry (excludes 408 Request Timeout and 429 Too Many Requests). */
    val isPermanentClientError: Boolean
        get() = status in 400..499 && status != 408 && status != 429
}

/**
 * HTTP failure indicating the server's response body exceeded the caller's configured byte cap.
 * Subclasses [IOException] so generic transport catchers remain compatible while callers such as
 * login and capability fetchers can translate oversized replies into structured errors.
 */
class HttpResponseTooLargeException(
    val maxBytes: Int,
    val declaredLength: Long = -1L,
    message: String = if (declaredLength > maxBytes.toLong()) {
        "HTTP response body length $declaredLength exceeds limit of $maxBytes bytes"
    } else {
        "HTTP response body exceeded limit of $maxBytes bytes"
    },
) : IOException(message)

/** Minimal HTTP surface the viewer needs; a fake is used in tests. */
interface Http {
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse

    suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse

    suspend fun put(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse = post(url, body, contentType, headers, timeoutMs, maxResponseBytes)

    suspend fun delete(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse = HttpResponse(405, ByteArray(0))

    suspend fun request(
        method: String,
        url: String,
        body: ByteArray? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse = when (method.uppercase()) {
        "GET" -> get(url, headers, timeoutMs, maxResponseBytes)
        "POST" -> post(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)
        "PUT" -> put(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)
        "DELETE" -> delete(url, headers, timeoutMs, maxResponseBytes)
        else -> throw UnsupportedOperationException("HTTP method $method is not supported by ${this::class.simpleName}")
    }

    /**
     * Evicts idle pooled transport connections (e.g. after a mobile network handover or stalled
     * EventQueue watchdog recovery) so subsequent requests open fresh sockets without clearing
     * any disk caches.
     */
    fun evictIdleConnections() {}

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES: Int = 16 * 1024 * 1024
        const val MAX_ERROR_RESPONSE_BYTES: Int = 64 * 1024
        const val MAX_HEADER_BYTES: Int = 64 * 1024
    }
}
