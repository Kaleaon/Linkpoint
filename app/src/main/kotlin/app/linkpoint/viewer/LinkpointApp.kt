package app.linkpoint.viewer

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Build
import app.linkpoint.core.DeviceHardwareProfile
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.classifyDeviceTier
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.world.DeviceCapabilityProbe
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.NativeJ2kDecoder
import java.io.File
import java.util.Locale

/**
 * Three-tier Android memory pressure model mapped from `ComponentCallbacks2.onTrimMemory`
 * and `onLowMemory`. Defined in `core` so [app.linkpoint.core.ViewerSession] and app caches
 * share a single trim signal.
 */
typealias MemoryTrimTier = app.linkpoint.core.MemoryTrimTier

/**
 * Pure-Kotlin mapping from Android's `ComponentCallbacks2.onTrimMemory` level to [MemoryTrimTier].
 * Numeric literals 5/10/15 cover foreground `TRIM_MEMORY_RUNNING_MODERATE/LOW/CRITICAL` on API < 34
 * without referencing deprecated constants; `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_BACKGROUND` handle API 34+.
 * On [DeviceTier.CONSTRAINED] devices, `TRIM_MEMORY_UI_HIDDEN` escalates to [MemoryTrimTier.AGGRESSIVE]
 * while preserving [MemoryTrimTier.NORMAL] on [DeviceTier.STANDARD] and [DeviceTier.HIGH_END] tiers.
 */
internal fun mapTrimMemoryLevel(
    level: Int,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): MemoryTrimTier? = when {
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == 15 -> MemoryTrimTier.AGGRESSIVE

    level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
        if (deviceTier == DeviceTier.CONSTRAINED) MemoryTrimTier.AGGRESSIVE else MemoryTrimTier.NORMAL
    }

    level == 10 -> MemoryTrimTier.NORMAL

    level == 5 -> MemoryTrimTier.MODERATE

    else -> null
}

open class LinkpointApp : Application() {
    lateinit var bugReporter: AutoBugReporter
        private set

    private val hostLock = Any()

    @Volatile
    private var _host: ViewerHost? = null

    private lateinit var appPrefs: Prefs

    /**
     * Non-initializing accessor for opportunistic background callers (widgets, Quick Settings tiles,
     * broadcast receivers, locale refresh) so they never force heavy 3D viewer initialization.
     */
    val hostOrNull: ViewerHost?
        get() = _host

    /**
     * Thread-safe lazily initialized [ViewerHost]. First access loads [NativeJ2kDecoder],
     * constructs [ViewerHost], and installs the Coil image loader exactly once.
     */
    val host: ViewerHost
        get() = _host ?: ensureHostInitialized()

    @Volatile
    internal var lastObservedLocaleTag: String? = null
        private set

    @Volatile
    var deviceHardwareProfile: DeviceHardwareProfile = DeviceHardwareProfile()
        private set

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
        deviceHardwareProfile = hardwareProfile
        deviceTier = resolvedTier
        deviceTierDefaults = tierDefaults
        val prefs = Prefs(this, tierDefaults)
        appPrefs = prefs
        val initialLocaleTag = AppLocaleController.readInitialTag(this, prefs)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && initialLocaleTag.isNotEmpty()) {
            Locale.setDefault(AppLanguages.toLocale(initialLocaleTag))
        }
        // Install automatic crash/ANR/error capture before native graphics initialization.
        bugReporter = AutoBugReporter(this, prefs)
        // Only run the bounded blocking flush if a previous launch recorded a pre-UI
        // startup crash marker (issue #577); normal cold starts perform zero synchronous
        // disk scans or thread joins on the main thread.
        if (File(filesDir, "bug_reports/${AutoBugReporter.PRE_UI_CRASH_MARKER_NAME}").exists()) {
            bugReporter.flushPendingReportsBlocking()
        }
        NativeGraphicsLoader.registerAppInitializer { initNativeGraphics() }
        lastObservedLocaleTag = LocalizedContextProvider.activeLocaleTag(this)
    }

    private fun ensureHostInitialized(): ViewerHost = synchronized(hostLock) {
        _host?.let { return it }
        val prefs = if (::appPrefs.isInitialized) appPrefs else Prefs(this, deviceTierDefaults)
        val _ = installNativeJ2kDecoder()
        val created = try {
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
            created.streamingCache.installCoilImageLoader()
        } catch (t: Throwable) {
            val _ = bugReporter.captureException(
                throwable = t,
                title = "Coil image loader init failed",
            )
        }
        onHostCreated(created)
        _host = created
        created
    }

    /**
     * Hook invoked immediately after [ViewerHost] is created in [ensureHostInitialized].
     * Overridable in tests to configure test-specific dispatchers without changing production defaults.
     */
    protected open fun onHostCreated(host: ViewerHost) {}

    /**
     * Installs native JPEG 2000 decoding (`liblinkpoint_j2k.so`) on first [ViewerHost] creation.
     * Overridable in tests to verify lazy initialization without loading native libraries.
     */
    protected open fun installNativeJ2kDecoder(): Boolean = NativeJ2kDecoder.installIfAvailable()

    /**
     * Probes hardware RAM, heap class, and performance class once during startup.
     * Overridable in tests to verify tier-dependent initialization without mutating host JVM heap.
     */
    protected open fun probeDeviceHardwareProfile(): DeviceHardwareProfile = DeviceCapabilityProbe.probeHardwareProfile(this)

    internal fun updateRuntimeDeviceTier(
        profile: DeviceHardwareProfile,
        tier: DeviceTier,
    ) {
        deviceHardwareProfile = profile
        deviceTier = tier
        deviceTierDefaults = DeviceTierDefaults.forTier(tier)
    }

    /**
     * Loads native Filament library on first 3D entry (invoked lazily via [NativeGraphicsLoader]).
     * `filamat-android` (`MobileMaterialCompiler.ensureInitialized()`) remains separately lazy and
     * runs only when runtime `.mat` compilation occurs.
     * Overridden as a no-op by Robolectric JVM tests where Android `.so` libraries are absent.
     */
    protected open fun initNativeGraphics() {
        val filamentError = NativeGraphicsLoader.initializeFilament(
            initFilament = { com.google.android.filament.Filament.init() },
            onFilamentFailure = { error ->
                val _ = bugReporter.captureException(
                    throwable = error,
                    severity = BugReportSeverity.RENDERER_ERROR,
                    title = "Filament native init failed",
                    syncToDisk = true,
                )
                bugReporter.markPreUiCrash()
            },
        )
        isFilamentInitialized = filamentError == null
        filamentInitError = filamentError
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val syncedTag = AppLocaleController.syncFromPlatform(this, Prefs(this))
        hostOrNull?.syncAppLanguageTagFromPlatform(syncedTag)
        val refreshContext = if (!newConfig.locales.isEmpty && newConfig.locales != resources.configuration.locales) {
            createConfigurationContext(newConfig)
        } else {
            this
        }
        val currentTag = LocalizedContextProvider.activeLocaleTag(refreshContext)
        val pendingRefresh = AppLocaleController.consumePendingConfigRefresh()
        if (pendingRefresh || currentTag != lastObservedLocaleTag) {
            lastObservedLocaleTag = currentTag
            LocaleRefreshCoordinator.refresh(refreshContext)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val initializedHost = hostOrNull ?: return
        val tier = mapTrimMemoryLevel(level, deviceTier) ?: return
        initializedHost.trimMemory(tier)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        val initializedHost = hostOrNull ?: return
        initializedHost.trimMemory(MemoryTrimTier.AGGRESSIVE)
    }
}
