package app.linkpoint.core.cache

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.HttpResponseTooLargeException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Caching [Http] wrapper backed by a [DiskByteCache] for idempotent `GET` downloads.
 *
 * Stateful/real-time endpoints (login, EventQueueGet long-polls, ExtEnvironment parcel weather,
 * voice signaling, and any `POST` call) explicitly bypass the cache so live simulator state is
 * never served stale.
 */
class CachingHttp(
    private val delegate: Http,
    private val diskCache: DiskByteCache,
    private val keyPrefix: String = "http_get:",
    private val maxCacheableEntryBytes: Int = 32 * 1024 * 1024,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Http {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse {
        require(maxResponseBytes >= 0) { "maxResponseBytes must be non-negative: $maxResponseBytes" }
        val cacheable = isCacheableGet(url, headers)
        val cacheKey = "$keyPrefix$url"
        val expectedDirGen = if (cacheable) diskCache.dirGeneration() else null
        if (cacheable) {
            withContext(ioDispatcher) { diskCache.get(cacheKey) }?.let { cached ->
                if (cached.size > maxResponseBytes) {
                    throw HttpResponseTooLargeException(
                        maxBytes = maxResponseBytes,
                        declaredLength = cached.size.toLong(),
                        message = "Cached HTTP response body (${cached.size} bytes) exceeds limit of $maxResponseBytes bytes",
                    )
                }
                return HttpResponse(200, cached)
            }
        }
        val response = delegate.get(url, headers, timeoutMs, maxResponseBytes)
        if (cacheable && response.ok && response.body.isNotEmpty() && response.body.size <= maxCacheableEntryBytes) {
            withContext(ioDispatcher) {
                diskCache.put(cacheKey, response.body, expectedDirGeneration = expectedDirGen)
            }
        }
        return response
    }

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = delegate.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)

    override suspend fun put(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = delegate.put(url, body, contentType, headers, timeoutMs, maxResponseBytes)

    override suspend fun delete(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = delegate.delete(url, headers, timeoutMs, maxResponseBytes)

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = when (method.uppercase()) {
        "GET" -> get(url, headers, timeoutMs, maxResponseBytes)
        "POST" -> post(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)
        "PUT" -> put(url, body ?: ByteArray(0), contentType ?: "application/octet-stream", headers, timeoutMs, maxResponseBytes)
        "DELETE" -> delete(url, headers, timeoutMs, maxResponseBytes)
        else -> delegate.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
    }

    override fun evictIdleConnections() {
        delegate.evictIdleConnections()
    }

    companion object {
        internal fun isCacheableGet(url: String, headers: Map<String, String>): Boolean {
            if (headers["Cache-Control"]?.contains("no-store", ignoreCase = true) == true) return false
            val lower = url.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
            // Never cache live grid RPCs, event queues, parcel weather, search, or voice caps.
            if ("eventqueue" in lower) return false
            if ("extenvironment" in lower) return false
            if ("parcel_id=" in lower && "environment" in lower) return false
            if ("get_grid_info" in lower) return false
            if ("voice" in lower && ("provision" in lower || "signal" in lower || "moderation" in lower)) return false
            return true
        }
    }
}
