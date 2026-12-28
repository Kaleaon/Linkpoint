package app.linkpoint.viewer.world

import android.os.Build
import android.view.Display
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePowerDisplayMonitorTest {

    @Test
    fun `ThermalHeadroomPoller polls with 10s forecast and enforces 10-second rate limit on API 30+`() {
        var nowMs = 1_000L
        val forecastArgs = mutableListOf<Int>()
        val readings = ArrayDeque(listOf(0.5f, 0.8f, 0.95f))

        val poller = ThermalHeadroomPoller(
            sdkInt = Build.VERSION_CODES.R,
            clockMs = { nowMs },
            headroomProvider = { forecastSeconds ->
                forecastArgs += forecastSeconds
                readings.removeFirst()
            },
        )

        // First poll invokes provider with forecastSeconds = 10.
        assertEquals(0.5f, poller.poll()!!, 0.0001f)
        assertEquals(listOf(10), forecastArgs)

        // Repeated calls within 10s return cached reading without invoking provider.
        nowMs += 5_000L
        assertEquals(0.5f, poller.poll()!!, 0.0001f)
        nowMs += 4_999L
        assertEquals(0.5f, poller.poll()!!, 0.0001f)
        assertEquals(1, forecastArgs.size)

        // At >= 10s elapsed, provider is polled again and returns 0.8f.
        nowMs += 1L
        assertEquals(0.8f, poller.poll()!!, 0.0001f)
        assertEquals(listOf(10, 10), forecastArgs)

        // Another 10s later -> returns 0.95f.
        nowMs += 10_000L
        assertEquals(0.95f, poller.poll()!!, 0.0001f)
        assertEquals(listOf(10, 10, 10), forecastArgs)
    }

    @Test
    fun `ThermalHeadroomPoller ignores NaN, negative, infinite, and throwing provider results`() {
        var nowMs = 0L
        var nextResult: Float? = Float.NaN
        var shouldThrow = false

        val poller = ThermalHeadroomPoller(
            sdkInt = Build.VERSION_CODES.R,
            clockMs = { nowMs },
            headroomProvider = {
                if (shouldThrow) error("thermal HAL unavailable")
                nextResult
            },
        )

        // Initial NaN is ignored -> null.
        assertNull(poller.poll())

        // Negative result is ignored -> remains null.
        nowMs += 10_000L
        nextResult = -0.25f
        assertNull(poller.poll())

        // Infinite result is ignored -> remains null.
        nowMs += 10_000L
        nextResult = Float.POSITIVE_INFINITY
        assertNull(poller.poll())

        // Valid reading 0.8f is accepted.
        nowMs += 10_000L
        nextResult = 0.8f
        assertEquals(0.8f, poller.poll()!!, 0.0001f)

        // Subsequent NaN or negative or exception is ignored without corrupting the last valid reading.
        nowMs += 10_000L
        nextResult = Float.NaN
        assertEquals(0.8f, poller.poll()!!, 0.0001f)

        nowMs += 10_000L
        nextResult = -1.0f
        assertEquals(0.8f, poller.poll()!!, 0.0001f)

        nowMs += 10_000L
        shouldThrow = true
        assertEquals(0.8f, poller.poll()!!, 0.0001f)
    }

    @Test
    fun `ThermalHeadroomPoller is a no-op on API 26 to 29`() {
        var providerCalls = 0
        for (api in 26..29) {
            val poller = ThermalHeadroomPoller(
                sdkInt = api,
                clockMs = { 0L },
                headroomProvider = {
                    providerCalls++
                    0.85f
                },
            )
            assertNull(poller.poll())
        }
        assertEquals(0, providerCalls)
    }

    @Test
    fun `GameModeBridge guards GameManager getGameMode behind API 31 and maps all platform modes`() {
        var providerCalls = 0
        for (api in 29..30) {
            val bridge = GameModeBridge(
                sdkInt = api,
                platformModeProvider = {
                    providerCalls++
                    AndroidGameMode.PLATFORM_MODE_PERFORMANCE
                },
                platformStateReporter = { _, _ -> },
            )
            assertEquals(AndroidGameMode.UNSUPPORTED, bridge.queryGameMode())
        }
        assertEquals(0, providerCalls)

        var platformMode = AndroidGameMode.PLATFORM_MODE_STANDARD
        val bridgeApi31 = GameModeBridge(
            sdkInt = Build.VERSION_CODES.S,
            platformModeProvider = { platformMode },
            platformStateReporter = { _, _ -> },
        )
        assertEquals(AndroidGameMode.STANDARD, bridgeApi31.queryGameMode())

        platformMode = AndroidGameMode.PLATFORM_MODE_BATTERY
        assertEquals(AndroidGameMode.BATTERY, bridgeApi31.queryGameMode())

        platformMode = AndroidGameMode.PLATFORM_MODE_PERFORMANCE
        assertEquals(AndroidGameMode.PERFORMANCE, bridgeApi31.queryGameMode())

        platformMode = AndroidGameMode.PLATFORM_MODE_CUSTOM
        assertEquals(AndroidGameMode.CUSTOM, bridgeApi31.queryGameMode())
    }

    @Test
    fun `GameModeBridge guards GameState reporting behind API 33 and deduplicates unchanged transitions`() {
        val reported = mutableListOf<Pair<Boolean, Boolean>>()
        val bridgeApi32 = GameModeBridge(
            sdkInt = Build.VERSION_CODES.S_V2,
            platformModeProvider = { AndroidGameMode.PLATFORM_MODE_STANDARD },
            platformStateReporter = { loading, interactive -> reported += loading to interactive },
        )
        assertEquals(false, bridgeApi32.reportGameState(isLoading = true, interactive = false))
        assertEquals(0, reported.size)

        val bridgeApi33 = GameModeBridge(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            platformModeProvider = { AndroidGameMode.PLATFORM_MODE_PERFORMANCE },
            platformStateReporter = { loading, interactive -> reported += loading to interactive },
        )
        // Login / teleport loading -> dispatched once
        assertEquals(true, bridgeApi33.reportGameState(isLoading = true, interactive = false))
        assertEquals(false, bridgeApi33.reportGameState(isLoading = true, interactive = false))
        // Interactive connected -> dispatched once
        assertEquals(true, bridgeApi33.reportGameState(isLoading = false, interactive = true))
        assertEquals(false, bridgeApi33.reportGameState(isLoading = false, interactive = true))
        assertEquals(listOf(true to false, false to true), reported)
    }

    @Test
    fun `PresentationDisplayTracker emits hot-plug add, change, and remove transitions while filtering default and invalid displays`() {
        var connected = mutableListOf(
            ExternalPresentationDisplay(
                displayId = Display.DEFAULT_DISPLAY,
                name = "Built-in Screen",
                widthPx = 1080,
                heightPx = 2400,
                refreshRateHz = 120f,
                isValid = true,
            ),
            ExternalPresentationDisplay(
                displayId = 9,
                name = "Stale Display",
                widthPx = 1920,
                heightPx = 1080,
                refreshRateHz = 60f,
                isValid = false,
            ),
        )
        val tracker = PresentationDisplayTracker(queryPresentationDisplays = { connected.toList() })
        assertTrue("Default and invalid displays must be filtered out", tracker.displays.value.isEmpty())

        // Hot-plug USB-C monitor (displayId = 2)
        val monitor = ExternalPresentationDisplay(
            displayId = 2,
            name = "USB-C Monitor",
            widthPx = 1920,
            heightPx = 1080,
            refreshRateHz = 60f,
        )
        connected.add(monitor)
        tracker.onDisplayAdded(2)
        assertEquals(listOf(monitor), tracker.displays.value)

        // Display mode change updates resolution & refresh rate
        val monitor4k = monitor.copy(widthPx = 3840, heightPx = 2160, refreshRateHz = 120f)
        connected = mutableListOf(monitor4k)
        tracker.onDisplayChanged(2)
        assertEquals(listOf(monitor4k), tracker.displays.value)
        assertEquals("3840×2160", tracker.displays.value.single().resolutionLabel)

        // Default display callbacks do not drop active presentation displays
        tracker.onDisplayChanged(Display.DEFAULT_DISPLAY)
        assertEquals(listOf(monitor4k), tracker.displays.value)

        // Hot-unplug clears presentation display list
        connected.clear()
        tracker.onDisplayRemoved(2)
        assertTrue(tracker.displays.value.isEmpty())
    }
}
