package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class GestureEditorComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun createModeSupportsAddingStepsViaPickersPreviewAndSaving() {
        val folderId = UUID.randomUUID()
        val animAssetId = UUID.randomUUID()
        val soundAssetId = UUID.randomUUID()
        val animItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Wave Animation",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "Friendly wave",
            assetId = animAssetId,
        )
        val soundItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Hello Chime",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "Chime",
            assetId = soundAssetId,
        )

        var previewedAsset: GestureAsset? = null
        var savedName: String? = null
        var savedAsset: GestureAsset? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = folderId),
                    inventoryItems = listOf(animItem, soundItem),
                    onPreview = { asset, _ -> previewedAsset = asset },
                    onSave = { name, _, asset, _ ->
                        savedName = name
                        savedAsset = asset
                    },
                    onDismiss = {},
                )
            }
        }

        // Update name and trigger
        composeRule.onNodeWithTag("gesture_editor_name_input")
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag("gesture_editor_name_input")
            .performTextInput("Wave Greeting")
        composeRule.onNodeWithTag("gesture_editor_trigger_input")
            .performScrollTo()
            .performTextInput("/wave")

        // Add Animation step from picker
        val _ = composeRule.onNodeWithTag("gesture_editor_add_animation")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${animItem.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Add Sound step from picker
        val _ = composeRule.onNodeWithTag("gesture_editor_add_sound")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${soundItem.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Add Chat step
        val _ = composeRule.onNodeWithTag("gesture_editor_add_chat")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("gesture_step_chat_input")
            .performTextInput("Hello everyone!")
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Verify 3 steps are rendered
        val _ = composeRule.onNodeWithTag("gesture_editor_steps_header")
            .performScrollTo()
            .assertTextContains("Steps (3/64)")

        // Tap Preview -> invokes local preview callback without saving
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { previewedAsset != null }
        val previewed = requireNotNull(previewedAsset)
        assertEquals(3, previewed.steps.size)
        assertEquals("/wave", previewed.trigger)

        // Tap Create -> invokes save callback with built asset
        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { savedAsset != null }
        val saved = requireNotNull(savedAsset)
        assertEquals("Wave Greeting", savedName)
        assertEquals(
            listOf(
                GestureStep.Animation("Wave Animation", animAssetId, stop = false),
                GestureStep.Sound("Hello Chime", soundAssetId),
                GestureStep.Chat("Hello everyone!"),
            ),
            saved.steps,
        )
    }

    @Test
    fun readOnlyGestureDisablesSaveAndShowsPermissionNotice() {
        val noModItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "NoMod Dance",
            assetType = 21,
            invType = 20,
            description = "Locked gesture",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_COPY,
        )
        val initial = GestureAsset(
            trigger = "/dance",
            replaceWith = "dances",
            steps = listOf(GestureStep.Chat("Dancing!")),
        )
        val reason = GestureEditorLogic.resolveReadOnlyReason(noModItem, isLibraryItem = false)!!

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(
                        item = noModItem,
                        initialAsset = initial,
                        initiallyActive = true,
                        readOnly = true,
                        readOnlyReason = reason,
                    ),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("gesture_editor_readonly_notice")
            .assertIsDisplayed()
            .assertTextContains("Modify", substring = true)
        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
    }

    @Test
    fun dismissingWithUnsavedEditsShowsDiscardConfirmation() {
        var dismissed = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = UUID.randomUUID()),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithTag("gesture_editor_trigger_input")
            .performScrollTo()
            .performTextInput("/unsaved")
        val _ = composeRule.onNodeWithTag("gesture_editor_cancel_button")
            .performClick()

        val _ = composeRule.onNodeWithTag("gesture_discard_confirm")
            .assertIsDisplayed()
            .performClick()
        assertTrue("Confirming discard should dismiss the editor", dismissed)
    }
}
