package app.linkpoint.viewer.ui

import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit and source-contract tests for WCAG 2.2 SC 1.4.4 (Resize Text) and SC 1.4.10 (Reflow)
 * guarantees across Linkpoint's shared panels, headers, lists, and diagnostics surfaces.
 */
class ReflowAndOverflowUiTest {

    private fun uiRootDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate UI source root (cwd=${File(".").absolutePath})")
    }

    private fun uiFile(relativePath: String): String {
        val file = File(uiRootDir(), relativePath)
        if (!file.isFile) {
            error("Could not locate UI source file: $relativePath (cwd=${File(".").absolutePath})")
        }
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

    @Test
    fun horizontalScrollIsRestrictedToDocumentedNonChipAllowlistAcrossUiTree() {
        // Explicit allowlist of the 11 verified non-chip horizontalScroll sites under
        // app/src/main/kotlin/app/linkpoint/viewer/ui/ (WCAG 2.2 SC 1.4.10 Reflow guardrail).
        // Chip and button rows must use ThemedFlowActionRow (or ThemedOverflowActionMenu) instead.
        val allowlist: Map<String, Int> = linkedMapOf(
            // 1: Featured layout/palette combo preview cards (appearance_featured_combos)
            "AppearancePicker.kt" to 1,
            // 1: Inventory folder breadcrumb trail (inventory_breadcrumb_row)
            "InfoScreens.kt" to 1,
            // 1: Monospace LSL script source code editor (lsl_source_input)
            "LslScriptEditorDialog.kt" to 1,
            // 1: Mesh upload queue item preview strip
            "MeshUploadDialog.kt" to 1,
            // 1: Custom notification filter tab Surface strip
            "NotificationCenterUi.kt" to 1,
            // 1: Quick routines card carousel (quick_routines_carousel)
            "QuickRoutinesSection.kt" to 1,
            // 2: Shared adaptive compact nav bar primitives (2 overloads)
            "ShellChromePrimitives.kt" to 2,
            // 2: Custom WorldToolSafetyPill and WorldToolMoreLinkPill strips
            "WorldScreen.kt" to 2,
            // 1: Shared ThemedSegmentedSubViewBar scroll-mode primitive
            "components/ThemedSegmentedSubViewBar.kt" to 1,
        )

        val root = uiRootDir()
        val actualCounts = linkedMapOf<String, Int>()
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .forEach { file ->
                val relPath = file.relativeTo(root).invariantSeparatorsPath
                val occurrences = uiFile(relPath).split(".horizontalScroll(").size - 1
                if (occurrences > 0) {
                    actualCounts[relPath] = occurrences
                }
            }

        assertEquals(
            "Only the 11 documented non-chip horizontalScroll sites are permitted under ui/. " +
                "Migrate chip/button strips to ThemedFlowActionRow.",
            allowlist,
            actualCounts,
        )
    }

    @Test
    fun partitionImSwitcherIndicesKeepsSmallListInlineWithNoOverflow() {
        val partitioned = partitionImSwitcherIndices(totalCount = 4, activeIndex = 2, maxInline = 6)
        assertEquals(listOf(0, 1, 2, 3), partitioned.inline)
        assertEquals(emptyList<Int>(), partitioned.overflow)
    }

    @Test
    fun partitionImSwitcherIndicesMovesExcessThreadsToOverflowAndKeepsActiveInline() {
        val partitioned = partitionImSwitcherIndices(totalCount = 9, activeIndex = 7, maxInline = 6)
        assertEquals(listOf(0, 1, 2, 3, 4, 7), partitioned.inline)
        assertEquals(listOf(5, 6, 8), partitioned.overflow)
    }

    @Test
    fun imSwitcherStripShowsInThreadOnlyWhenAnotherEntryExists() {
        assertFalse(imSwitcherStripVisible(totalEntries = 1, inThread = true, chipsLook = true))
        assertTrue(imSwitcherStripVisible(totalEntries = 2, inThread = true, chipsLook = false))
        assertTrue(imSwitcherStripVisible(totalEntries = 1, inThread = false, chipsLook = true))
        assertFalse(imSwitcherStripVisible(totalEntries = 3, inThread = false, chipsLook = false))
        assertFalse(imSwitcherStripVisible(totalEntries = 0, inThread = false, chipsLook = true))
    }

    @Test
    fun imSwitcherActiveIndexUsesConferencesThenThreadsOrdering() {
        val confA = UUID.randomUUID()
        val confB = UUID.randomUUID()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val conferences = listOf(confA, confB)
        val peers = listOf(peerA, peerB)
        assertEquals(3, imSwitcherActiveIndex(conferences, peers, null, peerB))
        assertEquals(1, imSwitcherActiveIndex(conferences, peers, confB, null))
        assertEquals(null, imSwitcherActiveIndex(conferences, peers, null, null))
        assertEquals(null, imSwitcherActiveIndex(conferences, peers, UUID.randomUUID(), peerA))
    }

    @Test
    fun partitionChatLogChannelIndicesKeepsAllAndSelectedChannelInline() {
        val channels = listOf(
            ChatLogStore.CHANNEL_ALL to "All",
            "local" to "Local",
            "im:1" to "Alice",
            "im:2" to "Bob",
            "im:3" to "Carol",
            "im:4" to "Dave",
            "im:5" to "Eve",
            "im:6" to "Frank",
            "im:7" to "Grace",
        )
        val partitioned = partitionChatLogChannelIndices(
            channels = channels,
            selectedChannel = "im:6",
            maxInline = 6,
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 7), partitioned.inline)
        assertEquals(listOf(5, 6, 8), partitioned.overflow)
    }

    @Test
    fun partitionChatLogChannelIndicesPreservesBothPinnedChannelsWhenBothAreBeyondCap() {
        val channels = listOf(
            "local" to "Local",
            "im:1" to "Alice",
            "im:2" to "Bob",
            "im:3" to "Carol",
            "im:4" to "Dave",
            "im:5" to "Eve",
            "im:6" to "Frank",
            "im:7" to "Grace",
            ChatLogStore.CHANNEL_ALL to "All",
        )
        val partitioned = partitionChatLogChannelIndices(
            channels = channels,
            selectedChannel = "im:7",
            maxInline = 6,
        )
        assertEquals(6, partitioned.inline.size)
        assertTrue(8 in partitioned.inline)
        assertTrue(7 in partitioned.inline)
        assertEquals(listOf(4, 5, 6), partitioned.overflow)
    }
}
