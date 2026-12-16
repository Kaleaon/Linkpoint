package app.linkpoint.viewer.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
