package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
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
import org.robolectric.shadows.ShadowLooper

/**
 * Behavioral Robolectric Compose UI tests for opt-in precision controls on [ThemedLabeledSlider]
 * and [ThemedUndoRedoHeaderActions]: 48dp touch targets, TalkBack semantics, stepper clamping,
 * numeric entry validation, double-tap reset, and compact-mode preservation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class PrecisionSliderComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun precisionSliderEnforces48dpTargetsSemanticsClampingAndDoubleTapReset() {
        var current by mutableFloatStateOf(119f)
        var finishedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Head Pitch",
                    value = current,
                    onValueChange = { current = it },
                    onValueChangeFinished = { finishedCount++ },
                    valueRange = -120f..120f,
                    unit = SliderValueUnit.DEGREES,
                    precisionStep = 1f,
                    defaultValue = 0f,
                    allowDirectInput = true,
                    testTagPrefix = "test_pitch",
                )
            }
        }

        val dec = composeRule.onNodeWithTag("test_pitch_step_dec")
        val inc = composeRule.onNodeWithTag("test_pitch_step_inc")
        val pill = composeRule.onNodeWithTag("test_pitch_value_pill")

        // 48dp touch targets
        val _ = dec.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = inc.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = pill.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        // TalkBack semantics on steppers and value pill
        val _ = dec.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Decrease Head Pitch")),
        )
        val _ = inc.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Increase Head Pitch")),
        )
        val _ = pill.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "119°"),
        )
        val _ = pill.assert(
            SemanticsMatcher("Has Reset custom action") { node ->
                node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
                    .any { it.label.contains("Reset") }
            },
        )

        // Increment to max (120°) -> + button disables at upper bound
        val _ = inc.performClick()
        composeRule.waitForIdle()
        assertEquals(120f, current, 0.001f)
        assertEquals(1, finishedCount)
        val _ = inc.assertIsNotEnabled()

        // Decrement by 1° -> 119°
        val _ = dec.performClick()
        composeRule.waitForIdle()
        assertEquals(119f, current, 0.001f)
        assertEquals(2, finishedCount)
        val _ = inc.assertIsEnabled()

        // Double-tap value pill resets to defaultValue (0°)
        val _ = pill.performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertEquals(0f, current, 0.001f)
        assertEquals(3, finishedCount)
    }

    @Test
    fun numericEntryDialogValidatesRangeAndAppliesPercentValue() {
        var current by mutableFloatStateOf(0.50f)
        var finishedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Torso Muscle",
                    value = current,
                    onValueChange = { current = it },
                    onValueChangeFinished = { finishedCount++ },
                    valueRange = 0f..1f,
                    unit = SliderValueUnit.PERCENT,
                    precisionStep = 0.01f,
                    defaultValue = 0.50f,
                    allowDirectInput = true,
                    testTagPrefix = "test_muscle",
                )
            }
        }

        // Open numeric entry dialog by tapping value pill (advance past double-tap timeout)
        val _ = composeRule.onNodeWithTag("test_muscle_value_pill").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("test_muscle_numeric_input")
        val confirm = composeRule.onNodeWithTag("test_muscle_numeric_confirm")
        val _ = input.assertIsDisplayed()

        // Enter out-of-range value -> shows validation error, does not mutate slider
        input.performTextClearance()
        input.performTextInput("150")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0.50f, current, 0.001f)
        assertEquals(0, finishedCount)
        val _ = composeRule.onNodeWithText("Value must be between 0 and 100").assertIsDisplayed()

        // Enter valid percent "62" -> sets slider to 0.62f and closes dialog
        input.performTextClearance()
        input.performTextInput("62")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0.62f, current, 0.001f)
        assertEquals(1, finishedCount)
    }

    @Test
    fun numericEntryDialogAcceptsNegativeUnicodeMinusAndArabicIndicDigits() {
        var current by mutableFloatStateOf(0f)
        var finishedCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Head Pitch",
                    value = current,
                    onValueChange = { current = it },
                    onValueChangeFinished = { finishedCount++ },
                    valueRange = -120f..120f,
                    unit = SliderValueUnit.DEGREES,
                    precisionStep = 1f,
                    defaultValue = 0f,
                    allowDirectInput = true,
                    testTagPrefix = "test_signed_pitch",
                )
            }
        }

        fun openDialog() {
            val _ = composeRule.onNodeWithTag("test_signed_pitch_value_pill").performClick()
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitForIdle()
        }

        // 1. Standard ASCII negative value
        openDialog()
        val input = composeRule.onNodeWithTag("test_signed_pitch_numeric_input")
        val confirm = composeRule.onNodeWithTag("test_signed_pitch_numeric_confirm")
        val _ = input.assertIsDisplayed()

        // Non-numeric text (possible with KeyboardType.Text) is rejected with inline error
        input.performTextClearance()
        input.performTextInput("abc")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0f, current, 0.001f)
        assertEquals(0, finishedCount)
        val _ = composeRule.onNodeWithText("Enter a valid number").assertIsDisplayed()

        // Out-of-range negative value is rejected with range error
        input.performTextClearance()
        input.performTextInput("-150")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(0f, current, 0.001f)
        assertEquals(0, finishedCount)
        val _ = composeRule.onNodeWithText("Value must be between -120 and 120").assertIsDisplayed()

        // Valid ASCII negative value applies cleanly
        input.performTextClearance()
        input.performTextInput("-45")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(-45f, current, 0.001f)
        assertEquals(1, finishedCount)

        // 2. Unicode minus sign (U+2212)
        openDialog()
        val _ = input.assertIsDisplayed()
        input.performTextClearance()
        input.performTextInput("\u221230")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(-30f, current, 0.001f)
        assertEquals(2, finishedCount)

        // 3. Arabic-Indic digits with Unicode minus and Arabic decimal separator (U+066B)
        openDialog()
        val _ = input.assertIsDisplayed()
        input.performTextClearance()
        input.performTextInput("\u2212٤٥٫٥")
        val _ = confirm.performClick()
        composeRule.waitForIdle()
        assertEquals(-45.5f, current, 0.001f)
        assertEquals(3, finishedCount)
    }

    @Test
    fun defaultSliderWithoutPrecisionOptionsPreservesCompactLayout() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Draw Distance",
                    value = 128f,
                    onValueChange = {},
                    valueRange = 32f..512f,
                    unit = SliderValueUnit.METERS,
                    testTagPrefix = "compact_slider",
                )
            }
        }

        composeRule.onNodeWithTag("compact_slider_step_dec").assertDoesNotExist()
        composeRule.onNodeWithTag("compact_slider_step_inc").assertDoesNotExist()
        composeRule.onNodeWithTag("compact_slider_value_pill").assertDoesNotExist()
    }

    @Test
    fun numericInputSliderSupportsDoubleTapAndAccessibilityResetToDefault() {
        var current by mutableFloatStateOf(0.80f)
        val committed = mutableListOf<Float>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLabeledSlider(
                    label = "Body Height",
                    value = current,
                    onValueChange = { current = it },
                    valueRange = 0f..1f,
                    unit = SliderValueUnit.PERCENT,
                    precisionStep = 0.01f,
                    defaultValue = 0.50f,
                    allowDirectInput = true,
                    numericInputConfig = SliderNumericInputConfig(
                        mode = SliderNumericInputMode.INTEGER_0_TO_100,
                        onNumericCommit = { next ->
                            committed += next
                            current = next
                        },
                    ),
                    valueChipTestTag = "numeric_height_chip",
                    numericFieldTestTag = "numeric_height_field",
                )
            }
        }

        val chip = composeRule.onNodeWithTag("numeric_height_chip")
        val _ = chip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val _ = chip.assert(
            SemanticsMatcher("Has Reset custom action") { node ->
                node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
                    .any { it.label.contains("Reset") }
            },
        )

        // Double-tap resets to defaultValue via onNumericCommit without entering inline editing.
        val _ = chip.performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertEquals(0.50f, current, 0.001f)
        assertEquals(listOf(0.50f), committed)
        composeRule.onNodeWithTag("numeric_height_field").assertDoesNotExist()

        // Double-tapping when already at defaultValue stays safe and does not enter inline edit mode.
        val _ = chip.performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertEquals(0.50f, current, 0.001f)
        assertEquals(listOf(0.50f, 0.50f), committed)
        composeRule.onNodeWithTag("numeric_height_field").assertDoesNotExist()

        // Mutate value, then invoke TalkBack CustomAccessibilityAction to reset via onNumericCommit.
        composeRule.runOnUiThread { current = 0.25f }
        composeRule.waitForIdle()
        val resetAction = chip.fetchSemanticsNode().config
            .getOrElse(SemanticsActions.CustomActions) { emptyList() }
            .first { it.label.contains("Reset") }
        composeRule.runOnUiThread {
            assertTrue(resetAction.action())
        }
        composeRule.waitForIdle()
        assertEquals(0.50f, current, 0.001f)
        assertEquals(listOf(0.50f, 0.50f, 0.50f), committed)

        // Single-tap (after double-tap timeout) still opens inline numeric editing.
        composeRule.mainClock.autoAdvance = false
        try {
            val _ = chip.performClick()
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.mainClock.advanceTimeByFrame()
            val _ = composeRule.onNodeWithTag("numeric_height_field").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun numericInputSliderDisablesResetWhenDisabledAndOmitsResetActionWithoutDefault() {
        var disabledCurrent by mutableFloatStateOf(0.80f)
        var disabledCommitCount = 0
        var noDefaultCurrent by mutableFloatStateOf(0.40f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    ThemedLabeledSlider(
                        label = "Disabled Height",
                        value = disabledCurrent,
                        onValueChange = { disabledCurrent = it },
                        valueRange = 0f..1f,
                        enabled = false,
                        defaultValue = 0.50f,
                        numericInputConfig = SliderNumericInputConfig(
                            mode = SliderNumericInputMode.INTEGER_0_TO_100,
                            onNumericCommit = {
                                disabledCommitCount++
                                disabledCurrent = it
                            },
                        ),
                        valueChipTestTag = "disabled_numeric_chip",
                    )
                    ThemedLabeledSlider(
                        label = "No Default Width",
                        value = noDefaultCurrent,
                        onValueChange = { noDefaultCurrent = it },
                        valueRange = 0f..1f,
                        numericInputConfig = SliderNumericInputConfig(
                            mode = SliderNumericInputMode.INTEGER_0_TO_100,
                            onNumericCommit = { noDefaultCurrent = it },
                        ),
                        valueChipTestTag = "no_default_numeric_chip",
                        numericFieldTestTag = "no_default_numeric_field",
                    )
                }
            }
        }

        val disabledChip = composeRule.onNodeWithTag("disabled_numeric_chip")
        val _ = disabledChip.assert(
            SemanticsMatcher("No Reset custom action when disabled") { node ->
                node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
                    .none { it.label.contains("Reset") }
            },
        )
        val _ = disabledChip.performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertEquals(0.80f, disabledCurrent, 0.001f)
        assertEquals(0, disabledCommitCount)

        val noDefaultChip = composeRule.onNodeWithTag("no_default_numeric_chip")
        val _ = noDefaultChip.assert(
            SemanticsMatcher("No Reset custom action when defaultValue is null") { node ->
                node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
                    .none { it.label.contains("Reset") }
            },
        )
        // Without defaultValue, single-click opens inline edit immediately without double-tap delay.
        composeRule.mainClock.autoAdvance = false
        try {
            val _ = noDefaultChip.performClick()
            Snapshot.sendApplyNotifications()
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("no_default_numeric_field").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun undoRedoHeaderActionsExpose48dpTouchTargetsAndEnabledStates() {
        var undoClicks = 0
        var redoClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedUndoRedoHeaderActions(
                    canUndo = true,
                    canRedo = false,
                    onUndo = { undoClicks++ },
                    onRedo = { redoClicks++ },
                    undoTestTag = "hdr_undo",
                    redoTestTag = "hdr_redo",
                )
            }
        }

        val undoBtn = composeRule.onNodeWithTag("hdr_undo")
        val redoBtn = composeRule.onNodeWithTag("hdr_redo")
        val _ = undoBtn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsEnabled()
        val _ = redoBtn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsNotEnabled()
        val _ = undoBtn.performClick()
        composeRule.waitForIdle()
        assertTrue(undoClicks == 1)
        assertEquals(0, redoClicks)
    }
}
