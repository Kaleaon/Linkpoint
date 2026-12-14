package app.linkpoint.viewer

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.classifyDeviceTier
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.FilamentRuntimeState
import app.linkpoint.viewer.world.MobileMaterialCompiler
import java.io.File

internal data class StartupGraphicsResult(
    val filamentInitialized: Boolean,
    val filamentInitError: Throwable?,
    val filamatAttempted: Boolean,
    val filamatInitialized: Boolean,
    val filamatInitError: Throwable?,
)

/**
 * Pure-Kotlin/JVM-testable startup coordinator for native Filament and `filamat-android`
 * initialization. Catches [Throwable] (including [UnsatisfiedLinkError] and [LinkageError])
 * so early JNI/DCL failures cannot kill the process before the UI and crash uploader run.
 * When Filament fails to initialize, `filamat-android` initialization is skipped to avoid
 * a secondary native library load failure.
 */
internal fun initializeStartupGraphics(
    initFilament: () -> Unit,
    initMobileMaterialCompiler: () -> Unit,
    onFilamentFailure: (Throwable) -> Unit,
    onFilamatSkipped: () -> Unit = {},
    onFilamatFailure: (Throwable) -> Unit,
): StartupGraphicsResult {
    val filamentError: Throwable? = try {
        initFilament()
        FilamentRuntimeState.markInitialized()
        null
    } catch (t: Throwable) {
        FilamentRuntimeState.markFailed(t)
        onFilamentFailure(t)
        t
    }
    if (filamentError != null) {
        onFilamatSkipped()
        return StartupGraphicsResult(
            filamentInitialized = false,
            filamentInitError = filamentError,
            filamatAttempted = false,
            filamatInitialized = false,
            filamatInitError = null,
        )
    }
    val filamatError: Throwable? = try {
        initMobileMaterialCompiler()
        null
    } catch (t: Throwable) {
        onFilamatFailure(t)
        t
    }
    return StartupGraphicsResult(
        filamentInitialized = true,
        filamentInitError = null,
        filamatAttempted = true,
        filamatInitialized = filamatError == null,
        filamatInitError = filamatError,
    )
}

/**
 * Three-tier Android memory pressure model mapped from `ComponentCallbacks2.onTrimMemory`
 * and `onLowMemory`.
 */
enum class MemoryTrimTier(
    val gpuTextureBudgetFraction: Double,
    val isAggressive: Boolean,
) {
    /** Early foreground pressure (`TRIM_MEMORY_RUNNING_MODERATE`, level 5): trim GPU textures to 75%. */
    MODERATE(gpuTextureBudgetFraction = 0.75, isAggressive = false),

    /** Moderate pressure (`TRIM_MEMORY_RUNNING_LOW`, level 10, or `TRIM_MEMORY_UI_HIDDEN`): trim to 50%. */
    NORMAL(gpuTextureBudgetFraction = 0.50, isAggressive = false),

    /** Severe or background pressure (`TRIM_MEMORY_RUNNING_CRITICAL`, level 15, `TRIM_MEMORY_BACKGROUND`+, or `onLowMemory`). */
    AGGRESSIVE(gpuTextureBudgetFraction = 0.0, isAggressive = true),
}

/**
 * Pure-Kotlin mapping from Android's `ComponentCallbacks2.onTrimMemory` level to [MemoryTrimTier].
 * Numeric literals 5/10/15 cover foreground `TRIM_MEMORY_RUNNING_MODERATE/LOW/CRITICAL` on API < 34
 * without referencing deprecated constants; `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_BACKGROUND` handle API 34+.
 */
internal fun mapTrimMemoryLevel(level: Int): MemoryTrimTier? = when {
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == 15 -> MemoryTrimTier.AGGRESSIVE
    level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || level == 10 -> MemoryTrimTier.NORMAL
    level == 5 -> MemoryTrimTier.MODERATE
    else -> null
}

open class LinkpointApp : Application() {
    lateinit var bugReporter: AutoBugReporter
        private set
    lateinit var host: ViewerHost
        private set

    @Volatile
    private var lastObservedLocaleTag: String? = null

    @Volatile
    var deviceTier: DeviceTier = DeviceTier.STANDARD
        private set

    @Volatile
    var deviceTierDefaults: DeviceTierDefaults = DeviceTierDefaults.STANDARD
        private set

    @Volatile
    var isFilamentInitialized: Boolean = false
        private set

    @Volatile
    var filamentInitError: Throwable? = null
        private set

    override fun onCreate() {
        super.onCreate()
        val hardwareProfile = probeDeviceHardwareProfile()
        val resolvedTier = classifyDeviceTier(hardwareProfile)
        val tierDefaults = DeviceTierDefaults.forTier(resolvedTier)
        deviceTier = resolvedTier
        deviceTierDefaults = tierDefaults
        val prefs = Prefs(this, tierDefaults)
        // Install automatic crash/ANR/error capture before native graphics initialization.
        bugReporter = AutoBugReporter(this, prefs)
        // Only run the bounded blocking flush if a previous launch recorded a pre-UI
        // startup crash marker (issue #577); normal cold starts perform zero synchronous
        // disk scans or thread joins on the main thread.
        if (File(filesDir, "bug_reports/${AutoBugReporter.PRE_UI_CRASH_MARKER_NAME}").exists()) {
            bugReporter.flushPendingReportsBlocking()
        }
        initNativeGraphics()
        host = try {
            ViewerHost(this, prefs, bugReporter)
        } catch (t: Throwable) {
            // The app cannot run without the host, but persist the failure
            // synchronously first so the next launch's blocking flush can send
            // it even if construction throws on every start (issue #577).
            val _ = bugReporter.captureException(
                throwable = t,
                severity = BugReportSeverity.FATAL_CRASH,
                title = "ViewerHost init failed",
                syncToDisk = true,
            )
            bugReporter.markPreUiCrash()
            throw t
        }
        try {
            host.streamingCache.installCoilImageLoader()
        } catch (t: Throwable) {
            val _ = bugReporter.captureException(
                throwable = t,
                title = "Coil image loader init failed",
            )
        }
        lastObservedLocaleTag = LocalizedContextProvider.activeLocaleTag(this)
    }

    /**
     * Probes hardware RAM, heap class, and performance class once during startup.
     * Overridable in tests to verify tier-dependent initialization without mutating host JVM heap.
     */
    protected open fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceCapabilityProbe.probeHardwareProfile(this)

    /**
     * Loads native Filament and mobile material-compiler libraries.
     * Overridden as a no-op by Robolectric JVM tests where Android `.so` libraries are absent.
     */
    protected open fun initNativeGraphics() {
        val graphicsResult = initializeStartupGraphics(
            initFilament = { com.google.android.filament.Filament.init() },
            initMobileMaterialCompiler = { MobileMaterialCompiler.ensureInitialized() },
            onFilamentFailure = { error ->
                val _ = bugReporter.captureException(
                    throwable = error,
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "Filament native init failed",
                    syncToDisk = true,
                )
                bugReporter.markPreUiCrash()
            },
            onFilamatSkipped = {
                bugReporter.recordBreadcrumb(
                    category = "renderer",
                    message = "Skipped filamat-android init because Filament native init failed",
                )
            },
            onFilamatFailure = { error ->
                val _ = bugReporter.captureException(
                    throwable = error,
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "filamat-android mobile init failed",
                    syncToDisk = true,
                )
                bugReporter.markPreUiCrash()
            },
        )
        isFilamentInitialized = graphicsResult.filamentInitialized
        filamentInitError = graphicsResult.filamentInitError
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val currentTag = LocalizedContextProvider.activeLocaleTag(this)
        if (currentTag != lastObservedLocaleTag) {
            lastObservedLocaleTag = currentTag
            LocaleRefreshCoordinator.refresh(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::host.isInitialized) return
        val tier = mapTrimMemoryLevel(level) ?: return
        host.trimMemory(tier)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!::host.isInitialized) return
        host.trimMemory(MemoryTrimTier.AGGRESSIVE)
    }
}
