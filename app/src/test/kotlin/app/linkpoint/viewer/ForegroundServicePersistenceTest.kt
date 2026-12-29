package app.linkpoint.viewer

import android.net.ConnectivityManager
import android.os.Build
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for Lumiya-style foreground service (`FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING`),
 * counted Activity/session lifecycle decoupling, wake/Wi-Fi lock scoping, and
 * `ConnectivityManager.NetworkCallback` registration/handover handling.
 */
class ForegroundServicePersistenceTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/AndroidManifest.xml").isFile) return dir
            dir = dir.parentFile
        }
        error("Repository root not found")
    }

    @Test
    fun manifestDeclaresRemoteMessagingServiceTypeAndRequiredPermissions() {
        val manifest = File(repoRoot(), "app/src/main/AndroidManifest.xml").readText()
        val requiredPermissions = listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING",
            "android.permission.WAKE_LOCK",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.POST_NOTIFICATIONS",
        )
        for (perm in requiredPermissions) {
            assertTrue("Missing permission $perm in AndroidManifest.xml", manifest.contains(perm))
        }
        val viewerServiceBlock = Regex("""<service[^>]*android:name="\.ViewerService"[^>]*/>""")
            .find(manifest)?.value
            ?: error("ViewerService declaration not found in AndroidManifest.xml")
        assertTrue(
            "ViewerService must declare remoteMessaging foregroundServiceType: $viewerServiceBlock",
            viewerServiceBlock.contains("remoteMessaging"),
        )
    }

    @Test
    fun resolveForegroundServiceCapabilitiesSelectsRemoteMessagingOnAndroid14Plus() {
        // Android 14+ (API 34+): primary type is REMOTE_MESSAGING (avoids Android 15 dataSync cap).
        val api34Base = resolveForegroundServiceCapabilities(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            voiceActive = false,
            mediaActive = false,
            hasRecordAudioPermission = false,
        )
        assertEquals(setOf(ForegroundServiceCapability.REMOTE_MESSAGING), api34Base)

        val api35All = resolveForegroundServiceCapabilities(
            sdkInt = 35,
            voiceActive = true,
            mediaActive = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(
            setOf(
                ForegroundServiceCapability.REMOTE_MESSAGING,
                ForegroundServiceCapability.MEDIA_PLAYBACK,
                ForegroundServiceCapability.MICROPHONE,
            ),
            api35All,
        )

        // Voice without RECORD_AUDIO permission must NOT request MICROPHONE foreground type.
        val api35NoMicPerm = resolveForegroundServiceCapabilities(
            sdkInt = 35,
            voiceActive = true,
            mediaActive = false,
            hasRecordAudioPermission = false,
        )
        assertEquals(setOf(ForegroundServiceCapability.REMOTE_MESSAGING), api35NoMicPerm)

        // API 29-33 falls back to DATA_SYNC.
        val api33 = resolveForegroundServiceCapabilities(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            voiceActive = true,
            mediaActive = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(
            setOf(
                ForegroundServiceCapability.DATA_SYNC,
                ForegroundServiceCapability.MEDIA_PLAYBACK,
                ForegroundServiceCapability.MICROPHONE,
            ),
            api33,
        )

        // Android 10 (API 29) uses DATA_SYNC + MEDIA_PLAYBACK without MICROPHONE (API 30+).
        val api29 = resolveForegroundServiceCapabilities(
            sdkInt = Build.VERSION_CODES.Q,
            voiceActive = true,
            mediaActive = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(
            setOf(
                ForegroundServiceCapability.DATA_SYNC,
                ForegroundServiceCapability.MEDIA_PLAYBACK,
            ),
            api29,
        )
    }

    @Test
    fun connectionNotificationInfoFormatsGridRegionAndMediaVoiceState() {
        val connected = ConnectionNotificationInfo(
            connectionState = ConnectionState.CONNECTED,
            gridName = "Second Life",
            regionName = "Ahern",
            voiceActive = true,
            mediaActive = true,
            nowPlaying = "SomaFM Groove Salad",
        )
        assertEquals("Linkpoint · Second Life", connected.formatTitle("Linkpoint"))
        assertEquals(
            "Region: Ahern • Voice active • SomaFM Groove Salad",
            connected.formatContentText(),
        )

        val reconnecting = ConnectionNotificationInfo(
            connectionState = ConnectionState.RECONNECTING,
            gridName = "OSGrid",
            regionName = "Wright Plaza",
        )
        assertEquals("Linkpoint · Reconnecting (OSGrid)", reconnecting.formatTitle("Linkpoint"))
        assertEquals("Reconnecting to Wright Plaza…", reconnecting.formatContentText())

        val overrideStatus = ConnectionNotificationInfo(
            connectionState = ConnectionState.DISCONNECTED,
            gridName = "Second Life",
            statusOverride = "Waiting for network…",
        )
        assertEquals("Linkpoint", overrideStatus.formatTitle("Linkpoint"))
        assertEquals("Waiting for network…", overrideStatus.formatContentText())
    }

    @Test
    fun sessionLifecycleTrackerCountsVisibleActivitiesAndDecouplesSessionTeardown() {
        val transitions = mutableListOf<Boolean>()
        val tracker = SessionLifecycleTracker(
            initialVisibleCount = 0,
            onTransition = { transitions += it },
        )
        assertEquals(0, tracker.visibleActivityCount.value)
        assertFalse(tracker.appInForeground.value)

        // Activity 1 starts -> enters foreground.
        tracker.onActivityStarted()
        assertEquals(1, tracker.visibleActivityCount.value)
        assertTrue(tracker.appInForeground.value)
        assertEquals(listOf(true), transitions)

        // Overlapping Activity recreation: Activity 2 starts before Activity 1 stops.
        tracker.onActivityStarted()
        assertEquals(2, tracker.visibleActivityCount.value)
        assertTrue(tracker.appInForeground.value)
        assertEquals(listOf(true), transitions)

        tracker.onActivityStopped()
        assertEquals(1, tracker.visibleActivityCount.value)
        assertTrue(tracker.appInForeground.value)
        assertEquals(listOf(true), transitions)

        // Last visible Activity stops -> moves to background.
        tracker.onActivityStopped()
        assertEquals(0, tracker.visibleActivityCount.value)
        assertFalse(tracker.appInForeground.value)
        assertEquals(listOf(true, false), transitions)

        // Extra stop clamps cleanly at 0 without emitting duplicate transition.
        tracker.onActivityStopped()
        assertEquals(0, tracker.visibleActivityCount.value)
        assertFalse(tracker.appInForeground.value)
        assertEquals(listOf(true, false), transitions)

        // Teardown policy: keep service alive during active/reconnecting/auto-reconnect windows.
        assertFalse(SessionLifecycleTracker.shouldStopService(ConnectionState.CONNECTING, willAutoReconnect = false, explicitDisconnect = false))
        assertFalse(SessionLifecycleTracker.shouldStopService(ConnectionState.CONNECTED, willAutoReconnect = false, explicitDisconnect = false))
        assertFalse(SessionLifecycleTracker.shouldStopService(ConnectionState.RECONNECTING, willAutoReconnect = false, explicitDisconnect = false))
        assertFalse(SessionLifecycleTracker.shouldStopService(ConnectionState.DISCONNECTED, willAutoReconnect = true, explicitDisconnect = false))

        // Stop only on explicit disconnect or unrecoverable disconnect (not auto-reconnecting).
        assertTrue(SessionLifecycleTracker.shouldStopService(ConnectionState.CONNECTED, willAutoReconnect = true, explicitDisconnect = true))
        assertTrue(SessionLifecycleTracker.shouldStopService(ConnectionState.DISCONNECTED, willAutoReconnect = false, explicitDisconnect = false))
    }

    @Test
    fun powerAndWifiLockManagerScopesWifiLockAndBoundedWakeLockSafely() = runBlocking {
        class FakeWifiLock : WifiLockHandle {
            override var isHeld: Boolean = false
            var acquireCalls = 0
            var releaseCalls = 0
            override fun acquire() {
                isHeld = true
                acquireCalls++
            }
            override fun release() {
                isHeld = false
                releaseCalls++
            }
        }

        class FakeWakeLock : WakeLockHandle {
            override var isHeld: Boolean = false
            val acquiredTimeouts = mutableListOf<Long>()
            var releaseCalls = 0
            override fun acquire(timeoutMs: Long) {
                isHeld = true
                acquiredTimeouts += timeoutMs
            }
            override fun release() {
                isHeld = false
                releaseCalls++
            }
        }

        val fakeWifi = FakeWifiLock()
        val fakeWake = FakeWakeLock()
        var nowMs = 1_000L
        val manager = PowerAndWifiLockManager(
            wifiLockFactory = { fakeWifi },
            wakeLockFactory = { fakeWake },
            clockMs = { nowMs },
        )

        // WifiLock not acquired when disconnected even if keep_wifi_on = true or voiceContinuityActive = true.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = false, voiceContinuityActive = true)
        assertFalse(manager.isWifiLockHeld)
        assertEquals(0, fakeWifi.acquireCalls)

        // Acquired when keep_wifi_on = true and session is active.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = true)
        assertTrue(manager.isWifiLockHeld)
        assertEquals(1, fakeWifi.acquireCalls)

        // Idempotent re-sync does not re-acquire.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = true)
        assertEquals(1, fakeWifi.acquireCalls)

        // Entering idle background AgentPause releases Wi-Fi lock when neither voice continuity nor reconnect is active.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = true, agentPaused = true)
        assertFalse(manager.isWifiLockHeld)
        assertEquals(1, fakeWifi.releaseCalls)

        // Active reconnect window while agentPaused = true reacquires and holds Wi-Fi lock when keep_wifi_on = true.
        manager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = true,
            agentPaused = true,
            reconnectActive = true,
        )
        assertTrue(manager.isWifiLockHeld)
        assertEquals(2, fakeWifi.acquireCalls)

        // Ending reconnect while still idle-paused releases Wi-Fi lock again.
        manager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = true,
            agentPaused = true,
            reconnectActive = false,
        )
        assertFalse(manager.isWifiLockHeld)
        assertEquals(2, fakeWifi.releaseCalls)

        // Starting voice continuity while keep_wifi_on = false acquires Wi-Fi lock even when agentPaused = true.
        manager.syncWifiLock(keepWifiOn = false, sessionActive = true, agentPaused = true, voiceContinuityActive = true)
        assertTrue(manager.isWifiLockHeld)
        assertEquals(3, fakeWifi.acquireCalls)

        // Ending voice continuity while agentPaused = true releases Wi-Fi lock immediately.
        manager.syncWifiLock(keepWifiOn = false, sessionActive = true, agentPaused = true, voiceContinuityActive = false)
        assertFalse(manager.isWifiLockHeld)
        assertEquals(3, fakeWifi.releaseCalls)

        // Returning to foreground (agentPaused = false) reacquires Wi-Fi lock when keep_wifi_on = true.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = true, agentPaused = false)
        assertTrue(manager.isWifiLockHeld)
        assertEquals(4, fakeWifi.acquireCalls)

        // Disconnecting releases Wi-Fi lock even if keep_wifi_on, voiceContinuityActive, and reconnectActive are true.
        manager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = false,
            agentPaused = false,
            voiceContinuityActive = true,
            reconnectActive = true,
        )
        assertFalse(manager.isWifiLockHeld)
        assertEquals(4, fakeWifi.releaseCalls)

        // WakeLock timeout is strictly bounded and a shorter overlapping acquire does NOT
        // overwrite a longer active deadline.
        manager.acquireHandshakeWakeLock("reconnect_window", timeoutMs = 999_999L)
        assertTrue(manager.isWakeLockHeld)
        assertEquals(listOf(PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS), fakeWake.acquiredTimeouts)

        nowMs += 10_000L
        manager.acquireHandshakeWakeLock("handover_probe", timeoutMs = 100L)
        assertEquals(
            listOf(PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS),
            fakeWake.acquiredTimeouts,
        )

        // A later acquire whose deadline exceeds the current deadline extends the wake lock.
        nowMs += 20_000L
        manager.acquireHandshakeWakeLock("extended_probe", timeoutMs = 120_000L)
        assertEquals(
            listOf(
                PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS,
                PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS,
            ),
            fakeWake.acquiredTimeouts,
        )

        // If the native wake lock expires before release, the next acquire re-acquires it.
        fakeWake.isHeld = false
        nowMs += 1_000L
        manager.acquireHandshakeWakeLock("post_expiry_probe", timeoutMs = 5_000L)
        assertTrue(manager.isWakeLockHeld)
        assertEquals(
            listOf(
                PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS,
                PowerAndWifiLockManager.MAX_WAKE_LOCK_TIMEOUT_MS,
                PowerAndWifiLockManager.MIN_WAKE_LOCK_TIMEOUT_MS,
            ),
            fakeWake.acquiredTimeouts,
        )

        // Releasing reasons keeps wake lock held until all reasons release.
        manager.releaseHandshakeWakeLock("reconnect_window")
        manager.releaseHandshakeWakeLock("extended_probe")
        manager.releaseHandshakeWakeLock("post_expiry_probe")
        assertTrue(manager.isWakeLockHeld)
        assertEquals(setOf("handover_probe"), manager.activeWakeLockReasons)

        manager.releaseHandshakeWakeLock("handover_probe")
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())

        // withWakeLock releases even when block throws.
        val thrown = runCatching {
            manager.withWakeLock("failing_handshake", timeoutMs = 30_000L) {
                assertTrue(manager.isWakeLockHeld)
                throw IllegalStateException("simulated failure")
            }
        }
        assertTrue(thrown.isFailure)
        assertFalse(manager.isWakeLockHeld)

        // releaseAll() clears both locks unconditionally.
        manager.syncWifiLock(keepWifiOn = true, sessionActive = true)
        manager.acquireHandshakeWakeLock("bg_handshake")
        assertTrue(manager.isWifiLockHeld)
        assertTrue(manager.isWakeLockHeld)
        manager.releaseAll()
        assertFalse(manager.isWifiLockHeld)
        assertFalse(manager.isWakeLockHeld)
    }

    @Test
    fun powerAndWifiLockManagerReferenceCountsOverlappingNetworkHandoverCallers() = runBlocking {
        class FakeWakeLock : WakeLockHandle {
            override var isHeld: Boolean = false
            var acquireCalls = 0
            var releaseCalls = 0
            override fun acquire(timeoutMs: Long) {
                isHeld = true
                acquireCalls++
            }
            override fun release() {
                isHeld = false
                releaseCalls++
            }
        }

        val fakeWake = FakeWakeLock()
        var nowMs = 1_000L
        val manager = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWake },
            clockMs = { nowMs },
        )

        // Two overlapping network_handover callers acquire the same reason.
        manager.acquireHandshakeWakeLock("network_handover")
        nowMs += 1_000L
        manager.acquireHandshakeWakeLock("network_handover")
        assertTrue(manager.isWakeLockHeld)
        assertEquals(setOf("network_handover"), manager.activeWakeLockReasons)
        assertEquals(2, fakeWake.acquireCalls)
        assertEquals(0, fakeWake.releaseCalls)

        // First caller finishes: wake lock MUST remain held for the second caller.
        manager.releaseHandshakeWakeLock("network_handover")
        assertTrue(manager.isWakeLockHeld)
        assertEquals(setOf("network_handover"), manager.activeWakeLockReasons)
        assertEquals(0, fakeWake.releaseCalls)

        // Final caller finishes: wake lock releases cleanly.
        manager.releaseHandshakeWakeLock("network_handover")
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
        assertEquals(1, fakeWake.releaseCalls)

        // Extra release does not underflow or throw.
        manager.releaseHandshakeWakeLock("network_handover")
        assertFalse(manager.isWakeLockHeld)
        assertEquals(1, fakeWake.releaseCalls)
    }

    @Test
    fun sessionReconnectingWakeLockReleasesOnLoggingOutAndConnectingWithoutLeaking() {
        class FakeWakeLock : WakeLockHandle {
            override var isHeld: Boolean = false
            var acquireCalls = 0
            var releaseCalls = 0
            override fun acquire(timeoutMs: Long) {
                isHeld = true
                acquireCalls++
            }
            override fun release() {
                isHeld = false
                releaseCalls++
            }
        }

        val fakeWake = FakeWakeLock()
        var nowMs = 1_000L
        val manager = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWake },
            clockMs = { nowMs },
        )

        var held = false

        // Repeated RECONNECTING emissions while online only acquire once.
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
        nowMs += 1_000L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
        assertTrue(held)
        assertTrue(manager.isWakeLockHeld)
        assertEquals(setOf(SESSION_RECONNECTING_WAKE_LOCK_REASON), manager.activeWakeLockReasons)
        assertEquals(1, fakeWake.acquireCalls)

        // Transition to LOGGING_OUT releases the wake lock cleanly.
        held = syncReconnectWakeLockForState(ConnectionState.LOGGING_OUT, isOnline = true, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
        assertEquals(1, fakeWake.releaseCalls)

        // Re-entering RECONNECTING and transitioning to CONNECTING also releases cleanly.
        nowMs += 1_000L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
        assertTrue(held)
        assertTrue(manager.isWakeLockHeld)
        assertEquals(2, fakeWake.acquireCalls)

        held = syncReconnectWakeLockForState(ConnectionState.CONNECTING, isOnline = true, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
        assertEquals(2, fakeWake.releaseCalls)

        // Transitioning to CONNECTED and DISCONNECTED when not held does not leak or underflow.
        held = syncReconnectWakeLockForState(ConnectionState.CONNECTED, isOnline = true, held, manager)
        held = syncReconnectWakeLockForState(ConnectionState.DISCONNECTED, isOnline = false, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertEquals(2, fakeWake.releaseCalls)
    }

    @Test
    fun sessionReconnectingWakeLockGatesOnConnectivityAndStaysBalancedAcrossRapidFlaps() {
        class FakeWakeLock : WakeLockHandle {
            override var isHeld: Boolean = false
            var acquireCalls = 0
            var releaseCalls = 0
            val acquiredTimeouts = mutableListOf<Long>()
            override fun acquire(timeoutMs: Long) {
                isHeld = true
                acquireCalls++
                acquiredTimeouts += timeoutMs
            }
            override fun release() {
                isHeld = false
                releaseCalls++
            }
        }

        val fakeWake = FakeWakeLock()
        var nowMs = 1_000L
        val manager = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = { fakeWake },
            clockMs = { nowMs },
        )

        var held = false

        // Entering RECONNECTING while offline must acquire zero partial wake locks.
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = false, held, manager)
        nowMs += 1_000L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = false, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
        assertEquals(0, fakeWake.acquireCalls)
        assertEquals(0, fakeWake.releaseCalls)

        // Connectivity returns while still RECONNECTING -> acquires bounded wake lock once.
        nowMs += 1_000L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
        assertTrue(held)
        assertTrue(manager.isWakeLockHeld)
        assertEquals(setOf(SESSION_RECONNECTING_WAKE_LOCK_REASON), manager.activeWakeLockReasons)
        assertEquals(1, fakeWake.acquireCalls)
        assertEquals(listOf(PowerAndWifiLockManager.DEFAULT_WAKE_LOCK_TIMEOUT_MS), fakeWake.acquiredTimeouts)

        // Connectivity drops mid-recovery while still RECONNECTING -> releases immediately.
        nowMs += 1_000L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = false, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
        assertEquals(1, fakeWake.releaseCalls)

        // Rapid online/offline flaps while in RECONNECTING keep reference counting balanced.
        repeat(5) {
            nowMs += 500L
            held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
            assertTrue(held)
            assertTrue(manager.isWakeLockHeld)
            nowMs += 500L
            held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = false, held, manager)
            assertFalse(held)
            assertFalse(manager.isWakeLockHeld)
        }
        assertEquals(6, fakeWake.acquireCalls)
        assertEquals(6, fakeWake.releaseCalls)
        assertTrue(manager.activeWakeLockReasons.isEmpty())

        // Final online recovery followed by CONNECTED releases cleanly.
        nowMs += 500L
        held = syncReconnectWakeLockForState(ConnectionState.RECONNECTING, isOnline = true, held, manager)
        assertTrue(held)
        assertTrue(manager.isWakeLockHeld)
        held = syncReconnectWakeLockForState(ConnectionState.CONNECTED, isOnline = true, held, manager)
        assertFalse(held)
        assertFalse(manager.isWakeLockHeld)
        assertEquals(7, fakeWake.acquireCalls)
        assertEquals(7, fakeWake.releaseCalls)
        assertTrue(manager.activeWakeLockReasons.isEmpty())
    }

    @Test
    fun connectivityObserverRegistersAndUnregistersIdempotentlyAndSignalsHandovers() {
        var registerCount = 0
        var unregisterCount = 0
        var registeredCallback: ConnectivityManager.NetworkCallback? = null

        val registrar = object : AndroidConnectivityObserver.NetworkCallbackRegistrar {
            override fun register(callback: ConnectivityManager.NetworkCallback) {
                registerCount++
                registeredCallback = callback
            }

            override fun unregister(callback: ConnectivityManager.NetworkCallback) {
                unregisterCount++
                if (registeredCallback === callback) registeredCallback = null
            }
        }

        val monitor = BasicNetworkMonitor(initialOnline = true)
        val observer = AndroidConnectivityObserver(
            cm = null,
            networkMonitor = monitor,
            registrar = registrar,
        )

        assertFalse(observer.isRegistered)
        observer.start()
        observer.start() // idempotent
        assertTrue(observer.isRegistered)
        assertEquals(1, registerCount)
        assertTrue(registeredCallback != null)

        // Simulate Wi-Fi -> Cellular handover and offline -> online restoration.
        observer.onNetworkSnapshot(networkHandle = 10L, online = true)
        assertEquals(0L, observer.handoverCount.value)
        observer.onNetworkSnapshot(networkHandle = 20L, online = true)
        assertEquals(1L, observer.handoverCount.value)
        observer.onNetworkSnapshot(networkHandle = 20L, online = false)
        assertFalse(monitor.isOnline.value)
        observer.onNetworkSnapshot(networkHandle = 30L, online = true)
        assertTrue(monitor.isOnline.value)
        assertEquals(2L, observer.handoverCount.value)

        // Unregister on disconnect is idempotent.
        observer.stop()
        observer.stop()
        assertFalse(observer.isRegistered)
        assertEquals(1, unregisterCount)
        assertTrue(registeredCallback == null)

        // Reconnecting re-registers cleanly.
        observer.start()
        assertTrue(observer.isRegistered)
        assertEquals(2, registerCount)
    }
}
