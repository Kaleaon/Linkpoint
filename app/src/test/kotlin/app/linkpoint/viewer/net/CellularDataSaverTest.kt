package app.linkpoint.viewer.net

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.METERED_TRAFFIC_BACKGROUND_POLL_INTERVAL_MS
import app.linkpoint.viewer.METERED_TRAFFIC_FOREGROUND_POLL_INTERVAL_MS
import app.linkpoint.viewer.runMeteredTrafficPollingScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularDataSaverTest {

    @Test
    fun `CellularDataSaverPolicy resolves active state across OFF, AUTO_ON_METERED, and ALWAYS_ON`() {
        assertFalse(CellularDataSaverPolicy.isActive(CellularDataSaverMode.OFF, isMeteredNetwork = false))
        assertFalse(CellularDataSaverPolicy.isActive(CellularDataSaverMode.OFF, isMeteredNetwork = true))

        assertFalse(CellularDataSaverPolicy.isActive(CellularDataSaverMode.AUTO_ON_METERED, isMeteredNetwork = false))
        assertTrue(CellularDataSaverPolicy.isActive(CellularDataSaverMode.AUTO_ON_METERED, isMeteredNetwork = true))

        assertTrue(CellularDataSaverPolicy.isActive(CellularDataSaverMode.ALWAYS_ON, isMeteredNetwork = false))
        assertTrue(CellularDataSaverPolicy.isActive(CellularDataSaverMode.ALWAYS_ON, isMeteredNetwork = true))
    }

    @Test
    fun `effectiveMaxTextureDimension clamps to preset when active and restores saved Wi-Fi cap when inactive`() {
        val savedWifiDimension = 1024

        // Metered with BALANCED -> 512px
        assertEquals(
            512,
            CellularDataSaverPolicy.effectiveMaxTextureDimension(
                savedDimension = savedWifiDimension,
                saverActive = true,
                preset = CellularDataSaverPreset.BALANCED,
            ),
        )
        // Metered with STRICT -> 256px
        assertEquals(
            256,
            CellularDataSaverPolicy.effectiveMaxTextureDimension(
                savedDimension = savedWifiDimension,
                saverActive = true,
                preset = CellularDataSaverPreset.STRICT,
            ),
        )
        // Never raises a lower saved Wi-Fi dimension (e.g., 256px stays 256px under BALANCED 512px)
        assertEquals(
            256,
            CellularDataSaverPolicy.effectiveMaxTextureDimension(
                savedDimension = 256,
                saverActive = true,
                preset = CellularDataSaverPreset.BALANCED,
            ),
        )
        // Returning to Wi-Fi restores exact saved Wi-Fi dimension
        assertEquals(
            savedWifiDimension,
            CellularDataSaverPolicy.effectiveMaxTextureDimension(
                savedDimension = savedWifiDimension,
                saverActive = false,
                preset = CellularDataSaverPreset.STRICT,
            ),
        )
    }

    @Test
    fun `effectivePredictivePreloading suspends when saver active and restores saved preference on Wi-Fi`() {
        assertFalse(CellularDataSaverPolicy.effectivePredictivePreloading(savedEnabled = true, saverActive = true))
        assertTrue(CellularDataSaverPolicy.effectivePredictivePreloading(savedEnabled = true, saverActive = false))
        assertFalse(CellularDataSaverPolicy.effectivePredictivePreloading(savedEnabled = false, saverActive = false))
        assertFalse(CellularDataSaverPolicy.effectivePredictivePreloading(savedEnabled = false, saverActive = true))
    }

    @Test
    fun `MeteredSessionTrafficTracker accumulates only metered byte deltas and supports session reset`() {
        var uidTotalBytes: Long? = 10_000_000L
        val tracker = MeteredSessionTrafficTracker(uidBytesProvider = { uidTotalBytes })

        // Baseline on Wi-Fi -> 0 metered bytes
        assertEquals(0L, tracker.sample(isMeteredNow = false))

        // Transfer 5 MB on Wi-Fi -> still 0 metered bytes
        uidTotalBytes = 15_000_000L
        assertEquals(0L, tracker.sample(isMeteredNow = false))

        // Handover to metered cellular at 15 MB baseline -> still 0 until bytes flow while metered
        assertEquals(0L, tracker.sample(isMeteredNow = true))

        // Transfer 2.5 MiB on metered cellular -> counted
        val twoPointFiveMiB = (2.5 * CellularDataSaverPolicy.BYTES_PER_MIB).toLong()
        uidTotalBytes = 15_000_000L + twoPointFiveMiB
        assertEquals(twoPointFiveMiB, tracker.sample(isMeteredNow = true))

        // Switch back to Wi-Fi after another 1 MiB transferred during metered interval -> final metered delta counted
        val oneMiB = CellularDataSaverPolicy.BYTES_PER_MIB
        uidTotalBytes = 15_000_000L + twoPointFiveMiB + oneMiB
        assertEquals(twoPointFiveMiB + oneMiB, tracker.sample(isMeteredNow = false))

        // Transfer 10 MiB on Wi-Fi -> ignored
        uidTotalBytes = 15_000_000L + twoPointFiveMiB + oneMiB + (10L * oneMiB)
        assertEquals(twoPointFiveMiB + oneMiB, tracker.sample(isMeteredNow = false))

        // Budget check: 3.5 MiB < 5 MB budget, >= 3 MB budget
        assertFalse(CellularDataSaverPolicy.isBudgetExceeded(tracker.meteredSessionBytes.value, budgetMb = 5))
        assertTrue(CellularDataSaverPolicy.isBudgetExceeded(tracker.meteredSessionBytes.value, budgetMb = 3))
        assertFalse(CellularDataSaverPolicy.isBudgetExceeded(tracker.meteredSessionBytes.value, budgetMb = 0))

        // Reset clears counter cleanly
        tracker.resetSession(isMeteredNow = true)
        assertEquals(0L, tracker.meteredSessionBytes.value)
    }

    @Test
    fun `MeteredSessionTrafficTracker tolerates UNSUPPORTED null counters without crashing`() {
        val tracker = MeteredSessionTrafficTracker(uidBytesProvider = { null })
        assertEquals(0L, tracker.sample(isMeteredNow = true))
        assertEquals(0L, tracker.sample(isMeteredNow = true))
        tracker.resetSession(isMeteredNow = false)
        assertEquals(0L, tracker.meteredSessionBytes.value)
    }

    @Test
    fun `resolveTrafficPollIntervalMs returns null when unmetered, disconnected, or backgrounded without budget`() {
        // Unmetered -> always null regardless of session, foreground, or budget
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = false,
                isSessionActive = true,
                isForeground = true,
                budgetMb = 250,
            ),
        )
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = false,
                isSessionActive = true,
                isForeground = false,
                budgetMb = 250,
            ),
        )

        // Disconnected -> always null even on metered foreground with budget
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = false,
                isForeground = true,
                budgetMb = 250,
            ),
        )
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = false,
                isForeground = false,
                budgetMb = 250,
            ),
        )

        // Backgrounded with no budget (0 or negative) -> null
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = false,
                budgetMb = 0,
            ),
        )
        assertNull(
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = false,
                budgetMb = -10,
            ),
        )
    }

    @Test
    fun `resolveTrafficPollIntervalMs returns foreground and background intervals when active and metered`() {
        // Active foreground metered session -> foreground interval even when budget is 0
        assertEquals(
            CellularDataSaverPolicy.DEFAULT_FOREGROUND_POLL_INTERVAL_MS,
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = true,
                budgetMb = 0,
            ),
        )
        assertEquals(
            CellularDataSaverPolicy.DEFAULT_FOREGROUND_POLL_INTERVAL_MS,
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = true,
                budgetMb = 500,
            ),
        )

        // Active background metered session with budget > 0 -> background interval
        assertEquals(
            CellularDataSaverPolicy.DEFAULT_BACKGROUND_POLL_INTERVAL_MS,
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = false,
                budgetMb = 100,
            ),
        )

        // Custom interval overrides are respected
        assertEquals(
            10_000L,
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = true,
                budgetMb = 0,
                foregroundIntervalMs = 10_000L,
                backgroundIntervalMs = 45_000L,
            ),
        )
        assertEquals(
            45_000L,
            CellularDataSaverPolicy.resolveTrafficPollIntervalMs(
                isMetered = true,
                isSessionActive = true,
                isForeground = false,
                budgetMb = 100,
                foregroundIntervalMs = 10_000L,
                backgroundIntervalMs = 45_000L,
            ),
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `runMeteredTrafficPollingScheduler gates polling on metered network, active session, foreground, and budget`() = runTest {
        val isMetered = MutableStateFlow(false)
        val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val appInForeground = MutableStateFlow(true)
        val budgetMb = MutableStateFlow(0)
        var samples = 0

        val job = launch {
            runMeteredTrafficPollingScheduler(
                isMetered = isMetered,
                connectionState = connectionState,
                appInForeground = appInForeground,
                budgetMb = budgetMb,
            ) {
                samples++
            }
        }
        runCurrent()

        // 1. Unmetered -> zero samples even after 5 minutes
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(0, samples)

        // 2. Metered but disconnected -> samples once on transition, zero periodic wakeups
        isMetered.value = true
        runCurrent()
        assertEquals(1, samples)
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(1, samples)

        // 3. Connected in foreground on metered network -> immediate transition sample + 15s polling
        connectionState.value = ConnectionState.CONNECTED
        runCurrent()
        assertEquals(2, samples)

        advanceTimeBy(METERED_TRAFFIC_FOREGROUND_POLL_INTERVAL_MS - 1L)
        runCurrent()
        assertEquals(2, samples)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, samples)

        // 4. Backgrounded with no budget -> one final transition sample, then zero periodic wakeups
        appInForeground.value = false
        runCurrent()
        assertEquals(4, samples)

        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(4, samples)

        // 5. Enabling budget while backgrounded -> transition sample + 60s background polling
        budgetMb.value = 100
        runCurrent()
        assertEquals(5, samples)

        advanceTimeBy(METERED_TRAFFIC_BACKGROUND_POLL_INTERVAL_MS - 1L)
        runCurrent()
        assertEquals(5, samples)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(6, samples)

        // 6. Disconnecting while metered -> one final transition sample, then zero periodic wakeups
        connectionState.value = ConnectionState.DISCONNECTED
        runCurrent()
        assertEquals(7, samples)

        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(7, samples)

        job.cancel()
    }
}
