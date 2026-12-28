package app.linkpoint.viewer.notifications

import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.mcp.McpToolPermission
import app.linkpoint.viewer.McpApprovalActionDispatcher
import app.linkpoint.viewer.McpApprovalActionSecurity
import app.linkpoint.viewer.McpApprovalNotificationActions
import app.linkpoint.viewer.McpApprovalNotificationController
import app.linkpoint.viewer.McpApprovalNotificationPoster
import app.linkpoint.viewer.McpApprovalNotificationSnapshot
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.applyNotificationDeepLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class McpApprovalNotificationTest {

    private class FakePoster : McpApprovalNotificationPoster {
        var channelEnsured = false
        val posted = CopyOnWriteArrayList<McpApprovalNotificationSnapshot>()
        var cancelCount = 0

        override fun ensureChannelRegistered() {
            channelEnsured = true
        }

        override fun postApproval(snapshot: McpApprovalNotificationSnapshot) {
            posted += snapshot
        }

        override fun cancelApproval() {
            cancelCount += 1
        }
    }

    private class FakeBridge : McpSessionBridge {
        val executedTools = CopyOnWriteArrayList<Pair<String, JsonObject>>()

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            executedTools += toolName to arguments
            return McpExecutionResult(text = "{\"ok\":true}")
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{\"uri\":\"$uri\"}")

        override fun onKillSwitchTriggered() = Unit
    }

    private fun samplePending(
        id: String = "req-1",
        clientName: String = "Claude Desktop",
        toolName: String = "send_local_chat",
        toolTitle: String = "Send Local Chat",
        category: McpToolCategory = McpToolCategory.SOCIAL,
        argumentsSummary: String = "message=\"On my way\"",
        createdAtMs: Long = 10_000L,
        expiresAtMs: Long = 55_000L,
        extensionsUsed: Int = 0,
        maxExtensions: Int = 10,
    ) = McpPendingApproval(
        id = id,
        clientName = clientName,
        toolName = toolName,
        toolTitle = toolTitle,
        category = category,
        argumentsSummary = argumentsSummary,
        createdAtMs = createdAtMs,
        expiresAtMs = expiresAtMs,
        canApproveForSession = true,
        extensionsUsed = extensionsUsed,
        maxExtensions = maxExtensions,
    )

    @Test
    fun `posts when backgrounded or in PiP and suppresses in full-screen foreground`() {
        val pending = MutableStateFlow<List<McpPendingApproval>>(emptyList())
        val inForeground = MutableStateFlow(true)
        val inPip = MutableStateFlow(false)
        val poster = FakePoster()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = McpApprovalNotificationController(
            scope = scope,
            pendingApprovals = pending,
            appInForeground = inForeground,
            isInPictureInPictureMode = inPip,
            poster = poster,
            clock = { 10_000L },
        )
        try {
            controller.start()
            assertTrue(poster.channelEnsured)
            assertTrue(poster.posted.isEmpty())
            assertEquals(0, poster.cancelCount)

            // Full-screen foreground: must suppress notification
            val req1 = samplePending(id = "req-1")
            pending.value = listOf(req1)
            assertTrue(poster.posted.isEmpty())
            assertEquals(0, poster.cancelCount)

            // Enter Picture-in-Picture while still foregrounded: must post
            inPip.value = true
            assertEquals(1, poster.posted.size)
            assertEquals("req-1", poster.posted.last().pending.id)
            assertEquals(1, poster.posted.last().queueCount)
            assertEquals(45_000L, poster.posted.last().remainingMs)
            assertFalse(poster.posted.last().onlyAlertOnce)
            assertFalse(poster.posted.last().untrustedRelayWarning)

            // Return to full-screen foreground: must cancel automatically
            inPip.value = false
            assertEquals(1, poster.cancelCount)

            // Move app to background: must post again
            inForeground.value = false
            assertEquals(2, poster.posted.size)
            assertFalse(poster.posted.last().onlyAlertOnce)

            // Queue second request behind head: updates quietly with queueCount=2
            val req2 = samplePending(id = "req-2", clientName = "Relay (untrusted: Remote Agent)")
            pending.value = listOf(req1, req2)
            assertEquals(3, poster.posted.size)
            assertEquals("req-1", poster.posted.last().pending.id)
            assertEquals(2, poster.posted.last().queueCount)
            assertTrue(poster.posted.last().onlyAlertOnce)

            // Advance queue to req2: alerts again and flags untrusted relay identity
            pending.value = listOf(req2)
            assertEquals(4, poster.posted.size)
            assertEquals("req-2", poster.posted.last().pending.id)
            assertEquals(1, poster.posted.last().queueCount)
            assertFalse(poster.posted.last().onlyAlertOnce)
            assertTrue(poster.posted.last().untrustedRelayWarning)

            // Queue empties: cancels automatically
            pending.value = emptyList()
            assertEquals(2, poster.cancelCount)
        } finally {
            controller.stop()
            scope.cancel()
        }
    }

    @Test
    fun `nonce verification rejects forged or stale intents and dispatches approve, deny, and extend`() = runBlocking {
        val bridge = FakeBridge()
        var now = 100_000L
        val policy = McpPolicyController(
            approvalTimeoutMs = 45_000L,
            clock = { now },
        )
        policy.setPermission("send_local_chat", McpToolPermission.ASK)

        val expectedNonce = "test-process-nonce-secret-value"
        val dispatcher = McpApprovalActionDispatcher(
            expectedNonceProvider = { expectedNonce },
            policyControllerProvider = { policy },
        )

        // 1. Trigger an ASK-guarded tool call and verify invalid nonce + stale ID do nothing
        val call1 = async {
            policy.authorizeAndExecuteTool(
                clientName = "Claude Desktop",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("Hello")) },
                bridge = bridge,
            )
        }
        val pending1 = withTimeout(2_000L) {
            policy.pendingApprovals.first { it.isNotEmpty() }.first()
        }

        assertFalse(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, pending1.id, "wrong-nonce"))
        assertFalse(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, pending1.id, null))
        assertFalse(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, pending1.id, ""))
        assertFalse(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, "stale-request-id", expectedNonce))
        assertFalse(dispatcher.dispatch("unknown.action", pending1.id, expectedNonce))
        assertEquals(1, policy.pendingApprovals.value.size)

        // 2. Extend +45s with valid nonce
        val oldExpiry = pending1.expiresAtMs
        assertTrue(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_EXTEND, pending1.id, expectedNonce))
        val extended = policy.pendingApprovals.value.single()
        assertEquals(oldExpiry + McpPolicyController.APPROVAL_EXTENSION_INCREMENT_MS, extended.expiresAtMs)
        assertEquals(1, extended.extensionsUsed)

        // 3. Approve with valid nonce executes tool and records APPROVED_ONCE
        assertTrue(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, pending1.id, expectedNonce))
        val res1 = withTimeout(2_000L) { call1.await() }
        assertFalse(res1.isError)
        assertEquals(1, bridge.executedTools.size)
        assertEquals(McpAuditDecision.APPROVED_ONCE, policy.auditLog.value.first().decision)
        assertTrue(policy.pendingApprovals.value.isEmpty())

        // Replaying the same requestId after resolution is a safe no-op
        assertFalse(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_APPROVE, pending1.id, expectedNonce))

        // 4. Deny with valid nonce records DENIED_BY_USER and does not execute tool
        val call2 = async {
            policy.authorizeAndExecuteTool(
                clientName = "Claude Desktop",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("Denied")) },
                bridge = bridge,
            )
        }
        val pending2 = withTimeout(2_000L) {
            policy.pendingApprovals.first { it.isNotEmpty() }.first()
        }
        assertTrue(dispatcher.dispatch(McpApprovalNotificationActions.ACTION_DENY, pending2.id, expectedNonce))
        val res2 = withTimeout(2_000L) { call2.await() }
        assertTrue(res2.isError)
        assertEquals(1, bridge.executedTools.size)
        assertEquals(McpAuditDecision.DENIED_BY_USER, policy.auditLog.value.first().decision)
    }

    @Test
    fun `timeout expiration and kill switch cancel notification and preserve fail-safe deny`() = runBlocking {
        val bridge = FakeBridge()
        val policy = McpPolicyController(approvalTimeoutMs = 80L)
        policy.setPermission("send_local_chat", McpToolPermission.ASK)

        val inForeground = MutableStateFlow(false)
        val inPip = MutableStateFlow(false)
        val poster = FakePoster()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = McpApprovalNotificationController(
            scope = scope,
            pendingApprovals = policy.pendingApprovals,
            appInForeground = inForeground,
            isInPictureInPictureMode = inPip,
            poster = poster,
        )
        try {
            controller.start()

            // Timeout expires without user input -> TIMED_OUT + notification cancelled
            val timeoutRes = policy.authorizeAndExecuteTool(
                clientName = "Claude Desktop",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("Timeout test")) },
                bridge = bridge,
            )
            assertTrue(timeoutRes.isError)
            assertEquals(McpAuditDecision.TIMED_OUT, policy.auditLog.value.first().decision)
            assertTrue(poster.posted.isNotEmpty())
            assertEquals(1, poster.cancelCount)
            assertTrue(policy.pendingApprovals.value.isEmpty())

            // Kill Switch engages while request pending -> notification cancelled
            val longPolicy = McpPolicyController(approvalTimeoutMs = 45_000L)
            longPolicy.setPermission("send_local_chat", McpToolPermission.ASK)
            val poster2 = FakePoster()
            val controller2 = McpApprovalNotificationController(
                scope = scope,
                pendingApprovals = longPolicy.pendingApprovals,
                appInForeground = inForeground,
                isInPictureInPictureMode = inPip,
                poster = poster2,
            )
            controller2.start()
            val killedCall = async {
                longPolicy.authorizeAndExecuteTool(
                    clientName = "Claude Desktop",
                    toolName = "send_local_chat",
                    arguments = buildJsonObject { put("message", JsonPrimitive("Kill test")) },
                    bridge = bridge,
                )
            }
            val _ = withTimeout(2_000L) { longPolicy.pendingApprovals.first { it.isNotEmpty() } }
            assertEquals(1, poster2.posted.size)

            longPolicy.triggerKillSwitch("Test")
            val killedRes = withTimeout(2_000L) { killedCall.await() }
            assertTrue(killedRes.isError)
            assertEquals(1, poster2.cancelCount)
            controller2.stop()
        } finally {
            controller.stop()
            scope.cancel()
        }
    }

    @Test
    fun `NotificationDeepLink round-trips and routes MCP_CONTROL_CENTER`() {
        val original = NotificationDeepLink(destination = NotificationDestination.MCP_CONTROL_CENTER)
        val extras = original.toExtrasMap()
        assertEquals("mcp_control_center", extras[NotificationDeepLink.EXTRA_DESTINATION])

        val parsed = NotificationDeepLink.parseFromExtras(
            destination = extras[NotificationDeepLink.EXTRA_DESTINATION],
            targetId = extras[NotificationDeepLink.EXTRA_TARGET_ID],
            displayName = extras[NotificationDeepLink.EXTRA_DISPLAY_NAME],
        )
        assertNotNull(parsed)
        assertEquals(NotificationDestination.MCP_CONTROL_CENTER, parsed!!.destination)
        assertNull(parsed.targetId)

        var openedMcpControlCenter = false
        var openedWorldAlerts = false
        applyNotificationDeepLink(
            deepLink = parsed,
            knownName = { null },
            knownGroupName = { null },
            openPrivateIm = { _, _ -> },
            openGroupChat = { _, _, _ -> },
            openLocalChat = {},
            openChatTab = {},
            openWorldAlerts = { openedWorldAlerts = true },
            openMcpControlCenter = { openedMcpControlCenter = true },
        )
        assertTrue(openedMcpControlCenter)
        assertFalse(openedWorldAlerts)
    }

    @Test
    fun `McpApprovalActionSecurity constant-time verifier rejects mismatched lengths and whitespace-only values`() {
        val nonce = McpApprovalActionSecurity.processNonce
        assertTrue(nonce.length >= 32)
        assertTrue(McpApprovalActionSecurity.verifyNonce(nonce, nonce))
        assertFalse(McpApprovalActionSecurity.verifyNonce("${nonce}x", nonce))
        assertFalse(McpApprovalActionSecurity.verifyNonce(nonce.dropLast(1), nonce))
        assertFalse(McpApprovalActionSecurity.verifyNonce("   ", nonce))
        assertFalse(McpApprovalActionSecurity.verifyNonce(null, nonce))
    }

    @Test
    fun `suppresses posting and cancels active notification when Do Not Disturb or channel toggle disables alerts`() {
        val pending = MutableStateFlow<List<McpPendingApproval>>(emptyList())
        val inForeground = MutableStateFlow(false)
        val inPip = MutableStateFlow(false)
        val doNotDisturb = MutableStateFlow(false)
        val notifyMcpApprovals = MutableStateFlow(true)
        val poster = FakePoster()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = McpApprovalNotificationController(
            scope = scope,
            pendingApprovals = pending,
            appInForeground = inForeground,
            isInPictureInPictureMode = inPip,
            poster = poster,
            clock = { 10_000L },
            doNotDisturb = doNotDisturb,
            notifyMcpApprovals = notifyMcpApprovals,
        )
        try {
            controller.start()

            // Backgrounded with DND off and channel enabled -> posts notification.
            val req1 = samplePending(id = "req-1")
            pending.value = listOf(req1)
            assertEquals(1, poster.posted.size)
            assertEquals(0, poster.cancelCount)

            // Enabling DND cancels active notification immediately.
            doNotDisturb.value = true
            assertEquals(1, poster.cancelCount)

            // New approvals while DND is active stay suppressed in both background and PiP.
            val req2 = samplePending(id = "req-2")
            pending.value = listOf(req1, req2)
            inForeground.value = true
            inPip.value = true
            assertEquals(1, poster.posted.size)

            // Disabling DND while still in PiP posts the pending approval.
            doNotDisturb.value = false
            assertEquals(2, poster.posted.size)
            assertEquals("req-1", poster.posted.last().pending.id)
            assertFalse(poster.posted.last().onlyAlertOnce)

            // Disabling notifyMcpApprovals cancels the active PiP notification immediately.
            notifyMcpApprovals.value = false
            assertEquals(2, poster.cancelCount)

            // Switching to background while channel is disabled keeps it suppressed.
            inForeground.value = false
            inPip.value = false
            assertEquals(2, poster.posted.size)

            // Re-enabling notifyMcpApprovals posts again.
            notifyMcpApprovals.value = true
            assertEquals(3, poster.posted.size)
            assertFalse(poster.posted.last().onlyAlertOnce)
        } finally {
            controller.stop()
            scope.cancel()
        }
    }

    @Test
    fun `cancelForSessionReset dismisses active notification and keeps controller observing next session`() {
        val pending = MutableStateFlow<List<McpPendingApproval>>(emptyList())
        val inForeground = MutableStateFlow(false)
        val inPip = MutableStateFlow(false)
        val poster = FakePoster()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = McpApprovalNotificationController(
            scope = scope,
            pendingApprovals = pending,
            appInForeground = inForeground,
            isInPictureInPictureMode = inPip,
            poster = poster,
            clock = { 10_000L },
        )
        try {
            controller.start()
            pending.value = listOf(samplePending(id = "req-epoch-0"))
            assertEquals(1, poster.posted.size)
            assertEquals(0, poster.cancelCount)

            // Session teardown explicitly cancels the heads-up notification immediately.
            controller.cancelForSessionReset()
            assertEquals(1, poster.cancelCount)
            pending.value = emptyList()

            // A new session's pending approval still posts normally because observation stays active.
            pending.value = listOf(samplePending(id = "req-epoch-1").copy(sessionEpoch = 1L))
            assertEquals(2, poster.posted.size)
            assertEquals("req-epoch-1", poster.posted.last().pending.id)
            assertEquals(1L, poster.posted.last().pending.sessionEpoch)
            assertFalse(poster.posted.last().onlyAlertOnce)
        } finally {
            controller.stop()
            scope.cancel()
        }
    }

    @Test
    fun `dispatcher rejects stale session epoch actions for approve, deny, and extend`() = runBlocking {
        val bridge = FakeBridge()
        val policy = McpPolicyController(approvalTimeoutMs = 45_000L)
        policy.setPermission("send_local_chat", McpToolPermission.ASK)

        val expectedNonce = "test-session-epoch-nonce"
        val dispatcher = McpApprovalActionDispatcher(
            expectedNonceProvider = { expectedNonce },
            policyControllerProvider = { policy },
        )

        // Advance session epoch to 1 (simulating a grid or account switch)
        policy.resetSessionState(reason = "grid_switch", clearAuditLog = true)
        assertEquals(1L, policy.currentSessionEpoch())

        val call = async {
            policy.authorizeAndExecuteTool(
                clientName = "MainGridAgent",
                toolName = "send_local_chat",
                arguments = buildJsonObject { put("message", JsonPrimitive("Hello Main Grid")) },
                bridge = bridge,
            )
        }
        val pending = withTimeout(2_000L) {
            policy.pendingApprovals.first { it.isNotEmpty() }.first()
        }
        assertEquals(1L, pending.sessionEpoch)

        // Delayed notification actions carrying prior epoch 0 must be rejected
        assertFalse(
            dispatcher.dispatch(
                action = McpApprovalNotificationActions.ACTION_APPROVE,
                requestId = pending.id,
                providedNonce = expectedNonce,
                providedSessionEpoch = 0L,
            ),
        )
        assertFalse(
            dispatcher.dispatch(
                action = McpApprovalNotificationActions.ACTION_EXTEND,
                requestId = pending.id,
                providedNonce = expectedNonce,
                providedSessionEpoch = 0L,
            ),
        )
        assertFalse(
            dispatcher.dispatch(
                action = McpApprovalNotificationActions.ACTION_DENY,
                requestId = pending.id,
                providedNonce = expectedNonce,
                providedSessionEpoch = 0L,
            ),
        )
        assertEquals(1, policy.pendingApprovals.value.size)
        assertTrue(bridge.executedTools.isEmpty())

        // Matching epoch 1 succeeds
        assertTrue(
            dispatcher.dispatch(
                action = McpApprovalNotificationActions.ACTION_APPROVE,
                requestId = pending.id,
                providedNonce = expectedNonce,
                providedSessionEpoch = 1L,
            ),
        )
        val result = withTimeout(2_000L) { call.await() }
        assertFalse(result.isError)
        assertEquals(1, bridge.executedTools.size)
    }
}
