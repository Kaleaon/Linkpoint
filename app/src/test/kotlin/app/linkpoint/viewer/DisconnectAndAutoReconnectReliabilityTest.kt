package app.linkpoint.viewer

import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Behavioral and contract unit tests covering:
 * - Simulator `KickUser` stopping auto-reconnect and `ViewerService` even across dispatchers.
 * - Auto-reconnect timeout cleanup cancelling `loginJob`, calling `session.cancelConnection()`,
 *   and resetting `loginUi` so Attempt 2 starts cleanly from `DISCONNECTED`.
 * - Hosted `Grid.LOCAL` auto-reconnect gating and `remember = false` preservation.
 * - Single connect-time FGS sync path in `ViewerHost`.
 */
class DisconnectAndAutoReconnectReliabilityTest {

    private fun resolveHostFile(): File {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        if (direct.exists()) return direct
        return File("app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
    }

    @Test
    fun kickDisconnectStopsAutoReconnectAndViewerServiceEvenWhenCollectorsRaceAcrossDispatchers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 200L,
                maxDelayMs = 200L,
            )
            val stateFlow = MutableStateFlow(ConnectionState.CONNECTED)
            val noticesFlow = MutableSharedFlow<ViewerNotice>(extraBufferCapacity = 8)

            val userWantsConnected = AtomicBoolean(true)
            val lastDisconnectWasKick = AtomicBoolean(false)
            val stopServiceCount = AtomicInteger(0)
            val loginAttempts = AtomicInteger(0)
            val disconnectHandled = CompletableDeferred<Unit>()
            val kickHandled = CompletableDeferred<Unit>()

            val stateSubscribed = CompletableDeferred<Unit>()
            val noticesSubscribed = CompletableDeferred<Unit>()

            // Collector 1 (Dispatchers.Default): reacts to DISCONNECTED (simulates racing ahead of notices).
            val stateJob = scope.launch(Dispatchers.Default) {
                stateSubscribed.complete(Unit)
                stateFlow.collect { st ->
                    if (st == ConnectionState.DISCONNECTED) {
                        val canStart = userWantsConnected.get() && !lastDisconnectWasKick.get()
                        if (!canStart) {
                            stopServiceCount.incrementAndGet()
                        } else {
                            controller.start(
                                shouldContinue = { userWantsConnected.get() },
                                attemptReconnect = {
                                    loginAttempts.incrementAndGet()
                                    ReconnectAttemptResult.RETRY
                                },
                            )
                        }
                        disconnectHandled.complete(Unit)
                    }
                }
            }

            // Collector 2 (Dispatchers.IO): intentionally waits until DISCONNECTED was already processed,
            // proving that the ViewerNotice.Disconnected(kicked = true) handler still cancels reconnect
            // and stops ViewerService even in the worst-case cross-dispatcher ordering.
            val noticesJob = scope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                noticesSubscribed.complete(Unit)
                noticesFlow.collect { notice ->
                    if (notice is ViewerNotice.Disconnected && notice.kicked) {
                        disconnectHandled.await()
                        lastDisconnectWasKick.set(true)
                        userWantsConnected.set(false)
                        controller.cancel()
                        stopServiceCount.incrementAndGet()
                        kickHandled.complete(Unit)
                    }
                }
            }

            withTimeout(2_000L) {
                stateSubscribed.await()
                noticesSubscribed.await()
            }

            // Emit notice before DISCONNECTED state (as ViewerSession does now).
            assertTrue(noticesFlow.tryEmit(ViewerNotice.Disconnected("Kicked", kicked = true)))
            stateFlow.value = ConnectionState.DISCONNECTED

            withTimeout(5_000L) { kickHandled.await() }
            // Wait past the controller's 200ms backoff window to verify no reconnect attempt fires.
            delay(300L)

            assertFalse("userWantsConnected must be false after kick", userWantsConnected.get())
            assertEquals("AutoReconnectController must be Idle after kick", AutoReconnectState.Idle, controller.state.value)
            assertEquals("No auto-reconnect attempt may run after kick", 0, loginAttempts.get())
            assertTrue("stopViewerService must be called after kick", stopServiceCount.get() >= 1)

            stateJob.cancel()
            noticesJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryTimeoutCancelsStalledLoginJobAndSessionSoAttempt2Succeeds() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 10L,
                maxDelayMs = 10L,
            )

            val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
            val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
            var loginJob: Job? = null
            val attempt1JobCancelled = AtomicBoolean(false)
            val cancelConnectionCalls = AtomicInteger(0)
            val attemptsStarted = AtomicInteger(0)
            val connected = CompletableDeferred<Unit>()

            val started = controller.start(
                shouldContinue = { connectionState.value != ConnectionState.CONNECTED },
                attemptReconnect = { attempt ->
                    // Mirrors ViewerHost.scheduleAutoReconnect()'s guard: must start from DISCONNECTED.
                    if (connectionState.value != ConnectionState.DISCONNECTED) {
                        return@start ReconnectAttemptResult.ABORT
                    }
                    attemptsStarted.incrementAndGet()
                    loginUi.value = LoginUi.Working
                    connectionState.value = ConnectionState.CONNECTING

                    if (attempt == 1) {
                        // Simulate a stalled login attempt that exceeds the timeout.
                        loginJob = scope.launch {
                            try {
                                delay(60_000L)
                            } finally {
                                attempt1JobCancelled.set(true)
                            }
                        }
                    } else {
                        // Attempt 2 connects cleanly.
                        loginJob = scope.launch {
                            delay(15L)
                            connectionState.value = ConnectionState.CONNECTED
                            loginUi.value = LoginUi.Idle
                        }
                    }

                    val result = awaitReconnectAttempt(
                        isUserWantingConnected = { true },
                        connectionState = { connectionState.value },
                        loginUiState = { loginUi.value },
                        onNeedsMfa = {},
                        onTimeoutCleanup = {
                            loginJob?.cancel()
                            loginJob = null
                            cancelConnectionCalls.incrementAndGet()
                            connectionState.value = ConnectionState.DISCONNECTED
                            loginUi.value = LoginUi.Idle
                        },
                        timeoutMs = 60L,
                        pollIntervalMs = 10L,
                    )
                    if (result == ReconnectAttemptResult.CONNECTED) {
                        connected.complete(Unit)
                    }
                    result
                },
            )
            assertTrue(started)

            connected.await()
            assertEquals("Expected Attempt 1 (timeout) then Attempt 2 (connected)", 2, attemptsStarted.get())
            assertTrue("Stalled Attempt 1 loginJob must be cancelled on timeout", attempt1JobCancelled.get())
            assertEquals("session.cancelConnection() must be called once on timeout", 1, cancelConnectionCalls.get())
            assertEquals(ConnectionState.CONNECTED, connectionState.value)
            assertEquals(LoginUi.Idle, loginUi.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun canAutoReconnectCredentialsAllowsHostedLocalGridWithActiveLocalSecret() {
        assertTrue(
            "Hosted Grid.LOCAL session with active local secret must allow auto-reconnect",
            canAutoReconnectCredentials(
                grid = Grid.LOCAL,
                name = "Local Resident",
                secret = "",
                hasLocalSecret = true,
            ),
        )
        assertFalse(
            "Grid.LOCAL without active local secret and without password must not auto-reconnect",
            canAutoReconnectCredentials(
                grid = Grid.LOCAL,
                name = "Local Resident",
                secret = "",
                hasLocalSecret = false,
            ),
        )
        assertFalse(
            "External grid with empty secret must not auto-reconnect even if hasLocalSecret is true",
            canAutoReconnectCredentials(
                grid = Grid.AGNI,
                name = "External Resident",
                secret = "",
                hasLocalSecret = true,
            ),
        )
        assertTrue(
            "External grid with retained secret must allow auto-reconnect",
            canAutoReconnectCredentials(
                grid = Grid.AGNI,
                name = "External Resident",
                secret = "hunter2",
                hasLocalSecret = false,
            ),
        )
        assertFalse(
            "Blank resident name must never allow auto-reconnect",
            canAutoReconnectCredentials(
                grid = Grid.LOCAL,
                name = "   ",
                secret = "hunter2",
                hasLocalSecret = true,
            ),
        )
    }

    @Test
    fun viewerHostRetainsRememberFlagHandlesKicksAndUsesSingleConnectFgsSyncPath() {
        val hostSrc = resolveHostFile().readText()

        // Requirement 2: Kick handler cancels reconnect, clears userWantsConnected, and stops ViewerService.
        val kickBlock = hostSrc
            .substringAfter("is ViewerNotice.Disconnected -> {")
            .substringBefore("is ViewerNotice.Teleport -> {")
        assertTrue(kickBlock.contains("if (notice.kicked)"))
        assertTrue(kickBlock.contains("userWantsConnected = false"))
        assertTrue(kickBlock.contains("autoReconnectController.cancel()"))
        assertTrue(kickBlock.contains("stopViewerService()"))

        // Requirement 5: login() retains remember and scheduleAutoReconnect() reuses it instead of hardcoding true.
        assertTrue(hostSrc.contains("retainedRemember = remember"))
        val reconnectFn = hostSrc
            .substringAfter("private fun scheduleAutoReconnect()")
            .substringBefore("fun handleNotificationDeepLink(")
        assertTrue(reconnectFn.contains("val remember = retainedRemember"))
        assertTrue(reconnectFn.contains("remember = remember,"))
        assertFalse(
            "scheduleAutoReconnect must not hardcode remember = true",
            reconnectFn.contains("remember = true"),
        )

        // Requirement 6: startOrUpdateViewerService delegates to syncForegroundService, and CONNECTED syncs once.
        val startOrUpdateFn = hostSrc
            .substringAfter("private fun startOrUpdateViewerService(")
            .substringBefore("private fun scheduleAutoReconnect()")
        assertTrue(startOrUpdateFn.contains("syncForegroundService(statusOverride = statusText)"))
        assertFalse(startOrUpdateFn.contains("startForegroundService("))

        val connectedBranch = hostSrc
            .substringAfter("session.state.collect { st ->")
            .substringAfter("if (st == ConnectionState.CONNECTED) {")
            .substringBefore("if (st == ConnectionState.DISCONNECTED) {")
        assertEquals(
            "Expected exactly one syncForegroundService() call in ConnectionState.CONNECTED branch",
            1,
            Regex("""\bsyncForegroundService\(""").findAll(connectedBranch).count(),
        )
        assertFalse(connectedBranch.contains("updateForegroundServiceStatus("))
        assertFalse(connectedBranch.contains("ViewerService.updateNotification("))

        val loginFn = hostSrc
            .substringAfter("fun login(")
            .substringBefore("fun cancelLogin()")
        assertFalse(
            "login() must not call startOrUpdateViewerService() directly on connect",
            loginFn.contains("startOrUpdateViewerService("),
        )
    }
}
