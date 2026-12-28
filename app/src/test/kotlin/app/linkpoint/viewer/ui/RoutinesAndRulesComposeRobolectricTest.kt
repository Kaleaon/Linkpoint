package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.linkpoint.core.mcp.AutomationRule
import app.linkpoint.core.mcp.AutomationStepBuilders
import app.linkpoint.core.mcp.AutomationStorageCodec.stringArg
import app.linkpoint.core.mcp.AutomationTriggerType
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.DefaultAutomationRules
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.viewer.AutomationBannerState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class RoutinesAndRulesComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun autoRulesTabRendersDefaultRulesAndTogglesRuleState() {
        val defaultRules = DefaultAutomationRules.STARTER_RULES
        val toggledEvents = mutableListOf<Pair<String, Boolean>>()
        var rulesState by mutableStateOf(defaultRules)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL,
                    customRoutines = emptyList(),
                    rules = rulesState,
                    availableAoSetNames = listOf("Default AO", "Club AO"),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { id, enabled ->
                        toggledEvents += id to enabled
                        rulesState = rulesState.map { if (it.id == id) it.copy(enabled = enabled) else it }
                    },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        val firstRule = defaultRules.first()
        val _ = composeRule.onNodeWithTag("routines_rules_screen").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("automation_rule_card_${firstRule.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("automation_rule_toggle_${firstRule.id}").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(firstRule.id to !firstRule.enabled), toggledEvents)
    }

    @Test
    fun switchingToRoutinesTabAndCreatingCustomRoutineInvokesSaveCallback() {
        var savedRoutine: QuickRoutine? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL,
                    customRoutines = emptyList(),
                    rules = DefaultAutomationRules.STARTER_RULES,
                    availableAoSetNames = listOf("Default AO", "Dance AO"),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = { savedRoutine = it },
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        // Switch to Routines tab
        val _ = composeRule.onNodeWithText("Routines").performClick()
        composeRule.waitForIdle()

        // Tap "+ New" to open Routine Builder sheet
        val _ = composeRule.onNodeWithTag("routines_rules_new_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("routine_builder_sheet").assertIsDisplayed()

        // Fill in name and outfit parameter before adding step
        val nameField = composeRule.onNodeWithTag("routine_builder_name_input")
        val _ = nameField.performScrollTo()
        nameField.performTextInput("Evening Chill")
        composeRule.waitForIdle()
        val _ = nameField.assertTextContains("Evening Chill")

        val paramField = composeRule.onNodeWithTag("routine_step_param_input")
        val _ = paramField.performScrollTo()
        paramField.performTextInput("Lounge Wear")
        composeRule.waitForIdle()

        val addStepButton = composeRule.onNodeWithTag("routine_builder_add_step_button")
        val _ = addStepButton.performScrollTo()
        val _ = addStepButton.assertIsEnabled()
        val _ = addStepButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val saveButton = composeRule.onNodeWithTag("routine_builder_save_button")
        val _ = saveButton.performScrollTo()
        val _ = saveButton.assertIsEnabled()
        val _ = saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val routine = savedRoutine
        assertNotNull("Expected custom routine to be saved", routine)
        assertEquals("Evening Chill", routine!!.name)
        assertFalse("Saved custom routine must have isBuiltIn=false", routine.isBuiltIn)
        assertTrue("Saved custom routine must have at least one step", routine.steps.isNotEmpty())
    }

    @Test
    fun pinnedAutomationBannerDisplaysUndoButtonAndTriggersCallback() {
        var undoClicked = false
        val banner = AutomationBannerState(
            executionId = 1L,
            ruleName = "Low Battery Saver",
            routineName = "Battery Saver",
            message = "Low Battery Saver ran Battery Saver",
            canUndo = true,
            isRunning = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL,
                    customRoutines = emptyList(),
                    rules = DefaultAutomationRules.STARTER_RULES,
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = banner,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = { undoClicked = true },
                    onDismissBanner = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("routines_studio_undo_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("routines_studio_undo_button").performClick()
        composeRule.waitForIdle()

        assertTrue("Expected Undo button click to invoke onUndoBanner", undoClicked)
    }

    @Test
    fun ruleEditorWarnsWhenRegionTriggerTargetsTeleportRoutine() {
        val teleportRoutine = QuickRoutine(
            id = "custom_tp_home",
            name = "Jump Home",
            summary = "Teleport home",
            icon = QuickRoutineIcon.PLACE,
            steps = listOf(AutomationStepBuilders.landmarkStep("secondlife://Home/128/128/25")),
            isBuiltIn = false,
        )
        val regionRule = AutomationRule(
            id = "rule_loop_check",
            name = "Loop Check",
            triggerType = AutomationTriggerType.REGION_ENTER,
            matchValue = "Sand*",
            routineId = teleportRoutine.id,
            enabled = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL + teleportRoutine,
                    customRoutines = listOf(teleportRoutine),
                    rules = listOf(regionRule),
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        // Open edit sheet for the rule that targets a teleport routine
        val _ = composeRule.onNodeWithTag("automation_rule_edit_${regionRule.id}").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("rule_editor_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("rule_teleport_loop_warning").performScrollTo()
        val _ = composeRule.onNodeWithTag("rule_teleport_loop_warning").assertIsDisplayed()
    }

    @Test
    fun ruleEditorWarnsWhenParcelTriggerTargetsHomeTeleportRoutine() {
        val homeRoutine = QuickRoutine(
            id = "custom_go_home",
            name = "Return Home",
            summary = "Teleport home",
            icon = QuickRoutineIcon.PLACE,
            steps = listOf(AutomationStepBuilders.teleportHomeStep()),
            isBuiltIn = false,
        )
        val parcelRule = AutomationRule(
            id = "rule_home_loop_check",
            name = "Home Loop Check",
            triggerType = AutomationTriggerType.PARCEL_ENTER,
            matchValue = "Club*",
            routineId = homeRoutine.id,
            enabled = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL + homeRoutine,
                    customRoutines = listOf(homeRoutine),
                    rules = listOf(parcelRule),
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("automation_rule_edit_${parcelRule.id}").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("rule_teleport_loop_warning").performScrollTo()
        val _ = composeRule.onNodeWithTag("rule_teleport_loop_warning").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("rule_editor_save_button").performScrollTo()
        val _ = composeRule.onNodeWithTag("rule_editor_save_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("rule_editor_save_hint").performScrollTo()
        val _ = composeRule.onNodeWithTag("rule_editor_save_hint").assertIsDisplayed()
    }

    @Test
    fun routineBuilderLiveOutfitLandmarkAndHomePickersBuildTypedSteps() {
        var savedRoutine: QuickRoutine? = null
        val outfitId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val outfits = listOf(
            RoutineOutfitOption(name = "Evening Gown", folderUuid = outfitId),
            RoutineOutfitOption(name = "Casual Denim", folderUuid = "11111111-2222-3333-4444-555555555555"),
        )
        val landmarks = listOf(
            RoutineLandmarkOption(label = "Sky Club", destination = "secondlife://Neon%20City/64/64/500"),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL,
                    customRoutines = emptyList(),
                    rules = emptyList(),
                    availableAoSetNames = listOf("Club AO"),
                    availableOutfits = outfits,
                    availableLandmarks = landmarks,
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    initialTab = TAB_ROUTINES,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = { savedRoutine = it },
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("routines_rules_new_button").performClick()
        composeRule.waitForIdle()

        // Blank outfit disables Add step and shows inline hint; Save also shows inline hint.
        val _ = composeRule.onNodeWithTag("routine_builder_add_step_button").performScrollTo()
        val _ = composeRule.onNodeWithTag("routine_builder_add_step_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("routine_step_validation_hint").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("routine_builder_save_button").performScrollTo()
        val _ = composeRule.onNodeWithTag("routine_builder_save_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("routine_builder_save_hint").performScrollTo().assertIsDisplayed()

        // Enter routine name
        val nameField = composeRule.onNodeWithTag("routine_builder_name_input")
        val _ = nameField.performScrollTo()
        nameField.performTextInput("Arrival Pack")
        composeRule.waitForIdle()

        // Pick saved outfit chip
        val outfitChip = composeRule.onNodeWithTag("routine_outfit_pick_$outfitId")
        val _ = outfitChip.performScrollTo()
        val _ = outfitChip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val addButton = composeRule.onNodeWithTag("routine_builder_add_step_button")
        val _ = addButton.performScrollTo()
        val _ = addButton.assertIsEnabled()
        val _ = addButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Switch to Landmark, verify blank disables Add step, pick landmark chip, add step
        val landmarkKind = composeRule.onNodeWithTag("routine_step_kind_landmark")
        val _ = landmarkKind.performScrollTo()
        val _ = landmarkKind.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("routine_builder_add_step_button").performScrollTo()
        val _ = composeRule.onNodeWithTag("routine_builder_add_step_button").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("routine_step_validation_hint").performScrollTo().assertIsDisplayed()

        val landmarkChip = composeRule.onNodeWithTag("routine_landmark_pick_0")
        val _ = landmarkChip.performScrollTo()
        val _ = landmarkChip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = addButton.performScrollTo()
        val _ = addButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Tap explicit Home chip and add Home teleport step
        val homeChip = composeRule.onNodeWithTag("routine_landmark_pick_home")
        val _ = homeChip.performScrollTo()
        val _ = homeChip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = addButton.performScrollTo()
        val _ = addButton.assertIsEnabled()
        val _ = addButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Save routine
        val saveButton = composeRule.onNodeWithTag("routine_builder_save_button")
        val _ = saveButton.performScrollTo()
        val _ = saveButton.assertIsEnabled()
        val _ = saveButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val routine = savedRoutine
        assertNotNull(routine)
        assertEquals(3, routine!!.steps.size)
        assertEquals("wear_or_detach_inventory", routine.steps[0].toolName)
        assertEquals(outfitId, routine.steps[0].stringArg("folderUuid"))
        assertEquals("Evening Gown", routine.steps[0].stringArg("query"))
        assertEquals("teleport_to_slurl", routine.steps[1].toolName)
        assertEquals("secondlife://Neon%20City/64/64/500", routine.steps[1].stringArg("destination"))
        assertEquals("teleport_history_action", routine.steps[2].toolName)
        assertEquals("home", routine.steps[2].stringArg("action"))
        assertTrue(AutomationStepBuilders.containsTeleportStep(routine))
    }

    @Test
    fun routineBuilderEditsExistingStepInPlacePreservingOrder() {
        var savedRoutine: QuickRoutine? = null
        val existingRoutine = QuickRoutine(
            id = "custom_edit_steps",
            name = "Photo Setup",
            summary = "3 steps",
            icon = QuickRoutineIcon.PHOTO_CAMERA,
            steps = listOf(
                AutomationStepBuilders.outfitStep("Old Outfit"),
                AutomationStepBuilders.weatherStep("clear"),
                AutomationStepBuilders.stopMovementStep(),
            ),
            isBuiltIn = false,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL + existingRoutine,
                    customRoutines = listOf(existingRoutine),
                    rules = emptyList(),
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    initialTab = TAB_ROUTINES,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = { savedRoutine = it },
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = {},
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        // Open existing custom routine for editing
        val _ = composeRule.onNodeWithTag("automation_routine_edit_${existingRoutine.id}").performClick()
        composeRule.waitForIdle()

        // Tap Edit on step 1 (index 0: Old Outfit)
        val editFirst = composeRule.onNodeWithTag("routine_step_edit_0")
        val _ = editFirst.performScrollTo()
        val _ = editFirst.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Verify composer loaded "Old Outfit" and switched to Update step + Cancel edit
        val paramInput = composeRule.onNodeWithTag("routine_step_param_input")
        val _ = paramInput.performScrollTo()
        val _ = paramInput.assertTextContains("Old Outfit")
        val _ = composeRule.onNodeWithTag("routine_builder_cancel_edit_button").performScrollTo()
        val _ = composeRule.onNodeWithTag("routine_builder_cancel_edit_button").assertIsDisplayed()

        // Replace text with "Studio Jacket" and tap Update step
        val _ = paramInput.performScrollTo()
        paramInput.performTextClearance()
        paramInput.performTextInput("Studio Jacket")
        composeRule.waitForIdle()

        val updateBtn = composeRule.onNodeWithTag("routine_builder_update_step_button")
        val _ = updateBtn.performScrollTo()
        val _ = updateBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Save routine and verify step 0 updated in place while steps 1 and 2 kept order
        val saveBtn = composeRule.onNodeWithTag("routine_builder_save_button")
        val _ = saveBtn.performScrollTo()
        val _ = saveBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val routine = savedRoutine
        assertNotNull(routine)
        assertEquals(3, routine!!.steps.size)
        assertEquals("Studio Jacket", routine.steps[0].stringArg("query"))
        assertEquals("set_weather", routine.steps[1].toolName)
        assertEquals("stop_movement", routine.steps[2].toolName)
    }

    @Test
    fun ruleEditorDisplaysCustomDebounceAndCooldownAndInlineSaveHint() {
        var savedRule: AutomationRule? = null
        val customTimingRule = AutomationRule(
            id = "rule_custom_timing",
            name = "Custom Timing Rule",
            routineId = BuiltInRoutines.BATTERY_SAVER.id,
            triggerType = AutomationTriggerType.BATTERY_OR_THERMAL,
            enabled = true,
            debounceMs = 45_000L,
            cooldownMs = 900_000L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                RoutinesAndRulesContent(
                    allRoutines = BuiltInRoutines.ALL,
                    customRoutines = emptyList(),
                    rules = listOf(customTimingRule),
                    availableAoSetNames = emptyList(),
                    routineStatus = QuickRoutineStatus.Idle,
                    killSwitchEngaged = false,
                    bannerState = null,
                    initialTab = TAB_AUTO_RULES,
                    onBack = {},
                    onRunRoutine = {},
                    onStopRoutine = {},
                    onSaveRoutine = {},
                    onDeleteRoutine = {},
                    onMoveCustomRoutine = { _, _ -> },
                    onSaveRule = { savedRule = it },
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onUndoBanner = {},
                    onDismissBanner = {},
                )
            }
        }

        // Open edit sheet for rule with custom 45s debounce and 900s cooldown
        val _ = composeRule.onNodeWithTag("automation_rule_edit_${customTimingRule.id}").performClick()
        composeRule.waitForIdle()

        val debounceChip = composeRule.onNodeWithTag("rule_debounce_custom_chip")
        val _ = debounceChip.performScrollTo()
        val _ = debounceChip.assertIsSelected()
        val _ = debounceChip.assertTextContains("45", substring = true)

        val cooldownChip = composeRule.onNodeWithTag("rule_cooldown_custom_chip")
        val _ = cooldownChip.performScrollTo()
        val _ = cooldownChip.assertIsSelected()
        val _ = cooldownChip.assertTextContains("900", substring = true)

        // Clearing rule name disables Save and displays inline validation hint
        val nameInput = composeRule.onNodeWithTag("rule_editor_name_input")
        val _ = nameInput.performScrollTo()
        nameInput.performTextClearance()
        composeRule.waitForIdle()

        val saveBtn = composeRule.onNodeWithTag("rule_editor_save_button")
        val _ = saveBtn.performScrollTo()
        val _ = saveBtn.assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("rule_editor_save_hint").performScrollTo()
        val _ = composeRule.onNodeWithTag("rule_editor_save_hint").assertIsDisplayed()

        // Restore name, edit custom debounce to 75s, and save
        val _ = nameInput.performScrollTo()
        nameInput.performTextInput("Updated Rule")
        composeRule.waitForIdle()

        val _ = debounceChip.performScrollTo()
        val _ = debounceChip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val customDebounceInput = composeRule.onNodeWithTag("rule_debounce_custom_input")
        val _ = customDebounceInput.performScrollTo()
        customDebounceInput.performTextClearance()
        customDebounceInput.performTextInput("75")
        composeRule.waitForIdle()

        val _ = saveBtn.performScrollTo()
        val _ = saveBtn.assertIsEnabled()
        val _ = saveBtn.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val rule = savedRule
        assertNotNull(rule)
        assertEquals("Updated Rule", rule!!.name)
        assertEquals(75_000L, rule.debounceMs)
        assertEquals(900_000L, rule.cooldownMs)
    }

    @Test
    fun buildRoutineLandmarkOptionsPrioritizesFavoritesAndDeduplicatesDestinations() {
        val favId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val otherId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val unresolvedId = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val folderId = UUID.fromString("00000000-0000-0000-0000-000000000010")

        val favItem = InventoryItem(
            id = favId,
            parentId = folderId,
            name = "Favorite Plaza",
            assetType = 3,
            invType = 3,
            assetId = null,
            description = "",
        )
        val otherItem = InventoryItem(
            id = otherId,
            parentId = folderId,
            name = "Duplicate Plaza",
            assetType = 3,
            invType = 3,
            assetId = null,
            description = "",
        )
        val unresolvedItem = InventoryItem(
            id = unresolvedId,
            parentId = folderId,
            name = "Pending Landmark",
            assetType = 3,
            invType = 3,
            assetId = null,
            description = "",
        )
        val resolved = mapOf(
            favId to ResolvedLandmark(
                itemId = favId,
                assetId = null,
                name = "Favorite Plaza",
                description = "",
                isFavorite = true,
                regionName = "Ahern",
                localX = 128f,
                localY = 128f,
                localZ = 25f,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
            otherId to ResolvedLandmark(
                itemId = otherId,
                assetId = null,
                name = "Duplicate Plaza",
                description = "",
                isFavorite = false,
                regionName = "Ahern",
                localX = 128f,
                localY = 128f,
                localZ = 25f,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
        )
        val recent = listOf(
            TeleportHistoryEntry(
                regionName = "Ahern",
                regionHandle = 1L,
                x = 128f,
                y = 128f,
                z = 25f,
                timestampMs = 100L,
            ),
            TeleportHistoryEntry(
                regionName = "Sand Box",
                regionHandle = 2L,
                x = 10f,
                y = 20f,
                z = 30f,
                timestampMs = 200L,
            ),
        )

        val options = buildRoutineLandmarkOptions(
            favoriteLandmarks = listOf(favItem),
            allLandmarks = listOf(otherItem, unresolvedItem),
            resolvedLandmarks = resolved,
            recentTeleportLocations = recent,
            inventory = InventoryState(),
        )

        assertEquals(2, options.size)
        assertEquals("Favorite Plaza", options[0].label)
        assertEquals("secondlife://Ahern/128/128/25", options[0].destination)
        assertEquals("Sand Box (10, 20, 30)", options[1].label)
        assertEquals("secondlife://Sand%20Box/10/20/30", options[1].destination)
    }
}
