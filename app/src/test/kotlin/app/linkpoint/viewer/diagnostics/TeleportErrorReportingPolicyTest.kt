package app.linkpoint.viewer.diagnostics

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.viewer.R
import app.linkpoint.viewer.shouldReportSessionErrorNotice
import app.linkpoint.viewer.ui.crystal.teleportFailureReasonResId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for GitHub issue #581:
 * - Expected server-side teleport rejections (`no_host`, region full, etc.) must not trigger
 *   spurious auto-bug reports in `ViewerHost`.
 * - Unexpected session errors (such as timeouts or internal failures) must still be reported.
 * - Canonical teleport failure codes map to localized string resources.
 */
class TeleportErrorReportingPolicyTest {

    @Test
    fun expectedTeleportNoHostRejectionIsNotAutoReported() {
        val classified = TeleportMessages.classifyFailure("no_host")
        val notice = ViewerNotice.Error(
            text = "Teleport failed: ${classified.message}",
            typedReason = SessionNoticeReason.TeleportFailed(classified.message),
            expectedUserError = classified.expectedUserError,
            reasonCode = classified.reasonCode,
        )
        assertFalse(
            "Expected server-side no_host rejection must not file an auto-bug report",
            shouldReportSessionErrorNotice(ConnectionState.CONNECTED, notice),
        )
    }

    @Test
    fun expectedTeleportInvalidTportAndCanonicalRejectionsAreNotAutoReported() {
        for (token in listOf(
            "invalid_tport",
            "noaccess_tport",
            "no_access_tport",
            "estate_banned",
            "parcel_banned",
            "parcel_full",
            "region_restarting",
            "region_shutting_down",
            "cannot_teleport_while_sitting",
            "cant_tport_initiate",
            "busy_tport",
            "toofast_tport",
            "no_payment_info",
            "adult_only",
            "no_response",
            "couldnt_start_teleport",
            "too_many_requests",
            "no_home",
        )) {
            val classified = TeleportMessages.classifyFailure(token)
            val notice = ViewerNotice.Error(
                text = "Teleport failed: ${classified.message}",
                typedReason = SessionNoticeReason.TeleportFailed(classified.message),
                expectedUserError = classified.expectedUserError,
                reasonCode = classified.reasonCode,
            )
            assertFalse(
                "Expected server-side $token rejection must not file an auto-bug report",
                shouldReportSessionErrorNotice(ConnectionState.CONNECTED, notice),
            )
        }
    }

    @Test
    fun transientHandoverCircuitErrorIsNotAutoReportedWhileReconnecting() {
        val notice = ViewerNotice.Error(
            text = "The simulator did not answer the circuit request",
            typedReason = SessionNoticeReason.CircuitRequestUnanswered,
        )
        assertFalse(shouldReportSessionErrorNotice(ConnectionState.RECONNECTING, notice))
        assertTrue(shouldReportSessionErrorNotice(ConnectionState.CONNECTED, notice))
    }

    @Test
    fun unexpectedTeleportAndSessionErrorsRemainAutoReported() {
        val timeoutNotice = ViewerNotice.Error(
            text = "Teleport timed out",
            typedReason = SessionNoticeReason.TeleportTimedOut,
        )
        assertTrue(shouldReportSessionErrorNotice(ConnectionState.CONNECTED, timeoutNotice))

        val unknownClassified = TeleportMessages.classifyFailure("Unexpected simulator error")
        val unknownNotice = ViewerNotice.Error(
            text = "Teleport failed: ${unknownClassified.message}",
            typedReason = SessionNoticeReason.TeleportFailed(unknownClassified.message),
            expectedUserError = unknownClassified.expectedUserError,
            reasonCode = unknownClassified.reasonCode,
        )
        assertTrue(shouldReportSessionErrorNotice(ConnectionState.CONNECTED, unknownNotice))
    }

    @Test
    fun canonicalTeleportFailureCodesMapToLocalizedStringResources() {
        assertEquals(R.string.teleport_error_no_host, teleportFailureReasonResId(TeleportMessages.CODE_NO_HOST))
        assertEquals(
            R.string.teleport_error_invalid_tport,
            teleportFailureReasonResId(TeleportMessages.CODE_INVALID_TELEPORT),
        )
        assertEquals(
            R.string.teleport_error_landmark_not_found,
            teleportFailureReasonResId(TeleportMessages.CODE_LANDMARK_NOT_FOUND),
        )
        assertEquals(R.string.teleport_error_region_full, teleportFailureReasonResId(TeleportMessages.CODE_REGION_FULL))
        assertEquals(R.string.teleport_error_parcel_full, teleportFailureReasonResId(TeleportMessages.CODE_PARCEL_FULL))
        assertEquals(
            R.string.teleport_error_region_restarting,
            teleportFailureReasonResId(TeleportMessages.CODE_REGION_RESTARTING),
        )
        assertEquals(
            R.string.teleport_error_access_denied,
            teleportFailureReasonResId(TeleportMessages.CODE_ACCESS_DENIED),
        )
        assertEquals(
            R.string.teleport_error_maturity_restricted,
            teleportFailureReasonResId(TeleportMessages.CODE_MATURITY_RESTRICTED),
        )
        assertEquals(
            R.string.teleport_error_payment_info_required,
            teleportFailureReasonResId(TeleportMessages.CODE_PAYMENT_INFO_REQUIRED),
        )
        assertEquals(
            R.string.teleport_error_in_progress,
            teleportFailureReasonResId(TeleportMessages.CODE_IN_PROGRESS),
        )
        assertEquals(R.string.teleport_error_cancelled, teleportFailureReasonResId(TeleportMessages.CODE_CANCELLED))
        assertEquals(
            R.string.teleport_error_no_response,
            teleportFailureReasonResId(TeleportMessages.CODE_NO_RESPONSE),
        )
        assertEquals(
            R.string.teleport_error_couldnt_start,
            teleportFailureReasonResId(TeleportMessages.CODE_COULDNT_START),
        )
        assertEquals(
            R.string.teleport_error_too_many_requests,
            teleportFailureReasonResId(TeleportMessages.CODE_TOO_MANY_REQUESTS),
        )
        assertEquals(
            R.string.teleport_error_no_home,
            teleportFailureReasonResId(TeleportMessages.CODE_NO_HOME),
        )
        assertEquals(
            R.string.teleport_error_sitting,
            teleportFailureReasonResId(TeleportMessages.CODE_CANNOT_TELEPORT_SITTING),
        )
        assertNull(teleportFailureReasonResId(null))
        assertNull(teleportFailureReasonResId("unknown_code"))
    }
}
