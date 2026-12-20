package app.linkpoint.viewer.world

import android.app.GameManager
import android.app.GameState
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Metadata for a connected external Android presentation display (USB-C monitor, HDMI/DP output,
 * or wired display glasses) returned by `DisplayManager.DISPLAY_CATEGORY_PRESENTATION`.
 */
data class ExternalPresentationDisplay(
    val displayId: Int,
    val name: String,
    val widthPx: Int,
    val heightPx: Int,
    val refreshRateHz: Float,
    val isValid: Boolean = true,
) {
    val resolutionLabel: String
        get() = if (widthPx > 0 && heightPx > 0) "$widthPx×$heightPx" else ""
}

/**
 * Pure-Kotlin tracker for connected external presentation displays, injectable for unit testing.
 * Filters out `Display.DEFAULT_DISPLAY` and invalid displays, deduplicates by `displayId`, and
 * emits updated lists on display add/remove/change events.
 */
class PresentationDisplayTracker(
    private val queryPresentationDisplays: () -> List<ExternalPresentationDisplay>,
) {
    private val _displays = MutableStateFlow(sanitizeDisplays(queryPresentationDisplays()))
    val displays: StateFlow<List<ExternalPresentationDisplay>> = _displays.asStateFlow()

    fun refresh(): List<ExternalPresentationDisplay> {
        val next = sanitizeDisplays(runCatching { queryPresentationDisplays() }.getOrDefault(emptyList()))
        if (_displays.value != next) {
            _displays.value = next
        }
        return next
    }

    fun onDisplayAdded(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) return
        val _ = refresh()
    }

    fun onDisplayRemoved(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) return
        val _ = refresh()
    }

    fun onDisplayChanged(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) return
        val _ = refresh()
    }

    companion object {
        internal fun sanitizeDisplays(
            raw: List<ExternalPresentationDisplay>,
        ): List<ExternalPresentationDisplay> = raw
            .asSequence()
            .filter { it.isValid && it.displayId != Display.DEFAULT_DISPLAY }
            .distinctBy { it.displayId }
            .sortedBy { it.displayId }
            .toList()
    }
}

/**
 * Live hardware snapshot of display refresh timing and power/thermal state.
 */
data class DisplayPowerTelemetry(
    val refreshRateHz: Float = AdaptiveVSyncController.DEFAULT_REFRESH_HZ,
    val appVsyncOffsetNanos: Long = 0L,
    val presentationDeadlineNanos: Long = 16_666_666L,
    val powerState: DevicePowerState = DevicePowerState(),
    val isWideColorGamut: Boolean = false,
)

/**
 * Rate-limited poller for Android `PowerManager.getThermalHeadroom(10)` (API 30+).
 *
 * Enforces Android's 10-second minimum polling interval, ignores `NaN`/infinite/negative
 * readings, and no-ops cleanly on API 26–29.
 */
class ThermalHeadroomPoller(
    private val sdkInt: Int,
    private val minIntervalMs: Long = THERMAL_HEADROOM_POLL_INTERVAL_MS,
    private val forecastSeconds: Int = THERMAL_HEADROOM_FORECAST_SECONDS,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val headroomProvider: (forecastSeconds: Int) -> Float?,
) {
    private var lastPollMs: Long = Long.MIN_VALUE
    private var cachedHeadroom: Float? = null

    @Synchronized
    fun poll(): Float? {
        if (sdkInt < Build.VERSION_CODES.R) return null
        val nowMs = clockMs()
        if (lastPollMs != Long.MIN_VALUE && (nowMs - lastPollMs) < minIntervalMs) {
            return cachedHeadroom
        }
        lastPollMs = nowMs
        val raw = runCatching { headroomProvider(forecastSeconds) }.getOrNull()
        val sanitized = DevicePowerState.sanitizeThermalHeadroom(raw)
        if (sanitized != null) {
            cachedHeadroom = sanitized
        }
        return cachedHeadroom
    }

    companion object {
        const val THERMAL_HEADROOM_FORECAST_SECONDS = 10
        const val THERMAL_HEADROOM_POLL_INTERVAL_MS = 10_000L
    }
}

/**
 * API-guarded bridge for Android's [GameManager] (`getGameMode()` on API 31+, `setGameState()`
 * on API 33+) with injectable providers for pure JVM unit testing.
 */
class GameModeBridge(
    private val sdkInt: Int,
    private val platformModeProvider: () -> Int?,
    private val platformStateReporter: (isLoading: Boolean, interactive: Boolean) -> Unit,
) {
    private val stateLock = Any()
    private var lastReportedLoading: Boolean? = null
    private var lastReportedInteractive: Boolean? = null

    fun queryGameMode(): AndroidGameMode {
        if (sdkInt < Build.VERSION_CODES.S) return AndroidGameMode.UNSUPPORTED
        val raw = runCatching { platformModeProvider() }.getOrNull() ?: return AndroidGameMode.UNSUPPORTED
        return AndroidGameMode.fromPlatformMode(raw)
    }

    /**
     * Reports loading/interactive gameplay state to Android's OS performance governor on API 33+.
     * Deduplicates unchanged state transitions to avoid unnecessary Binder IPC calls.
     * Returns `true` if a new state was dispatched to the platform.
     */
    fun reportGameState(
        isLoading: Boolean,
        interactive: Boolean,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
        synchronized(stateLock) {
            if (lastReportedLoading == isLoading && lastReportedInteractive == interactive) {
                return false
            }
            lastReportedLoading = isLoading
            lastReportedInteractive = interactive
        }
        val _ = runCatching { platformStateReporter(isLoading, interactive) }
        return true
    }
}

/**
 * Observes real Android display refresh rate (`DisplayManager`), charging/battery state
 * (`BatteryManager`), OS Battery Saver (`PowerManager.isPowerSaveMode`), thermal status
 * (`PowerManager.currentThermalStatus`, API 29+), proactive thermal headroom forecasting
 * (`PowerManager.getThermalHeadroom(10)`, API 30+), and Android Game Mode (`GameManager`,
 * API 31+ / `GameState`, API 33+) without requiring any extra permissions.
 */
class DevicePowerDisplayMonitor(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val batteryManager = appContext.getSystemService(BatteryManager::class.java)
    private val gameManager: GameManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching { appContext.getSystemService(GameManager::class.java) }.getOrNull()
    } else {
        null
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gameModeBridge = GameModeBridge(
        sdkInt = Build.VERSION.SDK_INT,
        platformModeProvider = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                gameManager?.gameMode
            } else {
                null
            }
        },
        platformStateReporter = { isLoading, interactive ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val stateMode = when {
                    isLoading -> GameState.MODE_CONTENT
                    interactive -> GameState.MODE_GAMEPLAY_INTERRUPTIBLE
                    else -> GameState.MODE_NONE
                }
                gameManager?.setGameState(GameState(isLoading, stateMode))
            }
        },
    )
    private val thermalHeadroomPoller = ThermalHeadroomPoller(
        sdkInt = Build.VERSION.SDK_INT,
        headroomProvider = { forecastSeconds ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                powerManager?.getThermalHeadroom(forecastSeconds)
            } else {
                null
            }
        },
    )

    private val presentationDisplayTracker = PresentationDisplayTracker(
        queryPresentationDisplays = ::queryPresentationDisplays,
    )

    private val _telemetry = MutableStateFlow(readCurrentSnapshot(displayOverride = null, appBatterySaver = false))
    val telemetry: StateFlow<DisplayPowerTelemetry> = _telemetry.asStateFlow()

    /** Live list of connected external presentation displays (USB-C monitors, HDMI, display glasses). */
    val externalDisplays: StateFlow<List<ExternalPresentationDisplay>> = presentationDisplayTracker.displays

    /**
     * Test-only thermal sensor override for GMD emulators where hardware thermal sensors report
     * nominal or `NaN` values.
     */
    data class ThermalSensorOverride(
        val thermalHeadroom: Float? = null,
        val thermalThrottling: Boolean = false,
        val isSevereThermal: Boolean = false,
    )

    @Volatile private var started = false

    @Volatile private var appBatterySaverFlag = false

    @Volatile private var pictureInPictureFlag = false

    @Volatile private var trackedDisplayId: Int = Display.DEFAULT_DISPLAY

    @Volatile private var thermalOverrideForTesting: ThermalSensorOverride? = null

    private val thermalHeadroomPollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            refresh(displayOverride = null)
            val _ = mainHandler.postDelayed(this, ThermalHeadroomPoller.THERMAL_HEADROOM_POLL_INTERVAL_MS)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            presentationDisplayTracker.onDisplayAdded(displayId)
        }

        override fun onDisplayRemoved(displayId: Int) {
            presentationDisplayTracker.onDisplayRemoved(displayId)
        }

        override fun onDisplayChanged(displayId: Int) {
            presentationDisplayTracker.onDisplayChanged(displayId)
            if (displayId == trackedDisplayId) {
                refresh(displayOverride = displayManager?.getDisplay(displayId))
            }
        }
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refresh(displayOverride = null, batteryIntent = if (intent?.action == Intent.ACTION_BATTERY_CHANGED) intent else null)
        }
    }

    private val thermalListener = PowerManager.OnThermalStatusChangedListener {
        refresh(displayOverride = null)
    }

    fun start(display: Display? = null) {
        if (display != null) {
            trackedDisplayId = display.displayId
        }
        if (started) {
            refresh(displayOverride = display)
            return
        }
        started = true
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        val filter = IntentFilter().apply {
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val _ = runCatching {
            ContextCompat.registerReceiver(
                appContext,
                powerReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        val _ = runCatching {
            powerManager?.addThermalStatusListener(appContext.mainExecutor, thermalListener)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            mainHandler.removeCallbacks(thermalHeadroomPollRunnable)
            val _ = mainHandler.postDelayed(
                thermalHeadroomPollRunnable,
                ThermalHeadroomPoller.THERMAL_HEADROOM_POLL_INTERVAL_MS,
            )
        }
        refresh(displayOverride = display)
    }

    fun stop() {
        if (!started) return
        started = false
        mainHandler.removeCallbacks(thermalHeadroomPollRunnable)
        val _ = runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        val _ = runCatching { appContext.unregisterReceiver(powerReceiver) }
        val _ = runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
    }

    fun updateAppBatterySaver(enabled: Boolean) {
        appBatterySaverFlag = enabled
        val cur = _telemetry.value
        if (cur.powerState.appBatterySaver != enabled) {
            _telemetry.value = cur.copy(powerState = cur.powerState.copy(appBatterySaver = enabled))
        }
    }

    fun updatePictureInPictureMode(enabled: Boolean) {
        pictureInPictureFlag = enabled
        val cur = _telemetry.value
        if (cur.powerState.inPictureInPicture != enabled) {
            _telemetry.value = cur.copy(powerState = cur.powerState.copy(inPictureInPicture = enabled))
        }
    }

    fun updateDisplay(display: Display?) {
        if (display != null) {
            trackedDisplayId = display.displayId
            refresh(displayOverride = display)
        }
    }

    /**
     * Test-only hook to inject deterministic thermal headroom and throttling transitions on
     * emulators where hardware thermal sensors report nominal or `NaN` values. Pass `null` to
     * restore live `PowerManager.currentThermalStatus` and `PowerManager.getThermalHeadroom` reads.
     */
    @VisibleForTesting
    fun setThermalOverrideForTesting(override: ThermalSensorOverride?) {
        thermalOverrideForTesting = override
        refresh(displayOverride = null)
    }

    fun refresh(displayOverride: Display? = null, batteryIntent: Intent? = null) {
        _telemetry.value = readCurrentSnapshot(
            displayOverride = displayOverride,
            appBatterySaver = appBatterySaverFlag,
            batteryIntent = batteryIntent,
        )
        val _ = presentationDisplayTracker.refresh()
    }

    /** Explicitly re-query `DisplayManager.DISPLAY_CATEGORY_PRESENTATION` and return connected displays. */
    fun refreshExternalDisplays(): List<ExternalPresentationDisplay> = presentationDisplayTracker.refresh()

    /** Returns the live Android [Display] for an external presentation display ID, or null if detached. */
    fun getPresentationDisplay(displayId: Int): Display? {
        if (displayId == Display.DEFAULT_DISPLAY) return null
        val dm = displayManager ?: return null
        val presentationDisplays = runCatching {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        }.getOrNull().orEmpty()
        return presentationDisplays.firstOrNull { it.displayId == displayId && it.isValid }
            ?: runCatching { dm.getDisplay(displayId) }.getOrNull()?.takeIf { it.isValid && it.displayId != Display.DEFAULT_DISPLAY }
    }

    private fun queryPresentationDisplays(): List<ExternalPresentationDisplay> {
        val dm = displayManager ?: return emptyList()
        val rawDisplays = runCatching {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        }.getOrNull().orEmpty()
        return rawDisplays.mapNotNull { display ->
            runCatching {
                val mode = display.mode
                ExternalPresentationDisplay(
                    displayId = display.displayId,
                    name = display.name?.takeIf { it.isNotBlank() } ?: "Display #${display.displayId}",
                    widthPx = mode?.physicalWidth ?: 0,
                    heightPx = mode?.physicalHeight ?: 0,
                    refreshRateHz = AdaptiveVSyncController.sanitizeRefreshHz(display.refreshRate),
                    isValid = display.isValid,
                )
            }.getOrNull()
        }
    }

    /**
     * Reports loading/interactive state to Android's [GameManager.setGameState] on API 33+ so
     * the OS CPU/GPU governor can boost scene readiness during login, region handover, and teleports.
     */
    fun reportGameState(
        isLoading: Boolean,
        interactive: Boolean,
    ) {
        val _ = gameModeBridge.reportGameState(isLoading = isLoading, interactive = interactive)
    }

    private fun readCurrentSnapshot(
        displayOverride: Display?,
        appBatterySaver: Boolean,
        batteryIntent: Intent? = null,
    ): DisplayPowerTelemetry {
        val display = displayOverride
            ?: displayManager?.getDisplay(trackedDisplayId)
            ?: displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val refreshHz = AdaptiveVSyncController.sanitizeRefreshHz(display?.refreshRate ?: AdaptiveVSyncController.DEFAULT_REFRESH_HZ)
        val vsyncOffsetNs = runCatching { display?.appVsyncOffsetNanos ?: 0L }.getOrDefault(0L)
        val deadlineNs = runCatching {
            display?.presentationDeadlineNanos?.takeIf { it > 0L }
                ?: (1_000_000_000.0 / refreshHz).toLong()
        }.getOrDefault((1_000_000_000.0 / refreshHz).toLong())

        val stickyBattery = batteryIntent ?: runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val status = stickyBattery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = stickyBattery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0

        val level = stickyBattery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = stickyBattery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = when {
            level >= 0 && scale > 0 -> ((level * 100f) / scale).toInt().coerceIn(0, 100)

            else -> runCatching {
                batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            }.getOrNull()?.takeIf { it in 0..100 } ?: 100
        }

        val osPowerSave = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
        val currentThermalStatus = runCatching {
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val sensorOverride = thermalOverrideForTesting
        val osThermalThrottling = sensorOverride?.thermalThrottling
            ?: (currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE)
        val isSevereThermal = sensorOverride?.isSevereThermal
            ?: (currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
        val thermalHeadroom = if (sensorOverride != null) {
            DevicePowerState.sanitizeThermalHeadroom(sensorOverride.thermalHeadroom)
        } else {
            thermalHeadroomPoller.poll()
        }
        val thermalThrottling = osThermalThrottling ||
            (thermalHeadroom != null && thermalHeadroom >= DevicePowerState.THERMAL_HEADROOM_CRITICAL_THRESHOLD)
        val isWideColorGamut = runCatching { display?.isWideColorGamut == true }.getOrDefault(false)
        val gameMode = gameModeBridge.queryGameMode()

        return DisplayPowerTelemetry(
            refreshRateHz = refreshHz,
            appVsyncOffsetNanos = vsyncOffsetNs,
            presentationDeadlineNanos = deadlineNs,
            powerState = DevicePowerState(
                isCharging = isCharging,
                batteryPercent = batteryPct,
                osPowerSaveMode = osPowerSave,
                thermalThrottling = thermalThrottling,
                isSevereThermal = isSevereThermal,
                appBatterySaver = appBatterySaver,
                inPictureInPicture = pictureInPictureFlag,
                thermalHeadroom = thermalHeadroom,
                gameMode = gameMode,
            ),
            isWideColorGamut = isWideColorGamut,
        )
    }
}
