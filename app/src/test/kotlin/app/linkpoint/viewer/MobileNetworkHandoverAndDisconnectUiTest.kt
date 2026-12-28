package app.linkpoint.viewer

import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.viewer.net.AndroidConnectivityObserver
import app.linkpoint.viewer.net.OkHttpViewerHttp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Unit tests for Android connectivity handover detection, OkHttp coroutine cancellation,
 * DisconnectNotice formatting, and UI/service contract checks across shells and screens.
 */
class MobileNetworkHandoverAndDisconnectUiTest {
    @Test
    fun connectivityObserverDetectsSeamlessHandoverAndOfflineRestore() {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val observer = AndroidConnectivityObserver(context = null, networkMonitor = monitor)
        assertTrue(monitor.isOnline.value)
        assertEquals(0L, observer.handoverCount.value)

        // Initial network snapshot establishes baseline handle without false handover.
        observer.onNetworkSnapshot(networkHandle = 1001L, online = true)
        assertTrue(monitor.isOnline.value)
        assertEquals(0L, observer.handoverCount.value)

        // Same network handle update (e.g. signal strength change) is not a handover.
        observer.onNetworkSnapshot(networkHandle = 1001L, online = true)
        assertEquals(0L, observer.handoverCount.value)

        // Seamless Wi-Fi -> Cellular handover (handle changes while staying online).
        observer.onNetworkSnapshot(networkHandle = 2002L, online = true)
        assertTrue(monitor.isOnline.value)
        assertEquals(1L, observer.handoverCount.value)

        // Stale offline callback from abandoned Wi-Fi interface must NOT mark cellular offline.
        observer.onNetworkSnapshot(networkHandle = 1001L, online = false)
        assertTrue(monitor.isOnline.value)
        assertEquals(1L, observer.handoverCount.value)

        // Dropping offline on the active interface does not increment handover counter.
        observer.onNetworkSnapshot(networkHandle = 2002L, online = false)
        assertFalse(monitor.isOnline.value)
        assertEquals(1L, observer.handoverCount.value)

        // Coming back online (even on the original Wi-Fi handle) increments handover counter.
        observer.onNetworkSnapshot(networkHandle = 1001L, online = true)
        assertTrue(monitor.isOnline.value)
        assertEquals(2L, observer.handoverCount.value)
    }

    @Test
    fun okHttpViewerHttpAbortsSlowRequestImmediatelyOnCoroutineCancellation() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val accepted = CompletableDeferred<Unit>()
            val releaseServer = CompletableDeferred<Unit>()
            val serverJob =
                launch(Dispatchers.IO) {
                    try {
                        server.accept().use { sock ->
                            accepted.complete(Unit)
                            sock.getInputStream().read(ByteArray(1024))
                            releaseServer.await()
                        }
                    } catch (_: Throwable) {
                    }
                }

            val http = OkHttpViewerHttp(endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val reqJob =
                launch(Dispatchers.IO) {
                    http.get("http://127.0.0.1:${server.localPort}/hang", timeoutMs = 15_000)
                }

            withTimeout(3_000) { accepted.await() }
            withTimeout(3_000) { reqJob.cancelAndJoin() }
            assertTrue("Expected cancelled OkHttp job to be cancelled", reqJob.isCancelled)
            assertFalse(
                "Expected cancellation to finish while server still holds socket open",
                releaseServer.isCompleted,
            )
            releaseServer.complete(Unit)
            serverJob.cancel()
        }
    }

    @Test
    fun disconnectNoticeFormatsReasonAndRegionClearly() {
        val withRegion =
            DisconnectNotice(
                reason = "The simulator stopped responding",
                regionName = "Ahern",
                timestampMs = 1_700_000_000_000L,
            )
        assertEquals("The simulator stopped responding in Ahern.", withRegion.formattedDetail())

        val withoutRegion =
            DisconnectNotice(
                reason = "Logged in elsewhere",
                regionName = null,
                timestampMs = 1_700_000_000_000L,
            )
        assertEquals("Logged in elsewhere.", withoutRegion.formattedDetail())
    }

    @Test
    fun kickedDisconnectBannerIsAcknowledgeOnly() {
        val kicked = disconnectBannerActions(kicked = true, hasRetainedChat = true)
        assertFalse(kicked.showReconnect)
        assertFalse(kicked.showDismiss)
        assertTrue(kicked.showAcknowledge)
        assertFalse(kicked.showViewChat)

        val dropped = disconnectBannerActions(kicked = false, hasRetainedChat = true)
        assertTrue(dropped.showReconnect)
        assertTrue(dropped.showDismiss)
        assertFalse(dropped.showAcknowledge)
        assertTrue(dropped.showViewChat)
        assertFalse(disconnectBannerActions(kicked = false, hasRetainedChat = false).showViewChat)
        assertFalse(DisconnectNotice(reason = "x").kicked)
        assertTrue(DisconnectNotice(reason = "x", kicked = true).kicked)
    }

    @Test
    fun shellsAndScreensExposeRecoveryBannersCancelAndReconnectControls() {
        val rootDir =
            listOf(File("."), File("..")).first {
                File(it, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").exists()
            }
        val hostSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val rootSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val designPackSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ui/DesignPackShells.kt").readText()
        val recoverySrc =
            File(
                rootDir,
                "app/src/main/kotlin/app/linkpoint/viewer/ui/ErrorRecoveryComponents.kt",
            ).readText()
        val loginSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()

        // ViewerHost wires monitor, recovery manager, reconnect-aware ViewerService retention/stop on DISCONNECTED, and login cancel.
        assertTrue(hostSrc.contains("networkMonitor = networkMonitor"))
        assertTrue(hostSrc.contains("errorRecoveryManager = errorRecoveryManager"))
        assertTrue(hostSrc.contains("app.stopService(Intent(app, ViewerService::class.java))"))
        assertTrue(hostSrc.contains("val willAutoReconnect ="))
        assertTrue(hostSrc.contains("if (!willAutoReconnect)"))
        assertTrue(hostSrc.contains("fun cancelLogin()"))
        assertTrue(hostSrc.contains("fun dismissDisconnectNotice()"))
        assertTrue(hostSrc.contains("fun retryActiveRecovery()"))

        // Root keeps Main mounted during RECONNECTING, passes safeTopBarPadding to ErrorRecoveryBanner in Zen mode, and shows Cancel on ConnectingScreen.
        assertTrue(rootSrc.contains("ConnectionState.RECONNECTING"))
        assertTrue(rootSrc.contains("ErrorRecoveryBanner(host, modifier = Modifier.safeTopBarPadding())"))
        assertTrue(rootSrc.contains("connecting_cancel_button"))
        assertTrue(rootSrc.contains("host.cancelLogin()"))

        val primitivesSrc =
            File(
                rootDir,
                "app/src/main/kotlin/app/linkpoint/viewer/ui/ShellChromePrimitives.kt",
            ).readText()
        // ShellTopBarFrame renders ErrorRecoveryBanner(host) in the Scaffold topBar slot and all 4 DesignPackShells mount it.
        assertTrue(primitivesSrc.contains("ErrorRecoveryBanner(host)"))
        val topBarBannerOccurrences =
            Regex(
                """ShellTopBarFrame\(\s*host\s*=\s*state\.host""",
            ).findAll(designPackSrc).count()
        assertTrue(
            "Expected ShellTopBarFrame(host = state.host in all 4 DesignPackShells, found $topBarBannerOccurrences",
            topBarBannerOccurrences >= 4,
        )

        // ErrorRecoveryComponents wires Safe Home to teleportHome() and removes raw jargon.
        assertTrue(recoverySrc.contains("host.session.teleportHome()"))
        assertTrue(recoverySrc.contains("ConnectionState.RECONNECTING"))
        assertFalse(recoverySrc.contains("System Recovery"))
        assertFalse(recoverySrc.contains("Diagnostic Telemetry"))

        // LoginScreen renders persistent disconnect banner with Reconnect and side-by-side Cancel.
        assertTrue(loginSrc.contains("lastDisconnectNotice"))
        assertTrue(loginSrc.contains("login_disconnect_banner"))
        assertTrue(loginSrc.contains("login_disconnect_dismiss"))
        assertTrue(loginSrc.contains("login_disconnect_reconnect"))
        assertTrue(loginSrc.contains("login_cancel_button"))
        assertTrue(loginSrc.contains("login_auto_reconnect_banner"))
        assertTrue(loginSrc.contains("login_auto_reconnect_cancel"))

        // ViewerHost wires SessionLifecycleTracker -> session.setAppForeground and AutoReconnectController.
        val mainActivitySrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        assertTrue(mainActivitySrc.contains("host.onActivityStarted()"))
        assertTrue(mainActivitySrc.contains("host.onActivityStopped()"))
        assertTrue(hostSrc.contains("session.setAppForeground(inForeground)"))
        assertTrue(hostSrc.contains("AutoReconnectController"))
        assertTrue(hostSrc.contains("val autoReconnectState"))
        assertTrue(recoverySrc.contains("host.autoReconnectState.collectAsState()"))
    }

    @Test
    fun sessionLifecycleTrackerReferenceCountsForegroundTransitionsCleanly() {
        val transitions = mutableListOf<Boolean>()
        val tracker = SessionLifecycleTracker(onTransition = { transitions += it })

        assertFalse(tracker.appInForeground.value)
        assertEquals(0, tracker.visibleActivityCount.value)

        // First activity starts -> foreground.
        tracker.onActivityStarted()
        assertTrue(tracker.appInForeground.value)
        assertEquals(1, tracker.visibleActivityCount.value)
        assertEquals(listOf(true), transitions)

        // Second activity starts before first stops (e.g. activity transition) -> stays foreground without duplicate emit.
        tracker.onActivityStarted()
        assertEquals(2, tracker.visibleActivityCount.value)
        tracker.onActivityStopped()
        assertTrue(tracker.appInForeground.value)
        assertEquals(1, tracker.visibleActivityCount.value)
        assertEquals(listOf(true), transitions)

        // Last visible activity stops -> background.
        tracker.onActivityStopped()
        assertFalse(tracker.appInForeground.value)
        assertEquals(0, tracker.visibleActivityCount.value)
        assertEquals(listOf(true, false), transitions)

        // Extra stop does not underflow or re-emit.
        tracker.onActivityStopped()
        assertEquals(0, tracker.visibleActivityCount.value)
        assertEquals(listOf(true, false), transitions)

        // Returning to foreground emits true again.
        tracker.onActivityStarted()
        assertTrue(tracker.appInForeground.value)
        assertEquals(listOf(true, false, true), transitions)
    }
}
