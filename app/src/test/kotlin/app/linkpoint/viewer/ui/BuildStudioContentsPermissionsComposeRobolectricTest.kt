package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.ScriptRunStatus
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.scene.SimObject
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class BuildStudioContentsPermissionsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun noModifyPrimDisablesMutatingContentsActionsShowsBannerAndKeepsReadOnlyActionsEnabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 81L, fullId = objId)
        val noModInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = UUID.randomUUID(),
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val scriptItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "ReadOnlyScript",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val notecardItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "Instructions",
            description = "",
            assetType = 7,
            invType = 7,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val items = listOf(scriptItem, notecardItem)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = noModInfo,
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = emptyMap(),
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("contents_read_only_banner").assertExists()
        val _ = composeRule.onNodeWithTag("contents_new_script").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_add_item").assertIsNotEnabled()

        val deleteButtons = composeRule.onAllNodesWithTag("contents_delete_item")
        assertEquals(2, deleteButtons.fetchSemanticsNodes().size)
        val _ = deleteButtons[0].assertIsNotEnabled()
        val _ = deleteButtons[1].assertIsNotEnabled()

        // Read-only Contents actions remain enabled.
        val _ = composeRule.onNodeWithTag("contents_refresh").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_edit_script").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_read_notecard").assertIsEnabled()
        val copyButtons = composeRule.onAllNodesWithTag("contents_copy_item")
        assertEquals(2, copyButtons.fetchSemanticsNodes().size)
        val _ = copyButtons[0].assertIsEnabled()
        val _ = copyButtons[1].assertIsEnabled()
    }

    @Test
    fun modifiablePrimEnablesMutatingContentsActionsAndHidesReadOnlyBanner() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 82L, fullId = objId)
        val modInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = null,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        val notecardItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "Editable Note",
            description = "",
            assetType = 7,
            invType = 7,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        val items = listOf(notecardItem)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = modInfo,
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = emptyMap(),
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        composeRule.onNodeWithTag("contents_read_only_banner").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("contents_new_script").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_add_item").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_delete_item").assertIsEnabled()
    }

    @Test
    fun nonModifiablePrimDisablesAllScriptExecutionControlsAndShowsInspectEvenWhenScriptOwnerMaskHasModify() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val otherOwnerId = UUID.randomUUID()
        val selected = SimObject(localId = 83L, fullId = objId)
        val noModInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = otherOwnerId,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val scriptItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "ThirdPartyScript",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            ownerId = otherOwnerId,
        )
        val items = listOf(scriptItem)
        val statusMap = mapOf(
            (objId to scriptItem.itemId) to ScriptRunStatus(objId, scriptItem.itemId, running = true, mono = true),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = noModInfo,
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = statusMap,
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("contents_scripts_reset_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_scripts_run_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_scripts_stop_all").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_script_toggle_running").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_script_reset").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("contents_edit_script")
            .assertIsEnabled()
            .assertTextEquals("Inspect")
    }

    @Test
    fun ownedModifiablePrimWithNoModifyScriptEnablesExecutionControlsAndShowsInspect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objId = UUID.randomUUID()
        val selected = SimObject(localId = 84L, fullId = objId)
        val modInfo = ObjectInspectInfo(
            objectId = objId,
            ownerId = null,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        val noModScript = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "CommercialScript",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val items = listOf(noModScript)
        val statusMap = mapOf(
            (objId to noModScript.itemId) to ScriptRunStatus(objId, noModScript.itemId, running = false, mono = true),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    BuildStudioContentsTab(
                        host = app.host,
                        selectedObject = selected,
                        inspectInfo = modInfo,
                        items = items,
                        loadState = TaskInventoryLoadState.Loaded(items),
                        scriptStatusMap = statusMap,
                        isConnected = true,
                        disconnectedMsg = "Disconnected",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("contents_scripts_reset_all").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_scripts_run_all").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_scripts_stop_all").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_script_toggle_running").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_script_reset").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("contents_edit_script")
            .assertIsEnabled()
            .assertTextEquals("Inspect")
    }
}
