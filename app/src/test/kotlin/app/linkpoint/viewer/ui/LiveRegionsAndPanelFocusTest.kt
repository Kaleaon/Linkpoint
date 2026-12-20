package app.linkpoint.viewer.ui

import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.mcp.McpToolCategory
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.crystal.TeleportBannerTransitionDefaults
import app.linkpoint.viewer.ui.poser.PoseCaptureLandmarkDetectionState
import app.linkpoint.viewer.ui.poser.resolvePoseCaptureLandmarkDetectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit and source-contract tests for local live regions, non-modal panel focus management,
 * MCP expiry throttling, and silent-local teleport announcements (WCAG 2.2 SC 1.3.1, 2.4.3, 4.1.3).
 */
class LiveRegionsAndPanelFocusTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun mcpApprovalExpiryTrackerEmitsSingleTwentySecondWarningAndResetsAfterExtension() {
        val tracker = McpApprovalExpiryTracker()
        assertEquals(20L, McpHudAnnouncementDefaults.EXPIRY_WARNING_THRESHOLD_SEC)

        // Initial deadline does not count as an extension
        assertFalse(tracker.onDeadlineChanged(46_000L))

        // Above 20s threshold produces no warning
        assertNull(tracker.onTick(remainingSec = 45L, toolTitle = "Send Chat"))
        assertNull(tracker.onTick(remainingSec = 30L, toolTitle = "Send Chat"))
        assertNull(tracker.onTick(remainingSec = 21L, toolTitle = "Send Chat"))

        // Crossing <= 20s emits exactly one warning
        val warning = tracker.onTick(remainingSec = 20L, toolTitle = "Send Chat")
        assertNotNull(warning)
        assertEquals("20 seconds remaining to approve or deny Send Chat.", warning)

        // Subsequent 500 ms ticks never re-trigger speech
        for (sec in listOf(20L, 19L, 19L, 15L, 10L, 5L, 2L, 1L, 0L)) {
            assertNull("Tick at ${sec}s must not spam expiry warning", tracker.onTick(sec, "Send Chat"))
        }

        // Extending expiresAtMs resets the tracker so the next 20s crossing warns once again
        assertTrue(tracker.onDeadlineChanged(91_000L))
        assertNull(tracker.onTick(remainingSec = 55L, toolTitle = "Send Chat"))
        assertNull(tracker.onTick(remainingSec = 21L, toolTitle = "Send Chat"))
        val secondWarning = tracker.onTick(remainingSec = 20L, toolTitle = "Send Chat")
        assertEquals("20 seconds remaining to approve or deny Send Chat.", secondWarning)
        assertNull(tracker.onTick(remainingSec = 19L, toolTitle = "Send Chat"))

        // Extension confirmation message formatting
        assertEquals(
            "Extended timer for Send Chat. 65 seconds remaining.",
            McpHudAnnouncementDefaults.formatApprovalExtendedAnnouncement("Send Chat", 65L),
        )
    }

    @Test
    fun mcpHudAnnouncementDefaultsFormatAlertsAndPendingCounts() {
        val pending = McpPendingApproval(
            id = "req-1",
            clientName = "Claude Desktop",
            toolName = "send_local_chat",
            toolTitle = "Send Local Chat",
            category = McpToolCategory.SOCIAL,
            argumentsSummary = """{"message":"hello"}""",
            createdAtMs = 1_000L,
            expiresAtMs = 61_000L,
            canApproveForSession = true,
        )
        assertEquals(
            "Agent action request: Claude Desktop wants to run Send Local Chat (${McpToolCategory.SOCIAL.label}). Expires in 60 seconds.",
            McpHudAnnouncementDefaults.formatApprovalRequestAnnouncement(pending, initialRemainingSec = 60L),
        )
        assertEquals(
            "MCP emergency kill switch engaged. All agent actions halted.",
            McpHudAnnouncementDefaults.formatKillSwitchAlert(),
        )
        assertEquals("No pending MCP approvals.", McpHudAnnouncementDefaults.formatPendingCountStatus(0))
        assertEquals("1 pending MCP approval.", McpHudAnnouncementDefaults.formatPendingCountStatus(1))
        assertEquals("4 pending MCP approvals.", McpHudAnnouncementDefaults.formatPendingCountStatus(4))
    }

    @Test
    fun teleportSilentLocalAnnouncementCoversSameRegionArrivalsWithoutRemoteBanner() {
        val format: (Int, String) -> String = { resId, target ->
            when (resId) {
                R.string.teleport_arrived_at -> "Arrived at $target"
                R.string.teleport_arriving_at -> "Arriving at $target"
                R.string.teleport_within_region -> "Teleporting within $target"
                else -> error("Unexpected announcement resource $resId")
            }
        }
        assertNull(TeleportBannerTransitionDefaults.silentLocalAnnouncement(null, "current region", format))

        val remote = TeleportSessionState(
            destination = "Ahern",
            regionName = "Ahern",
            phase = TeleportPhase.COMPLETED,
            presentationMode = TeleportPresentationMode.BANNER_REMOTE,
        )
        assertNull(TeleportBannerTransitionDefaults.silentLocalAnnouncement(remote, "current region", format))

        val silentFailed = TeleportSessionState(
            destination = "Sandbox",
            regionName = "Sandbox",
            phase = TeleportPhase.FAILED,
            presentationMode = TeleportPresentationMode.SILENT_LOCAL,
        )
        assertNull(TeleportBannerTransitionDefaults.silentLocalAnnouncement(silentFailed, "current region", format))

        val silentArrived = TeleportSessionState(
            destination = "Sandbox (128, 128, 25)",
            regionName = "Sandbox",
            phase = TeleportPhase.COMPLETED,
            presentationMode = TeleportPresentationMode.SILENT_LOCAL,
        )
        assertEquals("Arrived at Sandbox", TeleportBannerTransitionDefaults.silentLocalAnnouncement(silentArrived, "current region", format))

        val silentArriving = TeleportSessionState(
            destination = "Sandbox (64, 64, 25)",
            regionName = "Sandbox",
            phase = TeleportPhase.ARRIVING,
            presentationMode = TeleportPresentationMode.SILENT_LOCAL,
        )
        assertEquals("Arriving at Sandbox", TeleportBannerTransitionDefaults.silentLocalAnnouncement(silentArriving, "current region", format))
    }

    @Test
    fun chatLiveRegionsAndMiniFeedMergingAreWiredInWorldChatBarAndChatScreen() {
        val worldChatBar = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt")
        val chatScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt")

        assertTrue("WorldChatBar must use ChatAnnouncementCoalescer", worldChatBar.contains("ChatAnnouncementCoalescer("))
        assertTrue("WorldChatBar must suppress speech when inputFocused or chatScreenVisible", worldChatBar.contains("val suppressChatSpeech = inputFocused || chatScreenVisible") && worldChatBar.contains("suppress = suppressChatSpeech"))
        assertTrue("WorldChatBar must expose world_chat_live_region", worldChatBar.contains("testTag(\"world_chat_live_region\")"))
        assertTrue("WorldChatBar must announce valid slash command status politely", worldChatBar.contains("testTag(\"world_chat_slash_status\")") && worldChatBar.contains("linkpointPoliteStatus"))
        assertTrue("WorldChatBar must announce unmatched slash command errors assertively", worldChatBar.contains("testTag(\"world_chat_slash_error\")") && worldChatBar.contains("linkpointAssertiveAlert"))
        assertTrue("WorldChatMiniFeed rows must merge sender and body text", worldChatBar.contains("semantics(mergeDescendants = true)"))

        assertTrue("ChatScreen must track chatScreenVisible on ViewerHost", chatScreen.contains("host.setChatScreenVisible(true)") && chatScreen.contains("host.setChatScreenVisible(false)"))
        assertTrue("GroupsChat must coalesce group chat entries and expose group_chat_live_region", Regex("""ingestGroupChat\([\s\S]*?testTag\("group_chat_live_region"\)""").containsMatchIn(chatScreen))
        assertTrue("Messages IM/conference announcers must be identity-bound to the open thread and expose their live regions", Regex("""remember\(id, chatAnnounceLabels\) \{ ChatAnnouncementCoalescer\(labels = chatAnnounceLabels\) \}[\s\S]*?remember\(activeConfId, chatAnnounceLabels\) \{ ChatAnnouncementCoalescer\(labels = chatAnnounceLabels\) \}[\s\S]*?ingestConferenceChat\([\s\S]*?testTag\("im_chat_live_region"\)[\s\S]*?testTag\("conference_chat_live_region"\)""").containsMatchIn(chatScreen))
    }

    @Test
    fun mcpHudOverlaysAndWorldDrawersWirePaneTitleFocusAndLiveRegions() {
        val mcpHud = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/McpHudOverlays.kt")
        val minimap = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue("McpApprovalOverlayCard must set paneTitle", mcpHud.contains("paneTitle ="))
        assertTrue(
            "McpApprovalOverlayCard must mark header as focusable heading",
            mcpHud.contains("linkpointFocusableHeader(headerFocusRequester)") || mcpHud.contains("heading()"),
        )
        assertTrue("McpApprovalOverlayCard must use NonModalPanelFocusEffect", mcpHud.contains("NonModalPanelFocusEffect("))
        assertTrue("McpApprovalOverlayCard must use linkpointAssertiveAlert", mcpHud.contains("linkpointAssertiveAlert("))
        assertTrue("McpApprovalOverlayCard must use McpApprovalExpiryTracker", mcpHud.contains("McpApprovalExpiryTracker()"))
        assertTrue("McpHudKillSwitchChip must announce kill switch assertively", mcpHud.contains("testTag(\"mcp_kill_switch_live_alert\")"))
        assertTrue("McpHudKillSwitchChip must announce pending count politely", mcpHud.contains("testTag(\"mcp_pending_count_live_status\")"))

        assertTrue("WorldMinimapOverlay must set paneTitle", minimap.contains("paneTitle = miniMapLabel"))
        assertTrue("WorldMinimapOverlay must use NonModalPanelFocusEffect", minimap.contains("NonModalPanelFocusEffect("))
        assertTrue("WaypointAutopilotStrip must use AutoPilotAnnouncementTracker", minimap.contains("AutoPilotAnnouncementTracker()"))

        assertTrue("WorldScreen must provide LocalPanelHeaderFocusRequester to ActiveWorldTool drawers", worldScreen.contains("LocalPanelHeaderFocusRequester provides activeDrawerFocusRequester"))
        assertTrue("world_cam_bottom_sheet must set paneTitle and heading() for consolidated camera/hover controls", worldScreen.contains("testTag(\"world_cam_bottom_sheet\")") && worldScreen.contains("paneTitle = camSheetTitle") && worldScreen.contains("heading()"))
        assertTrue("world_quick_touch_banner must use linkpointPoliteStatus", worldScreen.contains("testTag(\"world_quick_touch_banner\")") && worldScreen.contains("linkpointPoliteStatus"))
    }

    @Test
    fun loadingStatesAssertiveAlertsPoliteStatusesAndScriptDialogAreWired() {
        val bugReport = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BugReportUi.kt")
        val gridSplash = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt")
        val loginScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt")
        val root = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val systemDialogHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        val graphics = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")
        val more = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")
        val teleport = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/crystal/TeleportModalSheet.kt")
        val people = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/PeopleScreens.kt")

        assertTrue("PostCrashLoginBanner must use linkpointAssertiveAlert", bugReport.contains("linkpointAssertiveAlert(") && bugReport.contains("login_post_crash_alert"))
        assertTrue("GridInfoDetails must adopt LinkpointLoadingState", gridSplash.contains("LinkpointLoadingState("))
        assertTrue("SlurlWebView error card must use linkpointAssertiveAlert", gridSplash.contains("linkpointAssertiveAlert()") && gridSplash.contains("slurl_webview_error_alert"))
        assertTrue("LoginUi.Working must adopt LinkpointLoadingState", loginScreen.contains("LinkpointLoadingState("))
        assertTrue("ConnectingScreen must adopt LinkpointLoadingState", root.contains("LinkpointLoadingState("))
        assertTrue(
            "SystemDialogSheetHost must expose script_dialog_card and live-region semantics",
            systemDialogHost.contains("script_dialog_card") &&
                systemDialogHost.contains("linkpointAssertiveAlert(") &&
                systemDialogHost.contains("LiveRegionMode.Polite"),
        )
        assertTrue("settings_render_engine_status must use linkpointPoliteStatus", graphics.contains("linkpointPoliteStatus(mergeDescendants = true)"))
        assertTrue("LocalGridStatus.Failed must use linkpointAssertiveAlert", more.contains("settings_local_region_error") && more.contains("linkpointAssertiveAlert()"))
        assertTrue("LocalRegionSettingsPanel must announce simulator status and clipboard copies politely", more.contains("settings_local_region_live_status") && more.contains("settings_local_region_clipboard_status"))
        assertTrue("TeleportModalSheet must announce SILENT_LOCAL and set paneTitle", teleport.contains("teleport_silent_local_announcement") && teleport.contains("paneTitle = if (isFailed)"))
        assertTrue("AutoPilotStatusBanner must use AutoPilotAnnouncementTracker", people.contains("AutoPilotAnnouncementTracker()"))

        // Guardrail: never use deprecated View.announceForAccessibility in any modified UI file
        for (src in listOf(bugReport, gridSplash, loginScreen, root, systemDialogHost, graphics, more, teleport, people)) {
            assertFalse("Must not use deprecated announceForAccessibility", src.contains("announceForAccessibility"))
        }
    }

    @Test
    fun overlayCloseViewportFocusRestorationOnlyRunsInTouchModeWhenWorldIsActive() {
        // Touch mode with world active, no overlay open, and no text input focused restores viewport focus
        assertTrue(
            shouldRestoreViewportFocusAfterOverlayClose(
                isActive = true,
                isTouchMode = true,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )

        // Non-touch (keyboard/D-pad) mode must preserve trigger focus restoration instead of clearing to WorldSurfaceView
        assertFalse(
            shouldRestoreViewportFocusAfterOverlayClose(
                isActive = true,
                isTouchMode = false,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )

        // Inactive world, open overlay, or focused text input must not steal focus back to WorldSurfaceView
        assertFalse(
            shouldRestoreViewportFocusAfterOverlayClose(
                isActive = false,
                isTouchMode = true,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            shouldRestoreViewportFocusAfterOverlayClose(
                isActive = true,
                isTouchMode = true,
                anyOverlayOpen = true,
                textInputFocused = false,
            ),
        )
        assertFalse(
            shouldRestoreViewportFocusAfterOverlayClose(
                isActive = true,
                isTouchMode = true,
                anyOverlayOpen = false,
                textInputFocused = true,
            ),
        )

        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen overlay-close LaunchedEffect must gate viewport focus restoration via shouldRestoreViewportFocusAfterOverlayClose",
            worldScreen.contains("shouldRestoreViewportFocusAfterOverlayClose(") &&
                worldScreen.contains("isTouchMode = inputModeManager.inputMode == InputMode.Touch"),
        )
    }

    @Test
    fun poseCaptureLandmarkDetectionStateThrottlesConsecutiveFrames() {
        assertEquals(
            PoseCaptureLandmarkDetectionState.NONE,
            resolvePoseCaptureLandmarkDetectionState(0),
        )
        assertEquals(
            PoseCaptureLandmarkDetectionState.NONE,
            resolvePoseCaptureLandmarkDetectionState(-1),
        )
        assertEquals(
            PoseCaptureLandmarkDetectionState.DETECTED,
            resolvePoseCaptureLandmarkDetectionState(1),
        )
        assertEquals(
            PoseCaptureLandmarkDetectionState.DETECTED,
            resolvePoseCaptureLandmarkDetectionState(28),
        )
        assertEquals(
            PoseCaptureLandmarkDetectionState.DETECTED,
            resolvePoseCaptureLandmarkDetectionState(33),
        )
    }

    @Test
    fun standardizedInlineStatusAndLoadingSurfacesEnforceLiveRegionPrimitives() {
        val requiredTokensByFile: Map<String, List<String>> = mapOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt" to listOf(
                "fun ThemedInlineStatusText(",
                "fun ThemedInlineStatusBanner(",
                "fun Modifier.linkpointPoliteStatus(",
                "fun Modifier.linkpointAssertiveAlert(",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedControls.kt" to listOf(
                "resolveThemedTextFieldSupportingText(",
                "linkpointPoliteStatus()",
                "ThemedInlineStatusText(",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/GroupAdminPanels.kt" to listOf(
                "LinkpointLoadingState(",
                "ThemedInlineStatusText(",
                "group_bans_error",
                "group_role_editor_error",
                "group_role_delete_error",
                "group_assign_roles_error",
                "group_edit_info_error",
                "group_create_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt" to listOf(
                "LinkpointLoadingState(",
                "ThemedInlineStatusText(",
                "group_notice_error_message_",
                "group_eject_error",
                "group_post_notice_error",
                "group_invite_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/poser/PoseCaptureDialog.kt" to listOf(
                "resolvePoseCaptureLandmarkDetectionState(",
                "poser_capture_landmark_status",
                "LinkpointLoadingState(",
                "poser_capture_processing_indicator",
                "ThemedInlineStatusText(",
                "poser_capture_status_message",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/poser/PoserPublishDialog.kt" to listOf(
                "LinkpointLoadingState(",
                "poser_publish_quoting_indicator",
                "poser_publish_uploading_indicator",
                "ThemedInlineStatusText(",
                "poser_publish_error_text",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/InventoryMediaPreviewSheet.kt" to listOf(
                "linkpointAssertiveAlert(mergeDescendants = true)",
                "inventory_preview_error",
                "linkpointPoliteStatus(mergeDescendants = true)",
                "inventory_preview_status_pill",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt" to listOf(
                "ThemedInlineStatusText(",
                "settings_maturity_syncing",
                "settings_maturity_error",
                "settings_maturity_confirmed",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/ScriptDialogInteractionContent.kt" to listOf(
                "ThemedInlineStatusText(",
                "script_dialog_disconnected_notice",
                "script_dialog_textbox_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/EepEditorDialog.kt" to listOf(
                "ThemedInlineStatusText(",
                "eep_editor_error",
                "eep_editor_status",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/MyEnvironmentsPickerSheet.kt" to listOf(
                "ThemedInlineStatusText(",
                "my_environments_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt" to listOf(
                "ThemedInlineStatusText(",
                "map_search_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt" to listOf(
                "ThemedInlineStatusText(",
                "notif_experience_error_",
                "notif_reconnecting_notice_",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/WorldAoDrawer.kt" to listOf(
                "LinkpointLoadingState(",
                "ao_notecard_importing",
                "ThemedInlineStatusText(",
                "ao_notecard_import_error",
            ),
            "src/main/kotlin/app/linkpoint/viewer/ui/SystemDialogSheetHost.kt" to listOf(
                "ThemedInlineStatusText(",
                "script_permission_reconnecting_notice",
            ),
        )

        for ((path, requiredTokens) in requiredTokensByFile) {
            val source = readAppSource(path)
            assertFalse(
                "$path must not use deprecated View.announceForAccessibility",
                "announceForAccessibility" in source,
            )
            for (token in requiredTokens) {
                assertTrue(
                    "$path must wire live-region contract token '$token'",
                    token in source,
                )
            }
        }
    }
}
