package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for [SystemInfoFormatter], [resolveGridStatusPageUrl], and UI/navigation contracts
 * for [HelpAndGridStatusScreen] and the Diagnostics Copy System Info button.
 */
class HelpAndGridStatusTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun systemInfoFormatterFormatsConnectedSessionWithoutPii() {
        val snapshot = SystemInfoSnapshot(
            viewerChannel = "Linkpoint",
            versionName = "1.4.0",
            versionCode = 140,
            gridLabel = "Second Life (Main Grid - Agni)",
            connectionState = "CONNECTED",
            regionName = "Ahern",
            regionHandle = 1099511628032L,
            circuitRemote = "216.82.51.14:13001",
            capabilityCount = 42,
            androidRelease = "15",
            androidSdkInt = 35,
        )

        val formatted = SystemInfoFormatter.format(snapshot)
        assertEquals(
            listOf(
                "Viewer: Linkpoint 1.4.0 (140)",
                "Grid: Second Life (Main Grid - Agni)",
                "Connection: CONNECTED",
                "Region: Ahern (1099511628032)",
                "Circuit: 216.82.51.14:13001",
                "Capabilities: 42",
                "Android: 15 (API 35)",
            ).joinToString("\n"),
            formatted,
        )
        assertFalse("System info must not include password fields", formatted.contains("password", ignoreCase = true))
        assertFalse("System info must not include token fields", formatted.contains("token", ignoreCase = true))
        assertFalse("System info must not include session_id fields", formatted.contains("session_id", ignoreCase = true))
        assertFalse("System info must not include android_id/device_id fields", formatted.contains("device_id", ignoreCase = true))
    }

    @Test
    fun systemInfoFormatterUsesEmDashForUnknownDisconnectedFields() {
        val snapshot = SystemInfoSnapshot(
            viewerChannel = "Linkpoint",
            versionName = "1.4.0",
            versionCode = 140,
            gridLabel = "On-device Local Region",
            connectionState = "DISCONNECTED",
            regionName = null,
            regionHandle = null,
            circuitRemote = null,
            capabilityCount = -3,
            androidRelease = "",
            androidSdkInt = 34,
        )

        val formatted = SystemInfoFormatter.format(snapshot)
        assertTrue(formatted.contains("Region: — (—)"))
        assertTrue(formatted.contains("Circuit: —"))
        assertTrue(formatted.contains("Capabilities: 0"))
        assertTrue(formatted.contains("Android: — (API 34)"))
    }

    @Test
    fun resolveGridStatusPageUrlExtractsHttpsOriginAndRejectsUnsafeUrls() {
        assertEquals(
            "https://status.secondlifegrid.net",
            resolveGridStatusPageUrl("https://status.secondlifegrid.net/api/v2/summary.json"),
        )
        assertEquals(
            "https://status.example.org:8443",
            resolveGridStatusPageUrl("https://status.example.org:8443/api/v2/summary.json"),
        )
        assertEquals("", resolveGridStatusPageUrl(""))
        assertEquals("", resolveGridStatusPageUrl("http://status.secondlifegrid.net/api/v2/summary.json"))
        assertEquals("", resolveGridStatusPageUrl("https://user:pass@status.secondlifegrid.net/api/v2/summary.json"))
        assertEquals("", resolveGridStatusPageUrl("javascript:alert(1)"))
    }

    @Test
    fun helpAndGridStatusRouteSharedDetailsAndDiagnosticsCopyButtonAreWired() {
        val moreSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        val helpSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/HelpAndGridStatusScreen.kt")
        val bugSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")

        assertTrue(
            "MoreScreen must declare HELP_GRID_STATUS under VIEWER_SYSTEM",
            moreSrc.contains("HELP_GRID_STATUS(") && moreSrc.contains("MoreScreen.HELP_GRID_STATUS -> HelpAndGridStatusScreen("),
        )
        assertTrue(
            "HelpAndGridStatusScreen must reuse shared GridInfoDetails and rememberGridLiveInfoState",
            helpSrc.contains("GridInfoDetails(") && helpSrc.contains("rememberGridLiveInfoState("),
        )
        assertFalse(
            "HelpAndGridStatusScreen must never mount login-only SlurlWebView",
            helpSrc.contains("SlurlWebView"),
        )
        assertTrue(
            "HelpAndGridStatusScreen must announce copy confirmation with linkpointPoliteStatus",
            helpSrc.contains("help_system_info_copied_notice") && helpSrc.contains("linkpointPoliteStatus()"),
        )
        assertTrue(
            "HelpAndGridStatusScreen must expose Copy System Info and Open Diagnostics buttons",
            helpSrc.contains("help_copy_system_info_btn") && helpSrc.contains("help_open_diagnostics_btn"),
        )
        assertTrue(
            "BugReportUi session_diagnostics must expose diagnostics_copy_system_info_btn using SystemInfoFormatter",
            bugSrc.contains("diagnostics_copy_system_info_btn") && bugSrc.contains("SystemInfoFormatter.format("),
        )
    }
}
