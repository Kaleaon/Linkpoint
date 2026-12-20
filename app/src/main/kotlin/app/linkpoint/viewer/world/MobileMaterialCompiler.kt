package app.linkpoint.viewer.world

import android.content.Context
import android.util.Log
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.ParsedMatFile
import app.linkpoint.core.scene.ParsedMatParameter
import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.filamat.MaterialBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Result of off-main-thread material payload preparation (asset `.filamat` read, disk cache hit,
 * or on-device `filamat-android` compilation from `.mat` source).
 *
 * Passed to [MobileMaterialCompiler.buildPreparedMaterial] or [Materials.attachOptionalMaterial]
 * on the Filament main thread so zero asset I/O or shader compilation occurs on the UI thread.
 */
data class PreparedMaterialPayload(
    val name: String,
    val bytes: ByteArray?,
    val source: String,
    val elapsedMs: Long,
    val cacheFilePath: String? = null,
    val error: String? = null,
    val targetApiName: String = "OPENGL",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreparedMaterialPayload) return false
        return name == other.name &&
            bytes.contentEquals(other.bytes) &&
            source == other.source &&
            elapsedMs == other.elapsedMs &&
            cacheFilePath == other.cacheFilePath &&
            error == other.error &&
            targetApiName == other.targetApiName
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + (bytes?.contentHashCode() ?: 0)
        result = 31 * result + source.hashCode()
        result = 31 * result + elapsedMs.hashCode()
        result = 31 * result + (cacheFilePath?.hashCode() ?: 0)
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + targetApiName.hashCode()
        return result
    }
}

/**
 * Compiles Filament `.mat` material definitions into mobile `.filamat` binary packages directly
 * on Android devices using `com.google.android.filament:filamat-android` (`libfilamat-jni.so`),
 * with SHA-256 content-addressed disk caching so each shader compiles once per install/update.
 *
 * Loading order for [prepareMaterialPayload] / [loadOrCompile]:
 *  1. Precompiled `assets/materials/<name>.filamat` (if bundled by CI/matc)
 *  2. On-device cached mobile `.filamat` (`noBackupFilesDir/filamat_cache/<name>_v<ver>_<hash>.filamat`)
 *  3. Runtime mobile compilation of `assets/materials/<name>.mat` via `MaterialBuilder`
 *     targeting `Platform.MOBILE` + `TargetApi.OPENGL` + `Optimization.SIZE`
 */
object MobileMaterialCompiler {
    private const val TAG = "MobileFilamat"
    const val FILAMENT_VERSION = "1.82.0"
    private const val CACHE_DIR_NAME = "filamat_cache"
    internal const val DEFAULT_MAX_CACHE_BYTES = 16L * 1024L * 1024L
    internal const val SOURCE_ASSET = "Asset (.filamat)"
    internal const val SOURCE_MOBILE_CACHE = "Mobile Cache (.filamat)"
    internal const val SOURCE_MOBILE_COMPILED = "Mobile Compiled (filamat-android)"
    internal const val SOURCE_MISSING = "Missing"
    internal const val SOURCE_FALLBACK = "Fallback"

    private val initLock = Any()

    @Volatile private var initialized = false

    @Volatile private var effectiveMaxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES

    val maxCacheBytes: Long
        get() = effectiveMaxCacheBytes

    /**
     * Updates the tier-scaled shader cache byte cap in place. When [context] is provided,
     * immediately enforces the new budget on `noBackupFilesDir/filamat_cache`.
     */
    fun updateMaxCacheBytes(
        newMaxBytes: Long,
        context: Context? = null,
    ) {
        val clamped = newMaxBytes.coerceAtLeast(0L)
        effectiveMaxCacheBytes = clamped
        if (context != null) {
            val _ = enforceCacheBudget(cacheDirectory(context), clamped)
        }
    }

    private val _records = MutableStateFlow<List<MaterialCompileRecord>>(emptyList())
    val records: StateFlow<List<MaterialCompileRecord>> = _records.asStateFlow()

    @Volatile var onCompileFailure: ((name: String, error: Throwable) -> Unit)? = null

    fun ensureInitialized() {
        if (initialized) return
        synchronized(initLock) {
            if (!initialized) {
                MaterialBuilder.init()
                initialized = true
                Log.i(TAG, "Initialized filamat-android mobile material compiler ($FILAMENT_VERSION)")
            }
        }
    }

    /** Record a precompiled asset material so Diagnostics shows the full material table. */
    fun recordAssetLoad(name: String, sizeBytes: Int, elapsedMs: Long) {
        upsertRecord(
            MaterialCompileRecord(
                name = name,
                source = SOURCE_ASSET,
                sizeBytes = sizeBytes,
                compileMs = elapsedMs,
            ),
        )
    }

    /**
     * Background-safe material payload loader. Performs asset `.filamat` reads, persistent disk
     * cache lookups, `.mat` parsing, `MaterialBuilder` compilation, and atomic disk cache writes
     * without touching Filament's main-thread `Engine`.
     */
    fun prepareMaterialPayload(
        context: Context,
        name: String,
        targetApi: MaterialBuilder.TargetApi = MaterialBuilder.TargetApi.OPENGL,
        preferSourceOverAsset: Boolean = false,
        skipDiskCache: Boolean = false,
    ): PreparedMaterialPayload = prepareMaterialPayloadWithProvider(
        name = name,
        targetApiName = targetApi.name,
        preferSourceOverAsset = preferSourceOverAsset,
        skipDiskCache = skipDiskCache,
        cacheDir = cacheDirectory(context),
        readAssetBytes = { path ->
            runCatching { context.assets.open(path).use { it.readBytes() } }.getOrNull()
        },
        readAssetText = { path ->
            runCatching { context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
        },
        compileSource = { parsed ->
            ensureInitialized()
            compileParsedMaterial(parsed, targetApi)
        },
    )

    /**
     * Suspend helper that reads all core `.filamat` asset payloads on [Dispatchers.IO].
     * Respects coroutine cancellation between materials.
     */
    suspend fun prepareCoreMaterialPayloads(
        context: Context,
        names: List<String> = Materials.CORE_MATERIAL_NAMES,
        targetApi: MaterialBuilder.TargetApi = MaterialBuilder.TargetApi.OPENGL,
    ): Map<String, PreparedMaterialPayload> = withContext(Dispatchers.IO) {
        val _ = pruneStaleCache(context, targetApi)
        val result = LinkedHashMap<String, PreparedMaterialPayload>(names.size)
        for (name in names) {
            currentCoroutineContext().ensureActive()
            result[name] = prepareMaterialPayload(context, name, targetApi = targetApi)
        }
        result
    }

    /**
     * Suspend helper that prepares an optional material payload off the main thread:
     * asset/cache I/O runs on [Dispatchers.IO] and CPU-bound `MaterialBuilder` compilation
     * runs on [Dispatchers.Default].
     */
    suspend fun prepareOptionalMaterialPayload(
        context: Context,
        name: String,
        targetApi: MaterialBuilder.TargetApi = MaterialBuilder.TargetApi.OPENGL,
        preferSourceOverAsset: Boolean = false,
        skipDiskCache: Boolean = false,
    ): PreparedMaterialPayload {
        val startNs = System.nanoTime()
        currentCoroutineContext().ensureActive()

        val ioResult = withContext(Dispatchers.IO) {
            // 1. Prefer precompiled asset .filamat if bundled.
            if (!preferSourceOverAsset) {
                val assetBytes = runCatching {
                    context.assets.open("materials/$name.filamat").use { it.readBytes() }
                }.getOrNull()
                if (assetBytes != null && assetBytes.isNotEmpty()) {
                    val ms = (System.nanoTime() - startNs) / 1_000_000L
                    return@withContext PreparedOrSource.Ready(
                        PreparedMaterialPayload(
                            name = name,
                            bytes = assetBytes,
                            source = SOURCE_ASSET,
                            elapsedMs = ms,
                            targetApiName = targetApi.name,
                        ),
                    )
                }
            }

            // 2. Load .mat source from assets (expanding //!include directives) for on-device mobile compilation.
            val rawMatSource = runCatching {
                context.assets.open("materials/$name.mat").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
            if (rawMatSource == null) {
                return@withContext PreparedOrSource.Ready(
                    PreparedMaterialPayload(
                        name = name,
                        bytes = null,
                        source = SOURCE_MISSING,
                        elapsedMs = 0L,
                        error = "Neither materials/$name.filamat nor materials/$name.mat found in assets",
                        targetApiName = targetApi.name,
                    ),
                )
            }
            val matSource = try {
                MatFileParser.expandIncludes(rawMatSource) { incName ->
                    runCatching {
                        context.assets.open("materials/include/$incName").bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }.getOrNull()
                }
            } catch (t: Throwable) {
                val ms = (System.nanoTime() - startNs) / 1_000_000L
                return@withContext PreparedOrSource.Ready(
                    PreparedMaterialPayload(
                        name = name,
                        bytes = null,
                        source = SOURCE_FALLBACK,
                        elapsedMs = ms,
                        error = "${t::class.simpleName}: ${t.message}",
                        targetApiName = targetApi.name,
                    ),
                )
            }

            val cacheDir = cacheDirectory(context)
            val cacheFile = File(cacheDir, cacheFileName(name, targetApi.name, matSource))

            // 3. Check persistent mobile .filamat disk cache.
            if (!skipDiskCache && cacheFile.isFile && cacheFile.length() > 32L) {
                val cachedBytes = runCatching { cacheFile.readBytes() }.getOrNull()
                if (cachedBytes != null && cachedBytes.isNotEmpty()) {
                    val _ = runCatching { cacheFile.setLastModified(System.currentTimeMillis()) }
                    val ms = (System.nanoTime() - startNs) / 1_000_000L
                    return@withContext PreparedOrSource.Ready(
                        PreparedMaterialPayload(
                            name = name,
                            bytes = cachedBytes,
                            source = SOURCE_MOBILE_CACHE,
                            elapsedMs = ms,
                            cacheFilePath = cacheFile.absolutePath,
                            targetApiName = targetApi.name,
                        ),
                    )
                }
            }

            PreparedOrSource.NeedsCompile(matSource, cacheDir, cacheFile)
        }

        if (ioResult is PreparedOrSource.Ready) {
            return ioResult.payload
        }

        val pending = ioResult as PreparedOrSource.NeedsCompile
        currentCoroutineContext().ensureActive()

        // 4. Compile .mat -> mobile .filamat on Dispatchers.Default.
        val compiledBytes = try {
            withContext(Dispatchers.Default) {
                ensureInitialized()
                val parsed = MatFileParser.parse(pending.matSource)
                compileParsedMaterial(parsed, targetApi)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val ms = (System.nanoTime() - startNs) / 1_000_000L
            Log.e(TAG, "Mobile .filamat compilation failed for '$name'", t)
            onCompileFailure?.invoke(name, t)
            return PreparedMaterialPayload(
                name = name,
                bytes = null,
                source = SOURCE_FALLBACK,
                elapsedMs = ms,
                error = "${t::class.simpleName}: ${t.message}",
                targetApiName = targetApi.name,
            )
        }

        // 5. Persist atomically on Dispatchers.IO so future runs skip compilation.
        withContext(Dispatchers.IO) {
            writeCacheAtomically(pending.cacheDir, pending.cacheFile, name, targetApi.name, compiledBytes)
        }
        val ms = (System.nanoTime() - startNs) / 1_000_000L
        Log.i(TAG, "Compiled mobile .filamat '$name' (${targetApi.name}, ${compiledBytes.size} bytes) in ${ms}ms")
        return PreparedMaterialPayload(
            name = name,
            bytes = compiledBytes,
            source = SOURCE_MOBILE_COMPILED,
            elapsedMs = ms,
            cacheFilePath = pending.cacheFile.absolutePath,
            targetApiName = targetApi.name,
        )
    }

    private sealed interface PreparedOrSource {
        data class Ready(val payload: PreparedMaterialPayload) : PreparedOrSource
        data class NeedsCompile(val matSource: String, val cacheDir: File, val cacheFile: File) : PreparedOrSource
    }

    /**
     * Pure-Kotlin/JVM-testable payload preparation core used by [prepareMaterialPayload].
     */
    internal fun prepareMaterialPayloadWithProvider(
        name: String,
        targetApiName: String = "OPENGL",
        preferSourceOverAsset: Boolean = false,
        skipDiskCache: Boolean = false,
        cacheDir: File,
        readAssetBytes: (String) -> ByteArray?,
        readAssetText: (String) -> String?,
        compileSource: (ParsedMatFile) -> ByteArray,
        clockNanos: () -> Long = System::nanoTime,
        maxCacheBytes: Long = effectiveMaxCacheBytes,
    ): PreparedMaterialPayload {
        val startNs = clockNanos()

        // 1. Prefer precompiled asset .filamat if bundled (unless caller requests updated .mat source first).
        if (!preferSourceOverAsset) {
            val assetBytes = readAssetBytes("materials/$name.filamat")
            if (assetBytes != null && assetBytes.isNotEmpty()) {
                val ms = ((clockNanos() - startNs) / 1_000_000L).coerceAtLeast(0L)
                return PreparedMaterialPayload(
                    name = name,
                    bytes = assetBytes,
                    source = SOURCE_ASSET,
                    elapsedMs = ms,
                    targetApiName = targetApiName,
                )
            }
        }

        // 2. Load .mat source from assets (expanding //!include directives) for on-device mobile compilation.
        val rawMatSource = readAssetText("materials/$name.mat")
        if (rawMatSource == null) {
            return PreparedMaterialPayload(
                name = name,
                bytes = null,
                source = SOURCE_MISSING,
                elapsedMs = 0L,
                error = "Neither materials/$name.filamat nor materials/$name.mat found in assets",
                targetApiName = targetApiName,
            )
        }
        val matSource = try {
            MatFileParser.expandIncludes(rawMatSource) { incName ->
                readAssetText("materials/include/$incName")
            }
        } catch (t: Throwable) {
            val ms = ((clockNanos() - startNs) / 1_000_000L).coerceAtLeast(0L)
            onCompileFailure?.invoke(name, t)
            return PreparedMaterialPayload(
                name = name,
                bytes = null,
                source = SOURCE_FALLBACK,
                elapsedMs = ms,
                error = "${t::class.simpleName}: ${t.message}",
                targetApiName = targetApiName,
            )
        }

        val cacheFile = File(cacheDir, cacheFileName(name, targetApiName, matSource))

        // 3. Check persistent mobile .filamat disk cache.
        if (!skipDiskCache && cacheFile.isFile && cacheFile.length() > 32L) {
            val cachedBytes = runCatching { cacheFile.readBytes() }.getOrNull()
            if (cachedBytes != null && cachedBytes.isNotEmpty()) {
                val _ = runCatching { cacheFile.setLastModified(System.currentTimeMillis()) }
                val ms = ((clockNanos() - startNs) / 1_000_000L).coerceAtLeast(0L)
                return PreparedMaterialPayload(
                    name = name,
                    bytes = cachedBytes,
                    source = SOURCE_MOBILE_CACHE,
                    elapsedMs = ms,
                    cacheFilePath = cacheFile.absolutePath,
                    targetApiName = targetApiName,
                )
            }
        }

        // 4. Compile .mat -> mobile .filamat natively on-device using filamat-android.
        return try {
            val parsed = MatFileParser.parse(matSource)
            val compiledBytes = compileSource(parsed)
            writeCacheAtomically(cacheDir, cacheFile, name, targetApiName, compiledBytes, maxCacheBytes)
            val ms = ((clockNanos() - startNs) / 1_000_000L).coerceAtLeast(0L)
            PreparedMaterialPayload(
                name = name,
                bytes = compiledBytes,
                source = SOURCE_MOBILE_COMPILED,
                elapsedMs = ms,
                cacheFilePath = cacheFile.absolutePath,
                targetApiName = targetApiName,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val ms = ((clockNanos() - startNs) / 1_000_000L).coerceAtLeast(0L)
            onCompileFailure?.invoke(name, t)
            PreparedMaterialPayload(
                name = name,
                bytes = null,
                source = SOURCE_FALLBACK,
                elapsedMs = ms,
                error = "${t::class.simpleName}: ${t.message}",
                targetApiName = targetApiName,
            )
        }
    }

    /**
     * Main-thread Filament builder that turns a [PreparedMaterialPayload] into a [Material]
     * and records diagnostics in [records]. Must be called on the Filament engine thread.
     */
    fun buildPreparedMaterial(
        engine: Engine,
        payload: PreparedMaterialPayload,
    ): Material? {
        val bytes = payload.bytes
        if (bytes == null || bytes.isEmpty()) {
            upsertRecord(
                MaterialCompileRecord(
                    name = payload.name,
                    source = payload.source,
                    sizeBytes = 0,
                    compileMs = payload.elapsedMs,
                    error = payload.error,
                ),
            )
            return null
        }

        val buildStartNs = System.nanoTime()
        return try {
            val mat = buildMaterialFromBytes(engine, bytes)
            val buildMs = (System.nanoTime() - buildStartNs) / 1_000_000L
            upsertRecord(
                MaterialCompileRecord(
                    name = payload.name,
                    source = payload.source,
                    sizeBytes = bytes.size,
                    compileMs = payload.elapsedMs + buildMs,
                ),
            )
            mat
        } catch (t: Throwable) {
            val buildMs = (System.nanoTime() - buildStartNs) / 1_000_000L
            Log.e(TAG, "Failed to build Filament material '${payload.name}' from ${payload.source}", t)
            if (payload.source == SOURCE_MOBILE_CACHE && payload.cacheFilePath != null) {
                val _ = runCatching { File(payload.cacheFilePath).delete() }
            }
            upsertRecord(
                MaterialCompileRecord(
                    name = payload.name,
                    source = SOURCE_FALLBACK,
                    sizeBytes = 0,
                    compileMs = payload.elapsedMs + buildMs,
                    error = "${t::class.simpleName}: ${t.message}",
                ),
            )
            onCompileFailure?.invoke(payload.name, t)
            null
        }
    }

    /**
     * Load `<name>.filamat` from assets if present, or compile `<name>.mat` natively on mobile
     * (using the persistent disk cache when up-to-date). Returns null if neither exists or
     * compilation fails, allowing callers to fall back gracefully without crashing.
     */
    fun loadOrCompile(
        engine: Engine,
        context: Context,
        name: String,
        targetApi: MaterialBuilder.TargetApi = MaterialBuilder.TargetApi.OPENGL,
        preferSourceOverAsset: Boolean = false,
    ): Material? {
        val payload = prepareMaterialPayload(
            context = context,
            name = name,
            targetApi = targetApi,
            preferSourceOverAsset = preferSourceOverAsset,
        )
        val built = buildPreparedMaterial(engine, payload)
        if (built != null || payload.source != SOURCE_MOBILE_CACHE) {
            return built
        }
        // Corrupted or incompatible cache file was removed by buildPreparedMaterial — recompile cleanly.
        val recompiled = prepareMaterialPayload(
            context = context,
            name = name,
            targetApi = targetApi,
            preferSourceOverAsset = preferSourceOverAsset,
            skipDiskCache = true,
        )
        return buildPreparedMaterial(engine, recompiled)
    }

    /** Delete all cached on-device `.filamat` binaries so they recompile fresh on next renderer init. */
    fun clearCache(context: Context): Int {
        val dir = cacheDirectory(context)
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        for (f in files) {
            if (f.delete()) deleted++
        }
        return deleted
    }

    /**
     * Prunes cached `.filamat` binaries that do not match [FILAMENT_VERSION] or [activeTargetApi],
     * removes leftover `.tmp` files, and enforces the LRU byte budget.
     */
    fun pruneStaleCache(
        context: Context,
        activeTargetApi: MaterialBuilder.TargetApi,
        maxCacheBytes: Long = effectiveMaxCacheBytes,
    ): Int = pruneStaleCache(cacheDirectory(context), activeTargetApi.name, maxCacheBytes)

    internal fun pruneStaleCache(
        cacheDir: File,
        activeTargetApiName: String,
        maxCacheBytes: Long = effectiveMaxCacheBytes,
    ): Int {
        if (!cacheDir.isDirectory) return 0
        val apiTag = activeTargetApiName.trim().lowercase()
        val expectedMarker = "_${apiTag}_v${FILAMENT_VERSION}_"
        var deleted = 0
        for (file in cacheDir.listFiles().orEmpty()) {
            if (!file.isFile) continue
            val isStale = file.name.endsWith(".tmp") ||
                (file.name.endsWith(".filamat") && !file.name.contains(expectedMarker))
            if (isStale && runCatching { file.delete() }.getOrDefault(false)) {
                deleted++
            }
        }
        deleted += enforceCacheBudget(cacheDir, maxCacheBytes)
        return deleted
    }

    internal fun enforceCacheBudget(
        cacheDir: File,
        maxCacheBytes: Long = effectiveMaxCacheBytes,
        protectedFile: File? = null,
    ): Int {
        if (maxCacheBytes <= 0L || !cacheDir.isDirectory) return 0
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".filamat") }?.toList().orEmpty()
        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= maxCacheBytes) return 0
        val protectedPath = protectedFile?.let { f ->
            runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
        }
        val candidates = files
            .filter { f ->
                val p = runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
                protectedPath == null || p != protectedPath
            }
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        var deleted = 0
        for (file in candidates) {
            if (totalBytes <= maxCacheBytes) break
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - size).coerceAtLeast(0L)
                deleted++
            }
        }
        return deleted
    }

    fun cacheSizeBytes(context: Context): Long {
        val dir = cacheDirectory(context)
        return dir.listFiles()?.sumOf { if (it.isFile) it.length().coerceAtLeast(0L) else 0L } ?: 0L
    }

    /**
     * Reclaims up to [bytesToFree] bytes from `noBackupFilesDir/filamat_cache` during low-disk
     * sweeps by deleting leftover `.tmp` files first and then oldest `.filamat` binaries.
     */
    fun reclaimCacheBytes(
        context: Context,
        bytesToFree: Long,
    ): PurgeResult = reclaimCacheBytes(cacheDirectory(context), bytesToFree)

    internal fun reclaimCacheBytes(
        cacheDir: File,
        bytesToFree: Long,
    ): PurgeResult {
        if (bytesToFree <= 0L || !cacheDir.isDirectory) return PurgeResult()
        val files = cacheDir.listFiles()?.filter { it.isFile }.orEmpty()
        if (files.isEmpty()) return PurgeResult()
        var filesRemoved = 0
        var bytesFreed = 0L

        for (file in files.filter { it.name.endsWith(".tmp") }) {
            if (bytesFreed >= bytesToFree) break
            val size = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                filesRemoved++
                bytesFreed += size
            }
        }

        val filamatCandidates = files
            .filter { it.name.endsWith(".filamat") }
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        for (file in filamatCandidates) {
            if (bytesFreed >= bytesToFree) break
            val size = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                filesRemoved++
                bytesFreed += size
            }
        }
        return PurgeResult(filesRemoved = filesRemoved, bytesFreed = bytesFreed)
    }

    private fun cacheDirectory(context: Context): File = File(context.noBackupFilesDir, CACHE_DIR_NAME)

    /**
     * Build a deterministic, graphics-API-isolated disk cache filename in `filamat_cache`
     * so Vulkan SPIR-V and OpenGL ES binaries never collide or evict each other.
     */
    internal fun cacheFileName(name: String, targetApiName: String, matSource: String): String {
        val apiTag = targetApiName.trim().lowercase()
        val sourceHash = sha256Short("$FILAMENT_VERSION|${targetApiName.trim().uppercase()}|$matSource")
        return "${name}_${apiTag}_v${FILAMENT_VERSION}_$sourceHash.filamat"
    }

    private fun writeCacheAtomically(
        cacheDir: File,
        cacheFile: File,
        name: String,
        targetApiName: String,
        compiledBytes: ByteArray,
        maxCacheBytes: Long = effectiveMaxCacheBytes,
    ) {
        val _ = runCatching {
            cacheDir.mkdirs()
            val apiTag = targetApiName.trim().lowercase()
            // Clean old hashes for this material + targetApi (and legacy untagged cache files)
            // without deleting cached binaries compiled for another graphics API.
            cacheDir.listFiles { f ->
                f.name != cacheFile.name && (
                    f.name.startsWith("${name}_${apiTag}_v") ||
                        f.name.startsWith("${name}_v")
                    )
            }?.forEach { it.delete() }
            val tmp = File(cacheDir, "${cacheFile.name}.tmp")
            tmp.writeBytes(compiledBytes)
            if (!tmp.renameTo(cacheFile)) {
                cacheFile.writeBytes(compiledBytes)
                tmp.delete()
            }
            val _ = enforceCacheBudget(cacheDir, maxCacheBytes, protectedFile = cacheFile)
        }
    }

    /** Main-thread Filament material construction from raw `.filamat` bytes. */
    fun buildMaterialFromBytes(engine: Engine, bytes: ByteArray): Material {
        val buf = ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder())
            .put(bytes)
            .also { it.flip() }
        return Material.Builder().payload(buf, buf.remaining()).build(engine)
    }

    private fun compileParsedMaterial(
        parsed: ParsedMatFile,
        targetApi: MaterialBuilder.TargetApi,
    ): ByteArray {
        val builder = MaterialBuilder()
            .platform(MaterialBuilder.Platform.MOBILE)
            .targetApi(targetApi)
            .optimization(MaterialBuilder.Optimization.SIZE)
            .name(parsed.name)
            .shading(mapShading(parsed.shadingModel))
            .reflectionMode(mapReflectionMode(parsed.reflections))
            .blending(mapBlending(parsed.blending))
            .transparencyMode(mapTransparencyMode(parsed.transparency))
            .vertexDomain(mapVertexDomain(parsed.vertexDomain))
            .culling(mapCulling(parsed.culling))
            .doubleSided(parsed.doubleSided)
            .depthCulling(parsed.depthCulling)
            .colorWrite(parsed.colorWrite)
            .flipUV(parsed.flipUV)
            .linearFog(parsed.linearFog)
            .specularAntiAliasing(parsed.specularAntiAliasing)
            .multiBounceAmbientOcclusion(parsed.multiBounceAmbientOcclusion)

        parsed.postLightingBlending?.let { builder.postLightingBlending(mapBlending(it)) }
        parsed.depthWrite?.let { builder.depthWrite(it) }
        parsed.maskThreshold?.let { builder.maskThreshold(it) }
        parsed.specularAntiAliasingVariance?.let { builder.specularAntiAliasingVariance(it) }
        parsed.specularAntiAliasingThreshold?.let { builder.specularAntiAliasingThreshold(it) }
        parsed.specularAmbientOcclusion?.let {
            builder.specularAmbientOcclusion(mapSpecularAmbientOcclusion(it))
        }
        val variantFilterMask = mapVariantFilterMask(parsed.variantFilter)
        if (variantFilterMask != 0) {
            builder.variantFilter(variantFilterMask)
        }

        for (attr in parsed.requires) {
            mapVertexAttribute(attr)?.let { builder.require(it) }
        }
        val varSlots = arrayOf(
            MaterialBuilder.Variable.CUSTOM0,
            MaterialBuilder.Variable.CUSTOM1,
            MaterialBuilder.Variable.CUSTOM2,
            MaterialBuilder.Variable.CUSTOM3,
            MaterialBuilder.Variable.CUSTOM4,
        )
        parsed.variables.forEachIndexed { idx, varName ->
            if (idx < varSlots.size) {
                builder.variable(varSlots[idx], varName)
            }
        }
        for (param in parsed.parameters) {
            applyParameter(builder, param)
        }

        parsed.vertexCode?.let { builder.materialVertex(it) }
        builder.material(parsed.fragmentCode)

        val pkg = builder.build()
        check(pkg.isValid) { "filamat-android produced an invalid MaterialPackage for '${parsed.name}'" }
        val buf = pkg.buffer
        val out = ByteArray(buf.remaining())
        buf.get(out)
        return out
    }

    private fun applyParameter(builder: MaterialBuilder, p: ParsedMatParameter) {
        val precision = when (p.precision?.lowercase()) {
            "low" -> MaterialBuilder.ParameterPrecision.LOW
            "medium" -> MaterialBuilder.ParameterPrecision.MEDIUM
            "high" -> MaterialBuilder.ParameterPrecision.HIGH
            else -> MaterialBuilder.ParameterPrecision.DEFAULT
        }
        val samplerType = mapSamplerType(p.type)
        if (samplerType != null) {
            val fmt = when (p.format?.lowercase()) {
                "int" -> MaterialBuilder.SamplerFormat.INT
                "uint" -> MaterialBuilder.SamplerFormat.UINT
                "shadow" -> MaterialBuilder.SamplerFormat.SHADOW
                else -> MaterialBuilder.SamplerFormat.FLOAT
            }
            builder.samplerParameter(samplerType, fmt, precision, p.name)
            return
        }
        val uniformType = mapUniformType(p.type)
            ?: throw IllegalArgumentException("Unsupported .mat parameter type '${p.type}' for '${p.name}'")
        val arr = p.arraySize
        if (arr != null && arr > 0) {
            builder.uniformParameterArray(uniformType, arr, precision, p.name)
        } else {
            builder.uniformParameter(uniformType, precision, p.name)
        }
    }

    private fun mapShading(raw: String): MaterialBuilder.Shading = when (raw.lowercase()) {
        "unlit" -> MaterialBuilder.Shading.UNLIT
        "subsurface" -> MaterialBuilder.Shading.SUBSURFACE
        "cloth" -> MaterialBuilder.Shading.CLOTH
        "specularglossiness", "specular_glossiness" -> MaterialBuilder.Shading.SPECULAR_GLOSSINESS
        else -> MaterialBuilder.Shading.LIT
    }

    internal fun mapReflectionMode(raw: String): MaterialBuilder.ReflectionMode = when (raw.trim().lowercase()) {
        "screenspace", "screen_space" -> MaterialBuilder.ReflectionMode.SCREEN_SPACE
        else -> MaterialBuilder.ReflectionMode.DEFAULT
    }

    internal fun mapVariantFilterMask(variantFilter: List<String>): Int {
        var mask = 0
        for (raw in variantFilter) {
            mask = mask or when (raw.trim().lowercase()) {
                "directionallighting", "directional_lighting" -> Material.UserVariantFilterBit.DIRECTIONAL_LIGHTING
                "dynamiclighting", "dynamic_lighting" -> Material.UserVariantFilterBit.DYNAMIC_LIGHTING
                "shadowreceiver", "shadow_receiver" -> Material.UserVariantFilterBit.SHADOW_RECEIVER
                "skinning" -> Material.UserVariantFilterBit.SKINNING
                "fog" -> Material.UserVariantFilterBit.FOG
                "vsm" -> Material.UserVariantFilterBit.VSM
                "ssr" -> Material.UserVariantFilterBit.SSR
                "ste", "stereo" -> Material.UserVariantFilterBit.STE
                "motionvectors", "motion_vectors" -> Material.UserVariantFilterBit.MOTION_VECTORS
                "all" -> Material.UserVariantFilterBit.ALL
                else -> 0
            }
        }
        return mask
    }

    internal fun mapBlending(raw: String): MaterialBuilder.BlendingMode = when (raw.lowercase()) {
        "transparent" -> MaterialBuilder.BlendingMode.TRANSPARENT
        "add" -> MaterialBuilder.BlendingMode.ADD
        "masked" -> MaterialBuilder.BlendingMode.MASKED
        "fade" -> MaterialBuilder.BlendingMode.FADE
        "multiply" -> MaterialBuilder.BlendingMode.MULTIPLY
        "screen" -> MaterialBuilder.BlendingMode.SCREEN
        else -> MaterialBuilder.BlendingMode.OPAQUE
    }

    internal fun mapSpecularAmbientOcclusion(raw: String): MaterialBuilder.SpecularAmbientOcclusion = when (raw.trim().lowercase()) {
        "simple" -> MaterialBuilder.SpecularAmbientOcclusion.SIMPLE
        "bentnormals", "bent_normals" -> MaterialBuilder.SpecularAmbientOcclusion.BENT_NORMALS
        else -> MaterialBuilder.SpecularAmbientOcclusion.NONE
    }

    internal fun mapTransparencyMode(raw: String): MaterialBuilder.TransparencyMode = when (raw.lowercase()) {
        "twopassesoneside", "two_passes_one_side" -> MaterialBuilder.TransparencyMode.TWO_PASSES_ONE_SIDE
        "twopassestwosides", "two_passes_two_sides" -> MaterialBuilder.TransparencyMode.TWO_PASSES_TWO_SIDES
        else -> MaterialBuilder.TransparencyMode.DEFAULT
    }

    private fun mapVertexDomain(raw: String): MaterialBuilder.VertexDomain = when (raw.lowercase()) {
        "world" -> MaterialBuilder.VertexDomain.WORLD
        "view" -> MaterialBuilder.VertexDomain.VIEW
        "device" -> MaterialBuilder.VertexDomain.DEVICE
        else -> MaterialBuilder.VertexDomain.OBJECT
    }

    private fun mapCulling(raw: String): MaterialBuilder.CullingMode = when (raw.lowercase()) {
        "none" -> MaterialBuilder.CullingMode.NONE
        "front" -> MaterialBuilder.CullingMode.FRONT
        "frontandback", "front_and_back" -> MaterialBuilder.CullingMode.FRONT_AND_BACK
        else -> MaterialBuilder.CullingMode.BACK
    }

    private fun mapVertexAttribute(raw: String): MaterialBuilder.VertexAttribute? = when (raw.lowercase()) {
        "position" -> MaterialBuilder.VertexAttribute.POSITION
        "tangents" -> MaterialBuilder.VertexAttribute.TANGENTS
        "color" -> MaterialBuilder.VertexAttribute.COLOR
        "uv0" -> MaterialBuilder.VertexAttribute.UV0
        "uv1" -> MaterialBuilder.VertexAttribute.UV1
        "boneindices", "bone_indices" -> MaterialBuilder.VertexAttribute.BONE_INDICES
        "boneweights", "bone_weights" -> MaterialBuilder.VertexAttribute.BONE_WEIGHTS
        "custom0" -> MaterialBuilder.VertexAttribute.CUSTOM0
        "custom1" -> MaterialBuilder.VertexAttribute.CUSTOM1
        else -> null
    }

    private fun mapSamplerType(raw: String): MaterialBuilder.SamplerType? = when (raw.lowercase()) {
        "sampler2d" -> MaterialBuilder.SamplerType.SAMPLER_2D
        "sampler2darray" -> MaterialBuilder.SamplerType.SAMPLER_2D_ARRAY
        "samplercubemap" -> MaterialBuilder.SamplerType.SAMPLER_CUBEMAP
        "samplerexternal" -> MaterialBuilder.SamplerType.SAMPLER_EXTERNAL
        "sampler3d" -> MaterialBuilder.SamplerType.SAMPLER_3D
        "samplercubemaparray" -> MaterialBuilder.SamplerType.SAMPLER_CUBEMAP_ARRAY
        else -> null
    }

    private fun mapUniformType(raw: String): MaterialBuilder.UniformType? = when (raw.lowercase()) {
        "bool" -> MaterialBuilder.UniformType.BOOL
        "bool2" -> MaterialBuilder.UniformType.BOOL2
        "bool3" -> MaterialBuilder.UniformType.BOOL3
        "bool4" -> MaterialBuilder.UniformType.BOOL4
        "float" -> MaterialBuilder.UniformType.FLOAT
        "float2" -> MaterialBuilder.UniformType.FLOAT2
        "float3" -> MaterialBuilder.UniformType.FLOAT3
        "float4" -> MaterialBuilder.UniformType.FLOAT4
        "int" -> MaterialBuilder.UniformType.INT
        "int2" -> MaterialBuilder.UniformType.INT2
        "int3" -> MaterialBuilder.UniformType.INT3
        "int4" -> MaterialBuilder.UniformType.INT4
        "uint" -> MaterialBuilder.UniformType.UINT
        "uint2" -> MaterialBuilder.UniformType.UINT2
        "uint3" -> MaterialBuilder.UniformType.UINT3
        "uint4" -> MaterialBuilder.UniformType.UINT4
        "mat3" -> MaterialBuilder.UniformType.MAT3
        "mat4" -> MaterialBuilder.UniformType.MAT4
        else -> null
    }

    private fun upsertRecord(record: MaterialCompileRecord) {
        _records.update { current ->
            (current.filterNot { it.name == record.name } + record).sortedBy { it.name }
        }
    }

    internal fun clearRecordsForTest() {
        _records.value = emptyList()
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
