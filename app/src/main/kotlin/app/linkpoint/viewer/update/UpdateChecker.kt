package app.linkpoint.viewer.update

import app.linkpoint.viewer.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Thin OkHttp wrapper over the GitHub releases API for
 * `Kaleaon/Linkpoint-Android` (public repo — no auth). Every failure is a
 * null / failed [Result], never an exception escaping to the caller: an
 * update check must never break app start or the settings screen.
 */
class UpdateChecker(
    private val client: OkHttpClient = OkHttpClient(),
    private val latestUrl: String = LATEST_RELEASE_URL,
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val userAgent: String =
        "Linkpoint-Android/$versionName (self-update check)"

    companion object {
        const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/latest"
    }

    /** The latest published release, or null when unreachable / unparsable. */
    suspend fun fetchLatest(): ReleaseInfo? = withContext(ioDispatcher) {
        runCatching {
            val request =
                Request
                    .Builder()
                    .url(latestUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/vnd.github+json")
                    .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val body = response.body.string()
                parseReleaseJson(body)
            }
        }.getOrNull()
    }

    /**
     * Download [asset] into [destFile], reporting `(downloaded, total)`
     * progress as bytes land. Verifies the byte count against the
     * API-reported size (when known) and the SHA-256 digest (when the API
     * provided one); on any mismatch the partial file is deleted and the
     * result is a failure.
     */
    suspend fun download(
        asset: ReleaseAsset,
        destFile: File,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): Result<File> = withContext(ioDispatcher) {
        runCatching {
            val request =
                Request
                    .Builder()
                    .url(asset.downloadUrl)
                    .header("User-Agent", userAgent)
                    .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Download failed (HTTP ${response.code})")
                val body = response.body
                val total = if (asset.sizeBytes > 0) asset.sizeBytes else body.contentLength()
                destFile.parentFile?.mkdirs()
                val digest = asset.sha256?.let { MessageDigest.getInstance("SHA-256") }
                var written = 0L
                body.byteStream().use { input ->
                    destFile.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            digest?.update(buffer, 0, read)
                            written += read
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
        }.onFailure { destFile.delete() }
    }
}
