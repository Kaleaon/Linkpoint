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
        val wakeReleased = CompletableDeferred<Unit>()
        val fakeWakeLock = object : WakeLockHandle {
            override val isHeld: Boolean get() = wakeHeld
            override fun acquire(timeoutMs: Long) {
                wakeHeld = true
                acquiredTimeouts += timeoutMs
            }

            override fun release() {
                wakeHeld = false
                wakeReleaseCalls++
                wakeReleased.complete(Unit)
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
            // Wake on the release itself, not by polling isWakeLockHeld.
            withTimeout(1_000L) { wakeReleased.await() }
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

    @Test
    fun dozeExitCoordinatorRunsHttpEvictProbeVoiceHandoverAndParcelAudioInOrderUnderWakeLockWhenOnline(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val acquiredTimeouts = CopyOnWriteArrayList<Long>()
        var wakeHeld = false
        var wakeReleased = CompletableDeferred<Unit>()
        val fakeWakeLock = object : WakeLockHandle {
            override val isHeld: Boolean get() = wakeHeld
            override fun acquire(timeoutMs: Long) {
                wakeHeld = true
                acquiredTimeouts += timeoutMs
            }

            override fun release() {
                wakeHeld = false
                wakeReleased.complete(Unit)
            }
        }
        val locks = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWakeLock },
            clockMs = { 1_000L },
        )

        var connectionState = ConnectionState.CONNECTED
        val events = CopyOnWriteArrayList<String>()
        val heldStates = CopyOnWriteArrayList<Boolean>()

        val coordinator = DozeExitRecoveryCoordinator(
            scope = sc,
            connectionStateProvider = { connectionState },
            wakeAutoReconnect = {},
            withWakeLock = { reason, timeoutMs, block ->
                locks.withWakeLock(reason, timeoutMs) {
                    block()
                }
            },
            probeSession = {
                events += "probe"
                heldStates += locks.isWakeLockHeld
            },
            isOnlineProvider = { true },
            onEvictHttpConnections = {
                events += "evict"
                heldStates += locks.isWakeLockHeld
            },
            onVoiceHandover = {
                events += "voice"
                heldStates += locks.isWakeLockHeld
            },
            onParcelAudioReconnect = {
                events += "parcel_audio"
                heldStates += locks.isWakeLockHeld
            },
        )

        try {
            // 1. CONNECTED + online runs full recovery sequence under bounded wake lock.
            coordinator.onDozeExited()
            withTimeout(1_000L) { wakeReleased.await() }
            withTimeout(1_000L) {
                sc.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }
            }
            assertEquals(listOf("evict", "probe", "voice", "parcel_audio"), events)
            assertEquals(listOf(true, true, true, true), heldStates)
            assertEquals(listOf(DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS), acquiredTimeouts)
            assertFalse(locks.isWakeLockHeld)

            // 2. RECONNECTING + online also runs full recovery sequence under bounded wake lock.
            events.clear()
            heldStates.clear()
            wakeReleased = CompletableDeferred()
            connectionState = ConnectionState.RECONNECTING

            coordinator.onDozeExited()
            withTimeout(1_000L) { wakeReleased.await() }
            withTimeout(1_000L) {
                sc.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }
            }
            assertEquals(listOf("evict", "probe", "voice", "parcel_audio"), events)
            assertEquals(listOf(true, true, true, true), heldStates)
            assertEquals(
                listOf(DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS, DOZE_EXIT_WAKE_LOCK_TIMEOUT_MS),
                acquiredTimeouts,
            )
            assertFalse(locks.isWakeLockHeld)
        } finally {
            locks.releaseAll()
            sc.cancel()
        }
    }

    @Test
    fun dozeExitCoordinatorSkipsVoiceAndParcelAudioWhenDisconnectedOrOfflineAndCoalescesOverlappingExits(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var wakeHeld = false
        var wakeReleased = CompletableDeferred<Unit>()
        val fakeWakeLock = object : WakeLockHandle {
            override val isHeld: Boolean get() = wakeHeld
            override fun acquire(timeoutMs: Long) {
                wakeHeld = true
            }

            override fun release() {
                wakeHeld = false
                wakeReleased.complete(Unit)
            }
        }
        val locks = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWakeLock },
            clockMs = { 1_000L },
        )

        var connectionState = ConnectionState.DISCONNECTED
        var isOnline = true
        val events = CopyOnWriteArrayList<String>()
        val wakeAutoReconnectCalls = AtomicInteger(0)
        var probeStarted = CompletableDeferred<Unit>()
        var probeGate = CompletableDeferred<Unit>()

        val coordinator = DozeExitRecoveryCoordinator(
            scope = sc,
            connectionStateProvider = { connectionState },
            wakeAutoReconnect = { wakeAutoReconnectCalls.incrementAndGet() },
            withWakeLock = { reason, timeoutMs, block ->
                locks.withWakeLock(reason, timeoutMs) {
                    block()
                }
            },
            probeSession = {
                events += "probe"
                probeStarted.complete(Unit)
                probeGate.await()
            },
            isOnlineProvider = { isOnline },
            onEvictHttpConnections = { events += "evict" },
            onVoiceHandover = { events += "voice" },
            onParcelAudioReconnect = { events += "parcel_audio" },
        )

        try {
            // 1. DISCONNECTED: wakes auto-reconnect, skips wake lock, HTTP eviction, probe, voice, and parcel audio.
            coordinator.onDozeExited()
            assertEquals(1, wakeAutoReconnectCalls.get())
            assertTrue(events.isEmpty())
            assertFalse(locks.isWakeLockHeld)

            // 2. CONNECTED + offline: runs HTTP eviction and probe, but skips voice handover and parcel audio.
            connectionState = ConnectionState.CONNECTED
            isOnline = false
            probeGate.complete(Unit)
            coordinator.onDozeExited()
            withTimeout(1_000L) { wakeReleased.await() }
            withTimeout(1_000L) {
                sc.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }
            }
            assertEquals(listOf("evict", "probe"), events)
            assertFalse(locks.isWakeLockHeld)

            // 3. Overlapping Doze exit events while active are coalesced into a single recovery run.
            events.clear()
            isOnline = true
            probeStarted = CompletableDeferred()
            probeGate = CompletableDeferred()
            wakeReleased = CompletableDeferred()

            coordinator.onDozeExited()
            withTimeout(1_000L) { probeStarted.await() }
            // Second overlapping Doze exit wakes auto-reconnect but does not launch a concurrent probe/handover.
            coordinator.onDozeExited()
            probeGate.complete(Unit)
            withTimeout(1_000L) { wakeReleased.await() }
            withTimeout(1_000L) {
                sc.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }
            }

            assertEquals(listOf("evict", "probe", "voice", "parcel_audio"), events)
            assertEquals(4, wakeAutoReconnectCalls.get())
            assertFalse(locks.isWakeLockHeld)
        } finally {
            locks.releaseAll()
            sc.cancel()
        }
    }
}
