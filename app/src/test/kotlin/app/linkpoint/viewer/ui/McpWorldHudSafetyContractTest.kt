package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests guarding the always-on MCP safety layer in the 3D World HUD:
 * - Kill Switch chip and Agent Action Approval Card stay reachable in Zen 3D mode.
 * - Kill Switch chip sits in the top-right Zen control row without overlapping the bell or Zen toggle.
 * - Tapping Kill Switch chip when halted in Zen mode exits Zen mode and opens MCP_CENTER.
 * - Floating approval card is single-owner (suppressed while ActiveWorldTool.MCP_CENTER is open).
 * - MCP URL inputs lock 3D movement keys via worldTextInputFocus.
 * - Quick Permission Profiles show auto-clearing inline feedback with TalkBack live regions.
 */
class McpWorldHudSafetyContractTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun zenModeKeepsMcpKillSwitchChipInTopRightControlRowAndExitsZenToOpenCenter() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        val topRightRow = world
            .substringAfter("// 1-tap Zen 3D toggle")
            .substringBefore("if (!zenMode && hudEditLayoutMode")

        assertTrue(
            "Top-right control row must be aligned TopEnd",
            topRightRow.contains(".align(Alignment.TopEnd)"),
        )
        assertTrue(
            "McpHudKillSwitchChip must live inside the top-right control row so it never overlaps bell or Zen toggle",
            topRightRow.contains("McpHudKillSwitchChip(") &&
                topRightRow.contains("NotificationBellButton(") &&
                topRightRow.contains("world_zen_toggle"),
        )
        val chipIdx = topRightRow.indexOf("McpHudKillSwitchChip(")
        val bellIdx = topRightRow.indexOf("NotificationBellButton(")
        val zenToggleIdx = topRightRow.indexOf("world_zen_toggle")
        assertTrue(
            "McpHudKillSwitchChip must appear before NotificationBellButton and world_zen_toggle in the TopEnd Row",
            chipIdx in 0 until bellIdx && bellIdx < zenToggleIdx,
        )
        assertTrue(
            "onOpenCenter must exit Zen mode before opening MCP_AGENT destination",
            topRightRow.contains("if (zenMode)") &&
                topRightRow.contains("onToggleZen()") &&
                topRightRow.contains("onOpenMoreDestination(\"MCP_AGENT\")"),
        )
    }

    @Test
    fun floatingApprovalCardIsAlwaysOnOutsideZenGateAndSingleOwnerWithMcpCenter() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        val minimapBlock = world
            .substringAfter("// Floating 3D Mini-Map HUD")
            .substringBefore("// Bottom Sheet: Camera Modes")
        assertFalse(
            "McpHudKillSwitchChip must not be gated inside the !zenMode minimap block",
            minimapBlock.contains("McpHudKillSwitchChip("),
        )
        assertFalse(
            "McpApprovalOverlayCard must not be gated inside the !zenMode minimap block",
            minimapBlock.contains("McpApprovalOverlayCard("),
        )

        val bannerQueueBlock = world
            .substringAfter("// Slot 3 (Top-Center):")
            .substringBefore("TopCenterBannerKind.LOVENSE_CONSENT ->")
        assertTrue(
            "MCP approval priority queue input must stay active outside !zenMode",
            bannerQueueBlock.contains("mcpApprovalPending = mcpPendingApprovals.isNotEmpty()"),
        )
        assertTrue(
            "Floating McpApprovalOverlayCard must render inside TopCenterBannerKind.MCP_APPROVAL",
            bannerQueueBlock.contains("TopCenterBannerKind.MCP_APPROVAL ->") &&
                bannerQueueBlock.contains("McpApprovalOverlayCard("),
        )
        assertFalse(
            "MCP approval banner must not be gated on !zenMode",
            bannerQueueBlock.contains("mcpApprovalPending = !zenMode"),
        )

        // Root.kt still delegates WORLD tab approvals to WorldScreen.
        assertTrue(
            "Root.kt must keep suppressing global approval card on WORLD tab",
            root.contains("(state != ConnectionState.DISCONNECTED && activeTab == \"WORLD\")"),
        )
    }

    @Test
    fun mcpControlCenterLocksUrlInputsAndShowsAutoClearingInlinePresetFeedback() {
        val center = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpControlCenterScreen.kt")

        val publicUrlBlock = center
            .substringAfter("if (accessScope == McpAccessScope.REMOTE_PUBLIC)")
            .substringBefore("if (accessScope == McpAccessScope.INTERNET_RELAY)")
        assertTrue(
            "mcp_public_url_input must apply worldTextInputFocus(host.worldInput)",
            publicUrlBlock.contains(".worldTextInputFocus(host.worldInput)") &&
                publicUrlBlock.contains("testTag(\"mcp_public_url_input\")"),
        )

        val relayUrlBlock = center
            .substringAfter("if (accessScope == McpAccessScope.INTERNET_RELAY)")
            .substringBefore("HorizontalDivider(")
        assertTrue(
            "mcp_relay_url_input must apply worldTextInputFocus(host.worldInput)",
            relayUrlBlock.contains(".worldTextInputFocus(host.worldInput)") &&
                relayUrlBlock.contains("testTag(\"mcp_relay_url_input\")"),
        )

        assertTrue(
            "copiedNotice must auto-clear via AccessibleAutoDismissEffect with 4s base timeout",
            center.contains("key = copiedNotice,") &&
                center.substringAfter("key = copiedNotice,").substringBefore("key = presetNotice,").contains("baseTimeoutMs = 4_000L"),
        )
        assertTrue(
            "presetNotice must auto-clear via AccessibleAutoDismissEffect with 4s base timeout",
            center.contains("key = presetNotice,") &&
                center.substringAfter("key = presetNotice,").substringBefore("val isRunning").contains("baseTimeoutMs = 4_000L"),
        )

        val presetCard = center
            .substringAfter("// ---- Quick Permission Governance Presets ----")
            .substringBefore("// ---- Per-Tool Permission Matrix ----")
        assertTrue(
            "Quick Permission Profiles card must update presetNotice instead of off-screen copiedNotice",
            Regex(
                """presetNotice\s*=\s*context\.getString\(\s*R\.string\.settings_mcp_control_center_applied_preset\b""",
            ).containsMatchIn(presetCard) &&
                !presetCard.contains("copiedNotice ="),
        )
        assertTrue(
            "Quick Permission Profiles card must render presetNotice inline with linkpointPoliteStatus",
            presetCard.contains("presetNotice?.let") &&
                presetCard.contains(".linkpointPoliteStatus(") &&
                presetCard.contains("mcp_preset_confirmation_notice"),
        )
    }

    @Test
    fun mcpHudOverlaysAttachAssertiveAlertAndPreserve48DpTouchTargets() {
        val overlays = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpHudOverlays.kt")

        val approvalFn = overlays.substringAfter("fun McpApprovalOverlayCard(")
        assertTrue(
            "McpApprovalOverlayCard must attach linkpointAssertiveAlert for TalkBack",
            approvalFn.contains(".linkpointAssertiveAlert("),
        )
        assertTrue(
            "McpHudKillSwitchChip must preserve 48.dp minimum touch target height",
            overlays.substringBefore("fun McpApprovalOverlayCard(").contains("defaultMinSize(minHeight = 48.dp)"),
        )
        assertTrue(
            "Approval buttons must preserve 48.dp minimum touch target height",
            Regex("""defaultMinSize\s*\([^)]*minHeight\s*=\s*48\.dp[^)]*\)""").findAll(approvalFn).count() >= 5,
        )
        assertTrue(
            "McpApprovalOverlayCard must expose a 48dp Extend button with mcp_extend_button tag",
            approvalFn.contains("testTag(\"mcp_extend_button\")") &&
                approvalFn.contains("onExtend(pending.id)"),
        )
        assertTrue(
            "McpApprovalOverlayCard must announce timer extensions politely via linkpointPoliteStatus",
            approvalFn.contains("linkpointPoliteStatus(extensionStatus)") &&
                approvalFn.contains("testTag(\"mcp_approval_extension_status\")"),
        )
    }

    @Test
    fun onExtendIsWiredAtAllThreeApprovalCardCallSitesAndTimeoutPresetsAreExposed() {
        val center = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpControlCenterScreen.kt")
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        assertTrue(
            "McpControlCenterScreen must wire onExtend to host.extendMcpApproval",
            center.contains("onExtend = { id -> host.extendMcpApproval(id) }"),
        )
        assertTrue(
            "WorldScreen must wire onExtend to host::extendMcpApproval",
            world.contains("onExtend = host::extendMcpApproval"),
        )
        assertTrue(
            "Root must wire onExtend to host.extendMcpApproval",
            root.contains("onExtend = { id -> host.extendMcpApproval(id) }"),
        )
        assertTrue(
            "McpControlCenterScreen must expose Approval Prompt Timeout presets backed by host.setMcpApprovalTimeoutMs",
            center.contains("McpPolicyController.APPROVAL_TIMEOUT_PRESETS_MS") &&
                center.contains("host.setMcpApprovalTimeoutMs(presetMs)") &&
                center.contains("mcp_approval_timeout_"),
        )
    }
}
