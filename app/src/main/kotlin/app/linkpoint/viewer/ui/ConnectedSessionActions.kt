package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException

/**
 * Returns true when [ViewerSession] is currently in [ConnectionState.CONNECTED] and safe to
 * dispatch simulator-mutating requests.
 */
internal fun ViewerSession.isConnected(): Boolean = state.value == ConnectionState.CONNECTED

/**
 * Shared UI-layer safe-dispatch boundary for simulator actions that require an active connection.
 *
 * Checks [ViewerSession.state] before invoking [action] and catches [IllegalStateException] in case
 * the socket transitions to [ConnectionState.RECONNECTING] or [ConnectionState.DISCONNECTED]
 * between the check and the simulator call. Returns `true` when [action] completed without a
 * disconnected error, or `false` if skipped/caught (invoking [onDisconnected] with
 * [disconnectedMessage] when provided).
 */
internal inline fun runConnectedSessionAction(
    session: ViewerSession,
    disconnectedMessage: String? = null,
    noinline onDisconnected: ((String) -> Unit)? = null,
    action: () -> Unit,
): Boolean {
    if (!session.isConnected()) {
        if (disconnectedMessage != null) {
            onDisconnected?.invoke(disconnectedMessage)
        }
        return false
    }
    val result = runCatching(action)
    val failure = result.exceptionOrNull()
    if (failure is CancellationException) throw failure
    if (failure is IllegalStateException) {
        if (disconnectedMessage != null) {
            onDisconnected?.invoke(disconnectedMessage)
        }
        return false
    }
    if (failure != null) {
        throw failure
    }
    return true
}

/**
 * Compact, localized inline notice shown inside simulator-mutating panels while the viewer is
 * reconnecting and simulator actions are temporarily paused.
 */
@Composable
internal fun SimulatorReconnectingBanner(
    modifier: Modifier = Modifier,
    testTag: String = "simulator_reconnecting_banner",
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Surface(
        shape = MaterialTheme.shapes.small,
        color = lp.warn.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, lp.warn.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .linkpointPoliteStatus()
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.SyncProblem,
                contentDescription = null,
                tint = lp.warn,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.shell_reconnecting_simulator_notice),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurface,
            )
        }
    }
}
