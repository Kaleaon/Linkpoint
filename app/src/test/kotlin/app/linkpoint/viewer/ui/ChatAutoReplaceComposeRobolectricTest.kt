package app.linkpoint.viewer.ui

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.chat.AutoReplaceList
import app.linkpoint.core.chat.DefaultAutoReplaceLists
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ChatAutoReplaceComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun worldChatBarExpandsAbbreviationShowsUndoAndRestoresOriginalWithoutReExpanding() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setChatAutoReplaceLists(DefaultAutoReplaceLists.defaults())
        app.host.setChatAutoReplaceEnabled(true)

        composeRule.setContent {
            WorldChatBar(
                host = app.host,
                focusRequester = remember { FocusRequester() },
                onOpenFullChat = {},
            )
        }

        val input = composeRule.onNodeWithTag("world_chat_input")
        input.performTextInput("brb ")
        composeRule.waitForIdle()

        val _ = input.assertTextContains("be right back ")
        val undoBanner = composeRule.onNodeWithTag("chat_autoreplace_undo_banner")
        val _ = undoBanner.assertIsDisplayed()

        val undoButton = composeRule.onNodeWithTag("chat_autoreplace_undo_button")
        val _ = undoButton.assertHeightIsAtLeast(48.dp)
        val _ = undoButton.assertWidthIsAtLeast(48.dp)
        val _ = undoButton.performClick()
        composeRule.waitForIdle()

        val _ = input.assertTextContains("brb ")
        composeRule.onNodeWithTag("chat_autoreplace_undo_banner").assertDoesNotExist()
    }

    @Test
    fun disablingAutoReplaceStopsExpansionWithoutDeletingSavedLists() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setChatAutoReplaceLists(DefaultAutoReplaceLists.defaults())
        app.host.setChatAutoReplaceEnabled(false)

        composeRule.setContent {
            WorldChatBar(
                host = app.host,
                focusRequester = remember { FocusRequester() },
                onOpenFullChat = {},
            )
        }

        val input = composeRule.onNodeWithTag("world_chat_input")
        input.performTextInput("brb ")
        composeRule.waitForIdle()

        val _ = input.assertTextContains("brb ")
        assertEquals(2, app.host.chatAutoReplaceLists.value.size)
    }

    @Test
    fun autoReplaceSettingsScreenDisplaysControlsReordersListsAndMaintains48dpTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setChatAutoReplaceEnabled(true)
        app.host.setChatAutoReplaceLists(
            listOf(
                AutoReplaceList("Abbreviations", linkedMapOf("brb" to "be right back", "ty" to "thank you")),
                AutoReplaceList("Spelling Corrections", linkedMapOf("brb" to "custom spelling override", "teh" to "the")),
            ),
        )

        var backPressed = false
        composeRule.setContent {
            AutoReplaceSettingsScreen(
                host = app.host,
                onBack = { backPressed = true },
            )
        }

        val _ = composeRule.onNodeWithTag("auto_replace_settings_screen").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("auto_replace_back_button")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("auto_replace_master_switch")
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("auto_replace_import_button")
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("auto_replace_export_button")
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("auto_replace_new_list_button")
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("auto_replace_move_up_Spelling Corrections")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        // Reorder Spelling Corrections above Abbreviations
        val _ = composeRule.onNodeWithTag("auto_replace_move_up_Spelling Corrections")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals("Spelling Corrections", app.host.chatAutoReplaceLists.value.first().name)

        // Toggle master switch off
        val _ = composeRule.onNodeWithTag("auto_replace_master_switch")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.chatAutoReplaceEnabled.value)

        // Scroll the LazyColumn to the entries card for the selected list and verify its entry is displayed
        val _ = composeRule.onNode(hasScrollAction()).performScrollToKey("entries_card_Abbreviations")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("be right back").assertIsDisplayed()

        // Tap Back (fixed top bar)
        val _ = composeRule.onNodeWithTag("auto_replace_back_button").performClick()
        composeRule.waitForIdle()
        assertTrue(backPressed)
    }
}
