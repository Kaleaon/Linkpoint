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
import kotlinx.coroutines.flow.first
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
                        userWantsConnected = MutableStateFlow(true),
                        connectionState = connectionState,
                        loginUiState = loginUi,
                        onNeedsMfa = {},
                        onTimeoutCleanup = {
                            loginJob?.cancel()
                            loginJob = null
                            cancelConnectionCalls.incrementAndGet()
                            connectionState.value = ConnectionState.DISCONNECTED
                            loginUi.value = LoginUi.Idle
                        },
                        timeoutMs = 60L,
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

    @Test
    fun awaitReconnectAttemptAbortsOnPermanentFailureCodesAndRetriesAlreadyLoggedIn() = runBlocking {
        val permanentCodes = listOf(
            "bad_credentials",
            "terms",
            "update_required",
            "critical_message",
            "account_disabled",
            "mfa_required",
            "mfa_failed",
        )
        for (code in permanentCodes) {
            val abortedCodes = ArrayList<String?>()
            val timeoutCleanups = AtomicInteger(0)
            val result = awaitReconnectAttempt(
                userWantsConnected = MutableStateFlow(true),
                connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
                loginUiState = MutableStateFlow<LoginUi>(LoginUi.Failed(message = "Failed: $code", code = code)),
                onNeedsMfa = {},
                onPermanentFailure = { failedCode -> abortedCodes += failedCode },
                onTimeoutCleanup = { timeoutCleanups.incrementAndGet() },
                timeoutMs = 200L,
            )
            assertEquals(
                "Expected ABORT on first '$code' failure",
                ReconnectAttemptResult.ABORT,
                result,
            )
            assertEquals("Expected onPermanentFailure to run once for '$code'", listOf<String?>(code), abortedCodes)
            assertEquals("Timeout cleanup must not run on immediate permanent failure", 0, timeoutCleanups.get())
        }

        val retryableCodes = listOf("already_logged_in", "login_failed", "transport_error")
        for (code in retryableCodes) {
            val aborted = AtomicInteger(0)
            val result = awaitReconnectAttempt(
                userWantsConnected = MutableStateFlow(true),
                connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
                loginUiState = MutableStateFlow<LoginUi>(LoginUi.Failed(message = "Retryable: $code", code = code)),
                onNeedsMfa = {},
                onPermanentFailure = { aborted.incrementAndGet() },
                onTimeoutCleanup = {},
                timeoutMs = 200L,
            )
            assertEquals(
                "Expected RETRY for '$code'",
                ReconnectAttemptResult.RETRY,
                result,
            )
            assertEquals("onPermanentFailure must not run for retryable '$code'", 0, aborted.get())
        }
    }

    @Test
    fun backgroundCriticalMessageNeverSetsCriticalMessageSeenOrSendsCriticalReadTrue() {
        // Background auto-reconnect never records critical_message as seen and never sends criticalRead = true.
        assertFalse(
            shouldRecordCriticalMessageSeen(isAutoReconnect = true, failureCode = "critical_message"),
        )
        assertFalse(
            resolveCriticalReadFlag(
                isAutoReconnect = true,
                criticalMessageSeenGridKey = Grid.AGNI.key,
                gridKey = Grid.AGNI.key,
            ),
        )
        assertFalse(
            resolveCriticalReadFlag(
                isAutoReconnect = true,
                criticalMessageSeenGridKey = null,
                gridKey = Grid.AGNI.key,
            ),
        )

        // Interactive login records critical_message when shown to the user and only then sends criticalRead = true.
        assertTrue(
            shouldRecordCriticalMessageSeen(isAutoReconnect = false, failureCode = "critical_message"),
        )
        assertFalse(
            shouldRecordCriticalMessageSeen(isAutoReconnect = false, failureCode = "bad_credentials"),
        )
        assertFalse(
            resolveCriticalReadFlag(
                isAutoReconnect = false,
                criticalMessageSeenGridKey = null,
                gridKey = Grid.AGNI.key,
            ),
        )
        assertTrue(
            resolveCriticalReadFlag(
                isAutoReconnect = false,
                criticalMessageSeenGridKey = Grid.AGNI.key,
                gridKey = Grid.AGNI.key,
            ),
        )
        assertFalse(
            resolveCriticalReadFlag(
                isAutoReconnect = false,
                criticalMessageSeenGridKey = Grid.AGNI.key,
                gridKey = Grid.ADITI.key,
            ),
        )

        // Verify ViewerHost.kt wires isAutoReconnect = true from scheduleAutoReconnect() into login()
        // and guards both criticalMessageSeenGridKey and criticalRead through these helpers.
        val hostSrc = resolveHostFile().readText()
        val reconnectFn = hostSrc
            .substringAfter("private fun scheduleAutoReconnect()")
            .substringBefore("fun handleNotificationDeepLink(")
        assertTrue(reconnectFn.contains("isAutoReconnect = true,"))
        assertTrue(reconnectFn.contains("onPermanentFailure = {"))
        assertTrue(reconnectFn.contains("clearSessionNotifications()"))
        assertTrue(reconnectFn.contains("session.clearReconnectSnapshot()"))

        val loginFn = hostSrc
            .substringAfter("fun login(")
            .substringBefore("fun cancelLogin()")
        assertTrue(loginFn.contains("isAutoReconnect: Boolean = false"))
        assertTrue(loginFn.contains("resolveCriticalReadFlag("))
        assertTrue(loginFn.contains("shouldRecordCriticalMessageSeen("))
    }

    @Test
    fun viewerHostGuardsNotificationResetOnWillAutoReconnectAndClearsOnTerminalPaths() {
        val hostSrc = resolveHostFile().readText()

        val disconnectedBranch = hostSrc
            .substringAfter("if (st == ConnectionState.DISCONNECTED) {")
            .substringBefore("wasConnected = false")
        assertTrue(
            "DISCONNECTED handler must guard clearSessionNotifications() with !willAutoReconnect",
            disconnectedBranch.contains("if (!willAutoReconnect)") &&
                disconnectedBranch.contains("clearSessionNotifications()"),
        )
        assertFalse(
            "DISCONNECTED handler must not unconditionally call notificationPresentation.reset()",
            disconnectedBranch.contains("notificationPresentation.reset()"),
        )
        assertFalse(
            "DISCONNECTED handler must not unconditionally call backgroundNotifications.cancelAllBackgroundNotifications()",
            disconnectedBranch.contains("backgroundNotifications.cancelAllBackgroundNotifications()"),
        )

        val kickBlock = hostSrc
            .substringAfter("is ViewerNotice.Disconnected -> {")
            .substringBefore("is ViewerNotice.Teleport -> {")
        assertTrue(kickBlock.contains("clearSessionNotifications()"))
        assertTrue(kickBlock.contains("session.clearReconnectSnapshot()"))

        val clearTransientFn = hostSrc
            .substringAfter("private fun clearSessionTransientState(")
            .substringBefore("fun logout()")
        assertTrue(clearTransientFn.contains("clearSessionNotifications()"))

        // Verify terminal disconnect and reconnect-abort paths clear voice continuity while active retries preserve it.
        val notAutoReconnectBranch = disconnectedBranch
            .split("if (!willAutoReconnect) {")
            .last()
            .split("uiSoundPolicy.resetCooldowns()")
            .first()
        val clearVoicePos = notAutoReconnectBranch.split("session.clearVoiceContinuity()").first().length
        val directReplyPos = notAutoReconnectBranch.split("failTrackedDirectRepliesAfter").first().length
        assertTrue(
            "DISCONNECTED !willAutoReconnect branch must call session.clearVoiceContinuity() before async notification cleanup",
            "session.clearVoiceContinuity()" in notAutoReconnectBranch && clearVoicePos < directReplyPos,
        )
        assertTrue(
            "ViewerNotice.Disconnected(kicked = true) must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in kickBlock,
        )

        val abortFn = hostSrc
            .split("private fun abortInFlightLindenLoginAndConnection(")
            .last()
            .split("fun cancelLogin()")
            .first()
        assertTrue(
            "abortInFlightLindenLoginAndConnection() must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in abortFn,
        )

        val cancelLoginFn = hostSrc
            .split("fun cancelLogin() {")
            .last()
            .split("fun clearRetainedChat()")
            .first()
        assertTrue(
            "cancelLogin() must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in cancelLoginFn,
        )

        val reconnectFn = hostSrc
            .split("private fun scheduleAutoReconnect()")
            .last()
            .split("fun handleNotificationDeepLink(")
            .first()
        val onNeedsMfaBlock = reconnectFn
            .split("onNeedsMfa = {")
            .last()
            .split("onPermanentFailure = {")
            .first()
        val onPermanentFailureBlock = reconnectFn
            .split("onPermanentFailure = {")
            .last()
            .split("onTimeoutCleanup = {")
            .first()
        val onTimeoutCleanupBlock = reconnectFn
            .split("onTimeoutCleanup = {")
            .last()
            .split("onExhausted = {")
            .first()
        val onExhaustedBlock = reconnectFn
            .split("onExhausted = {")
            .last()
        assertTrue(
            "scheduleAutoReconnect onNeedsMfa must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in onNeedsMfaBlock,
        )
        assertTrue(
            "scheduleAutoReconnect onPermanentFailure must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in onPermanentFailureBlock,
        )
        assertFalse(
            "scheduleAutoReconnect onTimeoutCleanup must preserve voice continuity while retries remain",
            "session.clearVoiceContinuity()" in onTimeoutCleanupBlock,
        )
        assertTrue(
            "scheduleAutoReconnect onExhausted must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in onExhaustedBlock,
        )

        val setAutoReconnectFn = hostSrc
            .split("fun setAutoReconnect(on: Boolean) {")
            .last()
            .split("fun setKeepWifiOn(")
            .first()
        val abortReconnectBranch = setAutoReconnectFn
            .split("if (wasAutoReconnectActive && session.state.value != ConnectionState.CONNECTED) {")
            .last()
            .split("} else {")
            .first()
        val disconnectedAutoReconnectBranch = setAutoReconnectFn
            .split("} else {")
            .last()
        assertTrue(
            "setAutoReconnect(false) abort-reconnect branch must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in abortReconnectBranch,
        )
        assertTrue(
            "setAutoReconnect(false) disconnected branch must call session.clearVoiceContinuity()",
            "session.clearVoiceContinuity()" in disconnectedAutoReconnectBranch,
        )
    }

    @Test
    fun wifiLockStaysHeldContinuouslyAcrossDisconnectAutoReconnectAndLoginHandshake() {
        var held = false
        var acquireCount = 0
        var releaseCount = 0
        val lockManager = PowerAndWifiLockManager(
            wifiLockFactory = {
                object : WifiLockHandle {
                    override val isHeld: Boolean get() = held
                    override fun acquire() {
                        held = true
                        acquireCount++
                    }

                    override fun release() {
                        held = false
                        releaseCount++
                    }
                }
            },
            wakeLockFactory = { null },
        )

        fun sync(
            state: ConnectionState,
            loginInProgress: Boolean = false,
            autoReconnectActive: Boolean = false,
            keepWifiOn: Boolean = true,
            voiceContinuityActive: Boolean = false,
        ) {
            lockManager.syncWifiLock(
                keepWifiOn = keepWifiOn,
                sessionActive = isEffectiveSessionActive(
                    connectionState = state,
                    loginInProgress = loginInProgress,
                    autoReconnectActive = autoReconnectActive,
                ),
                voiceContinuityActive = voiceContinuityActive,
            )
        }

        // 1. Connected session acquires the Wi-Fi lock.
        sync(state = ConnectionState.CONNECTED)
        assertTrue(lockManager.isWifiLockHeld)
        assertEquals(1, acquireCount)
        assertEquals(0, releaseCount)

        // 2. Unexpected disconnect with willAutoReconnect = true keeps lock held without release.
        sync(state = ConnectionState.DISCONNECTED, autoReconnectActive = true)
        assertTrue(lockManager.isWifiLockHeld)
        assertEquals(0, releaseCount)

        // 3. WaitingForNetwork, Scheduled, and Attempting all keep lock held continuously.
        for (reconnectState in listOf(
            AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 10),
            AutoReconnectState.Scheduled(attempt = 1, maxAttempts = 10, delayMs = 2_000L),
            AutoReconnectState.Attempting(attempt = 1, maxAttempts = 10),
        )) {
            assertTrue("Expected active auto-reconnect for $reconnectState", isAutoReconnectStateActive(reconnectState))
            val duringLogin = reconnectState is AutoReconnectState.Attempting
            sync(
                state = ConnectionState.DISCONNECTED,
                loginInProgress = duringLogin,
                autoReconnectActive = isAutoReconnectStateActive(reconnectState),
            )
            assertTrue("Wi-Fi lock must remain held during $reconnectState", lockManager.isWifiLockHeld)
            assertEquals("Wi-Fi lock must never be released during $reconnectState", 0, releaseCount)
        }

        // 4. Transport enters CONNECTING then CONNECTED; lock remains held with zero releases.
        sync(state = ConnectionState.CONNECTING, loginInProgress = true, autoReconnectActive = true)
        sync(state = ConnectionState.CONNECTED, loginInProgress = false, autoReconnectActive = false)
        assertTrue(lockManager.isWifiLockHeld)
        assertEquals(1, acquireCount)
        assertEquals(0, releaseCount)
    }

    @Test
    fun wifiLockHeldDuringLoginWorkingAndReleasedOnTerminalStates() {
        var held = false
        var releaseCount = 0
        val lockManager = PowerAndWifiLockManager(
            wifiLockFactory = {
                object : WifiLockHandle {
                    override val isHeld: Boolean get() = held
                    override fun acquire() {
                        held = true
                    }

                    override fun release() {
                        held = false
                        releaseCount++
                    }
                }
            },
            wakeLockFactory = { null },
        )

        // Interactive login starts (LoginUi.Working while session.state == DISCONNECTED).
        lockManager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.DISCONNECTED,
                loginInProgress = true,
                autoReconnectActive = false,
            ),
        )
        assertTrue("Wi-Fi lock must be held while LoginUi.Working is active", lockManager.isWifiLockHeld)

        // Login fails/cancels without auto-reconnect -> released immediately.
        lockManager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.DISCONNECTED,
                loginInProgress = false,
                autoReconnectActive = false,
            ),
        )
        assertFalse("Wi-Fi lock must be released when login fails/cancels", lockManager.isWifiLockHeld)
        assertEquals(1, releaseCount)

        // Auto-reconnect Exhausted and Idle are inactive -> release lock immediately.
        assertFalse(isAutoReconnectStateActive(AutoReconnectState.Idle))
        assertFalse(isAutoReconnectStateActive(AutoReconnectState.Exhausted(attempts = 10)))

        // Re-acquire during auto-reconnect, then verify LOGGING_OUT releases immediately.
        lockManager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = true,
            ),
        )
        assertTrue(lockManager.isWifiLockHeld)
        lockManager.syncWifiLock(
            keepWifiOn = true,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.LOGGING_OUT,
                loginInProgress = false,
                autoReconnectActive = false,
            ),
        )
        assertFalse("Explicit logout (LOGGING_OUT) must release Wi-Fi lock", lockManager.isWifiLockHeld)
        assertEquals(2, releaseCount)

        // Voice continuity alone also keeps lock held during auto-reconnect when keep_wifi_on is false.
        lockManager.syncWifiLock(
            keepWifiOn = false,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = true,
            ),
            voiceContinuityActive = true,
        )
        assertTrue("Voice continuity must keep Wi-Fi lock held during auto-reconnect", lockManager.isWifiLockHeld)

        // Exhausted releases lock even when voiceContinuityActive is true.
        lockManager.syncWifiLock(
            keepWifiOn = false,
            sessionActive = isEffectiveSessionActive(
                connectionState = ConnectionState.DISCONNECTED,
                autoReconnectActive = isAutoReconnectStateActive(AutoReconnectState.Exhausted(attempts = 10)),
            ),
            voiceContinuityActive = true,
        )
        assertFalse("AutoReconnectState.Exhausted must release Wi-Fi lock", lockManager.isWifiLockHeld)
    }

    @Test
    fun awaitReconnectAttemptReturnsRetryImmediatelyOnPostHttpHandshakeFailureAndReleasesWakeLock() = runBlocking {
        val userWantsConnected = MutableStateFlow(true)
        val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val loginUi = MutableStateFlow<LoginUi>(LoginUi.Working)
        val timeoutCleanups = AtomicInteger(0)

        var wakeHeld = false
        var wakeAcquireCount = 0
        var wakeReleaseCount = 0
        val lockManager = PowerAndWifiLockManager(
            wifiLockFactory = { null },
            wakeLockFactory = {
                object : WakeLockHandle {
                    override val isHeld: Boolean get() = wakeHeld
                    override fun acquire(timeoutMs: Long) {
                        wakeHeld = true
                        wakeAcquireCount++
                    }

                    override fun release() {
                        wakeHeld = false
                        wakeReleaseCount++
                    }
                }
            },
        )

        val driver = launch(Dispatchers.Default) {
            userWantsConnected.subscriptionCount.first { it > 0 }
            connectionState.subscriptionCount.first { it > 0 }
            loginUi.subscriptionCount.first { it > 0 }
            delay(20L)
            // HTTP login succeeds, session enters CONNECTING, loginUi resets to Idle.
            connectionState.value = ConnectionState.CONNECTING
            loginUi.value = LoginUi.Idle
            delay(20L)
            // Region simulator rejects/drops the UDP handshake -> session returns to DISCONNECTED.
            connectionState.value = ConnectionState.DISCONNECTED
        }

        val startNanos = System.nanoTime()
        val result = lockManager.withWakeLock("auto_reconnect_attempt") {
            assertTrue("Partial wake lock should be held while awaiting handshake", lockManager.isWakeLockHeld)
            awaitReconnectAttempt(
                userWantsConnected = userWantsConnected,
                connectionState = connectionState,
                loginUiState = loginUi,
                onNeedsMfa = {},
                onTimeoutCleanup = { timeoutCleanups.incrementAndGet() },
                timeoutMs = 45_000L,
            )
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
        driver.join()

        assertEquals(ReconnectAttemptResult.RETRY, result)
        assertEquals("Fast handshake failure must not run timeout cleanup", 0, timeoutCleanups.get())
        assertTrue("Expected fast failure detection well under 1s, took ${elapsedMs}ms", elapsedMs < 1_000L)
        assertFalse("Partial wake lock must be released immediately after handshake failure", lockManager.isWakeLockHeld)
        assertEquals(1, wakeAcquireCount)
        assertEquals(1, wakeReleaseCount)
    }

    @Test
    fun awaitReconnectAttemptIgnoresInitialIdleDisconnectedRaceWindowUntilAttemptProgresses() = runBlocking {
        val userWantsConnected = MutableStateFlow(true)
        val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
        val timeoutCleanups = AtomicInteger(0)

        val driver = launch(Dispatchers.Default) {
            userWantsConnected.subscriptionCount.first { it > 0 }
            connectionState.subscriptionCount.first { it > 0 }
            loginUi.subscriptionCount.first { it > 0 }
            delay(30L)
            loginUi.value = LoginUi.Working
            delay(20L)
            connectionState.value = ConnectionState.CONNECTING
            loginUi.value = LoginUi.Idle
            delay(20L)
            connectionState.value = ConnectionState.CONNECTED
        }

        val result = awaitReconnectAttempt(
            userWantsConnected = userWantsConnected,
            connectionState = connectionState,
            loginUiState = loginUi,
            onNeedsMfa = {},
            onTimeoutCleanup = { timeoutCleanups.incrementAndGet() },
            timeoutMs = 5_000L,
        )
        driver.join()

        assertEquals(ReconnectAttemptResult.CONNECTED, result)
        assertEquals(0, timeoutCleanups.get())
    }

    @Test
    fun awaitReconnectAttemptAbortsImmediatelyOnUserDisconnectReleasesWakeLockAndStopsController() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 10L,
                maxDelayMs = 10L,
            )
            val userWantsConnected = MutableStateFlow(true)
            val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
            val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
            val timeoutCleanups = AtomicInteger(0)
            val attemptsStarted = AtomicInteger(0)
            val attemptStarted = CompletableDeferred<Unit>()
            val attemptResult = CompletableDeferred<ReconnectAttemptResult>()

            var wakeHeld = false
            var wakeReleaseCount = 0
            val lockManager = PowerAndWifiLockManager(
                wifiLockFactory = { null },
                wakeLockFactory = {
                    object : WakeLockHandle {
                        override val isHeld: Boolean get() = wakeHeld
                        override fun acquire(timeoutMs: Long) {
                            wakeHeld = true
                        }

                        override fun release() {
                            wakeHeld = false
                            wakeReleaseCount++
                        }
                    }
                },
            )

            val started = controller.start(
                shouldContinue = { userWantsConnected.value && connectionState.value != ConnectionState.CONNECTED },
                attemptReconnect = {
                    attemptsStarted.incrementAndGet()
                    loginUi.value = LoginUi.Working
                    connectionState.value = ConnectionState.CONNECTING
                    attemptStarted.complete(Unit)
                    val res = lockManager.withWakeLock("auto_reconnect_attempt") {
                        awaitReconnectAttempt(
                            userWantsConnected = userWantsConnected,
                            connectionState = connectionState,
                            loginUiState = loginUi,
                            onNeedsMfa = {},
                            onTimeoutCleanup = {
                                timeoutCleanups.incrementAndGet()
                                connectionState.value = ConnectionState.DISCONNECTED
                                loginUi.value = LoginUi.Idle
                            },
                            timeoutMs = 45_000L,
                        )
                    }
                    attemptResult.complete(res)
                    res
                },
            )
            assertTrue(started)

            withTimeout(2_000L) { attemptStarted.await() }
            val startNanos = System.nanoTime()
            userWantsConnected.value = false

            val result = withTimeout(2_000L) { attemptResult.await() }
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
            delay(50L)

            assertEquals(ReconnectAttemptResult.ABORT, result)
            assertTrue("Expected immediate abort on user disconnect, took ${elapsedMs}ms", elapsedMs < 1_000L)
            assertEquals("onTimeoutCleanup must run once on user abort", 1, timeoutCleanups.get())
            assertFalse("Partial wake lock must be released immediately on user abort", lockManager.isWakeLockHeld)
            assertEquals(1, wakeReleaseCount)
            assertEquals("AutoReconnectController must stop after ABORT", AutoReconnectState.Idle, controller.state.value)
            assertEquals("No second reconnect attempt may start after ABORT", 1, attemptsStarted.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun controllerCancelMidAttemptRunsNonCancellableCleanupCancelsLoginJobAndReleasesWakeLock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 1L,
                maxDelayMs = 1L,
            )
            val userWantsConnected = MutableStateFlow(true)
            val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
            val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
            val cleanupCount = AtomicInteger(0)
            val cancelSessionCount = AtomicInteger(0)
            val cleanupCompleted = CompletableDeferred<Unit>()
            val attemptStarted = CompletableDeferred<Unit>()
            val attemptFinished = CompletableDeferred<Unit>()
            var activeLoginJob: Job? = null
            var detachedLoginJob: Job? = null

            var wakeHeld = false
            var wakeReleaseCount = 0
            val lockManager = PowerAndWifiLockManager(
                wifiLockFactory = { null },
                wakeLockFactory = {
                    object : WakeLockHandle {
                        override val isHeld: Boolean get() = wakeHeld
                        override fun acquire(timeoutMs: Long) {
                            wakeHeld = true
                        }

                        override fun release() {
                            wakeHeld = false
                            wakeReleaseCount++
                        }
                    }
                },
            )

            val started = controller.start(
                shouldContinue = { userWantsConnected.value && connectionState.value != ConnectionState.CONNECTED },
                attemptReconnect = {
                    try {
                        lockManager.withWakeLock("auto_reconnect_attempt") {
                            loginUi.value = LoginUi.Working
                            connectionState.value = ConnectionState.CONNECTING
                            val launched = scope.launch {
                                CompletableDeferred<Unit>().await()
                            }
                            activeLoginJob = launched
                            detachedLoginJob = launched
                            attemptStarted.complete(Unit)
                            awaitReconnectAttempt(
                                userWantsConnected = userWantsConnected,
                                connectionState = connectionState,
                                loginUiState = loginUi,
                                onNeedsMfa = {},
                                onTimeoutCleanup = {
                                    cleanupCount.incrementAndGet()
                                    val _ = cleanupCancelledReconnectAttempt(
                                        attemptLoginJob = launched,
                                        currentLoginJob = { activeLoginJob },
                                        clearLoginJobIfSame = { target ->
                                            if (activeLoginJob === target) {
                                                activeLoginJob = null
                                            }
                                        },
                                        connectionState = { connectionState.value },
                                        cancelSessionConnection = {
                                            cancelSessionCount.incrementAndGet()
                                            connectionState.value = ConnectionState.DISCONNECTED
                                        },
                                        resetLoginUi = {
                                            loginUi.value = LoginUi.Idle
                                        },
                                    )
                                    cleanupCompleted.complete(Unit)
                                },
                                timeoutMs = 45_000L,
                            )
                        }
                    } finally {
                        // cleanupCompleted fires inside onTimeoutCleanup, before
                        // awaitReconnectAttempt rethrows and withWakeLock's
                        // finally releases the wake lock. Barrier on the whole
                        // attempt unwinding so the release assertions below are
                        // deterministic (and happens-after the release writes).
                        attemptFinished.complete(Unit)
                    }
                },
            )
            assertTrue(started)

            withTimeout(2_000L) { attemptStarted.await() }
            withTimeout(2_000L) { userWantsConnected.subscriptionCount.first { it > 0 } }
            assertTrue("Detached login job should be active before cancel", detachedLoginJob?.isActive == true)

            controller.cancel()

            withTimeout(2_000L) { cleanupCompleted.await() }
            withTimeout(2_000L) { attemptFinished.await() }
            detachedLoginJob?.join()

            assertEquals("onTimeoutCleanup must run once on controller.cancel()", 1, cleanupCount.get())
            assertEquals("session.cancelConnection must run once on controller.cancel()", 1, cancelSessionCount.get())
            assertTrue("Detached loginJob must be cancelled on controller.cancel()", detachedLoginJob?.isCancelled == true)
            assertEquals("activeLoginJob reference must be cleared", null, activeLoginJob)
            assertEquals(ConnectionState.DISCONNECTED, connectionState.value)
            assertEquals(LoginUi.Idle, loginUi.value)
            assertFalse("Partial wake lock must be released on controller.cancel()", lockManager.isWakeLockHeld)
            assertEquals(1, wakeReleaseCount)
            assertEquals(AutoReconnectState.Idle, controller.state.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun controllerCancelAfterConnectedSkipsCleanupAndPreservesLiveSession() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 1L,
                maxDelayMs = 1L,
            )
            val userWantsConnected = MutableStateFlow(true)
            val connectionState = MutableStateFlow(ConnectionState.CONNECTING)
            val loginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
            val cleanupCount = AtomicInteger(0)
            val attemptEntered = CompletableDeferred<Unit>()
            val attemptFinished = CompletableDeferred<Unit>()

            val started = controller.start(
                shouldContinue = { userWantsConnected.value },
                attemptReconnect = {
                    attemptEntered.complete(Unit)
                    try {
                        awaitReconnectAttempt(
                            userWantsConnected = userWantsConnected,
                            connectionState = connectionState,
                            loginUiState = loginUi,
                            onNeedsMfa = {},
                            onTimeoutCleanup = {
                                cleanupCount.incrementAndGet()
                                connectionState.value = ConnectionState.DISCONNECTED
                            },
                            timeoutMs = 45_000L,
                        )
                    } finally {
                        attemptFinished.complete(Unit)
                    }
                },
            )
            assertTrue(started)

            withTimeout(2_000L) { attemptEntered.await() }
            withTimeout(2_000L) { connectionState.subscriptionCount.first { it > 0 } }

            // Simulate session.state.collect observing CONNECTED and immediately cancelling controller.
            connectionState.value = ConnectionState.CONNECTED
            controller.cancel()

            withTimeout(2_000L) { attemptFinished.await() }

            assertEquals("Cancellation after CONNECTED must not run onTimeoutCleanup", 0, cleanupCount.get())
            assertEquals("Live CONNECTED session must remain intact", ConnectionState.CONNECTED, connectionState.value)
            assertEquals(AutoReconnectState.Idle, controller.state.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleReconnectCleanupDoesNotClobberNewerManualLoginJobOrWorkingUi() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val reconnectJob = scope.launch { CompletableDeferred<Unit>().await() }
            val manualLoginJob = scope.launch { CompletableDeferred<Unit>().await() }
            var activeLoginJob: Job? = manualLoginJob
            val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
            val loginUi = MutableStateFlow<LoginUi>(LoginUi.Working)
            val cancelSessionCount = AtomicInteger(0)

            val performedFullCleanup = cleanupCancelledReconnectAttempt(
                attemptLoginJob = reconnectJob,
                currentLoginJob = { activeLoginJob },
                clearLoginJobIfSame = { target ->
                    if (activeLoginJob === target) {
                        activeLoginJob = null
                    }
                },
                connectionState = { connectionState.value },
                cancelSessionConnection = {
                    cancelSessionCount.incrementAndGet()
                },
                resetLoginUi = {
                    loginUi.value = LoginUi.Idle
                },
            )
            reconnectJob.join()

            assertFalse("Stale reconnect cleanup must not reset state when a newer manual login is active", performedFullCleanup)
            assertTrue("Old reconnect loginJob must still be cancelled", reconnectJob.isCancelled)
            assertTrue("Newer manual loginJob must remain active", manualLoginJob.isActive)
            assertEquals("activeLoginJob must still point to the manual loginJob", manualLoginJob, activeLoginJob)
            assertEquals("session.cancelConnection must not run for a newer manual login", 0, cancelSessionCount.get())
            assertEquals("LoginUi.Working for the manual login must not be overwritten", LoginUi.Working, loginUi.value)

            manualLoginJob.cancel()
            manualLoginJob.join()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun kickUserSessionFlagSuppressesAutoReconnectBeforeNoticeDelivery() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertTrue(
                "Session kick flag alone must mark disconnect as kicked before notices.collect runs",
                isKickDisconnect(
                    hostLastDisconnectWasKick = false,
                    sessionLastDisconnectWasKick = true,
                ),
            )
            assertTrue(
                "Host kick flag alone must mark disconnect as kicked",
                isKickDisconnect(
                    hostLastDisconnectWasKick = true,
                    sessionLastDisconnectWasKick = false,
                ),
            )
            assertFalse(
                "Non-kick disconnect must not be marked as kicked",
                isKickDisconnect(
                    hostLastDisconnectWasKick = false,
                    sessionLastDisconnectWasKick = false,
                ),
            )

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = monitor,
                baseDelayMs = 1L,
                maxDelayMs = 1L,
            )
            val sessionKickFlag = AtomicBoolean(false)
            val hostKickFlag = AtomicBoolean(false)
            val userWantsConnected = AtomicBoolean(true)
            val stateFlow = MutableStateFlow(ConnectionState.CONNECTED)
            val disconnectHandled = CompletableDeferred<Unit>()
            val stopServiceCount = AtomicInteger(0)
            val reconnectAttempts = AtomicInteger(0)

            val stateJob = scope.launch {
                stateFlow.collect { st ->
                    if (st == ConnectionState.DISCONNECTED) {
                        val kickedDisconnect = isKickDisconnect(
                            hostLastDisconnectWasKick = hostKickFlag.get(),
                            sessionLastDisconnectWasKick = sessionKickFlag.get(),
                        )
                        val canStartAutoReconnect = userWantsConnected.get() && !kickedDisconnect
                        if (!canStartAutoReconnect) {
                            stopServiceCount.incrementAndGet()
                        } else {
                            val _ = controller.start(
                                shouldContinue = { userWantsConnected.get() },
                                attemptReconnect = {
                                    reconnectAttempts.incrementAndGet()
                                    ReconnectAttemptResult.ABORT
                                },
                            )
                        }
                        disconnectHandled.complete(Unit)
                    }
                }
            }

            withTimeout(2_000L) { stateFlow.subscriptionCount.first { it > 0 } }

            // Incoming.KickUser sets session.lastDisconnectWasKick synchronously before teardown()
            // transitions state to DISCONNECTED, while notices.collect has not yet run.
            sessionKickFlag.set(true)
            stateFlow.value = ConnectionState.DISCONNECTED

            withTimeout(2_000L) { disconnectHandled.await() }

            assertEquals("KickUser must suppress auto-reconnect even before notice delivery", AutoReconnectState.Idle, controller.state.value)
            assertEquals("No reconnect attempt may start after KickUser", 0, reconnectAttempts.get())
            assertEquals("ViewerService must stop immediately on KickUser disconnect", 1, stopServiceCount.get())

            stateJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun awaitReconnectAttemptAbortsOnNeedsMfaAndCleansUpOnHungSocketTimeout() = runBlocking {
        val mfaCallbacks = AtomicInteger(0)
        val mfaCleanups = AtomicInteger(0)
        val mfaResult = awaitReconnectAttempt(
            userWantsConnected = MutableStateFlow(true),
            connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
            loginUiState = MutableStateFlow<LoginUi>(LoginUi.NeedsMfa("Enter 2FA code")),
            onNeedsMfa = { mfaCallbacks.incrementAndGet() },
            onTimeoutCleanup = { mfaCleanups.incrementAndGet() },
            timeoutMs = 5_000L,
        )
        assertEquals(ReconnectAttemptResult.ABORT, mfaResult)
        assertEquals(1, mfaCallbacks.get())
        assertEquals(0, mfaCleanups.get())

        val hungCleanups = AtomicInteger(0)
        val hungConnectionState = MutableStateFlow(ConnectionState.CONNECTING)
        val hungLoginUi = MutableStateFlow<LoginUi>(LoginUi.Idle)
        val hungResult = awaitReconnectAttempt(
            userWantsConnected = MutableStateFlow(true),
            connectionState = hungConnectionState,
            loginUiState = hungLoginUi,
            onNeedsMfa = {},
            onTimeoutCleanup = {
                hungCleanups.incrementAndGet()
                hungConnectionState.value = ConnectionState.DISCONNECTED
            },
            timeoutMs = 80L,
        )
        assertEquals(ReconnectAttemptResult.RETRY, hungResult)
        assertEquals(1, hungCleanups.get())
        assertEquals(ConnectionState.DISCONNECTED, hungConnectionState.value)
    }

    @Test
    fun shouldClearSessionAudioAndSnoozesOnLoginPreservesOnlySameSessionAutoReconnect() {
        assertFalse(
            "Same-grid same-account auto-reconnect must preserve metered audio override and until-relog snoozes",
            shouldClearSessionAudioAndSnoozesOnLogin(
                isAutoReconnect = true,
                sessionChanged = false,
            ),
        )
        assertTrue(
            "Auto-reconnect that resolves to a different grid or account must clear session audio and snoozes",
            shouldClearSessionAudioAndSnoozesOnLogin(
                isAutoReconnect = true,
                sessionChanged = true,
            ),
        )
        assertTrue(
            "Manual relog to the same grid and account must clear session audio and snoozes",
            shouldClearSessionAudioAndSnoozesOnLogin(
                isAutoReconnect = false,
                sessionChanged = false,
            ),
        )
        assertTrue(
            "Manual login to a different grid or account must clear session audio and snoozes",
            shouldClearSessionAudioAndSnoozesOnLogin(
                isAutoReconnect = false,
                sessionChanged = true,
            ),
        )
    }

    @Test
    fun terminalReconnectCallbacksClearMeteredAudioAndGroupSnoozesWhileTransientRetryPreservesThem() = runBlocking {
        var meteredAudioOverride = true
        var untilRelogSnoozes = setOf("group-1")

        fun clearTransientAudioAndSnoozes() {
            meteredAudioOverride = false
            untilRelogSnoozes = emptySet()
        }

        // 1. Transient failure (RETRY) must preserve both metered audio override and until-relog group snoozes.
        val retryResult = awaitReconnectAttempt(
            userWantsConnected = MutableStateFlow(true),
            connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
            loginUiState = MutableStateFlow<LoginUi>(LoginUi.Failed("Temporary network error", code = "network")),
            onNeedsMfa = ::clearTransientAudioAndSnoozes,
            onPermanentFailure = { clearTransientAudioAndSnoozes() },
            onTimeoutCleanup = {},
            timeoutMs = 5_000L,
        )
        assertEquals(ReconnectAttemptResult.RETRY, retryResult)
        assertTrue("Transient reconnect retry must preserve metered audio override", meteredAudioOverride)
        assertEquals("Transient reconnect retry must preserve until-relog group snoozes", setOf("group-1"), untilRelogSnoozes)

        // 2. Permanent login failure (e.g. bad credentials) must clear both states.
        val permanentResult = awaitReconnectAttempt(
            userWantsConnected = MutableStateFlow(true),
            connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
            loginUiState = MutableStateFlow<LoginUi>(LoginUi.Failed("Invalid credentials", code = "bad_credentials")),
            onNeedsMfa = ::clearTransientAudioAndSnoozes,
            onPermanentFailure = { clearTransientAudioAndSnoozes() },
            onTimeoutCleanup = {},
            timeoutMs = 5_000L,
        )
        assertEquals(ReconnectAttemptResult.ABORT, permanentResult)
        assertFalse("Permanent reconnect failure must clear metered audio override", meteredAudioOverride)
        assertTrue("Permanent reconnect failure must clear until-relog group snoozes", untilRelogSnoozes.isEmpty())

        // 3. MFA challenge during auto-reconnect must clear both states.
        meteredAudioOverride = true
        untilRelogSnoozes = setOf("group-2")
        val mfaResult = awaitReconnectAttempt(
            userWantsConnected = MutableStateFlow(true),
            connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
            loginUiState = MutableStateFlow<LoginUi>(LoginUi.NeedsMfa("MFA required")),
            onNeedsMfa = ::clearTransientAudioAndSnoozes,
            onPermanentFailure = { clearTransientAudioAndSnoozes() },
            onTimeoutCleanup = {},
            timeoutMs = 5_000L,
        )
        assertEquals(ReconnectAttemptResult.ABORT, mfaResult)
        assertFalse("MFA abort during auto-reconnect must clear metered audio override", meteredAudioOverride)
        assertTrue("MFA abort during auto-reconnect must clear until-relog group snoozes", untilRelogSnoozes.isEmpty())

        // 4. Exhausted auto-reconnect loop must clear both states via onExhausted.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            meteredAudioOverride = true
            untilRelogSnoozes = setOf("group-3")
            val exhaustedSignal = CompletableDeferred<Unit>()
            val controller = AutoReconnectController(
                scope = scope,
                networkMonitor = BasicNetworkMonitor(initialOnline = true),
                baseDelayMs = 1L,
                maxDelayMs = 1L,
                maxAttempts = 1,
            )
            val started = controller.start(
                shouldContinue = { true },
                attemptReconnect = { ReconnectAttemptResult.RETRY },
                onExhausted = {
                    clearTransientAudioAndSnoozes()
                    exhaustedSignal.complete(Unit)
                },
            )
            assertTrue(started)
            withTimeout(5_000L) { exhaustedSignal.await() }
            assertFalse("Exhausted auto-reconnect must clear metered audio override", meteredAudioOverride)
            assertTrue("Exhausted auto-reconnect must clear until-relog group snoozes", untilRelogSnoozes.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
