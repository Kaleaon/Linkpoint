package app.linkpoint.viewer

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TestNetwork
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.IdentityHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundReturnReconnectRecoveryTest {

    private class FakeConnectivityAccess(
        var activeNetworkValue: Network? = null,
        var capabilitiesByHandle: MutableMap<Long, NetworkCapabilities?> = mutableMapOf(),
    ) : AndroidConnectivityObserver.ConnectivityAccess {
        var activeNetworkCalls = 0

        override fun registerDefaultNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

        override fun activeNetwork(): Network? {
            activeNetworkCalls++
            return activeNetworkValue
        }

        override fun getNetworkCapabilities(network: Network): NetworkCapabilities? = capabilitiesByHandle[network.networkHandle]
    }

    private fun newCapabilityRegistry(): Pair<
        IdentityHashMap<NetworkCapabilities, Set<Int>>,
        (NetworkCapabilities, Int) -> Boolean,
        > {
        val registry = IdentityHashMap<NetworkCapabilities, Set<Int>>()
        val reader: (NetworkCapabilities, Int) -> Boolean = { caps, cap ->
            registry[caps]?.contains(cap) == true
        }
        return registry to reader
    }

    private fun capsWith(
        registry: IdentityHashMap<NetworkCapabilities, Set<Int>>,
        vararg capabilities: Int,
    ): NetworkCapabilities {
        val caps = NetworkCapabilities()
        registry[caps] = capabilities.toSet()
        return caps
    }

    @Test
    fun foregroundReturnRefreshesConnectivityBeforeWakingScheduledBackoffWhenDisconnectedAndReconnecting() {
        val calls = mutableListOf<String>()

        resumeConnectivityAndReconnectOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            autoReconnectActive = true,
            refreshConnectivity = { calls += "refreshNow" },
            wakeScheduledBackoff = { calls += "wakeScheduledBackoff" },
        )

        assertEquals(listOf("refreshNow", "wakeScheduledBackoff"), calls)
    }

    @Test
    fun foregroundReturnRefreshesOnlyConnectivityWhenConnectedAndAutoReconnectInactive() {
        val calls = mutableListOf<String>()

        resumeConnectivityAndReconnectOnForegroundReturn(
            connectionState = ConnectionState.CONNECTED,
            autoReconnectActive = false,
            refreshConnectivity = { calls += "refreshNow" },
            wakeScheduledBackoff = { calls += "wakeScheduledBackoff" },
        )

        assertEquals(listOf("refreshNow"), calls)
    }

    @Test
    fun foregroundReturnDoesNothingWhenLoggedOutAndIdle() {
        val calls = mutableListOf<String>()

        resumeConnectivityAndReconnectOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            autoReconnectActive = false,
            refreshConnectivity = { calls += "refreshNow" },
            wakeScheduledBackoff = { calls += "wakeScheduledBackoff" },
        )
        val reconciled = reconcileForegroundServiceOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            serviceRunning = false,
            loginInProgress = false,
            autoReconnectState = AutoReconnectState.Idle,
            onStartService = { calls += "startService:$it" },
            onSync = { calls += "sync:$it" },
        )

        assertFalse(reconciled)
        assertTrue("Logged-out foreground return must not refresh, wake, or start service", calls.isEmpty())
    }

    @Test
    fun waitingForNetworkWithStaleOfflineStateResumesAfterForegroundReturnRefreshReportsOnline() = runTest {
        val (registry, reader) = newCapabilityRegistry()
        val wifi = TestNetwork(2001L)
        val validatedCaps = capsWith(
            registry,
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        val access = FakeConnectivityAccess(
            activeNetworkValue = wifi,
            capabilitiesByHandle = mutableMapOf(wifi.networkHandle to validatedCaps),
        )
        // Simulate stale offline state because Doze suppressed NetworkCallback delivery.
        val monitor = BasicNetworkMonitor(initialOnline = false)
        val observer = AndroidConnectivityObserver(
            connectivityAccess = access,
            networkMonitor = monitor,
            registrar = null,
            capabilityReader = reader,
        )
        val attempts = mutableListOf<Int>()
        val controller = AutoReconnectController(
            scope = this,
            networkMonitor = monitor,
            maxAttempts = 5,
            baseDelayMs = 2_000L,
            maxDelayMs = 30_000L,
        )

        assertTrue(
            controller.start(
                shouldContinue = { true },
                attemptReconnect = { attempt ->
                    val _ = attempts.add(attempt)
                    ReconnectAttemptResult.CONNECTED
                },
            ),
        )
        runCurrent()
        assertEquals(AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 5), controller.state.value)
        assertTrue(controller.isActive)

        // Foreground return polls ConnectivityManager via refreshNow() and updates NetworkMonitor.
        resumeConnectivityAndReconnectOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            autoReconnectActive = controller.isActive,
            refreshConnectivity = { observer.refreshNow() },
            wakeScheduledBackoff = { controller.wakeScheduledBackoff() },
        )
        runCurrent()

        assertEquals(1, access.activeNetworkCalls)
        assertTrue(monitor.isOnline.value)
        assertFalse(
            "Controller must exit WaitingForNetwork once refreshNow() reports online",
            controller.state.value is AutoReconnectState.WaitingForNetwork,
        )

        advanceTimeBy(2_000L)
        advanceUntilIdle()
        assertEquals(listOf(1), attempts)
        assertEquals(AutoReconnectState.Idle, controller.state.value)
    }

    @Test
    fun scheduledBackoffWakesImmediatelyOnForegroundReturn() = runTest {
        val (registry, reader) = newCapabilityRegistry()
        val wifi = TestNetwork(2002L)
        val validatedCaps = capsWith(
            registry,
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        val access = FakeConnectivityAccess(
            activeNetworkValue = wifi,
            capabilitiesByHandle = mutableMapOf(wifi.networkHandle to validatedCaps),
        )
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val observer = AndroidConnectivityObserver(
            connectivityAccess = access,
            networkMonitor = monitor,
            registrar = null,
            capabilityReader = reader,
        )
        val attempts = mutableListOf<Int>()
        val controller = AutoReconnectController(
            scope = this,
            networkMonitor = monitor,
            maxAttempts = 5,
            baseDelayMs = 30_000L,
            maxDelayMs = 30_000L,
        )

        assertTrue(
            controller.start(
                shouldContinue = { true },
                attemptReconnect = { attempt ->
                    val _ = attempts.add(attempt)
                    ReconnectAttemptResult.CONNECTED
                },
            ),
        )
        runCurrent()
        assertEquals(
            AutoReconnectState.Scheduled(attempt = 1, maxAttempts = 5, delayMs = 30_000L),
            controller.state.value,
        )
        assertTrue(attempts.isEmpty())

        // Returning to foreground refreshes live connectivity and wakes the 30s scheduled backoff immediately.
        resumeConnectivityAndReconnectOnForegroundReturn(
            connectionState = ConnectionState.DISCONNECTED,
            autoReconnectActive = controller.isActive,
            refreshConnectivity = { observer.refreshNow() },
            wakeScheduledBackoff = { controller.wakeScheduledBackoff() },
        )
        runCurrent()

        assertEquals(1, access.activeNetworkCalls)
        assertEquals("Expected immediate reconnect attempt without waiting 30s backoff", listOf(1), attempts)
        assertEquals(AutoReconnectState.Idle, controller.state.value)
    }
}
