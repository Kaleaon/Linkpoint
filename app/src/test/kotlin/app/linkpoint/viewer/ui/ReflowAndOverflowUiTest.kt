package app.linkpoint.viewer.ui

import app.linkpoint.viewer.ui.components.OverflowMenuAction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit and source-contract tests for WCAG 2.2 SC 1.4.4 (Resize Text) and SC 1.4.10 (Reflow)
 * guarantees across Linkpoint's shared panels, headers, lists, and diagnostics surfaces.
 */
class ReflowAndOverflowUiTest {

    private fun uiFile(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/$relativePath"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate UI source file: $relativePath (cwd=${File(".").absolutePath})")
        return file.readText()
    }

    @Test
    fun shouldCollapseHeaderActionsCollapsesOnCompactViewportOrLargeFontScale() {
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 320, fontScale = 1.0f))
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 360, fontScale = 1.0f))
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 419, fontScale = 1.0f))
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 480, fontScale = 1.35f))
        assertTrue(shouldCollapseHeaderActions(screenWidthDp = 840, fontScale = 2.0f))
    }

    @Test
    fun shouldCollapseHeaderActionsStaysExpandedOnWideViewportAtNormalFontScale() {
        assertFalse(shouldCollapseHeaderActions(screenWidthDp = 420, fontScale = 1.0f))
        assertFalse(shouldCollapseHeaderActions(screenWidthDp = 420, fontScale = 1.3f))
        assertFalse(shouldCollapseHeaderActions(screenWidthDp = 720, fontScale = 1.15f))
    }

    @Test
    fun overflowMenuActionDefaultsPreserveSafeNonDestructiveEnabledState() {
        var clicked = false
        val action = OverflowMenuAction(
            label = "Profile",
            onClick = { clicked = true },
        )
        assertTrue(action.enabled)
        assertFalse(action.destructive)
        action.onClick()
        assertTrue(clicked)
    }

    @Test
    fun themedToolPanelSupportsOptInScrollableBodyAndWrappedTitles() {
        val src = uiFile("components/ThemedToolChrome.kt")
        assertTrue(
            "ThemedToolPanel must expose scrollableBody: Boolean = false",
            src.contains("scrollableBody: Boolean = false"),
        )
        assertTrue(
            "ThemedToolPanel must apply verticalScroll when scrollableBody is enabled",
            src.contains(".verticalScroll(rememberScrollState())"),
        )
        assertTrue(
            "ThemedToolPanel title must allow wrapping to 2 lines",
            src.contains("maxLines = 2"),
        )
    }

    @Test
    fun sharedOverflowMenuAndFlowActionRowAreDefinedInAccessibleControls() {
        val src = uiFile("components/AccessibleControls.kt")
        assertTrue(src.contains("fun ThemedOverflowActionMenu("))
        assertTrue(src.contains("fun ThemedFlowActionRow("))
        assertTrue(src.contains("minimumInteractiveComponentSize()"))
        assertTrue(src.contains("FlowRow("))
    }

    @Test
    fun rootHeaderOverflowAndLcarsIntrinsicHeightContractsHold() {
        val src = uiFile("Root.kt")
        assertTrue(src.contains("shouldCollapseHeaderActions("))
        assertTrue(src.contains("topbar_more_actions_button"))
        assertTrue(src.contains("ThemedOverflowActionMenu("))
        assertTrue(src.contains(".height(IntrinsicSize.Min)"))
        assertFalse(
            "LcarsSplitFrameShell must not hard-clip its top bar to .height(58.dp)",
            src.contains(".height(58.dp)"),
        )
    }

    @Test
    fun peopleScreensEliminateHorizontalScrollActionTraps() {
        val src = uiFile("PeopleScreens.kt")
        assertFalse(
            "PeopleScreens.kt should not use horizontalScroll strips for friend/radar actions",
            src.contains(".horizontalScroll("),
        )
        assertTrue(src.contains("ThemedFlowActionRow("))
        assertTrue(src.contains("friend_more_"))
        assertTrue(src.contains("radar_selected_action_bar"))
    }

    @Test
    fun voiceAndErrorRecoveryPanelsAvoidNestedScrollTraps() {
        val voiceSrc = uiFile("VoiceUi.kt")
        assertTrue(voiceSrc.contains("scrollableBody = true"))
        assertFalse(
            "VoiceControlsSheet must not nest a LazyColumn inside a vertically scrollable panel",
            voiceSrc.contains("LazyColumn("),
        )
        assertTrue(voiceSrc.contains("ThemedFlowActionRow("))

        val errorSrc = uiFile("ErrorRecoveryComponents.kt")
        assertFalse(
            "ErrorRecoveryModal must not nest a LazyColumn inside a verticalScroll dialog",
            errorSrc.contains("LazyColumn("),
        )
        assertTrue(errorSrc.contains("ThemedFlowActionRow("))
    }

    @Test
    fun worldDiagnosticsAndGridSplashAvoidNestedScrollTraps() {
        val splashSrc = uiFile("GridSplashPanel.kt")
        assertFalse(
            "GridSplashPanel tab strip must use FlowRow instead of horizontalScroll",
            splashSrc.contains(".horizontalScroll("),
        )
        assertTrue(splashSrc.contains("grid_splash_web_dialog"))
        assertTrue(splashSrc.contains("grid_splash_open_button"))
        assertTrue(splashSrc.contains("grid_destinations_open_button"))
    }

    @Test
    fun bugReportAndTeleportAndMapReflowContractsHold() {
        val bugSrc = uiFile("BugReportUi.kt")
        assertTrue(bugSrc.contains("scrollableBody = true"))
        assertTrue(bugSrc.contains("shell_bug_report_inspect_full_stack_trace"))
        assertTrue(bugSrc.contains("shell_bug_report_inspect_full_3d_scene_report"))
        assertTrue(bugSrc.contains("ThemedFlowActionRow("))

        val teleportSrc = uiFile("crystal/TeleportModalSheet.kt")
        assertTrue(teleportSrc.contains("FlowRow("))
        assertTrue(teleportSrc.contains("ThemedFlowActionRow("))
        assertFalse(
            "TeleportModalSheet must not hardcode 10.sp milestone labels",
            teleportSrc.contains("10.sp"),
        )

        val mapSrc = uiFile("MapScreen.kt")
        assertTrue(mapSrc.contains("ThemedFlowActionRow("))
    }
}
