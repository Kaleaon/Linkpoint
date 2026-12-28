package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.Friend
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp", application = TestLinkpointApp::class)
class FriendsSearchAndSortComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun seedFriends(session: ViewerSession, friends: List<Friend>) {
        val field = ViewerSession::class.java.getDeclaredField("_friends")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<List<Friend>>).value = friends
    }

    @Test
    fun searchFiltersFriendsShowsEmptyMatchStateAndClearRestoresList() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val aliceId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val bobId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        seedFriends(
            app.host.session,
            listOf(
                Friend(id = aliceId, name = "Alice Resident", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = bobId, name = "Bob Builder", online = false, rightsGiven = 0, rightsHas = 0),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(400.dp).height(720.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("friends_search_input").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friend_row_$bobId").assertIsDisplayed()

        // Filter to Bob only
        composeRule.onNodeWithTag("friends_search_input").performTextInput("bob")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_row_$bobId").assertIsDisplayed()
        composeRule.onNodeWithTag("friend_row_$aliceId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("friends_search_clear_button").assertIsDisplayed()

        // Non-matching query displays the search empty message instead of grid empty list message
        composeRule.onNodeWithTag("friends_search_input").performTextClearance()
        composeRule.onNodeWithTag("friends_search_input").performTextInput("nobody-matches")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("No friends match your search.").assertIsDisplayed()

        // Clear button restores full friends list
        val _ = composeRule.onNodeWithTag("friends_search_clear_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("friend_row_$bobId").assertIsDisplayed()
    }

    @Test
    fun sortMenuReordersFriendsByStatusNameAscAndNameDesc() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val alphaOfflineId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val zedOnlineId = UUID.fromString("20000000-0000-0000-0000-000000000002")
        seedFriends(
            app.host.session,
            listOf(
                Friend(id = alphaOfflineId, name = "Alpha Offline", online = false, rightsGiven = 0, rightsHas = 0),
                Friend(id = zedOnlineId, name = "Zed Online", online = true, rightsGiven = 0, rightsHas = 0),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(400.dp).height(720.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        // Default STATUS sort puts online Zed above offline Alpha
        val zedStatusTop = composeRule.onNodeWithTag("friend_row_$zedOnlineId").getUnclippedBoundsInRoot().top
        val alphaStatusTop = composeRule.onNodeWithTag("friend_row_$alphaOfflineId").getUnclippedBoundsInRoot().top
        assertTrue("STATUS sort must place online friend first", zedStatusTop < alphaStatusTop)

        // Switch to NAME_ASC: Alpha moves above Zed
        val _ = composeRule.onNodeWithTag("friends_sort_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friends_sort_option_name_asc").performClick()
        composeRule.waitForIdle()

        val alphaAscTop = composeRule.onNodeWithTag("friend_row_$alphaOfflineId").getUnclippedBoundsInRoot().top
        val zedAscTop = composeRule.onNodeWithTag("friend_row_$zedOnlineId").getUnclippedBoundsInRoot().top
        assertTrue("NAME_ASC sort must place Alpha above Zed", alphaAscTop < zedAscTop)

        // Switch to NAME_DESC: Zed moves above Alpha
        val _ = composeRule.onNodeWithTag("friends_sort_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friends_sort_option_name_desc").performClick()
        composeRule.waitForIdle()

        val zedDescTop = composeRule.onNodeWithTag("friend_row_$zedOnlineId").getUnclippedBoundsInRoot().top
        val alphaDescTop = composeRule.onNodeWithTag("friend_row_$alphaOfflineId").getUnclippedBoundsInRoot().top
        assertTrue("NAME_DESC sort must place Zed above Alpha", zedDescTop < alphaDescTop)
    }

    @Test
    fun conferenceSelectionPersistsAcrossSearchAndSearchFocusesWorldTextInput() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val aliceId = UUID.fromString("30000000-0000-0000-0000-000000000001")
        val bobId = UUID.fromString("40000000-0000-0000-0000-000000000002")
        seedFriends(
            app.host.session,
            listOf(
                Friend(id = aliceId, name = "Alice Resident", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = bobId, name = "Bob Builder", online = true, rightsGiven = 0, rightsHas = 0),
            ),
        )
        assertFalse("worldInput.textInputFocused must start false", app.host.worldInput.textInputFocused)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(400.dp).height(720.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        // Enter conference selection mode and select Alice
        val _ = composeRule.onNodeWithTag("friends_conference_select_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").assertIsSelected()

        // Search for Bob (hiding Alice) and verify worldTextInputFocus activates
        composeRule.onNodeWithTag("friends_search_input").performTextInput("Bob")
        composeRule.waitForIdle()
        assertTrue(
            "Focusing friends_search_input must set worldInput.textInputFocused = true",
            app.host.worldInput.textInputFocused,
        )
        val _ = composeRule.onNodeWithTag("friend_row_$bobId").performClick()
        composeRule.waitForIdle()

        // Clear search and verify both Alice and Bob remain selected
        val _ = composeRule.onNodeWithTag("friends_search_clear_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("friend_row_$aliceId").assertIsSelected()
        val _ = composeRule.onNodeWithTag("friend_row_$bobId").assertIsSelected()
    }
}
