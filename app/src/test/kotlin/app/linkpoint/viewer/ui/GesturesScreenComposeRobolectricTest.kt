package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GesturesScreenComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val filterDispatcher = UnconfinedTestDispatcher()

    private fun sampleData(): Pair<List<ActiveGesture>, List<InventoryItem>> {
        val waveId = UUID.randomUUID()
        val spinId = UUID.randomUUID()
        val clapId = UUID.randomUUID()
        val active = listOf(
            ActiveGesture(
                itemId = waveId,
                assetId = UUID.randomUUID(),
                name = "Dance Wave",
                trigger = "/wave",
                replaceWith = "waves enthusiastically",
                steps = listOf(GestureStep.Chat("Hi!")),
                loaded = true,
            ),
            ActiveGesture(
                itemId = spinId,
                assetId = UUID.randomUUID(),
                name = "Dance Spin",
                trigger = "/spin",
                steps = listOf(GestureStep.Chat("Spinning!")),
                loaded = true,
            ),
        )
        val inv = listOf(
            InventoryItem(
                id = waveId,
                parentId = UUID.randomUUID(),
                name = "Dance Wave",
                assetType = InventoryActionLogic.ASSET_GESTURE,
                invType = 20,
                description = "",
                assetId = active[0].assetId,
            ),
            InventoryItem(
                id = clapId,
                parentId = UUID.randomUUID(),
                name = "Quiet Clap",
                assetType = InventoryActionLogic.ASSET_GESTURE,
                invType = 20,
                description = "Gentle applause",
                assetId = UUID.randomUUID(),
            ),
        )
        return active to inv
    }

    @Test
    fun searchBarAndActiveOnlyChipFilterGestures() {
        val (active, inv) = sampleData()
        val waveId = active[0].itemId
        val spinId = active[1].itemId
        val clapId = inv[1].id

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GesturesScreenContent(
                    activeGestures = active,
                    inventoryGestures = inv,
                    filterDispatcher = filterDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        // Both active and inventory rows are initially shown
        val _ = composeRule.onNodeWithTag("gesture_active_row_$waveId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("gesture_active_row_$spinId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("gesture_inv_row_$clapId").assertIsDisplayed()

        // Search by trigger "/spin" filters to Dance Spin only
        composeRule.onNodeWithTag("gestures_search_input").performTextInput("/spin")
        composeRule.mainClock.advanceTimeBy(150L)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_active_row_$spinId").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("gesture_active_row_$waveId").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("gesture_inv_row_$clapId").fetchSemanticsNodes().isEmpty())

        // Clear search restores all items
        val _ = composeRule.onNodeWithTag("gestures_search_clear").performClick()
        composeRule.mainClock.advanceTimeBy(150L)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gesture_inv_row_$clapId").assertIsDisplayed()

        // Tap Active only chip hides inactive inventory gestures
        val _ = composeRule.onNodeWithTag("gestures_filter_active_only").performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("gesture_inv_row_$clapId").fetchSemanticsNodes().isEmpty())
        val _ = composeRule.onNodeWithTag("gesture_active_row_$waveId").assertIsDisplayed()
    }

    @Test
    fun longPressMultiSelectAndBulkBarInvokeBatchCallbacks() {
        val (active, inv) = sampleData()
        val waveId = active[0].itemId
        val spinId = active[1].itemId
        val clapId = inv[1].id

        var activatedBatch: Set<UUID>? = null
        var deactivatedBatch: Set<UUID>? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GesturesScreenContent(
                    activeGestures = active,
                    inventoryGestures = inv,
                    onActivateBatch = { activatedBatch = it },
                    onDeactivateBatch = { deactivatedBatch = it },
                    filterDispatcher = filterDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        // Long-press enters selection mode with waveId selected
        val _ = composeRule.onNodeWithTag("gesture_active_row_$waveId").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gestures_bulk_action_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("gestures_bulk_selected_count").assertTextContains("1 selected")

        // Tap Select all selects all 3 visible unique IDs
        val _ = composeRule.onNodeWithTag("gestures_bulk_select_all")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gestures_bulk_selected_count").assertTextContains("3 selected")

        // Tap Deactivate invokes batch callback and exits selection mode
        val _ = composeRule.onNodeWithTag("gestures_bulk_deactivate")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(waveId, spinId, clapId), deactivatedBatch)
        assertTrue(composeRule.onAllNodesWithTag("gestures_bulk_action_bar").fetchSemanticsNodes().isEmpty())

        // Re-enter via header Select toggle, verify Activate disabled with 0 selected, select clapId, tap Activate
        val _ = composeRule.onNodeWithTag("gestures_select_toggle_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gestures_bulk_activate").assertIsNotEnabled()

        val _ = composeRule.onNodeWithTag("gesture_inv_select_checkbox_$clapId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gestures_bulk_activate")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(clapId), activatedBatch)
    }

    @Test
    fun masterSwitchTogglesGesturesEnabledAndShowsMutedBanner() {
        val (active, inv) = sampleData()
        var toggledValue: Boolean? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GesturesScreenContent(
                    activeGestures = active,
                    inventoryGestures = inv,
                    gesturesEnabled = false,
                    onSetGesturesEnabled = { toggledValue = it },
                    filterDispatcher = filterDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gestures_disabled_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("gestures_master_switch")
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(true, toggledValue)
    }

    @Test
    fun sortChipSwitchesBetweenAToZAndActiveFirst() {
        val (active, inv) = sampleData()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GesturesScreenContent(
                    activeGestures = active,
                    inventoryGestures = inv,
                    filterDispatcher = filterDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gestures_sort_chip")
            .assertTextContains("Sort: A–Z")
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gestures_sort_active_first").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gestures_sort_chip")
            .assertTextContains("Sort: Active first")
        assertFalse(composeRule.onAllNodesWithTag("gestures_sort_active_first").fetchSemanticsNodes().isNotEmpty())
        val _ = composeRule.onNodeWithTag("gesture_active_row_${active.first().itemId}")
            .assertIsDisplayed()
    }

    @Test
    fun activeGestureRowRendersHotkeyBadgeWhenBoundAndOmitsWhenUnbound() {
        val boundId = UUID.randomUUID()
        val unboundId = UUID.randomUUID()
        val active = listOf(
            ActiveGesture(
                itemId = boundId,
                assetId = UUID.randomUUID(),
                name = "Bound Wave",
                trigger = "/wave",
                steps = listOf(GestureStep.Chat("Hi!")),
                loaded = true,
                key = app.linkpoint.core.tools.GestureEngine.KEY_F2,
                mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
            ),
            ActiveGesture(
                itemId = unboundId,
                assetId = UUID.randomUUID(),
                name = "Unbound Spin",
                trigger = "/spin",
                steps = listOf(GestureStep.Chat("Spin!")),
                loaded = true,
                key = 0,
                mask = 0,
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GesturesScreenContent(
                    activeGestures = active,
                    inventoryGestures = emptyList(),
                    filterDispatcher = filterDispatcher,
                )
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("gesture_active_hotkey_$boundId")
            .assertIsDisplayed()
            .assertTextContains("Ctrl+F2")
        assertTrue(
            composeRule.onAllNodesWithTag("gesture_active_hotkey_$unboundId")
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }
}
