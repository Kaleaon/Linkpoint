package app.linkpoint.viewer.ui

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureAuthoringError
import app.linkpoint.core.tools.GestureAuthoringIoException
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GestureEditorComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    // Injected into the step pickers so the off-main-thread filter executes
    // deterministically in the effect instead of depending on the shared
    // Dispatchers.Default pool being scheduled (and its resume being posted
    // through the paused main looper) within the wait budget on a loaded CI
    // runner. That the production default really runs off the main thread is
    // covered by GestureEditorLogicTest's supplied-dispatcher test.
    private val filterDispatcher = UnconfinedTestDispatcher()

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
                    filterDispatcher = filterDispatcher,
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
        waitForPickerCondition("animation picker item to load") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${animItem.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${animItem.id}")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Add Sound step from picker
        val _ = composeRule.onNodeWithTag("gesture_editor_add_sound")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("sound picker item to load") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${soundItem.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${soundItem.id}")
            .performScrollTo()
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

    @Test
    fun typedGestureAuthoringErrorRendersLocalizedErrorBanner() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = UUID.randomUUID()),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ ->
                        throw GestureAuthoringIoException(
                            error = GestureAuthoringError.CAPABILITY_UNAVAILABLE,
                            message = "This region does not advertise UpdateGestureAgentInventory.",
                        )
                    },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("gesture_editor_error").fetchSemanticsNodes().isNotEmpty()
        }

        val _ = composeRule.onNodeWithTag("gesture_editor_error")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("does not support uploading gestures", substring = true)))
    }

    @Test
    fun waitStepDialogAcceptsCommaDecimalInGermanLocale() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            var savedAsset: GestureAsset? = null
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    GestureEditorDialogContent(
                        mode = GestureEditMode.Create(folderId = UUID.randomUUID()),
                        inventoryItems = emptyList(),
                        onPreview = { _, _ -> },
                        onSave = { _, _, asset, _ -> savedAsset = asset },
                        onDismiss = {},
                    )
                }
            }

            val _ = composeRule.onNodeWithTag("gesture_editor_add_wait")
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
                .performTextClearance()
            composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
                .performTextInput("2,5")
            val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(timeoutMillis = 3_000L) { savedAsset != null }
            val waitStep = savedAsset!!.steps.single() as GestureStep.Wait
            assertEquals(2.5f, waitStep.waitSeconds, 0.001f)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun activeGestureLoaderFetchesUncachedMetadataAndOpensEditable() {
        val itemId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val fetchedItem = InventoryItem(
            id = itemId,
            parentId = UUID.randomUUID(),
            name = "Active Wave",
            assetType = InventoryActionLogic.ASSET_GESTURE,
            invType = 20,
            description = "Uncached active gesture",
            assetId = assetId,
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        var fetchMetadataCalls = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorLoaderDialogContent(
                    target = GestureEditorTarget.ActiveItem(
                        itemId = itemId,
                        displayName = "Active Wave",
                        assetId = assetId,
                    ),
                    inventory = InventoryState(),
                    activeGestures = listOf(
                        ActiveGesture(
                            itemId = itemId,
                            assetId = assetId,
                            name = "Active Wave",
                            trigger = "/wave",
                            steps = listOf(GestureStep.Chat("Waving!")),
                            loaded = true,
                        ),
                    ),
                    onFetchInventoryItem = {
                        fetchMetadataCalls++
                        fetchedItem
                    },
                    onFetchGestureAsset = {
                        GestureAsset(
                            trigger = "/wave",
                            steps = listOf(GestureStep.Chat("Waving!")),
                        )
                    },
                    onDismiss = {},
                    editorContent = { mode ->
                        GestureEditorDialogContent(
                            mode = mode,
                            inventoryItems = emptyList(),
                            onPreview = { _, _ -> },
                            onSave = { _, _, _, _ -> },
                            onDismiss = {},
                        )
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) { fetchMetadataCalls == 1 }
        val _ = composeRule.onNodeWithTag("gesture_editor_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("gesture_editor_readonly_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("gesture_editor_trigger_input")
            .performScrollTo()
            .performTextInput("2")
        val _ = composeRule.onNodeWithTag("gesture_editor_save_button").assertIsEnabled()
    }

    @Test
    fun activeGestureLoaderShowsRetryableErrorWhenMetadataFetchFails() {
        val itemId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val fetchedItem = InventoryItem(
            id = itemId,
            parentId = UUID.randomUUID(),
            name = "Flaky Wave",
            assetType = InventoryActionLogic.ASSET_GESTURE,
            invType = 20,
            description = "",
            assetId = assetId,
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        var attempts = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorLoaderDialogContent(
                    target = GestureEditorTarget.ActiveItem(
                        itemId = itemId,
                        displayName = "Flaky Wave",
                        assetId = assetId,
                    ),
                    inventory = InventoryState(),
                    activeGestures = emptyList(),
                    onFetchInventoryItem = {
                        attempts++
                        if (attempts == 1) {
                            throw IllegalStateException("Metadata fetch timed out")
                        }
                        fetchedItem
                    },
                    onFetchGestureAsset = { GestureAsset(trigger = "/flaky") },
                    onDismiss = {},
                    editorContent = { mode ->
                        GestureEditorDialogContent(
                            mode = mode,
                            inventoryItems = emptyList(),
                            onPreview = { _, _ -> },
                            onSave = { _, _, _, _ -> },
                            onDismiss = {},
                        )
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) { attempts == 1 }
        val _ = composeRule.onNodeWithTag("gesture_editor_load_error")
            .assertIsDisplayed()
            .assertTextContains("Metadata fetch timed out", substring = true)
        composeRule.onNodeWithTag("gesture_editor_readonly_notice").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("gesture_editor_load_retry")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            attempts == 2 &&
                composeRule.onAllNodesWithTag("gesture_editor_dialog")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_editor_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("gesture_editor_readonly_notice").assertDoesNotExist()
    }

    @Test
    fun saveAndPreviewErrorsStayPinnedAtTopWhileScrolledUp() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Long Gesture",
            assetType = InventoryActionLogic.ASSET_GESTURE,
            invType = 20,
            description = "Many steps",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        val manySteps = (1..12).map { GestureStep.Chat("Line $it") }
        val initial = GestureAsset(trigger = "/long", steps = manySteps)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(
                        item = item,
                        initialAsset = initial,
                        initiallyActive = false,
                    ),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> throw IllegalStateException("Preview playback failed") },
                    onSave = { _, _, _, _ -> throw IllegalStateException("Upload rejected by simulator") },
                    onDismiss = {},
                )
            }
        }

        // Trigger Preview error while scrolled at the top -> banner must be immediately visible without scrolling.
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("gesture_editor_error")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_editor_error")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Preview playback failed", substring = true)))

        // Dismiss the pinned banner.
        val _ = composeRule.onNodeWithText("Dismiss")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("gesture_editor_error")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("gesture_editor_error").assertDoesNotExist()

        // Make an edit at the top and trigger Save error -> banner must stay pinned at the top.
        composeRule.onNodeWithTag("gesture_editor_description_input")
            .performTextInput(" updated")
        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("gesture_editor_error")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_editor_error")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Upload rejected by simulator", substring = true)))
    }

    @Test
    fun waitStepValidatesRangeInlineWithoutSilentClamping() {
        var savedAsset: GestureAsset? = null
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = UUID.randomUUID()),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> },
                    onSave = { _, _, asset, _ -> savedAsset = asset },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("gesture_editor_add_wait")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        for ((badValue, expectedError) in listOf(
            "45" to "Duration must be between 0 and 30 seconds.",
            "-1" to "Duration must be between 0 and 30 seconds.",
            "abc" to "Enter a valid number between 0 and 30 seconds.",
        )) {
            composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
                .performTextClearance()
            composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
                .performTextInput(badValue)
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
                .assertIsNotEnabled()
            val _ = composeRule.onNodeWithText(expectedError)
                .assertIsDisplayed()
        }

        // Entering a valid duration clears the error and adds the exact step without clamping.
        composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
            .performTextClearance()
        composeRule.onNodeWithTag("gesture_step_wait_seconds_input")
            .performTextInput("2.5")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { savedAsset != null }
        assertEquals(
            listOf(GestureStep.Wait(waitSeconds = 2.5f, waitForAnimations = false, waitForTime = true)),
            requireNotNull(savedAsset).steps,
        )
    }

    @Test
    fun emptyAssetPickerShowsInlineReloadAndSearchClearButton() {
        var animReloads = 0
        var soundReloads = 0
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = UUID.randomUUID()),
                    inventoryItems = emptyList(),
                    animationPickerLoadState = AssetPickerLoadState(),
                    soundPickerLoadState = AssetPickerLoadState(error = "Sounds folder fetch failed"),
                    filterDispatcher = filterDispatcher,
                    onReloadAnimations = { animReloads++ },
                    onReloadSounds = { soundReloads++ },
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // Empty Animation picker offers inline Reload and search Clear button.
        // Reload only appears once the first filter has landed and confirmed the
        // inventory is really empty; before that the picker shows loading.
        val _ = composeRule.onNodeWithTag("gesture_editor_add_animation")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("empty animation picker to offer reload") {
            composeRule.onAllNodesWithTag("gesture_step_picker_reload")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_reload")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, animReloads)

        composeRule.onNodeWithTag("gesture_step_picker_search")
            .performTextInput("wave")
        waitForPickerCondition("picker search clear button to appear") {
            composeRule.onAllNodesWithTag("gesture_step_picker_search_clear")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_search_clear")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("picker search clear button to disappear") {
            composeRule.onAllNodesWithTag("gesture_step_picker_search_clear")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("gesture_step_picker_search_clear").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("gesture_step_cancel_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Sound picker with preload error shows error banner with Reload action.
        val _ = composeRule.onNodeWithTag("gesture_editor_add_sound")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        // The error banner renders immediately, but the picker still shows its
        // loading state until the first off-main-thread filter lands, and that
        // completion resumes through the paused main looper. A plain
        // waitForIdle() here can spin on the loading animation without ever
        // letting the resume land, so pump both clocks like the animation
        // picker above until loading clears and the banner is the surface.
        waitForPickerCondition("sound picker error banner after first filter") {
            composeRule.onAllNodesWithTag("gesture_step_picker_error")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("gesture_step_picker_loading")
                    .fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_error")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Sounds folder fetch failed", substring = true)))
        val _ = composeRule.onNodeWithText("Reload")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, soundReloads)
    }

    @Test
    fun deletingStepShowsUndoBannerAndRestoresAtOriginalIndex() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Three Steps",
            assetType = InventoryActionLogic.ASSET_GESTURE,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        val initial = GestureAsset(
            trigger = "/three",
            steps = listOf(
                GestureStep.Chat("First"),
                GestureStep.Chat("Second"),
                GestureStep.Chat("Third"),
            ),
        )
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(
                        item = item,
                        initialAsset = initial,
                        initiallyActive = false,
                    ),
                    inventoryItems = emptyList(),
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = { dismissed = true },
                )
            }
        }

        // Delete middle step ("Second")
        val _ = composeRule.onNodeWithTag("gesture_editor_step_delete_1")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_undo_banner")
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("gesture_editor_steps_header")
            .performScrollTo()
            .assertTextContains("Steps (2/64)")

        // Tap Undo -> restores "Second" at index 1
        val _ = composeRule.onNodeWithText("Undo")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("gesture_editor_undo_banner").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("gesture_editor_steps_header")
            .performScrollTo()
            .assertTextContains("Steps (3/64)")
        val _ = composeRule.onNodeWithTag("gesture_editor_step_1")
            .performScrollTo()
            .assert(hasAnyDescendant(hasText("Second", substring = true)))

        // Delete again and verify Cancel still shows ConfirmDestructiveDialog cleanly.
        val _ = composeRule.onNodeWithTag("gesture_editor_step_delete_0")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_cancel_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_discard_confirm")
            .assertIsDisplayed()
            .performClick()
        assertTrue("Confirming discard should still dismiss when undo banner is active", dismissed)
    }

    @Test
    fun stepPickerSearchFiltersAnimationsAndSoundsOffMainThreadAfterCoalescing() {
        val folderId = UUID.randomUUID()
        val waveAnim = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Happy Wave",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "Friendly greeting",
            assetId = UUID.randomUUID(),
        )
        val danceAnim = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Salsa Spin",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "Fast dance",
            assetId = UUID.randomUUID(),
        )
        val chimeSound = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Silver Chime",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "Temple bell resonance",
            assetId = UUID.randomUUID(),
        )
        val hornSound = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Fog Horn",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "Harbor blast",
            assetId = UUID.randomUUID(),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = folderId),
                    inventoryItems = emptyList(),
                    animationItems = listOf(waveAnim, danceAnim),
                    soundItems = listOf(chimeSound, hornSound),
                    filterDispatcher = filterDispatcher,
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // Open Animation step picker and verify both items load off-main-thread.
        val _ = composeRule.onNodeWithTag("gesture_editor_add_animation")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("both animation picker items to load") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${waveAnim.id}").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("gesture_step_picker_item_${danceAnim.id}").fetchSemanticsNodes().isNotEmpty()
        }

        // Refine query in two bursts to exercise coalescing.
        composeRule.onNodeWithTag("gesture_step_picker_search").performTextInput("Sal")
        composeRule.onNodeWithTag("gesture_step_picker_search").performTextInput("sa")
        waitForPickerCondition("animation search to keep only the salsa item") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${danceAnim.id}").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("gesture_step_picker_item_${waveAnim.id}").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${danceAnim.id}").assertIsDisplayed()

        // Clear search and verify both items return.
        val _ = composeRule.onNodeWithTag("gesture_step_picker_search_clear")
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("cleared animation search to restore the wave item") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${waveAnim.id}").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_cancel_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Open Sound step picker and search by description.
        val _ = composeRule.onNodeWithTag("gesture_editor_add_sound")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForPickerCondition("sound picker items to load") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${chimeSound.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("gesture_step_picker_search").performTextInput("temple")
        waitForPickerCondition("sound search to keep only the chime item") {
            composeRule.onAllNodesWithTag("gesture_step_picker_item_${chimeSound.id}").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("gesture_step_picker_item_${hornSound.id}").fetchSemanticsNodes().isEmpty()
        }
        val _ = composeRule.onNodeWithTag("gesture_step_picker_item_${chimeSound.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("gesture_step_confirm_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_steps_header")
            .performScrollTo()
            .assertTextContains("Steps (1/64)")
    }

    /**
     * Waits for an async step-picker condition, pumping the Compose test clock and paused
     * Robolectric main looper one frame per poll so coalescing delays (75 ms for typed
     * queries) fire and picker recompositions land without thrashing multiple frames of
     * the unbounded loading animation per iteration.
     *
     * The picker filter itself is deterministic here: tests inject [filterDispatcher],
     * so it executes in the picker's LaunchedEffect instead of on the shared
     * Dispatchers.Default pool. The clock is pumped manually with auto-advance off,
     * following the pattern the profile async-load tests use: advancing one 16 ms frame
     * per poll lets 0 ms initial loads land in 1-2 frames and 75 ms debounced searches
     * fire within ~5 polls without burning CPU on 7+ software-rendered loading frames
     * every 10 ms. Snapshot apply notifications are sent explicitly so a candidates
     * write invalidates the nested Dialog composition before the condition is re-checked.
     * Compose's `waitUntil` supplies the real-time 10s bound and yields between checks;
     * on timeout the message names which picker surfaces were present so a future
     * failure distinguishes "dialog never opened" from "filter never returned" (loading)
     * from "items filtered out" (empty).
     */
    private fun waitForPickerCondition(description: String, condition: () -> Boolean) {
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                if (condition()) {
                    true
                } else {
                    Snapshot.sendApplyNotifications()
                    composeRule.mainClock.advanceTimeByFrame()
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    Snapshot.sendApplyNotifications()
                    condition()
                }
            }
        } catch (timeout: ComposeTimeoutException) {
            val presentTags = listOf(
                "gesture_step_animation_dialog",
                "gesture_step_sound_dialog",
                "gesture_step_picker_search",
                "gesture_step_picker_loading",
                "gesture_step_picker_empty",
                "gesture_step_picker_error",
            ).filter { tag ->
                composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }
            throw AssertionError(
                "Timed out after 10000 ms waiting for $description; " +
                    "picker surfaces present: $presentTags",
                timeout,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun previewDefaultsToLocalModeAndLiveSwitchOptsIn() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Wave Draft",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val initial = GestureAsset(
            trigger = "/wave",
            steps = listOf(GestureStep.Chat("Local hello")),
        )
        val observedLocalFlags = mutableListOf<Boolean>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(item = item, initialAsset = initial, initiallyActive = true),
                    inventoryItems = emptyList(),
                    filterDispatcher = filterDispatcher,
                    onPreview = { _, _ -> },
                    onPreviewGesture = { _, _, localOnly, onLocalChat ->
                        val _ = observedLocalFlags.add(localOnly)
                        if (localOnly) {
                            onLocalChat("Local hello")
                        }
                    },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Default preview runs in local-only mode and displays local preview output
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { observedLocalFlags.size == 1 }
        assertEquals(listOf(true), observedLocalFlags)
        val _ = composeRule.onNodeWithTag("gesture_editor_local_preview_output")
            .performScrollTo()
            .assertIsDisplayed()

        // Toggle live broadcast opt-in and preview again -> localOnly == false
        val _ = composeRule.onNodeWithTag("gesture_editor_live_preview_switch")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { observedLocalFlags.size == 2 }
        assertEquals(listOf(true, false), observedLocalFlags)
    }

    @Test
    fun previewButtonBecomesActiveStopButtonThatCancelsInFlightPreview() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Long Gesture",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val initial = GestureAsset(
            trigger = "/long",
            steps = listOf(GestureStep.Wait(waitSeconds = 10f, waitForAnimations = false, waitForTime = true)),
        )
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        var stopCallbackCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(item = item, initialAsset = initial, initiallyActive = false),
                    inventoryItems = emptyList(),
                    filterDispatcher = filterDispatcher,
                    onPreview = { _, _ -> },
                    onPreviewGesture = { _, _, _, _ ->
                        val _ = started.complete(Unit)
                        try {
                            CompletableDeferred<Unit>().await()
                        } catch (e: CancellationException) {
                            cancelled = true
                            throw e
                        }
                    },
                    onStopPreview = { stopCallbackCount++ },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Tap Preview -> button stays enabled and switches label to Stop
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { started.isCompleted }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .assertTextContains("Stop")
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil(timeoutMillis = 3_000L) { cancelled }
        composeRule.waitForIdle()

        assertTrue("In-flight preview coroutine must be cancelled on Stop", cancelled)
        assertTrue("onStopPreview callback must be invoked", stopCallbackCount >= 1)
        val _ = composeRule.onNodeWithTag("gesture_editor_preview_button")
            .assertIsEnabled()
            .assertTextContains("Preview")
    }

    @Test
    fun hotkeyControlsAssignClearShowNonBlockingConflictsAndRespectReadOnly() {
        val folderId = UUID.randomUUID()
        val otherGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "Other Cheer",
            loaded = true,
            key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
        )
        val keyBindings = mapOf(
            app.linkpoint.viewer.input.WorldAction.TOGGLE_FLY to listOf(
                app.linkpoint.viewer.input.KeyChord(
                    keyCode = android.view.KeyEvent.KEYCODE_F5,
                    shift = true,
                ),
            ),
        )
        var savedAsset: GestureAsset? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Create(folderId = folderId),
                    inventoryItems = emptyList(),
                    activeGestures = listOf(otherGesture),
                    keyBindings = keyBindings,
                    filterDispatcher = filterDispatcher,
                    onPreview = { _, _ -> },
                    onSave = { _, _, asset, _ -> savedAsset = asset },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Modifier selector starts disabled when key is None
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_modifier").assertIsNotEnabled()

        // Select F5 and Shift -> conflict banner displays both conflicts, Save stays enabled
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_key")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_key_f5").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_modifier")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_mod_shift").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_conflict")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Other Cheer", substring = true)
            .assertTextContains("Toggle Fly", substring = true)

        // Save is non-blocking and writes KEY_F5 + MASK_SHIFT
        val _ = composeRule.onNodeWithTag("gesture_editor_save_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 3_000L) { savedAsset != null }
        val saved = requireNotNull(savedAsset)
        assertEquals(app.linkpoint.core.tools.GestureEngine.KEY_F5, saved.key)
        assertEquals(app.linkpoint.core.tools.GestureEngine.MASK_SHIFT, saved.mask)

        // Clearing shortcut resets to None and removes conflict banner
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_clear")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag("gesture_editor_hotkey_conflict")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun readOnlyGestureDisablesHotkeyControls() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Library Wave",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorDialogContent(
                    mode = GestureEditMode.Edit(
                        item = item,
                        initialAsset = GestureAsset(
                            key = app.linkpoint.core.tools.GestureEngine.KEY_F2,
                            mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
                            trigger = "/wave",
                        ),
                        initiallyActive = true,
                        readOnly = true,
                        readOnlyReason = GestureReadOnlyReason.LIBRARY_ITEM,
                    ),
                    inventoryItems = emptyList(),
                    filterDispatcher = filterDispatcher,
                    onPreview = { _, _ -> },
                    onSave = { _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_key")
            .performScrollTo()
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_modifier").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("gesture_editor_hotkey_clear").assertIsNotEnabled()
    }

    @Test
    fun activeFallbackLoaderPreservesKeyAndMaskWhenAssetFetchFails() {
        val itemId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val item = InventoryItem(
            id = itemId,
            parentId = UUID.randomUUID(),
            name = "Cached Wave",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = assetId,
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        var capturedMode: GestureEditMode.Edit? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GestureEditorLoaderDialogContent(
                    target = GestureEditorTarget.Item(item),
                    inventory = InventoryState(),
                    activeGestures = listOf(
                        ActiveGesture(
                            itemId = itemId,
                            assetId = assetId,
                            name = "Cached Wave",
                            trigger = "/wave",
                            steps = listOf(GestureStep.Chat("Hello!")),
                            loaded = true,
                            key = app.linkpoint.core.tools.GestureEngine.KEY_F4,
                            mask = app.linkpoint.core.tools.GestureEngine.MASK_ALT,
                        ),
                    ),
                    onFetchInventoryItem = { item },
                    onFetchGestureAsset = { null },
                    onDismiss = {},
                    editorContent = { mode ->
                        capturedMode = mode
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) { capturedMode != null }
        val mode = requireNotNull(capturedMode)
        assertEquals(app.linkpoint.core.tools.GestureEngine.KEY_F4, mode.initialAsset.key)
        assertEquals(app.linkpoint.core.tools.GestureEngine.MASK_ALT, mode.initialAsset.mask)
    }
}
