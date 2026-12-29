package app.linkpoint.viewer.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests guarding curated on-device Quick Routines integration across:
 * - QuickPrefsDrawer (top carousel + live progress & Stop banner)
 * - McpControlCenterScreen (Quick Routines card section)
 * - WorldScreen Tools Menu (Quick Routines shortcut chip)
 * - ViewerHost (in-process executeLocalMcpTool + Kill Switch cancellation wiring)
 */
class QuickRoutinesContractTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun quickPrefsDrawerRendersQuickRoutinesAtTopWithSubtitle() {
        val drawer = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")

        val routinesIdx = drawer.indexOf("QuickRoutinesSection(host = host)")
        val presenceIdx = drawer.indexOf("ThemedSectionTitle(stringResource(R.string.automation_step_presence))")
        assertTrue("QuickPrefsDrawer must render QuickRoutinesSection", routinesIdx >= 0)
        assertTrue("QuickRoutinesSection must appear above Presence controls", routinesIdx < presenceIdx)
        assertTrue(
            "QuickPrefsDrawer must use localized subtitle including Routines",
            drawer.contains("R.string.world_quick_prefs_subtitle"),
        )
    }

    @Test
    fun quickRoutinesSectionPreserves48DpTouchTargetsAndPoliteStatus() {
        val section = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickRoutinesSection.kt")

        assertTrue(
            "Routine cards must expose quick_routine_card_ testTag",
            section.contains("testTag(\"quick_routine_card_\${routine.id}\")"),
        )
        assertTrue(
            "Stop button must expose quick_routine_stop_button testTag and >= 48dp height",
            section.contains("testTag(\"quick_routine_stop_button\")") &&
                section.contains("defaultMinSize(minHeight = 48.dp)"),
        )
        assertTrue(
            "Status banners must attach linkpointPoliteStatus for TalkBack",
            section.contains(".linkpointPoliteStatus("),
        )
    }

    @Test
    fun mcpControlCenterIncludesQuickRoutinesCard() {
        val center = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpControlCenterScreen.kt")

        assertTrue(
            "McpControlCenterScreen must include mcp_quick_routines_card",
            center.contains("testTag(\"mcp_quick_routines_card\")") &&
                center.contains("QuickRoutinesSection("),
        )
    }

    @Test
    fun worldScreenToolsMenuIncludesQuickRoutinesShortcut() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        val toolsMenu = world
            .substringAfter("ActiveWorldTool.TOOLS_MENU -> {")
            .substringBefore("ActiveWorldTool.QUICK_PREFS -> QuickPrefsDrawer(")
        assertTrue(
            "Tools Menu must expose world_quick_routines_chip routing to ActiveWorldTool.QUICK_PREFS",
            toolsMenu.contains("testTag(\"world_quick_routines_chip\")") &&
                toolsMenu.contains("activeTool = ActiveWorldTool.QUICK_PREFS"),
        )
    }

    @Test
    fun viewerHostExposesLocalExecutionAndWiresKillSwitchToRoutineRunner() {
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt") +
            "\n" + readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHostMcpController.kt")
        val mcpController = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHostMcpController.kt")

        assertTrue(
            "ViewerHost must expose executeLocalMcpTool delegating to mcpPolicy.authorizeAndExecuteTool",
            host.contains("suspend fun executeLocalMcpTool(") &&
                host.contains("mcpPolicy.authorizeAndExecuteTool(") &&
                host.contains("QuickRoutineRunner.DEFAULT_CLIENT_NAME"),
        )
        val killSwitchFn = mcpController
            .substringAfter("fun triggerMcpKillSwitch(")
            .substringBefore("suspend fun executeLocalMcpTool(")
        assertTrue(
            "triggerMcpKillSwitch must halt active Quick Routines immediately",
            killSwitchFn.contains("quickRoutineRunner.onKillSwitchTriggered()"),
        )
    }
}
