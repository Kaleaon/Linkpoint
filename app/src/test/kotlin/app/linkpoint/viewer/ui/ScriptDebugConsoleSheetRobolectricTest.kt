package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ScriptDebugEntry
import app.linkpoint.core.model.ScriptDebugObjectGroup
import app.linkpoint.core.model.ScriptDebugState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.shared.ProjectedScriptErrorBadge
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ScriptDebugConsoleSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleState(doorId: UUID, kioskId: UUID): ScriptDebugState {
        val e1 = ScriptDebugEntry(
            id = 1L,
            objectId = doorId,
            objectName = "Door Controller",
            ownerId = UUID.randomUUID(),
            position = Vec3(128.2f, 144.4f, 24.1f),
            message = "Script run-time error: Stack-Heap Collision",
            timestampMs = 1_700_000_000_000L,
        )
        val e2 = ScriptDebugEntry(
            id = 2L,
            objectId = kioskId,
            objectName = "Vendor Kiosk",
            ownerId = UUID.randomUUID(),
            position = Vec3(64.0f, 92.0f, 22.0f),
            message = "Missing texture asset",
            timestampMs = 1_700_000_005_000L,
        )
        val g1 = ScriptDebugObjectGroup(
            objectId = doorId,
            objectName = "Door Controller",
            ownerId = e1.ownerId,
            position = e1.position,
            entries = listOf(e1),
            unreadCount = 1,
            lastTimestampMs = e1.timestampMs,
        )
        val g2 = ScriptDebugObjectGroup(
            objectId = kioskId,
            objectName = "Vendor Kiosk",
            ownerId = e2.ownerId,
            position = e2.position,
            entries = listOf(e2),
            unreadCount = 1,
            lastTimestampMs = e2.timestampMs,
        )
        return ScriptDebugState(
            entries = listOf(e1, e2),
            groups = listOf(g2, g1),
            unreadCount = 2,
        )
    }

    @Test
    fun tabsFilterEntriesInspectRespectsScenePresenceAndActionsDispatch() {
        val doorId = UUID.randomUUID()
        val kioskId = UUID.randomUUID()
        val state = sampleState(doorId, kioskId)

        var selectedTab by mutableStateOf<UUID?>(null)
        var inspectedId: UUID? = null
        var mutedPair: Pair<UUID, String>? = null
        var clearedObjectId: UUID? = null
        var clearedAll = false
        var copiedPayload: String? = null
        var mirrorEnabled by mutableStateOf(false)
        var clearOnCloseEnabled by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ScriptDebugConsoleSheet(
                    state = state,
                    selectedObjectId = selectedTab,
                    onSelectObjectTab = { selectedTab = it },
                    canInspectObject = { it == doorId },
                    onInspectObject = { inspectedId = it },
                    onMuteObject = { id, name -> mutedPair = id to name },
                    onClearObject = { clearedObjectId = it },
                    onClearAll = { clearedAll = true },
                    mirrorToLocalChat = mirrorEnabled,
                    onToggleMirrorToLocalChat = { mirrorEnabled = it },
                    clearOnClose = clearOnCloseEnabled,
                    onToggleClearOnClose = { clearOnCloseEnabled = it },
                    onClose = {},
                    onCopyText = { copiedPayload = it },
                )
            }
        }

        // All tab shows both entries
        composeRule.onNodeWithTag("script_debug_tab_all").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("script_debug_entry_1").assertIsDisplayed()
        composeRule.onNodeWithTag("script_debug_entry_2").assertIsDisplayed()

        // Switch to Door Controller tab (in scene -> Inspect enabled)
        composeRule.onNodeWithTag("script_debug_tab_$doorId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("(128, 144, 24)").assertIsDisplayed()
        composeRule.onNodeWithTag("script_debug_action_inspect")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(doorId, inspectedId)

        composeRule.onNodeWithTag("script_debug_action_mute")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(doorId to "Door Controller", mutedPair)

        composeRule.onNodeWithTag("script_debug_action_copy")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(copiedPayload.orEmpty().contains("Stack-Heap Collision"))

        composeRule.onNodeWithTag("script_debug_action_clear_tab")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(doorId, clearedObjectId)

        // Switch to Vendor Kiosk tab (not in scene -> Inspect disabled, Mute & Copy still active)
        composeRule.onNodeWithTag("script_debug_tab_$kioskId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("script_debug_action_inspect").assertIsNotEnabled()
        composeRule.onNodeWithTag("script_debug_action_mute").assertIsEnabled()
        composeRule.onNodeWithTag("script_debug_action_copy").assertIsEnabled()
        composeRule.onNodeWithTag("script_debug_out_of_scene_hint").assertIsDisplayed()

        // Footer toggles and Clear All
        composeRule.onNodeWithTag("script_debug_log_list")
            .performScrollToKey("script_debug_footer_prefs")
        composeRule.onNodeWithTag("script_debug_mirror_local_chat_toggle")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(mirrorEnabled)

        composeRule.onNodeWithTag("script_debug_clear_on_close_toggle")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(clearOnCloseEnabled)

        composeRule.onNodeWithTag("script_debug_clear_all_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(clearedAll)
    }

    @Test
    fun projectedScriptErrorOverlayDispatchesSelectedObjectIdOnTap() {
        val doorId = UUID.randomUUID()
        val badgesFlow = MutableStateFlow(
            listOf(
                ProjectedScriptErrorBadge(
                    objectId = doorId,
                    objectName = "Door Controller",
                    errorCount = 2,
                    screenX = 180f,
                    screenY = 220f,
                    distanceMeters = 8f,
                ),
            ),
        )
        var tappedId: UUID? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ProjectedScriptErrorOverlay(
                    badgesFlow = badgesFlow,
                    visible = true,
                    onSelectObject = { tappedId = it },
                )
            }
        }

        composeRule.onNodeWithTag("world_script_error_badge_$doorId")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(doorId, tappedId)
    }
}
