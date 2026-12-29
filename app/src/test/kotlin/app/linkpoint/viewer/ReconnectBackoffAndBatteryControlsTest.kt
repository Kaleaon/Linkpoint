package app.linkpoint.viewer

import android.content.SharedPreferences
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.BatteryComplianceState
import app.linkpoint.viewer.ui.BatterySettingsLaunchOutcome
import app.linkpoint.viewer.ui.classifyBatteryComplianceState
import app.linkpoint.viewer.ui.launchBatterySettingsWithFallback
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Unit tests for bounded exponential reconnect backoff with connectivity wake,
 * runtime Wi-Fi lock preference observation, manifest WAKE_LOCK removal, and
 * battery-optimization settings contract.
 */
class ReconnectBackoffAndBatteryControlsTest {

    @Test
    fun computeDelayMsDoublesUpToCapWithSymmetricJitterAndSpansOverFiveMinutes() {
        val expectedNominal = listOf(
            3_000L, 6_000L, 12_000L, 24_000L, 48_000L,
            60_000L, 60_000L, 60_000L, 60_000L, 60_000L,
        )
        assertEquals(ReconnectBackoff.MAX_ATTEMPTS, expectedNominal.size)

        var totalMinMs = 0L
        var totalMaxMs = 0L
        for (attempt in 0 until ReconnectBackoff.MAX_ATTEMPTS) {
            val nominal = ReconnectBackoff.computeDelayMs(attempt, randomUnit = 0.5)
            val min = ReconnectBackoff.computeDelayMs(attempt, randomUnit = 0.0)
            val max = ReconnectBackoff.computeDelayMs(attempt, randomUnit = 1.0)
            assertEquals("Nominal delay mismatch for attempt $attempt", expectedNominal[attempt], nominal)
            assertEquals("Min jitter mismatch for attempt $attempt", (expectedNominal[attempt] * 0.8).toLong(), min)
            assertEquals("Max jitter mismatch for attempt $attempt", (expectedNominal[attempt] * 1.2).toLong(), max)
            totalMinMs += min
            totalMaxMs += max

            repeat(20) {
                val sample = ReconnectBackoff.computeDelayMs(attempt)
                assertTrue(
                    "Sample $sample out of [$min, $max] for attempt $attempt",
                    sample in min..max,
                )
            }
        }
        assertTrue(
            "Even minimum-jitter total reconnect span ($totalMinMs ms) must exceed 5 minutes",
            totalMinMs >= 300_000L,
        )
        assertTrue("Max total span ($totalMaxMs ms) should stay bounded", totalMaxMs <= 500_000L)
    }

    @Test
    fun awaitBackoffOrWakeReturnsImmediatelyOnNetworkGenerationIncrement() = runBlocking {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val wakeSignal = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val startMs = System.currentTimeMillis()
        val triggerJob = launch {
            delay(50L)
            monitor.notifyNetworkHandover()
        }
        val woken = ReconnectBackoff.awaitBackoffOrWake(
            delayMs = 30_000L,
            networkMonitor = monitor,
            wakeSignal = wakeSignal,
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        triggerJob.join()
        assertTrue("Expected backoff to wake early on network handover", woken)
        assertTrue("Expected wake within 2s, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun awaitBackoffOrWakeReturnsImmediatelyOnExplicitWakeSignal() = runBlocking {
        val monitor = BasicNetworkMonitor(initialOnline = false)
        val wakeSignal = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val startMs = System.currentTimeMillis()
        val triggerJob = launch {
            delay(50L)
            wakeSignal.tryEmit(Unit)
        }
        val woken = ReconnectBackoff.awaitBackoffOrWake(
            delayMs = 30_000L,
            networkMonitor = monitor,
            wakeSignal = wakeSignal,
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        triggerJob.join()
        assertTrue("Expected backoff to wake early on wakeSignal", woken)
        assertTrue("Expected wake within 2s, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun awaitBackoffOrWakeReturnsFalseWhenDelayElapsesNormally() = runBlocking {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val wakeSignal = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val woken = ReconnectBackoff.awaitBackoffOrWake(
            delayMs = 40L,
            networkMonitor = monitor,
            wakeSignal = wakeSignal,
        )
        assertFalse("Expected normal timeout to return false", woken)
    }

    @Test
    fun wifiLockControllerAcquiresReleasesAndReacquiresOnKeepWifiOnToggle() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)
        assertTrue("keepWifiOn defaults to true", prefs.keepWifiOn)

        var acquireCount = 0
        var releaseCount = 0
        val controller = WifiLockController(
            isKeepWifiOn = { prefs.keepWifiOn },
            registerListener = { prefs.registerOnSharedPreferenceChangeListener(it) },
            unregisterListener = { prefs.unregisterOnSharedPreferenceChangeListener(it) },
            acquireLock = {
                object : WifiLockHandle {
                    override var isHeld: Boolean = false
                        private set

                    override fun acquire() {
                        if (!isHeld) {
                            isHeld = true
                            acquireCount++
                        }
                    }

                    override fun release() {
                        if (isHeld) {
                            isHeld = false
                            releaseCount++
                        }
                    }
                }
            },
        )

        // Service starts while connected -> acquires lock.
        controller.start()
        assertTrue(controller.isLockHeld)
        assertEquals(1, acquireCount)
        assertEquals(0, releaseCount)

        // Toggling keepWifiOn off releases lock immediately at runtime without stopping service.
        prefs.keepWifiOn = false
        assertFalse(controller.isLockHeld)
        assertEquals(1, acquireCount)
        assertEquals(1, releaseCount)

        // Toggling keepWifiOn back on reacquires lock immediately.
        prefs.keepWifiOn = true
        assertTrue(controller.isLockHeld)
        assertEquals(2, acquireCount)
        assertEquals(1, releaseCount)

        // Unrelated preference change does not churn lock.
        prefs.autoReconnect = false
        assertTrue(controller.isLockHeld)
        assertEquals(2, acquireCount)
        assertEquals(1, releaseCount)

        // Service destroy unregisters listener and releases lock safely.
        controller.stop()
        assertFalse(controller.isLockHeld)
        assertEquals(2, releaseCount)
        assertEquals(0, sp.listenerCount)

        // Subsequent preference toggles after destroy do not reacquire.
        prefs.keepWifiOn = false
        prefs.keepWifiOn = true
        assertFalse(controller.isLockHeld)
        assertEquals(2, acquireCount)
    }

    @Test
    fun manifestAndSettingsComplyWithBatteryAndPlayPolicyGuardrails() {
        val rootDir = listOf(File("."), File("..")).first {
            File(it, "app/src/main/AndroidManifest.xml").exists()
        }
        val manifest = File(rootDir, "app/src/main/AndroidManifest.xml").readText()
        assertFalse(
            "AndroidManifest.xml must not declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            manifest.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        )

        val settingsSrc = File(
            rootDir,
            "app/src/main/kotlin/app/linkpoint/viewer/ui/NotificationsAndConnectionSettingsSection.kt",
        ).readText()
        assertTrue(settingsSrc.contains("host.keepWifiOn"))
        assertTrue(settingsSrc.contains("host.setKeepWifiOn"))
        assertTrue(settingsSrc.contains("settings_keep_wifi_on_toggle"))
        assertTrue(settingsSrc.contains("isIgnoringBatteryOptimizations"))
        assertTrue(settingsSrc.contains("ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS"))
        assertTrue(settingsSrc.contains("Lifecycle.Event.ON_RESUME"))
        assertTrue(settingsSrc.contains("settings_battery_optimization_row"))
        assertFalse(
            "Must not launch ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (Google Play policy)",
            settingsSrc.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        )

        val graphicsSrc = File(
            rootDir,
            "app/src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt",
        ).readText()
        assertFalse(
            "GraphicsSettingsSection must not contain Wi-Fi keep-awake toggle",
            graphicsSrc.contains("settings_keep_wifi_on_toggle"),
        )
        assertFalse(
            "GraphicsSettingsSection must not contain battery optimization row",
            graphicsSrc.contains("settings_battery_optimization_row"),
        )
    }

    @Test
    fun classifyBatteryComplianceStateMapsAllThreeStatesWithCorrectPrecedence() {
        assertEquals(
            BatteryComplianceState.UNRESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = true,
                isBackgroundRestricted = false,
            ),
        )
        assertEquals(
            BatteryComplianceState.UNRESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = true,
                isBackgroundRestricted = true,
            ),
        )
        assertEquals(
            BatteryComplianceState.OPTIMIZED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = false,
                isBackgroundRestricted = false,
            ),
        )
        assertEquals(
            BatteryComplianceState.RESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = false,
                isBackgroundRestricted = true,
            ),
        )
        assertEquals(
            BatteryComplianceState.RESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = false,
                isBackgroundRestricted = false,
                isStandbyBucketRestricted = true,
            ),
        )
        assertEquals(
            BatteryComplianceState.UNRESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = true,
                isBackgroundRestricted = false,
                isStandbyBucketRestricted = true,
            ),
        )
        assertEquals(
            BatteryComplianceState.UNRESTRICTED,
            classifyBatteryComplianceState(
                isIgnoringBatteryOptimizations = true,
                isBackgroundRestricted = true,
                isStandbyBucketRestricted = true,
            ),
        )
    }

    @Test
    fun launchBatterySettingsWithFallbackCoversPrimaryFallbackThrowAndUnavailablePaths() {
        var primaryStarts = 0
        var fallbackStarts = 0

        // Primary resolves and launches cleanly -> no fallback needed.
        assertEquals(
            BatterySettingsLaunchOutcome.OPENED_BATTERY_OPTIMIZATION_LIST,
            launchBatterySettingsWithFallback(
                resolvePrimary = { true },
                startPrimary = { primaryStarts++ },
                resolveFallback = { true },
                startFallback = { fallbackStarts++ },
            ),
        )
        assertEquals(1, primaryStarts)
        assertEquals(0, fallbackStarts)

        // Primary unresolved on OEM firmware -> falls back to package-scoped App Info.
        assertEquals(
            BatterySettingsLaunchOutcome.OPENED_APP_DETAILS_FALLBACK,
            launchBatterySettingsWithFallback(
                resolvePrimary = { false },
                startPrimary = { primaryStarts++ },
                resolveFallback = { true },
                startFallback = { fallbackStarts++ },
            ),
        )
        assertEquals(1, primaryStarts)
        assertEquals(1, fallbackStarts)

        // Primary resolves but throws on launch -> falls back to package-scoped App Info.
        assertEquals(
            BatterySettingsLaunchOutcome.OPENED_APP_DETAILS_FALLBACK,
            launchBatterySettingsWithFallback(
                resolvePrimary = { true },
                startPrimary = { throw SecurityException("OEM blocked global battery list") },
                resolveFallback = { true },
                startFallback = { fallbackStarts++ },
            ),
        )
        assertEquals(2, fallbackStarts)

        // Neither settings activity resolves -> returns UNAVAILABLE so UI shows manual notice.
        assertEquals(
            BatterySettingsLaunchOutcome.UNAVAILABLE,
            launchBatterySettingsWithFallback(
                resolvePrimary = { false },
                startPrimary = { primaryStarts++ },
                resolveFallback = { false },
                startFallback = { fallbackStarts++ },
            ),
        )
        assertEquals(1, primaryStarts)
        assertEquals(2, fallbackStarts)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

        val listenerCount: Int get() = listeners.size

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                val changedKeys = LinkedHashSet<String>()
                if (clearAll) {
                    changedKeys += data.keys
                    data.clear()
                }
                for (k in removals) {
                    if (data.remove(k) != null) changedKeys += k
                }
                for ((k, v) in pending) {
                    val prev = data[k]
                    if (v == null) {
                        if (data.remove(k) != null) changedKeys += k
                    } else if (prev != v) {
                        data[k] = v
                        changedKeys += k
                    }
                }
                for (k in changedKeys) {
                    for (listener in listeners) {
                        listener.onSharedPreferenceChanged(this@InMemorySharedPreferences, k)
                    }
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners += listener
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners -= listener
        }
    }
}
