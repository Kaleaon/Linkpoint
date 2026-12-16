package app.linkpoint.viewer

import android.content.BroadcastReceiver
import android.os.Build
import android.os.PowerManager
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DozeExitRecoveryTest {

    @Test
    fun connectivityObserverRegistersDozeReceiverAndTriggersCallbackOnDeepAndLightDozeExit() {
        var deepIdle = false
        var lightIdle = false
        val registeredActions = CopyOnWriteArrayList<List<String>>()
        val unregisterCount = AtomicInteger(0)
        val dozeExitCount = AtomicInteger(0)

        val observer = AndroidConnectivityObserver(
            connectivityAccess = null,
            networkMonitor = BasicNetworkMonitor(initialOnline = true),
            registrar = null,
            dozeStateAccess = object : AndroidConnectivityObserver.DozeStateAccess {
                override fun isDeviceIdleMode(): Boolean = deepIdle
                override fun isDeviceLightIdleMode(): Boolean = lightIdle
            },
            dozeReceiverRegistrar = object : AndroidConnectivityObserver.DozeReceiverRegistrar {
                override fun register(receiver: BroadcastReceiver, actions: List<String>) {
                    registeredActions += actions
                }

                override fun unregister(receiver: BroadcastReceiver) {
                    unregisterCount.incrementAndGet()
                }
            },
            sdkIntProvider = { Build.VERSION_CODES.TIRAMISU },
        )
        observer.onDozeExit = { dozeExitCount.incrementAndGet() }

        observer.start()
        assertTrue(observer.isDozeReceiverRegistered)
        assertEquals(
            listOf(
                listOf(
                    PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED,
                    AndroidConnectivityObserver.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED,
                ),
            ),
            registeredActions,
        )

        // Entering deep or light Doze does NOT trigger recovery.
        deepIdle = true
        observer.onDozeBroadcast(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        lightIdle = true
        observer.onDozeBroadcast(AndroidConnectivityObserver.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
        assertEquals(0, dozeExitCount.get())

        // Exiting deep Doze triggers recovery.
        deepIdle = false
        observer.onDozeBroadcast(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        assertEquals(1, dozeExitCount.get())

        // Exiting light Doze on API 33+ triggers recovery.
        lightIdle = false
        observer.onDozeBroadcast(AndroidConnectivityObserver.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
        assertEquals(2, dozeExitCount.get())

        observer.stop()
        assertFalse(observer.isDozeReceiverRegistered)
        assertEquals(1, unregisterCount.get())
    }

    @Test
    fun connectivityObserverOmitsLightIdleActionBeforeApi33() {
        val registeredActions = CopyOnWriteArrayList<List<String>>()
        val dozeExitCount = AtomicInteger(0)
        val observer = AndroidConnectivityObserver(
            connectivityAccess = null,
            networkMonitor = BasicNetworkMonitor(initialOnline = true),
            registrar = null,
            dozeStateAccess = object : AndroidConnectivityObserver.DozeStateAccess {
                override fun isDeviceIdleMode(): Boolean = false
                override fun isDeviceLightIdleMode(): Boolean = false
            },
            dozeReceiverRegistrar = object : AndroidConnectivityObserver.DozeReceiverRegistrar {
                override fun register(receiver: BroadcastReceiver, actions: List<String>) {
                    registeredActions += actions
                }

                override fun unregister(receiver: BroadcastReceiver) = Unit
            },
            sdkIntProvider = { Build.VERSION_CODES.S },
        )
        observer.onDozeExit = { dozeExitCount.incrementAndGet() }

        observer.start()
        assertEquals(listOf(listOf(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)), registeredActions)

        // Light idle broadcast is ignored on API < 33.
        observer.onDozeBroadcast(AndroidConnectivityObserver.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
        assertEquals(0, dozeExitCount.get())

        observer.onDozeBroadcast(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        assertEquals(1, dozeExitCount.get())
        observer.stop()
    }

    @Test
    fun dozeExitCoordinatorWakesScheduledAutoReconnectAndRunsBoundedWakeLockCircuitProbe(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val acquiredTimeouts = CopyOnWriteArrayList<Long>()
        var wakeHeld = false
        var wakeReleaseCalls = 0
        val fakeWakeLock = object : WakeLockHandle {
            override val isHeld: Boolean get() = wakeHeld
            override fun acquire(timeoutMs: Long) {
                wakeHeld = true
                acquiredTimeouts += timeoutMs
            }

            override fun release() {
                wakeHeld = false
                wakeReleaseCalls++
            }
        }
        val locks = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWakeLock },
            clockMs = { 1_000L },
        )
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val autoReconnect = AutoReconnectController(
            scope = sc,
            networkMonitor = monitor,
            maxAttempts = 3,
            baseDelayMs = 60_000L,
            maxDelayMs = 60_000L,
        )

        var connectionState = ConnectionState.CONNECTED
        val probeStarted = CompletableDeferred<Boolean>()
        val probeRelease = CompletableDeferred<Unit>()
        val probeFinished = CompletableDeferred<Unit>()
        val probeCalls = AtomicInteger(0)

        val coordinator = DozeExitRecoveryCoordinator(
            scope = sc,
            connectionStateProvider = { connectionState },
            wakeAutoReconnect = { autoReconnect.wakeScheduledBackoff() },
            withWakeLock = { reason, timeoutMs, block ->
                locks.withWakeLock(reason, timeoutMs) {
                    block()
                }
            },
            probeSession = {
                probeCalls.incrementAndGet()
                probeStarted.complete(locks.isWakeLockHeld)
                probeRelease.await()
                probeFinished.complete(Unit)
            },
        )

        try {
            // 1. While CONNECTED: Doze exit acquires a bounded wake lock, runs circuit probe, and releases it.
            coordinator.onDozeExited()
            val heldDuringProbe = withTimeout(1_000L) { probeStarted.await() }
            assertTrue("Expected bounded wake lock to be held during Doze-exit circuit probe", heldDuringProbe)
            assertEquals(listOf(DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS), acquiredTimeouts)
            assertTrue(DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS <= PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS)

            probeRelease.complete(Unit)
            withTimeout(1_000L) { probeFinished.await() }
            withTimeout(1_000L) {
                while (locks.isWakeLockHeld) {
                    kotlinx.coroutines.delay(5L)
                }
            }
            assertFalse(locks.isWakeLockHeld)
            assertEquals(1, wakeReleaseCalls)
            assertEquals(1, probeCalls.get())

            // 2. While DISCONNECTED with a 60s scheduled auto-reconnect: Doze exit wakes backoff immediately.
            connectionState = ConnectionState.DISCONNECTED
            val reconnectAttempted = CompletableDeferred<Int>()
            assertTrue(
                autoReconnect.start(
                    shouldContinue = { true },
                    attemptReconnect = { attempt ->
                        reconnectAttempted.complete(attempt)
                        ReconnectAttemptResult.CONNECTED
                    },
                ),
            )
            withTimeout(1_000L) {
                autoReconnect.state.first { it is AutoReconnectState.Scheduled }
            }

            coordinator.onDozeExited()
            assertEquals(1, withTimeout(1_000L) { reconnectAttempted.await() })
            assertEquals("Disconnected Doze exit should not run an extra circuit probe", 1, probeCalls.get())
        } finally {
            autoReconnect.cancel()
            locks.releaseAll()
            sc.cancel()
        }
    }
}
