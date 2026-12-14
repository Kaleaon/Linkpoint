package app.linkpoint.viewer.net

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TestNetwork
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.viewer.PowerAndWifiLockManager
import app.linkpoint.viewer.ReconnectBackoff
import app.linkpoint.viewer.WakeLockHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidConnectivityObserverAndHandoverTest {
    private class FakeConnectivityAccess(
        var activeNetworkValue: Network? = null,
        var activeNetworkError: Throwable? = null,
        var capabilitiesByHandle: MutableMap<Long, NetworkCapabilities?> = mutableMapOf(),
        var capabilitiesError: Throwable? = null,
    ) : AndroidConnectivityObserver.ConnectivityAccess {
        val activeNetworkCalls = AtomicInteger(0)
        val getNetworkCapabilitiesCalls = AtomicInteger(0)
        val registerCalls = AtomicInteger(0)
        val unregisterCalls = AtomicInteger(0)

        override fun registerDefaultNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            val _ = registerCalls.incrementAndGet()
        }

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            val _ = unregisterCalls.incrementAndGet()
        }

        override fun activeNetwork(): Network? {
            val _ = activeNetworkCalls.incrementAndGet()
            activeNetworkError?.let { throw it }
            return activeNetworkValue
        }

        override fun getNetworkCapabilities(network: Network): NetworkCapabilities? {
            val _ = getNetworkCapabilitiesCalls.incrementAndGet()
            capabilitiesError?.let { throw it }
            return capabilitiesByHandle[network.networkHandle]
        }
    }

    private class FakeWakeLockHandle : WakeLockHandle {
        private var held = false
        val acquireCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        val maxConcurrentAcquires = AtomicInteger(0)
        private val activeDepth = AtomicInteger(0)

        override val isHeld: Boolean
            get() = held

        override fun acquire(timeoutMs: Long) {
            held = true
            val _ = acquireCalls.incrementAndGet()
            val depth = activeDepth.incrementAndGet()
            val _ = maxConcurrentAcquires.accumulateAndGet(depth, ::maxOf)
        }

        override fun release() {
            held = false
            val _ = releaseCalls.incrementAndGet()
            val _ = activeDepth.decrementAndGet()
        }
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
    fun reportsOfflineWhenUnvalidatedOrCaptivePortalAndRecoversOnValidation() {
        val (registry, reader) = newCapabilityRegistry()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val observer =
            AndroidConnectivityObserver(
                connectivityAccess = null,
                networkMonitor = monitor,
                registrar = null,
                capabilityReader = reader,
            )

        val hotelWifi = TestNetwork(1001L)
        val unvalidatedCaps = capsWith(registry, NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val captiveCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            )
        val validatedCaptiveCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            )
        val validatedCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )

        // INTERNET without VALIDATED must report offline.
        observer.callback.onCapabilitiesChanged(hotelWifi, unvalidatedCaps)
        assertFalse(monitor.isOnline.value)
        assertEquals(0L, monitor.networkGeneration.value)

        // INTERNET + CAPTIVE_PORTAL must remain offline.
        observer.callback.onCapabilitiesChanged(hotelWifi, captiveCaps)
        assertFalse(monitor.isOnline.value)
        assertEquals(0L, monitor.networkGeneration.value)

        // Even if VALIDATED is set alongside CAPTIVE_PORTAL, captive portal must stay offline.
        observer.callback.onCapabilitiesChanged(hotelWifi, validatedCaptiveCaps)
        assertFalse(monitor.isOnline.value)
        assertEquals(0L, monitor.networkGeneration.value)

        // Once portal sign-in completes (VALIDATED added, CAPTIVE_PORTAL cleared) on the same handle,
        // isOnline flips false -> true and networkGeneration increments.
        observer.callback.onCapabilitiesChanged(hotelWifi, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(1L, monitor.networkGeneration.value)

        // Switching from validated handle 1001 to captive portal handle 2002 marks offline,
        // and completing sign-in on handle 2002 increments networkGeneration again.
        val cafeWifi = TestNetwork(2002L)
        observer.callback.onCapabilitiesChanged(cafeWifi, captiveCaps)
        assertFalse(monitor.isOnline.value)
        assertEquals(1L, monitor.networkGeneration.value)

        observer.callback.onCapabilitiesChanged(cafeWifi, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(2L, monitor.networkGeneration.value)
    }

    @Test
    fun callbacksNeverQueryConnectivityManagerAndExceptionsNeverDefaultOnline() {
        val (registry, reader) = newCapabilityRegistry()
        val access = FakeConnectivityAccess()
        val monitor = BasicNetworkMonitor(initialOnline = false)
        val observer =
            AndroidConnectivityObserver(
                connectivityAccess = access,
                networkMonitor = monitor,
                registrar = null,
                capabilityReader = reader,
            )

        val wifi = TestNetwork(5001L)
        val cellular = TestNetwork(6002L)
        val validatedCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )

        // onAvailable must not query getNetworkCapabilities or optimistically flip online.
        observer.callback.onAvailable(wifi)
        assertEquals(0, access.getNetworkCapabilitiesCalls.get())
        assertEquals(0, access.activeNetworkCalls.get())
        assertFalse(monitor.isOnline.value)

        // Authoritative capability callback brings network online.
        observer.callback.onCapabilitiesChanged(wifi, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(1L, monitor.networkGeneration.value)

        // Switch to cellular, then receive stale onLost for abandoned Wi-Fi:
        // must make zero activeNetwork calls and must NOT mark cellular offline.
        observer.callback.onCapabilitiesChanged(cellular, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(2L, monitor.networkGeneration.value)

        observer.callback.onLost(wifi)
        assertEquals(0, access.activeNetworkCalls.get())
        assertTrue(monitor.isOnline.value)

        // Active interface onLost marks offline without querying activeNetwork.
        observer.callback.onLost(cellular)
        assertEquals(0, access.activeNetworkCalls.get())
        assertFalse(monitor.isOnline.value)

        // refreshNow with null capabilities treats network as offline.
        access.activeNetworkValue = wifi
        access.capabilitiesByHandle[wifi.networkHandle] = null
        observer.refreshNow()
        assertFalse(monitor.isOnline.value)

        // refreshNow with valid capabilities brings network online.
        access.capabilitiesByHandle[wifi.networkHandle] = validatedCaps
        observer.refreshNow()
        assertTrue(monitor.isOnline.value)

        // refreshNow when ConnectivityManager throws must NEVER default to online = true.
        access.activeNetworkError = SecurityException("Simulated binder failure")
        observer.refreshNow()
        assertFalse(monitor.isOnline.value)

        access.activeNetworkError = null
        access.capabilitiesError = RuntimeException("Simulated capabilities failure")
        observer.refreshNow()
        assertFalse(monitor.isOnline.value)
    }

    @Test
    fun concurrentSnapshotsUnavailableAndRefreshNowStayMonotonicallyConsistent() {
        val (registry, reader) = newCapabilityRegistry()
        val validatedCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )
        val captiveCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            )
        val wifi = TestNetwork(10L)
        val cell = TestNetwork(20L)
        val access =
            FakeConnectivityAccess(
                activeNetworkValue = wifi,
                capabilitiesByHandle =
                mutableMapOf(
                    wifi.networkHandle to validatedCaps,
                    cell.networkHandle to captiveCaps,
                ),
            )
        val monitor = BasicNetworkMonitor(initialOnline = false)
        val observer =
            AndroidConnectivityObserver(
                connectivityAccess = access,
                networkMonitor = monitor,
                registrar = null,
                capabilityReader = reader,
            )

        val executor = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(4)
        val observedGenerations = Collections.synchronizedList(mutableListOf<Long>())
        val failure = AtomicReference<Throwable?>(null)

        fun runWorker(block: () -> Unit) {
            val _ =
                executor.submit {
                    try {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        block()
                    } catch (t: Throwable) {
                        val _ = failure.compareAndSet(null, t)
                    } finally {
                        doneGate.countDown()
                    }
                }
        }

        runWorker {
            var prevGen = 0L
            repeat(250) { i ->
                val handle = if (i % 2 == 0) 10L else 20L
                observer.onNetworkSnapshot(handle, online = i % 3 != 0)
                val gen = monitor.networkGeneration.value
                assertTrue("Generation must never decrease ($gen < $prevGen)", gen >= prevGen)
                prevGen = gen
                val _ = observedGenerations.add(gen)
            }
        }
        runWorker {
            var prevGen = 0L
            repeat(250) {
                observer.callback.onUnavailable()
                val gen = monitor.networkGeneration.value
                assertTrue("Generation must never decrease ($gen < $prevGen)", gen >= prevGen)
                prevGen = gen
            }
        }
        runWorker {
            var prevGen = 0L
            repeat(250) { i ->
                access.activeNetworkValue = if (i % 2 == 0) wifi else cell
                observer.refreshNow()
                val gen = monitor.networkGeneration.value
                assertTrue("Generation must never decrease ($gen < $prevGen)", gen >= prevGen)
                prevGen = gen
            }
        }
        runWorker {
            var prevGen = 0L
            repeat(250) { i ->
                val net = if (i % 2 == 0) wifi else cell
                val caps = if (i % 2 == 0) validatedCaps else captiveCaps
                observer.callback.onCapabilitiesChanged(net, caps)
                val gen = monitor.networkGeneration.value
                assertTrue("Generation must never decrease ($gen < $prevGen)", gen >= prevGen)
                prevGen = gen
            }
        }

        startGate.countDown()
        assertTrue("Concurrency workers timed out", doneGate.await(10, TimeUnit.SECONDS))
        executor.shutdownNow()
        failure.get()?.let { throw it }

        // After quiescing, a final authoritative offline then online transition must leave state consistent.
        observer.callback.onUnavailable()
        assertFalse(monitor.isOnline.value)
        val genBeforeRestore = monitor.networkGeneration.value
        observer.callback.onCapabilitiesChanged(wifi, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(genBeforeRestore + 1L, monitor.networkGeneration.value)
    }

    @Test
    fun autoReconnectPausesOnCaptivePortalWithoutConsumingAttemptsAndResumesOnValidation() = runTest {
        val (registry, reader) = newCapabilityRegistry()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val observer =
            AndroidConnectivityObserver(
                connectivityAccess = null,
                networkMonitor = monitor,
                registrar = null,
                capabilityReader = reader,
            )

        val portalWifi = TestNetwork(777L)
        val captiveCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            )
        val validatedCaps =
            capsWith(
                registry,
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )

        // User connects to captive portal Wi-Fi -> observer marks offline.
        observer.callback.onAvailable(portalWifi)
        observer.callback.onCapabilitiesChanged(portalWifi, captiveCaps)
        assertFalse(monitor.isOnline.value)

        val attemptsSeen = mutableListOf<Int>()
        val controller =
            AutoReconnectController(
                scope = this,
                networkMonitor = monitor,
                maxAttempts = ReconnectBackoff.MAX_ATTEMPTS,
                baseDelayMs = 3_000L,
                maxDelayMs = 60_000L,
            )

        val started =
            controller.start(
                shouldContinue = { true },
                attemptReconnect = { attempt ->
                    val _ = attemptsSeen.add(attempt)
                    ReconnectAttemptResult.CONNECTED
                },
            )
        assertTrue(started)
        runCurrent()

        // Must pause in WaitingForNetwork (attempt 1 of MAX_ATTEMPTS) and burn zero attempts.
        assertEquals(
            AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = ReconnectBackoff.MAX_ATTEMPTS),
            controller.state.value,
        )
        advanceTimeBy(120_000L)
        runCurrent()
        assertTrue("Expected zero reconnect attempts during captive portal", attemptsSeen.isEmpty())
        assertEquals(
            AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = ReconnectBackoff.MAX_ATTEMPTS),
            controller.state.value,
        )

        // Captive portal sign-in succeeds -> VALIDATED arrives, CAPTIVE_PORTAL clears.
        observer.callback.onCapabilitiesChanged(portalWifi, validatedCaps)
        assertTrue(monitor.isOnline.value)
        assertEquals(1L, monitor.networkGeneration.value)

        // Controller wakes immediately and reconnects on attempt 1 without losing any attempts.
        advanceTimeBy(3_000L)
        advanceUntilIdle()
        assertEquals(listOf(1), attemptsSeen)
        assertEquals(AutoReconnectState.Idle, controller.state.value)
    }

    @Test
    fun handoverCoordinatorDebouncesRapidBurstsIntoSingleExecution() = runTest {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val fakeWake = FakeWakeLockHandle()
        val locks = PowerAndWifiLockManager(wifiLockFactory = { null }, wakeLockFactory = { fakeWake })

        val breadcrumbGens = mutableListOf<Long>()
        val probeCount = AtomicInteger(0)
        val voiceCount = AtomicInteger(0)
        val parcelAudioCount = AtomicInteger(0)

        val coordinator =
            NetworkHandoverCoordinator(
                scope = backgroundScope,
                networkMonitor = monitor,
                debounceMs = 300L,
                connectionStateProvider = { ConnectionState.CONNECTED },
                onHandoverBreadcrumb = { gen, _ -> val _ = breadcrumbGens.add(gen) },
                withWakeLock = { reason, block -> locks.withWakeLock(reason) { block() } },
                probeOrReconnect = { val _ = probeCount.incrementAndGet() },
                rebindTransport = {},
                onVoiceHandover = { val _ = voiceCount.incrementAndGet() },
                onParcelAudioReconnect = { val _ = parcelAudioCount.incrementAndGet() },
            )
        coordinator.start()
        runCurrent()

        // Rapid Wi-Fi flapping: 4 networkGeneration increments within 200ms.
        monitor.notifyNetworkHandover() // gen 1
        advanceTimeBy(50L)
        runCurrent()
        monitor.notifyNetworkHandover() // gen 2
        advanceTimeBy(50L)
        runCurrent()
        monitor.notifyNetworkHandover() // gen 3
        advanceTimeBy(100L)
        runCurrent()
        monitor.notifyNetworkHandover() // gen 4
        runCurrent()

        // Still inside debounce window -> zero handovers executed yet.
        assertEquals(0, probeCount.get())
        assertEquals(0, voiceCount.get())
        assertEquals(0, parcelAudioCount.get())
        assertFalse(locks.isWakeLockHeld)

        // Advance past debounce window -> exactly one settled handover runs for gen 4.
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(listOf(4L), breadcrumbGens)
        assertEquals(1, probeCount.get())
        assertEquals(1, voiceCount.get())
        assertEquals(1, parcelAudioCount.get())
        assertFalse(locks.isWakeLockHeld)
        assertEquals(1, fakeWake.acquireCalls.get())
        assertEquals(1, fakeWake.releaseCalls.get())
    }

    @Test
    fun handoverCoordinatorCancelsSupersededProbeAndParcelAudioAndReleasesWakeLock() = runTest {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val fakeWake = FakeWakeLockHandle()
        val locks = PowerAndWifiLockManager(wifiLockFactory = { null }, wakeLockFactory = { fakeWake })

        val firstProbeStarted = CompletableDeferred<Unit>()
        val firstProbeCancelled = CompletableDeferred<Unit>()
        val secondParcelStarted = CompletableDeferred<Unit>()
        val secondParcelCancelled = CompletableDeferred<Unit>()

        val probeCalls = AtomicInteger(0)
        val voiceCalls = AtomicInteger(0)
        val parcelCalls = AtomicInteger(0)
        val completedHandovers = AtomicInteger(0)

        val coordinator =
            NetworkHandoverCoordinator(
                scope = backgroundScope,
                networkMonitor = monitor,
                debounceMs = 300L,
                connectionStateProvider = { ConnectionState.CONNECTED },
                withWakeLock = { reason, block -> locks.withWakeLock(reason) { block() } },
                probeOrReconnect = {
                    val call = probeCalls.incrementAndGet()
                    if (call == 1) {
                        val _ = firstProbeStarted.complete(Unit)
                        try {
                            delay(10_000L)
                        } catch (e: CancellationException) {
                            val _ = firstProbeCancelled.complete(Unit)
                            throw e
                        }
                    }
                },
                rebindTransport = {},
                onVoiceHandover = { val _ = voiceCalls.incrementAndGet() },
                onParcelAudioReconnect = {
                    val call = parcelCalls.incrementAndGet()
                    if (call == 1) {
                        val _ = secondParcelStarted.complete(Unit)
                        try {
                            delay(10_000L)
                        } catch (e: CancellationException) {
                            val _ = secondParcelCancelled.complete(Unit)
                            throw e
                        }
                    }
                    val _ = completedHandovers.incrementAndGet()
                },
            )
        coordinator.start()
        runCurrent()

        // Handover 1 enters transport probe and holds wake lock.
        monitor.notifyNetworkHandover()
        advanceTimeBy(300L)
        runCurrent()
        assertTrue(firstProbeStarted.isCompleted)
        assertTrue(locks.isWakeLockHeld)
        assertEquals(0, voiceCalls.get())

        // Handover 2 supersedes handover 1 while probe is in flight:
        // handover 1 must cancel, release its wake lock, and skip voice/parcel audio.
        monitor.notifyNetworkHandover()
        runCurrent()
        assertTrue("Superseded transport probe must be cancelled", firstProbeCancelled.isCompleted)
        assertFalse("Wake lock must be released immediately on cancellation", locks.isWakeLockHeld)
        assertEquals(0, voiceCalls.get())

        // After debounce, handover 2 runs probe -> voice -> hangs in parcel audio reconnect.
        advanceTimeBy(300L)
        runCurrent()
        assertTrue(secondParcelStarted.isCompleted)
        assertTrue(locks.isWakeLockHeld)
        assertEquals(1, voiceCalls.get())

        // Handover 3 supersedes handover 2 while parcel audio reconnect is in flight:
        // handover 2's parcel audio job must cancel and release wake lock.
        monitor.notifyNetworkHandover()
        runCurrent()
        assertTrue("Superseded parcel audio job must be cancelled", secondParcelCancelled.isCompleted)
        assertFalse("Wake lock must be released when parcel audio job is cancelled", locks.isWakeLockHeld)

        // After debounce, handover 3 completes cleanly with zero overlapping wake locks.
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(3, probeCalls.get())
        assertEquals(2, voiceCalls.get())
        assertEquals(2, parcelCalls.get())
        assertEquals(1, completedHandovers.get())
        assertFalse(locks.isWakeLockHeld)
        assertEquals(1, fakeWake.maxConcurrentAcquires.get())
        assertEquals(fakeWake.acquireCalls.get(), fakeWake.releaseCalls.get())
    }

    @Test
    fun handoverCoordinatorSuppressesHandoverWhenOfflineDuringDebounce() = runTest {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val fakeWake = FakeWakeLockHandle()
        val locks = PowerAndWifiLockManager(wifiLockFactory = { null }, wakeLockFactory = { fakeWake })
        val rebindCalls = AtomicInteger(0)

        val coordinator =
            NetworkHandoverCoordinator(
                scope = backgroundScope,
                networkMonitor = monitor,
                debounceMs = 300L,
                connectionStateProvider = { ConnectionState.RECONNECTING },
                withWakeLock = { reason, block -> locks.withWakeLock(reason) { block() } },
                probeOrReconnect = {},
                rebindTransport = { val _ = rebindCalls.incrementAndGet() },
                onVoiceHandover = {},
                onParcelAudioReconnect = {},
            )
        coordinator.start()
        runCurrent()

        monitor.notifyNetworkHandover()
        advanceTimeBy(150L)
        runCurrent()
        monitor.setOnlineStatus(false)
        advanceTimeBy(300L)
        runCurrent()

        assertEquals(0, rebindCalls.get())
        assertFalse(locks.isWakeLockHeld)
        assertEquals(0, fakeWake.acquireCalls.get())
    }
}
