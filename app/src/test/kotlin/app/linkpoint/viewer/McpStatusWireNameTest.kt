package app.linkpoint.viewer

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

class McpStatusWireNameTest {

    private class CustomAppFailure(message: String?) : RuntimeException(message)

    @Test
    fun localGridStatusWireNamesMatchExpectedLiterals() {
        val statuses: List<Pair<LocalGridStatus, String>> = listOf(
            LocalGridStatus.Stopped to "Stopped",
            LocalGridStatus.Starting to "Starting",
            LocalGridStatus.Hosting(
                loginUrl = "http://127.0.0.1:19000/login",
                shareable = false,
                inviteCode = null,
            ) to "Hosting",
            LocalGridStatus.Failed("bind failed") to "Failed",
        )
        for ((status, expected) in statuses) {
            assertEquals(expected, status.wireName)
        }
    }

    @Test
    fun mcpRuntimeStatusWireNamesMatchExpectedLiterals() {
        val statuses: List<Pair<McpRuntimeStatus, String>> = listOf(
            McpRuntimeStatus.Stopped to "Stopped",
            McpRuntimeStatus.Starting to "Starting",
            McpRuntimeStatus.Running(
                endpointUrl = "http://127.0.0.1:8765/mcp",
                lanEnabled = false,
                port = 8765,
            ) to "Running",
            McpRuntimeStatus.Failed("port in use") to "Failed",
        )
        for ((status, expected) in statuses) {
            assertEquals(expected, status.wireName)
        }
    }

    @Test
    fun formatFailureDetailsMapsStandardExceptionsExplicitly() {
        assertEquals(
            "CancellationException: job cancelled",
            McpAppTestRunner.formatFailureDetails(CancellationException("job cancelled")),
        )
        assertEquals(
            "IllegalArgumentException: bad port",
            McpAppTestRunner.formatFailureDetails(IllegalArgumentException("bad port")),
        )
        assertEquals(
            "IllegalStateException: not connected",
            McpAppTestRunner.formatFailureDetails(IllegalStateException("not connected")),
        )
        assertEquals(
            "SecurityException: denied",
            McpAppTestRunner.formatFailureDetails(SecurityException("denied")),
        )
        assertEquals(
            "SocketTimeoutException: timed out",
            McpAppTestRunner.formatFailureDetails(SocketTimeoutException("timed out")),
        )
        assertEquals(
            "UnknownHostException: no host",
            McpAppTestRunner.formatFailureDetails(UnknownHostException("no host")),
        )
        assertEquals(
            "IOException: broken pipe",
            McpAppTestRunner.formatFailureDetails(IOException("broken pipe")),
        )
        assertEquals(
            "TimeoutException: deadline exceeded",
            McpAppTestRunner.formatFailureDetails(TimeoutException("deadline exceeded")),
        )
    }

    @Test
    fun formatFailureDetailsUsesConstantFallbackForCustomAndAnonymousThrowables() {
        assertEquals(
            "Exception: custom boom",
            McpAppTestRunner.formatFailureDetails(CustomAppFailure("custom boom")),
        )
        val anonymous = object : Throwable("anon boom") {}
        assertEquals(
            "Exception: anon boom",
            McpAppTestRunner.formatFailureDetails(anonymous),
        )
    }

    @Test
    fun formatFailureDetailsFallsBackWhenMessageIsNullOrBlank() {
        assertEquals(
            "IllegalStateException: unexpected failure",
            McpAppTestRunner.formatFailureDetails(IllegalStateException()),
        )
        assertEquals(
            "IllegalArgumentException: unexpected failure",
            McpAppTestRunner.formatFailureDetails(IllegalArgumentException("   \t\n  ")),
        )
        assertEquals(
            "Exception: unexpected failure",
            McpAppTestRunner.formatFailureDetails(CustomAppFailure(null)),
        )
        assertEquals(
            "Exception: unexpected failure",
            McpAppTestRunner.formatFailureDetails(CustomAppFailure("")),
        )
    }
}
