package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.SessionNoticeReason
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
            typedReason = SessionNoticeReason.CapabilitiesExpiredRestoring,
            transientRecovery = true,
        )
        assertTrue(
            "Transient capability restoration notice must not file a NON_FATAL_ERROR bug report",
            shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED),
        )
    }

    @Test
    fun reconnectingCircuitRequestNoiseRemainsSuppressedOnlyWhileReconnecting() {
        val notice = ViewerNotice.Error(
            text = "The simulator did not answer the circuit request",
            typedReason = SessionNoticeReason.CircuitRequestUnanswered,
        )
        assertTrue(shouldSuppressSessionErrorBugReport(notice, ConnectionState.RECONNECTING))
        assertFalse(shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED))
    }

    @Test
    fun maxWornWearablesExceededIsSuppressedByTypedReasonWhileConnected() {
        val englishNotice = ViewerNotice.Error(
            text = "Cannot wear more than 60 wearables at once",
            typedReason = SessionNoticeReason.MaxWornWearablesExceeded(60),
        )
        assertTrue(
            "Expected 60-wearable platform cap notice must not file a NON_FATAL_ERROR bug report",
            shouldSuppressSessionErrorBugReport(englishNotice, ConnectionState.CONNECTED),
        )
        assertFalse(
            "shouldReportSessionErrorNotice must suppress MaxWornWearablesExceeded",
            shouldReportSessionErrorNotice(ConnectionState.CONNECTED, englishNotice),
        )

        val localizedNotice = ViewerNotice.Error(
            text = "Es können nicht mehr als 60 Kleidungsstücke gleichzeitig getragen werden",
            typedReason = SessionNoticeReason.MaxWornWearablesExceeded(60),
        )
        assertTrue(
            "Suppression must key off SessionNoticeReason.MaxWornWearablesExceeded rather than English text",
            shouldSuppressSessionErrorBugReport(localizedNotice, ConnectionState.CONNECTED),
        )
        assertFalse(
            shouldReportSessionErrorNotice(ConnectionState.CONNECTED, localizedNotice),
        )
    }

    @Test
    fun genuineNonTransientSessionErrorIsStillReported() {
        val notice = ViewerNotice.Error(
            text = "Could not reach the region's capabilities: HTTP 500",
            typedReason = SessionNoticeReason.CapabilitiesUnreachable("HTTP 500"),
        )
        assertFalse(
            "Non-transient session errors must still be reported",
            shouldSuppressSessionErrorBugReport(notice, ConnectionState.CONNECTED),
        )
    }
}
