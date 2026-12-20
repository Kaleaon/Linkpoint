package app.linkpoint.viewer.data

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Path.Companion.toOkioPath
import okio.buffer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import coil3.disk.DiskCache as CoilDiskCache
import coil3.memory.MemoryCache as CoilMemoryCache

/**
 * Owns Android-native persistent caches for:
 *  - **Streaming Media** (`<root>/streaming`): singleton Jetpack Media3 [SimpleCache] backed by
 *    [LeastRecentlyUsedCacheEvictor] + [StandaloneDatabaseProvider]. Caches finite audio/video
 *    streams and HLS segments up to the Streaming budget while letting infinite SHOUTcast/Icecast
 *    streams bypass unbounded writes cleanly.
 *  - **Additional Downloads HTTP + Coil** (`<root>/downloads_http` & `<root>/downloads_coil`):
 *    OkHttp HTTP response cache for stream playlists/downloads and Coil 3 disk cache for map
 *    tiles (`map.secondlife.com`) and web images.
 */
@OptIn(UnstableApi::class)
class StreamingCacheController(
    private val context: Context,
    initialRootDir: File,
    initialStreamingLimitBytes: Long,
    initialDownloadsLimitBytes: Long,
    initialStreamingEnabled: Boolean = true,
    initialDownloadsEnabled: Boolean = true,
    initialMemoryCacheBytes: Long = DEFAULT_MEMORY_CACHE_BYTES,
    private val isMediaSessionActive: () -> Boolean = { false },
    private val isDiskPressureActive: () -> Boolean = { false },
    private val onExternalBytesWritten: (Long) -> Unit = {},
) {
    private data class DownloadsReclaimSnapshot(
        val httpCache: Cache?,
        val coilCache: CoilDiskCache?,
        val httpDir: File,
        val coilDir: File,
    )
    private val lock = Any()
    private val dbProvider by lazy { StandaloneDatabaseProvider(context.applicationContext) }

    private var rootDir: File = initialRootDir
    private var streamingLimitBytes: Long = initialStreamingLimitBytes.coerceAtLeast(0L)
    private var downloadsLimitBytes: Long = initialDownloadsLimitBytes.coerceAtLeast(0L)
    private var streamingEnabled: Boolean = initialStreamingEnabled
    private var downloadsEnabled: Boolean = initialDownloadsEnabled

    @Volatile
    private var memoryCacheLimitBytes: Long = initialMemoryCacheBytes.coerceAtLeast(MIN_MEMORY_CACHE_BYTES)

    private var simpleCache: SimpleCache? = null
    private var simpleCacheLimit: Long = -1L
    private var simpleCacheDir: File? = null
    private var cachedStreamingFallbackBytes: Long? = null

    @Volatile
    internal var directorySizeScanner: (File) -> Long = ::directorySizeBytes

    @Volatile
    internal var coilImageLoaderShutdownAction: (ImageLoader) -> Unit = { loader ->
        loader.shutdown()
    }

    @Volatile
    internal var simpleCacheDeleteAction: (File) -> Unit = { dir ->
        SimpleCache.delete(dir, dbProvider)
    }

    @Volatile
    internal var onBeforeSimpleCacheReleaseForTesting: (() -> Unit)? = null

    private var okHttpCache: Cache? = null
    private var coilDiskCache: CoilDiskCache? = null
    private var activeCoilImageLoader: ImageLoader? = null
    private var coilInstalled: Boolean = false

    /** Direct OkHttp client for live audio/video transport (no double HTTP body caching on media chunks). */
    val directOkHttpClient: OkHttpClient = ParcelMediaHttpGuard.newMediaOkHttpClientBuilder().build()

    /** OkHttp client with optional persistent HTTP response cache for playlists, downloads, and map tiles. */
    @Volatile
    var cachingOkHttpClient: OkHttpClient = directOkHttpClient
        private set

    init {
        val _ = rebuildDownloadClientsLocked()
    }

    /** Current Coil in-memory image cache ceiling in bytes. */
    fun memoryCacheLimitBytes(): Long = memoryCacheLimitBytes

    /** Update Coil's in-memory image cache ceiling in place and rebuild the active ImageLoader if installed. */
    fun updateCacheLimits(maxMemoryCacheBytes: Long) {
        val clamped = maxMemoryCacheBytes.coerceAtLeast(MIN_MEMORY_CACHE_BYTES)
        synchronized(lock) {
            if (memoryCacheLimitBytes == clamped) return
            memoryCacheLimitBytes = clamped
            if (coilInstalled) {
                refreshCoilImageLoaderLocked()
            }
        }
    }

    /**
     * Returns true when [reconfigure] with these streaming parameters would release the active
     * Media3 [SimpleCache]. Uses the exact same comparison as [reconfigure].
     */
    fun willResetStreamingCache(
        newRootDir: File,
        newStreamingLimitBytes: Long,
        newStreamingEnabled: Boolean,
    ): Boolean = synchronized(lock) {
        willResetStreamingCacheLocked(
            newRootDir = newRootDir,
            newStreamingLimitBytes = newStreamingLimitBytes,
            newStreamingEnabled = newStreamingEnabled,
        )
    }

    private fun willResetStreamingCacheLocked(
        newRootDir: File,
        newStreamingLimitBytes: Long,
        newStreamingEnabled: Boolean,
    ): Boolean {
        val rootChanged = rootDir.absolutePath != newRootDir.absolutePath
        return rootChanged ||
            streamingLimitBytes != newStreamingLimitBytes.coerceAtLeast(0L) ||
            streamingEnabled != newStreamingEnabled
    }

    fun reconfigure(
        newRootDir: File,
        newStreamingLimitBytes: Long,
        newDownloadsLimitBytes: Long,
        newStreamingEnabled: Boolean,
        newDownloadsEnabled: Boolean,
    ) {
        synchronized(lock) {
            val rootChanged = rootDir.absolutePath != newRootDir.absolutePath
            val streamingChanged = willResetStreamingCacheLocked(
                newRootDir = newRootDir,
                newStreamingLimitBytes = newStreamingLimitBytes,
                newStreamingEnabled = newStreamingEnabled,
            )
            val downloadsChanged = rootChanged ||
                downloadsLimitBytes != newDownloadsLimitBytes.coerceAtLeast(0L) ||
                downloadsEnabled != newDownloadsEnabled

            rootDir = newRootDir
            streamingLimitBytes = newStreamingLimitBytes.coerceAtLeast(0L)
            downloadsLimitBytes = newDownloadsLimitBytes.coerceAtLeast(0L)
            streamingEnabled = newStreamingEnabled
            downloadsEnabled = newDownloadsEnabled
            cachedStreamingFallbackBytes = null

            if (streamingChanged) {
                releaseSimpleCacheLocked(deleteDir = false)
            }
            if (downloadsChanged) {
                val previousCoilDiskCache = rebuildDownloadClientsLocked()
                if (coilInstalled) {
                    refreshCoilImageLoaderLocked()
                }
                val _ = runCatching { previousCoilDiskCache?.shutdown() }
            }
        }
    }

    fun buildMediaDataSourceFactory(userAgent: String): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(directOkHttpClient)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))
        val cache = synchronized(lock) {
            if (!streamingEnabled || streamingLimitBytes <= 0L) null else ensureSimpleCacheLocked()
        } ?: return upstream

        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(
                createWriteGatedDataSinkFactory(
                    CacheDataSink.Factory()
                        .setCache(cache)
                        .setFragmentSize(2L * 1024L * 1024L),
                ),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    internal fun createWriteGatedDataSinkFactory(delegateFactory: DataSink.Factory): DataSink.Factory = DataSink.Factory {
        PressureGatedDataSink(
            delegateFactory = delegateFactory,
            isDiskPressureActive = isDiskPressureActive,
            onBytesWritten = onExternalBytesWritten,
        )
    }

    fun installCoilImageLoader() {
        synchronized(lock) {
            coilInstalled = true
            purgeLegacyCoilDiskCacheLocked()
        }
        SingletonImageLoader.setSafe { appCtx ->
            synchronized(lock) {
                buildCoilImageLoaderLocked(appCtx).also { created ->
                    activeCoilImageLoader = created
                }
            }
        }
    }

    /** Clear Coil's in-memory image cache (e.g. map tiles & web images) on grid switch or cache clear. */
    fun clearMemoryCache() {
        val _ = runCatching {
            SingletonImageLoader.get(context.applicationContext).memoryCache?.clear()
        }
    }

    internal fun buildImageLoaderForTesting(appCtx: Context): ImageLoader = synchronized(lock) {
        buildCoilImageLoaderLocked(appCtx)
    }

    internal fun currentRootDir(): File = synchronized(lock) { rootDir }

    private fun buildCoilImageLoaderLocked(appCtx: Context): ImageLoader {
        val disk = coilDiskCache
        val memBytes = memoryCacheLimitBytes
        return ImageLoader.Builder(appCtx)
            .memoryCache {
                CoilMemoryCache.Builder()
                    .maxSizeBytes(memBytes)
                    .build()
            }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { cachingOkHttpClient }))
            }
            .apply {
                if (disk != null) {
                    diskCache { disk }
                } else {
                    diskCache(null)
                }
            }
            .build()
    }

    @kotlin.OptIn(coil3.annotation.DelicateCoilApi::class)
    private fun refreshCoilImageLoaderLocked() {
        val appCtx = runCatching { context.applicationContext }.getOrNull() ?: context
        val previousLoader = activeCoilImageLoader
        val nextLoader = runCatching { buildCoilImageLoaderLocked(appCtx) }.getOrNull() ?: return
        activeCoilImageLoader = nextLoader
        val _ = runCatching {
            SingletonImageLoader.setUnsafe(nextLoader)
        }
        if (previousLoader != null && previousLoader !== nextLoader) {
            val _ = runCatching { previousLoader.memoryCache?.clear() }
            val _ = runCatching { coilImageLoaderShutdownAction(previousLoader) }
        }
    }

    fun httpCacheLimitBytes(): Long = synchronized(lock) {
        if (!downloadsEnabled) return 0L
        val share = (downloadsLimitBytes / 3L).coerceAtLeast(0L)
        if (share >= MIN_DOWNLOAD_CACHE_BYTES) share else 0L
    }

    fun coilCacheLimitBytes(): Long = synchronized(lock) {
        if (!downloadsEnabled) return 0L
        val share = (downloadsLimitBytes / 3L).coerceAtLeast(0L)
        if (share >= MIN_DOWNLOAD_CACHE_BYTES) share else 0L
    }

    fun streamingBytesUsed(): Long = synchronized(lock) {
        simpleCache?.cacheSpace ?: cachedStreamingFallbackBytes ?: directorySizeScanner(File(rootDir, STREAMING_DIR)).also {
            cachedStreamingFallbackBytes = it
        }
    }

    fun downloadsExtraBytesUsed(): Long = synchronized(lock) {
        val httpBytes = runCatching { okHttpCache?.size() ?: directorySizeScanner(File(rootDir, HTTP_CACHE_DIR)) }
            .getOrElse { directorySizeScanner(File(rootDir, HTTP_CACHE_DIR)) }
        val coilBytes = runCatching { coilDiskCache?.size ?: directorySizeScanner(File(rootDir, COIL_CACHE_DIR)) }
            .getOrElse { directorySizeScanner(File(rootDir, COIL_CACHE_DIR)) }
        httpBytes + coilBytes
    }

    /**
     * Reclaim up to [bytesToFree] bytes from active OkHttp HTTP response cache and Coil disk cache
     * (evicting oldest entries first) without holding [AssetCacheManager] locks.
     */
    fun reclaimDownloadsExtraBytes(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val snapshot = synchronized(lock) {
            DownloadsReclaimSnapshot(
                httpCache = okHttpCache,
                coilCache = coilDiskCache,
                httpDir = File(rootDir, HTTP_CACHE_DIR),
                coilDir = File(rootDir, COIL_CACHE_DIR),
            )
        }
        var remaining = bytesToFree
        var total = PurgeResult()

        if (remaining > 0L) {
            val httpRes = if (snapshot.httpCache != null) {
                evictOldestFromOkHttpCache(snapshot.httpCache, remaining)
            } else {
                deleteOldestFilesInDirectory(snapshot.httpDir, remaining)
            }
            total += httpRes
            remaining = (remaining - httpRes.bytesFreed).coerceAtLeast(0L)
        }

        if (remaining > 0L) {
            val coilRes = if (snapshot.coilCache != null) {
                evictFromCoilDiskCache(snapshot.coilCache, snapshot.coilDir)
            } else {
                deleteOldestFilesInDirectory(snapshot.coilDir, remaining)
            }
            total += coilRes
        }
        return total
    }

    /**
     * Reclaim up to [bytesToFree] bytes from the streaming cache without disrupting active parcel
     * audio streams. Uses key-level removal when [SimpleCache] is active, and trims oldest files in
     * `streaming/` when [SimpleCache] is inactive and no media session is active.
     */
    fun reclaimStreamingBytes(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val (activeCache, streamingDir) = synchronized(lock) {
            simpleCache to File(rootDir, STREAMING_DIR)
        }
        if (activeCache != null) {
            return evictOldestFromSimpleCache(activeCache, bytesToFree)
        }
        if (isMediaSessionActive()) {
            return PurgeResult()
        }
        val result = deleteOldestFilesInDirectory(streamingDir, bytesToFree)
        if (result.filesRemoved > 0) {
            synchronized(lock) {
                cachedStreamingFallbackBytes = null
            }
        }
        return result
    }

    fun clearStreamingCache() {
        synchronized(lock) {
            cachedStreamingFallbackBytes = null
            releaseSimpleCacheLocked(deleteDir = true)
            DiskByteCache.deleteDirectoryContents(File(rootDir, STREAMING_DIR))
        }
    }

    /**
     * Drop Media3 SQLite metadata tables and delete files for a streaming cache directory [dir]
     * (for example an inactive grid's `streaming/` directory before tree deletion). If [dir]
     * matches the currently open [SimpleCache] directory, releases the active cache first so
     * Media3 does not reject deletion of an open cache instance.
     */
    fun deleteStreamingDirectory(dir: File) {
        synchronized(lock) {
            val targetPath = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            val activeCachePath = simpleCacheDir?.let { active ->
                runCatching { active.canonicalPath }.getOrElse { active.absolutePath }
            }
            val currentStreamingDir = File(rootDir, STREAMING_DIR)
            val currentStreamingPath = runCatching { currentStreamingDir.canonicalPath }
                .getOrElse { currentStreamingDir.absolutePath }
            if (activeCachePath != null && activeCachePath == targetPath) {
                releaseSimpleCacheLocked(deleteDir = false)
            }
            if (currentStreamingPath == targetPath) {
                cachedStreamingFallbackBytes = null
            }
            if (dir.exists()) {
                val _ = runCatching {
                    simpleCacheDeleteAction(dir)
                }.onFailure { err ->
                    Log.w(TAG, "SimpleCache.delete failed for $dir: ${err.message}")
                }
                DiskByteCache.deleteDirectoryContents(dir)
            }
        }
    }

    fun clearDownloadsExtraCache() {
        synchronized(lock) {
            val _ = runCatching { okHttpCache?.evictAll() }
            val _ = runCatching { coilDiskCache?.clear() }
            DiskByteCache.deleteDirectoryContents(File(rootDir, HTTP_CACHE_DIR))
            DiskByteCache.deleteDirectoryContents(File(rootDir, COIL_CACHE_DIR))
            purgeLegacyCoilDiskCacheLocked()
            val previousCoilDiskCache = rebuildDownloadClientsLocked()
            if (coilInstalled) {
                refreshCoilImageLoaderLocked()
            }
            val _ = runCatching { previousCoilDiskCache?.shutdown() }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseSimpleCacheLocked(deleteDir = false)
            val _ = runCatching { okHttpCache?.close() }
            okHttpCache = null
            val loader = activeCoilImageLoader
            activeCoilImageLoader = null
            if (loader != null) {
                val _ = runCatching { loader.memoryCache?.clear() }
                val _ = runCatching { coilImageLoaderShutdownAction(loader) }
            }
            val previousCoilDiskCache = coilDiskCache
            coilDiskCache = null
            val _ = runCatching { previousCoilDiskCache?.shutdown() }
        }
    }

    private fun purgeLegacyCoilDiskCacheLocked() {
        val _ = runCatching {
            val appCtx = runCatching { context.applicationContext }.getOrNull() ?: context
            val cacheDir = appCtx.cacheDir ?: return@runCatching
            val legacyDir = File(cacheDir, LEGACY_COIL_CACHE_DIR)
            if (legacyDir.exists()) {
                val _ = legacyDir.deleteRecursively()
            }
        }
    }

    private fun ensureSimpleCacheLocked(): SimpleCache? {
        cachedStreamingFallbackBytes = null
        val targetDir = File(rootDir, STREAMING_DIR).apply { mkdirs() }
        val existing = simpleCache
        if (existing != null && simpleCacheDir?.absolutePath == targetDir.absolutePath && simpleCacheLimit == streamingLimitBytes) {
            return existing
        }
        releaseSimpleCacheLocked(deleteDir = false)
        return runCatching {
            val evictor = LeastRecentlyUsedCacheEvictor(streamingLimitBytes.coerceAtLeast(MIN_SIMPLE_CACHE_BYTES))
            SimpleCache(targetDir, evictor, dbProvider).also { created ->
                simpleCache = created
                simpleCacheDir = targetDir
                simpleCacheLimit = streamingLimitBytes
            }
        }.onFailure { err ->
            Log.w(TAG, "SimpleCache unavailable for $targetDir: ${err.message}")
        }.getOrNull()
    }

    private fun releaseSimpleCacheLocked(deleteDir: Boolean) {
        onBeforeSimpleCacheReleaseForTesting?.invoke()
        val dir = simpleCacheDir ?: File(rootDir, STREAMING_DIR)
        simpleCache?.let { cache ->
            val _ = runCatching { cache.release() }
        }
        simpleCache = null
        simpleCacheDir = null
        simpleCacheLimit = -1L
        if (deleteDir && dir.exists()) {
            val _ = runCatching {
                simpleCacheDeleteAction(dir)
            }.onFailure { err ->
                Log.w(TAG, "SimpleCache.delete failed for $dir: ${err.message}")
            }
            DiskByteCache.deleteDirectoryContents(dir)
        }
    }

    private fun rebuildDownloadClientsLocked(): CoilDiskCache? {
        val _ = runCatching { okHttpCache?.close() }
        okHttpCache = null
        val previousCoilDiskCache = coilDiskCache

        val httpBytes = if (downloadsEnabled) (downloadsLimitBytes / 3L).coerceAtLeast(0L) else 0L
        val coilBytes = if (downloadsEnabled) (downloadsLimitBytes / 3L).coerceAtLeast(0L) else 0L

        if (httpBytes >= MIN_DOWNLOAD_CACHE_BYTES) {
            val httpDir = File(rootDir, HTTP_CACHE_DIR).apply { mkdirs() }
            okHttpCache = runCatching { Cache(httpDir, httpBytes) }.getOrNull()
        }

        coilDiskCache = if (coilBytes >= MIN_DOWNLOAD_CACHE_BYTES) {
            val coilDir = File(rootDir, COIL_CACHE_DIR).apply { mkdirs() }
            runCatching {
                CoilDiskCache.Builder()
                    .directory(coilDir.toOkioPath())
                    .maxSizeBytes(coilBytes)
                    .build()
            }.getOrNull()
        } else {
            null
        }

        val activeHttpCache = okHttpCache
        val clientBuilder = directOkHttpClient.newBuilder()
            .cache(activeHttpCache)
        if (activeHttpCache != null) {
            val _ = attachOkHttpCacheInterceptors(clientBuilder, activeHttpCache)
        }
        cachingOkHttpClient = clientBuilder.build()
        return previousCoilDiskCache
    }

    internal fun attachOkHttpCacheInterceptors(
        builder: OkHttpClient.Builder,
        cache: Cache,
    ): OkHttpClient.Builder {
        // Network interceptor runs right before OkHttp's CacheInterceptor stores a network response.
        // Marking the response no-store under disk pressure skips disk writes while still allowing
        // CacheInterceptor to serve already-cached entries on cache hits.
        val pressureWriteGateNetworkInterceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (isDiskPressureActive()) {
                response.newBuilder()
                    .header("Cache-Control", "no-store")
                    .build()
            } else {
                response
            }
        }

        // Application interceptor observes completed network responses and reports committed OkHttp
        // cache writes to onExternalBytesWritten once the body reaches EOF or closes.
        val writeReportingInterceptor = Interceptor { chain ->
            val writesBefore = cache.writeSuccessCount()
            val response = chain.proceed(chain.request())
            if (response.networkResponse == null) {
                return@Interceptor response
            }
            val body = response.body
            val reported = AtomicBoolean(false)
            val wrappedBody = object : ResponseBody() {
                private var bytesRead = 0L
                private val wrappedSource: BufferedSource = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val n = super.read(sink, byteCount)
                        if (n > 0L) {
                            bytesRead += n
                        } else if (n == -1L) {
                            reportIfCommitted()
                        }
                        return n
                    }

                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            reportIfCommitted()
                        }
                    }

                    private fun reportIfCommitted() {
                        if (bytesRead <= 0L) return
                        if (cache.writeSuccessCount() > writesBefore && reported.compareAndSet(false, true)) {
                            onExternalBytesWritten(bytesRead)
                        }
                    }
                }.buffer()

                override fun contentType(): MediaType? = body.contentType()

                override fun contentLength(): Long = body.contentLength()

                override fun source(): BufferedSource = wrappedSource
            }
            response.newBuilder()
                .body(wrappedBody)
                .build()
        }

        return builder
            .addInterceptor(writeReportingInterceptor)
            .addNetworkInterceptor(pressureWriteGateNetworkInterceptor)
    }

    private class PressureGatedDataSink(
        private val delegateFactory: DataSink.Factory,
        private val isDiskPressureActive: () -> Boolean,
        private val onBytesWritten: (Long) -> Unit,
    ) : DataSink {
        private var delegate: DataSink? = null

        override fun open(dataSpec: DataSpec) {
            if (isDiskPressureActive()) {
                delegate = null
                return
            }
            val sink = delegateFactory.createDataSink()
            sink.open(dataSpec)
            delegate = sink
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            val active = delegate ?: return
            active.write(buffer, offset, length)
            if (length > 0) {
                onBytesWritten(length.toLong())
            }
        }

        override fun close() {
            val active = delegate ?: return
            delegate = null
            active.close()
        }
    }

    private fun evictOldestFromOkHttpCache(cache: Cache, bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        return runCatching {
            val initialSize = cache.size().coerceAtLeast(0L)
            if (initialSize <= 0L) return PurgeResult()
            val targetSize = (initialSize - bytesToFree).coerceAtLeast(0L)
            var removed = 0
            val it = cache.urls()
            while (it.hasNext() && cache.size() > targetSize) {
                val _ = it.next()
                it.remove()
                removed++
            }
            val finalSize = cache.size().coerceAtLeast(0L)
            val freed = (initialSize - finalSize).coerceAtLeast(0L)
            PurgeResult(filesRemoved = removed, bytesFreed = freed)
        }.getOrDefault(PurgeResult())
    }

    private fun evictFromCoilDiskCache(cache: CoilDiskCache, coilDir: File): PurgeResult = runCatching {
        val before = cache.size.coerceAtLeast(0L)
        if (before <= 0L) return PurgeResult()
        val filesBefore = countRegularFiles(coilDir)
        cache.clear()
        val after = cache.size.coerceAtLeast(0L)
        val freed = (before - after).coerceAtLeast(0L)
        val filesAfter = countRegularFiles(coilDir)
        val removed = (filesBefore - filesAfter).coerceAtLeast(if (freed > 0L) 1 else 0)
        PurgeResult(filesRemoved = removed, bytesFreed = freed)
    }.getOrDefault(PurgeResult())

    private fun evictOldestFromSimpleCache(cache: SimpleCache, bytesToFree: Long): PurgeResult = runCatching {
        val keys = cache.keys.toList()
        if (keys.isEmpty()) return PurgeResult()
        val orderedKeys = keys.map { key ->
            val spans = runCatching { cache.getCachedSpans(key) }.getOrNull().orEmpty()
            val oldestTouch = spans.minOfOrNull { it.lastTouchTimestamp } ?: Long.MAX_VALUE
            Triple(key, oldestTouch, spans.size)
        }.sortedBy { it.second }

        var remaining = bytesToFree
        var removed = 0
        var freed = 0L
        for ((key, _, spanCount) in orderedKeys) {
            if (remaining <= 0L) break
            val before = cache.cacheSpace.coerceAtLeast(0L)
            val _ = runCatching { cache.removeResource(key) }
            val after = cache.cacheSpace.coerceAtLeast(0L)
            val delta = (before - after).coerceAtLeast(0L)
            if (delta > 0L) {
                removed += spanCount.coerceAtLeast(1)
                freed += delta
                remaining = (remaining - delta).coerceAtLeast(0L)
            }
        }
        PurgeResult(filesRemoved = removed, bytesFreed = freed)
    }.getOrDefault(PurgeResult())

    private fun deleteOldestFilesInDirectory(dir: File, bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L || !dir.exists()) return PurgeResult()
        val files = ArrayList<File>()
        dir.walkTopDown().forEach { f ->
            if (f.isFile) files.add(f)
        }
        if (files.isEmpty()) return PurgeResult()
        files.sortBy { it.lastModified() }
        var remaining = bytesToFree
        var removed = 0
        var freed = 0L
        for (file in files) {
            if (remaining <= 0L) break
            val len = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                removed++
                freed += len
                remaining = (remaining - len).coerceAtLeast(0L)
            }
        }
        return PurgeResult(filesRemoved = removed, bytesFreed = freed)
    }

    private fun countRegularFiles(dir: File): Int {
        if (!dir.exists()) return 0
        var count = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) count++
        }
        return count
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length().coerceAtLeast(0L)
        }
        return total
    }

    companion object {
        const val DEFAULT_MEMORY_CACHE_BYTES = 32L * 1024L * 1024L
        private const val MIN_MEMORY_CACHE_BYTES = 1L * 1024L * 1024L
        private const val TAG = "StreamingCacheCtrl"
        private const val STREAMING_DIR = "streaming"
        private const val HTTP_CACHE_DIR = "downloads_http"
        private const val COIL_CACHE_DIR = "downloads_coil"
        private const val LEGACY_COIL_CACHE_DIR = "image_cache"
        private const val MIN_SIMPLE_CACHE_BYTES = 1L * 1024L * 1024L
        private const val MIN_DOWNLOAD_CACHE_BYTES = 1L * 1024L * 1024L
    }
}
