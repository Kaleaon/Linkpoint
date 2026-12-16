package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression checks for [shouldSuppressSessionErrorBugReport] so transient in-progress
 * recovery notices do not file spurious NON_FATAL_ERROR auto-bug-reports (issue #617).
 */
class SessionErrorSuppressionTest {

    @Test
    fun transientCapabilityRecoveryNoticeIsSuppressedWhileConnected() {
        val notice = ViewerNotice.Error(
            text = "The region's capabilities expired; trying to restore them…",
            transientRecovery = true,
        )
        assertTrue(
            "Transient capability restoration notice must not file a NON_FATAL_ERROR bug report",
            shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED),
        )
    }

    @Test
    fun reconnectingCircuitRequestNoiseRemainsSuppressedOnlyWhileReconnecting() {
        val notice = ViewerNotice.Error("The simulator did not answer the circuit request")
        assertTrue(shouldSuppressSessionErrorBugReport(notice, ConnectionState.RECONNECTING))
        assertFalse(shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED))
    }

    @Test
    fun genuineNonTransientSessionErrorIsStillReported() {
        val notice = ViewerNotice.Error("Could not reach the region's capabilities: HTTP 500")
        assertFalse(
            "Non-transient session errors must still be reported",
            shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED),
        )
    }
}
