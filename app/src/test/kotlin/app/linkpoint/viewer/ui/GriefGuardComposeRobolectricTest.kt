package app.linkpoint.viewer.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.GriefGuardAnomalyKind
import app.linkpoint.core.scene.GriefGuardIncident
import app.linkpoint.core.scene.GriefGuardState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.GriefPanicShieldState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class GriefGuardComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun safetyAndIntegrationsShowsGriefPanicShieldPillAndActivatesInOneTap() {
        var toggleCalls = 0
        var active = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldToolsMenuSheetContent(
                    avatarPoseEnabled = false,
                    aoEnabled = false,
                    aoSlotShortLabel = "AO",
                    activeTool = ActiveWorldTool.TOOLS_MENU,
                    miniMapVisible = false,
                    quickTouch = false,
                    statsVisible = false,
                    pictureInPictureEnabled = false,
                    developerMode = false,
                    diagnosticPickMode = false,
                    rlvaEnabled = false,
                    rlvaRestrictionsCount = 0,
                    lovenseEnabled = true,
                    lovensePanicStopped = false,
                    mcpActiveOrKilled = true,
                    recentTeleports = emptyList(),
                    canTeleportNow = false,
                    rlvaTeleportBlocked = false,
                    isOffline = false,
                    onSelectTool = {},
                    onToggleMiniMap = {},
                    onToggleQuickTouch = {},
                    onTogglePictureInPicture = {},
                    onToggleStats = {},
                    onToggleDiagnosticPick = {},
                    onPanicStopLovense = {},
                    onTriggerMcpKillSwitch = {},
                    onOpenMoreDestination = {},
                    onOpenAreaSearch = {},
                    onOpenDiagnosticsMore = {},
                    onTeleportHistoryEntry = {},
                    onOpenFullTeleportHistory = {},
                    onClose = {},
                    onHapticChipTap = {},
                    griefPanicShieldActive = active,
                    griefGuardIncidentCount = 0,
                    onToggleGriefPanicShield = {
                        toggleCalls++
                        active = !active
                    },
                )
            }
        }

        val panicPill = composeRule.onNodeWithTag("world_grief_panic_shield_chip")
        val _ = panicPill.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("world_lovense_panic_stop_chip").assertExists()
        val _ = composeRule.onNodeWithTag("world_mcp_kill_switch_chip").assertExists()

        val _ = panicPill.performClick()
        assertEquals(1, toggleCalls)
        assertTrue(active)
    }

    @Test
    fun quarantineTrayOpensReportAbuseDialogWithPrePopulatedTargetAndNoAutoSubmit() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.dismissAbuseReport()

        val offenderId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val objectId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val incident = GriefGuardIncident(
            id = 7L,
            targetId = offenderId,
            targetType = AssetBlacklistType.AVATAR,
            offenderId = offenderId,
            offenderName = "Crasher Griefer",
            objectId = objectId,
            objectName = "Heavy Crasher Mesh",
            reason = GriefGuardAnomalyKind.AVATAR_CRASHER_ARC,
            detail = "ARC 420000 (18 attachments)",
            timestampMs = 123_456L,
            regionName = "Sandcastle",
            position = Vec3(128f, 64f, 24f),
        )
        val guardState = GriefGuardState(
            incidents = listOf(incident),
            latestBannerIncident = incident,
        )

        var restoredId: UUID? = null
        var promotedId: UUID? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                val abuseTarget by host.abuseReportTarget.collectAsState()
                GriefGuardQuarantineTraySheet(
                    panicShield = GriefPanicShieldState(active = true),
                    griefGuardState = guardState,
                    onSetPanicShieldActive = host::setGriefPanicShieldActive,
                    onRestoreIncident = { restoredId = it },
                    onPromotePermanent = { promotedId = it.targetId },
                    onReportAbuse = host::openAbuseReportForIncident,
                )
                abuseTarget?.let { target ->
                    ReportAbuseDialog(
                        host = host,
                        target = target,
                        onDismiss = host::dismissAbuseReport,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("grief_guard_quarantine_tray").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("grief_guard_restore_7").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(offenderId, restoredId)

        val _ = composeRule.onNodeWithTag("grief_guard_blacklist_7").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(offenderId, promotedId)

        val _ = composeRule.onNodeWithTag("grief_guard_report_7").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val stagedTarget = host.abuseReportTarget.value
        assertNotNull(stagedTarget)
        assertEquals(offenderId, stagedTarget!!.abuserId)
        assertEquals("Crasher Griefer", stagedTarget.abuserName)
        assertEquals(objectId, stagedTarget.objectId)
        assertEquals("Heavy Crasher Mesh", stagedTarget.objectName)
        assertEquals("Sandcastle", stagedTarget.regionName)
        assertEquals(Vec3(128f, 64f, 24f), stagedTarget.position)

        // ReportAbuseDialog is displayed with pre-populated details and Submit remains disabled until user confirms category + summary.
        val _ = composeRule.onNodeWithTag("report_abuse_dialog").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Crasher Griefer ($offenderId)", substring = true).assertIsDisplayed()
        val _ = composeRule.onAllNodesWithText("Sandcastle (128, 64, 24)", substring = true).onLast().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("report_abuse_submit_btn").assertIsNotEnabled()
    }
}
