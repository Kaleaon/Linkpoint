package app.linkpoint.viewer.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.McpApprovalActionDispatcher
import app.linkpoint.viewer.McpApprovalNotificationActions
import app.linkpoint.viewer.McpRuntime

/**
 * Non-exported broadcast receiver handling inline **Approve**, **Deny**, and **Extend +45s**
 * actions tapped from high-priority MCP approval notifications.
 */
class McpApprovalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val dispatcher = McpApprovalActionDispatcher(
            policyControllerProvider = {
                McpRuntime.policyController
                    ?: (context.applicationContext as? LinkpointApp)?.let { app ->
                        runCatching { app.host.mcpPolicy }.getOrNull()
                    }
            },
        )
        val providedSessionEpoch = if (intent.hasExtra(McpApprovalNotificationActions.EXTRA_SESSION_EPOCH)) {
            intent.getLongExtra(McpApprovalNotificationActions.EXTRA_SESSION_EPOCH, -1L)
        } else {
            null
        }
        val _ = dispatcher.dispatch(
            action = intent.action,
            requestId = intent.getStringExtra(McpApprovalNotificationActions.EXTRA_REQUEST_ID),
            providedNonce = intent.getStringExtra(McpApprovalNotificationActions.EXTRA_ACTION_NONCE),
            providedSessionEpoch = providedSessionEpoch,
        )
    }
}
