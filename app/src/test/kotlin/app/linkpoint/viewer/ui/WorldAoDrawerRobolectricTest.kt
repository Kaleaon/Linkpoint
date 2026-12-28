package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests for [WorldAoDrawer], verifying set renaming, three-state
 * Sit Override mode, Mouselook stand disable, HUD AO yield, per-slot cycling controls for non-Stand
 * slots, tap-to-play selection, animation reordering, and 48dp touch targets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class WorldAoDrawerRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun yieldToHudAoSwitchTogglesPersistsAndDrawerDisplaysYieldedSubtitle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activeSetId = host.aoProfile.value.activeSet().id
        host.updateAoSetOptions(activeSetId, yieldToHudAo = false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldAoDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        val yieldSwitch = composeRule.onNodeWithTag("ao_yield_hud_switch")
        val _ = yieldSwitch
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()

        val _ = yieldSwitch.performClick()
        composeRule.waitForIdle()

        assertTrue(host.aoProfile.value.activeSet().yieldToHudAo)
        val _ = yieldSwitch.assertIsOn()

        // Verify persistence through Prefs / AoCodec storage.
        val reloaded = host.prefs.loadAoProfile(host.activeAccountKey(), host.legacyActiveAccountKey())
        assertTrue(reloaded.activeSet().yieldToHudAo)

        // Verify yielded runtime subtitle renders when a HUD AO conflict is active.
        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = activeSetId,
            activeSetName = host.aoProfile.value.activeSet().name,
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "Firestorm HUD AO",
            yieldedToHudAo = true,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Yielded to Firestorm HUD AO").assertIsDisplayed()

        // Toggling back off persists false.
        val _ = yieldSwitch.performClick()
        composeRule.waitForIdle()
        assertFalse(host.aoProfile.value.activeSet().yieldToHudAo)
        val _ = yieldSwitch.assertIsOff()
    }

    @Test
    fun renameSetSitModeMouselookPerSlotCyclingTapToPlayAndReorderWork() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activeSetId = host.aoProfile.value.activeSet().id
        host.setAoEnabled(true)
        host.updateAoSetOptions(
            setId = activeSetId,
            mouselookStandDisable = false,
            sitOverrideMode = AoSitOverrideMode.OFF,
        )

        val sitAsset1 = UUID.randomUUID()
        val sitAsset2 = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        host.addAnimationToAo(
            AoSlot.SIT,
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = folderId,
                name = "Lounge Sit 1",
                assetId = sitAsset1,
                assetType = 20,
                invType = 19,
                description = "",
            ),
        )
        host.addAnimationToAo(
            AoSlot.SIT,
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = folderId,
                name = "Cross-Legged Sit",
                assetId = sitAsset2,
                assetType = 20,
                invType = 19,
                description = "",
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldAoDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        // 1. Live transport bar Prev/Next buttons have >= 48dp touch targets
        val _ = composeRule.onNodeWithTag("ao_prev_anim_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("ao_next_anim_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // 2. Rename AO Set via dialog
        val _ = composeRule.onNodeWithTag("ao_rename_set_button")
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val renameInput = composeRule.onNodeWithTag("ao_rename_set_name_input")
        renameInput.performTextClearance()
        renameInput.performTextInput("Casual")
        val _ = composeRule.onNodeWithTag("ao_rename_set_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals("Casual", host.aoProfile.value.activeSet().name)

        // 3. Sit Mode selector -> Smart -> Always
        val _ = composeRule.onNodeWithTag("ao_sit_override_mode_smart")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(AoSitOverrideMode.SMART, host.aoProfile.value.activeSet().resolvedSitOverrideMode())

        val _ = composeRule.onNodeWithTag("ao_sit_override_mode_always").performClick()
        composeRule.waitForIdle()
        assertEquals(AoSitOverrideMode.ALWAYS, host.aoProfile.value.activeSet().resolvedSitOverrideMode())

        // 4. Disable stands in Mouselook toggle
        val mouselookSwitch = composeRule.onNodeWithTag("ao_mouselook_stand_disable_switch")
        val _ = mouselookSwitch
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(host.aoProfile.value.activeSet().mouselookStandDisable)
        val _ = mouselookSwitch.assertIsOn()

        // 5. Select Sit slot and toggle per-slot Cycle and Shuffle
        val _ = composeRule.onNodeWithTag("ao_slot_sit")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertFalse(host.aoProfile.value.activeSet().slotConfigFor(AoSlot.SIT).cycleEnabled)
        assertFalse(host.aoProfile.value.activeSet().slotConfigFor(AoSlot.SIT).randomize)

        val _ = composeRule.onNodeWithTag("ao_slot_cycle_toggle")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        val _ = composeRule.onNodeWithTag("ao_slot_shuffle_toggle")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(host.aoProfile.value.activeSet().slotConfigFor(AoSlot.SIT).cycleEnabled)
        assertTrue(host.aoProfile.value.activeSet().slotConfigFor(AoSlot.SIT).randomize)

        // 6. Tap-to-play second Sit animation selects index 1
        val _ = composeRule.onNodeWithTag("ao_play_anim_$sitAsset2")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, host.selectedAoIndexForSlot(AoSlot.SIT))

        // 7. Reorder Sit animations: move second Sit animation up to index 0
        val _ = composeRule.onNodeWithTag("ao_move_up_anim_$sitAsset2")
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val reordered = host.aoProfile.value.activeSet().animationsFor(AoSlot.SIT)
        assertEquals(listOf(sitAsset2, sitAsset1), reordered.map { it.assetId })
    }

    @Test
    fun sitOverrideModeSelectorSwitchesModesPersistsAndDisplaysFurnitureYieldSubtitle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activeSetId = host.aoProfile.value.activeSet().id
        host.updateAoSetOptions(activeSetId, sitOverrideMode = AoSitOverrideMode.SMART)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldAoDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        val offChip = composeRule.onNodeWithTag("ao_sit_override_mode_off")
        val smartChip = composeRule.onNodeWithTag("ao_sit_override_mode_smart")
        val alwaysChip = composeRule.onNodeWithTag("ao_sit_override_mode_always")

        val _ = smartChip
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()
        val _ = offChip.assertIsNotSelected()
        val _ = alwaysChip.assertIsNotSelected()

        // Switch to Always and verify persistence.
        val _ = alwaysChip.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AoSitOverrideMode.ALWAYS, host.aoProfile.value.activeSet().sitOverrideMode)
        val _ = alwaysChip.assertIsSelected()
        val reloadedAlways = host.prefs.loadAoProfile(host.activeAccountKey(), host.legacyActiveAccountKey())
        assertEquals(AoSitOverrideMode.ALWAYS, reloadedAlways.activeSet().sitOverrideMode)

        // Switch to Off and verify paused subtitle when seated.
        val _ = offChip.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AoSitOverrideMode.OFF, host.aoProfile.value.activeSet().sitOverrideMode)
        val _ = offChip.assertIsSelected()
        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = activeSetId,
            activeSetName = host.aoProfile.value.activeSet().name,
            detectedSlot = AoSlot.SIT,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Paused on furniture sit").assertIsDisplayed()

        // Switch back to Smart and verify both named and generic furniture yield subtitles.
        val _ = smartChip.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AoSitOverrideMode.SMART, host.aoProfile.value.activeSet().sitOverrideMode)
        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = activeSetId,
            activeSetName = host.aoProfile.value.activeSet().name,
            detectedSlot = AoSlot.SIT,
            yieldedToFurnitureSit = true,
            furnitureSitSourceName = "AVsitter Sofa",
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Yielded to AVsitter Sofa").assertIsDisplayed()

        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = activeSetId,
            activeSetName = host.aoProfile.value.activeSet().name,
            detectedSlot = AoSlot.SIT,
            yieldedToFurnitureSit = true,
            furnitureSitSourceName = null,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Yielded to scripted furniture").assertIsDisplayed()
    }
}
