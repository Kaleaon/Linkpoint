package app.linkpoint.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source-contract and wiring tests for the session-scoped [app.linkpoint.core.OutboundChatQueue]
 * across [ViewerHost], [app.linkpoint.viewer.ui.ChatScreen], and
 * [app.linkpoint.viewer.notifications.ChatDirectReplyReceiver].
 */
class OutboundChatQueueIntegrationTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
            File("../app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun viewerHostOwnsQueueFlushesOnConnectedAndClearsOnLogoutOrTeardown() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(
            "ViewerHost must expose session-scoped outboundChatQueue",
            hostSrc.contains("val outboundChatQueue = OutboundChatQueue()"),
        )
        assertTrue(
            "ViewerHost must flush outboundChatQueue when ConnectionState.CONNECTED returns and reconcile notifications",
            hostSrc.contains("backgroundNotifications.onOutboundChatFlushed(report)"),
        )
        assertTrue(
            "ViewerHost must clear outboundChatQueue silently on logout / transient state reset",
            hostSrc.contains("quickRoutineRunner.stop(\"Session ended\")\n        outboundChatQueue.clear()"),
        )
        assertTrue(
            "ViewerHost must drain outboundChatQueue and notify failed direct replies on non-reconnecting disconnect",
            hostSrc.contains("backgroundNotifications.failTrackedDirectRepliesAfter(drainedQueuedIds)"),
        )
        assertTrue(
            "ViewerHost must drain outboundChatQueue when AutoReconnectState.Exhausted settles disconnected",
            hostSrc.contains("is AutoReconnectState.Exhausted -> {\n                        if (session.state.value == ConnectionState.DISCONNECTED) {\n                            val drainedIds = outboundChatQueue.drainAll().map { it.clientId }"),
        )
    }

    @Test
    fun viewerHostScopesQueueByGridAndAccountAndClearsOnGridTransitions() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(
            "ViewerHost.flushOutboundChatQueueOnConnect must pass currentGridKey and currentAccountId",
            hostSrc.contains("currentGridKey = currentGridKey") &&
                hostSrc.contains("currentAccountId = currentAccountId") &&
                hostSrc.contains("val currentAccountId = session.selfId"),
        )
        assertTrue(
            "ViewerHost.cancelLogin must clear outboundChatQueue and session notifications",
            hostSrc.contains("loginUi.value = LoginUi.Idle\n        outboundChatQueue.clear()\n        clearSessionNotifications()"),
        )
        assertTrue(
            "ViewerHost.enterWorld must clear outboundChatQueue and session notifications",
            hostSrc.contains("require(grid.kind == DestinationKind.LINKPOINT_WORLD) { \"not a world destination\" }\n        autoReconnectController.cancel()\n        outboundChatQueue.clear()\n        clearSessionNotifications()"),
        )
        assertTrue(
            "ViewerHost.switchActiveGridCacheLocked must clear outboundChatQueue and session notifications on grid change",
            hostSrc.contains("if (targetKey == caches.activeGridKey()) {\n            activeGridCacheKey.value = targetKey\n            return\n        }\n        outboundChatQueue.clear()\n        clearSessionNotifications()"),
        )
        assertTrue(
            "ViewerHost must wire sessionScopeProvider into BackgroundNotificationManager",
            hostSrc.contains("sessionScopeProvider = ::activeDirectReplySessionScope"),
        )
    }

    @Test
    fun shouldClearSessionStateOnLoginPreservesSameGridAutoReconnectAndClearsGridOrAccountSwitch() {
        assertFalse(
            "Same-grid auto-reconnect must preserve queued chat and notifications",
            shouldClearSessionStateOnLogin(
                isAutoReconnect = true,
                previousGridKey = "agni",
                targetGridKey = "agni",
                previousResidentName = "Alice Resident",
                targetResidentName = "Alice Resident",
            ),
        )
        assertFalse(
            "Manual re-login to same grid and resident (ignoring case/whitespace) does not clear prematurely",
            shouldClearSessionStateOnLogin(
                isAutoReconnect = false,
                previousGridKey = " AGNI ",
                targetGridKey = "agni",
                previousResidentName = "Alice Resident",
                targetResidentName = "alice resident",
            ),
        )
        assertTrue(
            "Manual login to a different grid must clear queued chat and notifications",
            shouldClearSessionStateOnLogin(
                isAutoReconnect = false,
                previousGridKey = "agni",
                targetGridKey = "aditi",
                previousResidentName = "Alice Resident",
                targetResidentName = "Alice Resident",
            ),
        )
        assertTrue(
            "Manual login to a different resident on the same grid must clear queued chat and notifications",
            shouldClearSessionStateOnLogin(
                isAutoReconnect = false,
                previousGridKey = "agni",
                targetGridKey = "agni",
                previousResidentName = "Alice Resident",
                targetResidentName = "Bob Resident",
            ),
        )
    }

    @Test
    fun chatScreenRendersQueuedBubblesWithTapToCancelAndQueuesWhileReconnecting() {
        val chatSrc = readAppSource("app/linkpoint/viewer/ui/ChatScreen.kt")

        assertTrue(
            "ChatScreen must collect host.outboundChatQueue.pendingMessages",
            chatSrc.contains("host.outboundChatQueue.pendingMessages.collectAsState()"),
        )
        assertTrue(
            "ChatScreen must enqueue local chat, 1:1 IM, and group chat when canQueueOutboundChat() is true",
            chatSrc.contains("host.enqueueLocalChat(") &&
                chatSrc.contains("host.enqueuePrivateIm(") &&
                chatSrc.contains("host.enqueueGroupChat("),
        )
        assertTrue(
            "ChatScreen must render QueuedChatBubble with localized status strings and cancel button",
            chatSrc.contains("private fun QueuedChatBubble(") &&
                chatSrc.contains("R.string.chat_queued_will_send_on_reconnect") &&
                chatSrc.contains("R.string.chat_queued_cancel") &&
                chatSrc.contains("chat_queued_cancel_\${queued.clientId}") &&
                chatSrc.contains("host.cancelQueuedChatMessage("),
        )
    }

    @Test
    fun directReplyReceiverAndPosterWireSessionScopeAndStaleSessionHandling() {
        val receiverSrc = readAppSource("app/linkpoint/viewer/notifications/ChatDirectReplyReceiver.kt")
        val notifSrc = readAppSource("app/linkpoint/viewer/BackgroundNotificationManager.kt")

        assertTrue(
            "ChatDirectReplyReceiver must check host.canQueueOutboundChat()",
            receiverSrc.contains("canQueueWhileReconnecting = { host?.canQueueOutboundChat() == true }"),
        )
        assertTrue(
            "ChatDirectReplyReceiver must enqueue private IM and group replies",
            receiverSrc.contains("host?.enqueuePrivateIm(") && receiverSrc.contains("host?.enqueueGroupChat("),
        )
        assertTrue(
            "ChatDirectReplyReceiver must post queued notification confirmation",
            receiverSrc.contains("onDirectReplyQueued(") && receiverSrc.contains("postDirectReplyQueued("),
        )
        assertTrue(
            "ChatDirectReplyReceiver must verify activeSessionScope and handle stale sessions",
            receiverSrc.contains("activeSessionScope = { host?.activeDirectReplySessionScope() }") &&
                receiverSrc.contains("onDirectReplyStaleSession(") &&
                receiverSrc.contains("postDirectReplyStaleSession("),
        )
        assertTrue(
            "AndroidBackgroundNotificationPoster must attach gridKey and accountId to buildReplyAction calls",
            notifSrc.contains("gridKey = sessionScope?.gridKey") &&
                notifSrc.contains("accountId = sessionScope?.accountId") &&
                notifSrc.contains("gridKey = sentScope?.gridKey") &&
                notifSrc.contains("gridKey = queuedScope?.gridKey"),
        )
    }
}
