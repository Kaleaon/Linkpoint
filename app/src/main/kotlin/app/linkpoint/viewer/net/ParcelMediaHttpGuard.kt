package app.linkpoint.viewer.net

import app.linkpoint.core.audio.StreamUrlResolver
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Raised when a parcel media request, playlist entry, or HTTP redirect targets a non-public host
 * or IP address (loopback, link-local, RFC 1918, CGNAT, unique-local, multicast, etc.).
 */
class BlockedMediaTargetException(message: String) : IOException(message)

/**
 * Shared SSRF guard for parcel audio/video HTTP clients (`StreamingCacheController` and
 * `StreamPlayer`). Enforces public-only DNS resolution and validates every initial request and
 * HTTP 3xx redirect target against [StreamUrlResolver.isPlayableHttpUrl] and
 * [StreamUrlResolver.isPublicAddress].
 */
object ParcelMediaHttpGuard {

    /**
     * [Dns] wrapper that rejects local-only hostnames (`localhost`, `*.local`) and aborts if any
     * resolved [InetAddress] is non-public.
     */
    class PublicOnlyDns(
        private val delegate: Dns = Dns.SYSTEM,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (StreamUrlResolver.isDisallowedHostname(hostname)) {
                throw UnknownHostException("Blocked non-public media host: $hostname")
            }
            val resolved = delegate.lookup(hostname)
            if (resolved.isEmpty()) {
                throw UnknownHostException("No DNS addresses resolved for $hostname")
            }
            val blocked = resolved.firstOrNull { !StreamUrlResolver.isPublicAddress(it) }
            if (blocked != null) {
                throw UnknownHostException("Blocked non-public media address for $hostname")
            }
            return resolved
        }
    }

    /**
     * Application interceptor that rejects non-playable/private initial URLs before hitting cache
     * or network layers.
     */
    val requestGuardInterceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (!StreamUrlResolver.isPlayableHttpUrl(request.url.toString())) {
            throw BlockedMediaTargetException("Blocked non-public media URL: ${request.url.host}")
        }
        chain.proceed(request)
    }

    /**
     * Network interceptor invoked on every HTTP hop (initial request and every followed 3xx
     * redirect). Validates the hop URL, the connected peer IP, and any `Location` redirect target.
     */
    val redirectGuardNetworkInterceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        if (!StreamUrlResolver.isPlayableHttpUrl(request.url.toString())) {
            throw BlockedMediaTargetException("Blocked non-public media URL: ${request.url.host}")
        }
        val peerAddress = chain.connection()?.route()?.socketAddress?.address
        if (peerAddress != null && !StreamUrlResolver.isPublicAddress(peerAddress)) {
            throw BlockedMediaTargetException("Blocked connection to non-public media address")
        }
        val response: Response = chain.proceed(request)
        if (response.isRedirect) {
            val location = response.header("Location")
            if (location != null) {
                val resolved = request.url.resolve(location)
                if (resolved == null || !StreamUrlResolver.isPlayableHttpUrl(resolved.toString())) {
                    response.close()
                    throw BlockedMediaTargetException("Blocked redirect to non-public media URL")
                }
            }
        }
        response
    }

    /**
     * Builds an [OkHttpClient.Builder] configured for parcel media streaming with public-only DNS
     * and redirect/request SSRF guards.
     */
    fun newMediaOkHttpClientBuilder(dnsDelegate: Dns = Dns.SYSTEM): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .dns(PublicOnlyDns(dnsDelegate))
            .addInterceptor(requestGuardInterceptor)
            .addNetworkInterceptor(redirectGuardNetworkInterceptor)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
}
