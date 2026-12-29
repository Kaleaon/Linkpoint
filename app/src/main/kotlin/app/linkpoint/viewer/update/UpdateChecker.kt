package app.linkpoint.viewer.update

import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.readBoundedBytes
import app.linkpoint.viewer.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Thin OkHttp wrapper over the GitHub releases API for
 * `Kaleaon/Linkpoint-Android` (public repo — no auth). Every failure is a
 * null / failed [Result], never an exception escaping to the caller: an
 * update check must never break app start or the settings screen.
 *
 * Enforces [endpointPolicy] via DNS resolution and peer-IP pinning, disables
 * automatic redirects in favor of bounded manual redirect validation against
 * the HTTPS scheme and host allowlists, and caps both metadata and APK download
 * response sizes.
 */
class UpdateChecker(
    private val client: OkHttpClient = defaultHttpClient(),
    private val latestUrl: String = LATEST_RELEASE_URL,
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    private val allowedApiHosts: Set<String> = DEFAULT_ALLOWED_API_HOSTS,
    private val allowedDownloadHosts: Set<String> = ALLOWED_UPDATE_DOWNLOAD_HOSTS,
    private val requireHttps: Boolean = true,
    private val maxMetadataBytes: Int = DEFAULT_MAX_METADATA_BYTES,
    private val maxDownloadBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
) {
    init {
        require(maxMetadataBytes > 0) { "maxMetadataBytes must be positive: $maxMetadataBytes" }
        require(maxDownloadBytes > 0L) { "maxDownloadBytes must be positive: $maxDownloadBytes" }
    }

    private val userAgent: String =
        "Linkpoint-Android/$versionName (self-update check)"

    private val policyDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = endpointPolicy.resolveAndValidate(hostname)
    }

    private val peerIpInterceptor = Interceptor { chain ->
        val peerAddress = chain.connection()?.route()?.socketAddress?.address
            ?: throw EndpointBlockedException("Missing peer socket address for ${chain.request().url.host}")
        endpointPolicy.validateAddress(peerAddress, chain.request().url.host)
        chain.proceed(chain.request())
    }

    private val policyClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(policyDns)
        .addNetworkInterceptor(peerIpInterceptor)
        .build()

    companion object {
        const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/latest"

        val DEFAULT_ALLOWED_API_HOSTS: Set<String> = setOf("api.github.com")

        const val MAX_REDIRECTS: Int = 3
        const val DEFAULT_MAX_METADATA_BYTES: Int = 1 * 1024 * 1024
        const val DEFAULT_MAX_DOWNLOAD_BYTES: Long = 256L * 1024L * 1024L

        private const val CONNECT_TIMEOUT_SECONDS: Long = 15L
        private const val WRITE_TIMEOUT_SECONDS: Long = 15L
        private const val READ_TIMEOUT_SECONDS: Long = 30L
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** The latest published release, or null when unreachable / unparsable. */
    suspend fun fetchLatest(): ReleaseInfo? = withContext(ioDispatcher) {
        runCatching {
            executeGetWithRedirects(
                initialUrl = latestUrl,
                allowedHosts = allowedApiHosts,
                acceptHeader = "application/vnd.github+json",
            ) { response ->
                if (!response.isSuccessful) return@executeGetWithRedirects null
                val body = response.body
                val bytes = body.byteStream().use { stream ->
                    readBoundedBytes(stream, body.contentLength(), maxMetadataBytes)
                }
                parseReleaseJson(bytes.toString(Charsets.UTF_8), allowedDownloadHosts)
            }
        }.getOrNull()
    }

    /**
     * Download [asset] into [destFile], reporting `(downloaded, total)`
     * progress as bytes land. Verifies the download URL against the HTTPS and
     * host allowlist, enforces a hard byte cap during streaming, and checks the
     * byte count against the API-reported size (when known) and the SHA-256
     * digest (when the API provided one); on any mismatch the partial file is
     * deleted and the result is a failure.
     */
    suspend fun download(
        asset: ReleaseAsset,
        destFile: File,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): Result<File> = withContext(ioDispatcher) {
        var wroteDestFile = false
        runCatching {
            if (asset.sizeBytes > maxDownloadBytes) {
                error("Download exceeds maximum allowed size of $maxDownloadBytes bytes")
            }
            val effectiveMaxBytes = if (asset.sizeBytes > 0L) {
                minOf(asset.sizeBytes, maxDownloadBytes)
            } else {
                maxDownloadBytes
            }
            executeGetWithRedirects(
                initialUrl = asset.downloadUrl,
                allowedHosts = allowedDownloadHosts,
                acceptHeader = null,
            ) { response ->
                if (!response.isSuccessful) error("Download failed (HTTP ${response.code})")
                val body = response.body
                val declaredLength = body.contentLength()
                if (declaredLength > effectiveMaxBytes) {
                    error("Download exceeds maximum allowed size of $effectiveMaxBytes bytes")
                }
                val total = if (asset.sizeBytes > 0) asset.sizeBytes else declaredLength
                val _ = destFile.parentFile?.mkdirs()
                val digest = asset.sha256?.let { MessageDigest.getInstance("SHA-256") }
                var written = 0L
                wroteDestFile = true
                body.byteStream().use { input ->
                    destFile.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            written += read
                            if (written > effectiveMaxBytes) {
                                error("Download exceeded maximum allowed size of $effectiveMaxBytes bytes")
                            }
                            out.write(buffer, 0, read)
                            digest?.update(buffer, 0, read)
                            onProgress(written, total)
                        }
                    }
                }
                if (asset.sizeBytes > 0 && written != asset.sizeBytes) {
                    error("Download incomplete: got $written of ${asset.sizeBytes} bytes")
                }
                if (digest != null) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(asset.sha256, ignoreCase = true)) {
                        error("Download failed its SHA-256 checksum check")
                    }
                }
                destFile
            }
        }.onFailure {
            if (wroteDestFile) {
                val _ = destFile.delete()
            }
        }
    }

    private fun validateUri(
        rawUrl: String,
        allowedHosts: Set<String>,
    ): URI {
        val uri = EndpointPolicy.parseHttpUri(rawUrl)
        validateSchemeAndHost(uri, allowedHosts)
        endpointPolicy.validateHostLiteral(uri.host)
        return uri
    }

    private fun validateSchemeAndHost(
        uri: URI,
        allowedHosts: Set<String>,
    ) {
        val scheme = uri.scheme?.lowercase()
        if (requireHttps && scheme != "https") {
            throw EndpointBlockedException("Blocked non-HTTPS update URL for host ${uri.host}")
        }
        val host = uri.host?.lowercase()
            ?: throw EndpointBlockedException("Update URL is missing a host")
        if (allowedHosts.none { it.equals(host, ignoreCase = true) }) {
            throw EndpointBlockedException("Blocked untrusted update host: $host")
        }
    }

    private fun <T> executeGetWithRedirects(
        initialUrl: String,
        allowedHosts: Set<String>,
        acceptHeader: String?,
        block: (Response) -> T,
    ): T {
        var currentUri = validateUri(initialUrl, allowedHosts)
        var redirects = 0
        while (true) {
            val reqBuilder = Request.Builder()
                .url(currentUri.toASCIIString())
                .header("User-Agent", userAgent)
            if (acceptHeader != null) {
                reqBuilder.header("Accept", acceptHeader)
            }
            val response = policyClient.newCall(reqBuilder.build()).execute()
            val location = response.header("Location")
            if (response.code in REDIRECT_STATUSES && !location.isNullOrBlank()) {
                response.close()
                if (redirects >= MAX_REDIRECTS) {
                    throw IOException("Too many HTTP redirects (max $MAX_REDIRECTS)")
                }
                val nextUri = endpointPolicy.validateRedirectUri("GET", currentUri, location)
                validateSchemeAndHost(nextUri, allowedHosts)
                currentUri = nextUri
                redirects++
            } else {
                return response.use(block)
            }
        }
    }
}
