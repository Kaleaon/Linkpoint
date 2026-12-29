package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp", application = TestLinkpointApp::class)
class GroupSearchAndSortComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Test
    fun groupsScreenPinsActiveTagFiltersInRealTimeAndClearsWith48dpTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val alphaId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val betaId = UUID.fromString("10000000-0000-0000-0000-000000000002")
        val zetaId = UUID.fromString("10000000-0000-0000-0000-000000000003")

        val groups = listOf(
            GroupInfo(alphaId, "Alpha Builders", acceptNotices = true),
            GroupInfo(betaId, "Beta Explorers", acceptNotices = true),
            GroupInfo(zetaId, "Zeta Guild", acceptNotices = true),
        )
        setSessionFlow(app.host.session, "_groups", groups)
        setSessionFlow(app.host.session, "_activeGroupId", zetaId)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            GroupsScreen(app.host)
        }
        composeRule.waitForIdle()

        // Active tag group (Zeta Guild) is pinned above Alpha Builders.
        val zetaTop = composeRule.onNodeWithTag("group_row_$zetaId").getUnclippedBoundsInRoot().top
        val alphaTop = composeRule.onNodeWithTag("group_row_$alphaId").getUnclippedBoundsInRoot().top
        assertTrue("Active group must appear above alphabetical peers", zetaTop < alphaTop)

        // Sort chips have >= 48dp touch target height.
        val recentChip = composeRule.onNodeWithTag("groups_sort_chip_recent_activity")
        val _ = recentChip.assertIsDisplayed()
        val _ = recentChip.assertHeightIsAtLeast(48.dp)

        // Type a query and verify filtering + clear button >= 48dp.
        val searchInput = composeRule.onNodeWithTag("groups_search_input")
        searchInput.performTextInput("beta")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$betaId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_row_$alphaId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_row_$zetaId").assertDoesNotExist()

        val clearBtn = composeRule.onNodeWithTag("groups_search_clear")
        val _ = clearBtn.assertIsDisplayed()
        val _ = clearBtn.assertWidthIsAtLeast(48.dp)
        val _ = clearBtn.assertHeightIsAtLeast(48.dp)
        val _ = clearBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$alphaId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_row_$zetaId").assertIsDisplayed()

        // Zero-match query shows empty filter state with reset button.
        searchInput.performTextInput("zzzz-no-match")
        composeRule.waitForIdle()

        val resetBtn = composeRule.onNodeWithTag("groups_filter_reset_button")
        val _ = resetBtn.assertIsDisplayed()
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$zetaId").assertIsDisplayed()
    }

    @Test
    fun rolesSubViewPlacesActiveGroupChipFirst() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val alphaId = UUID.fromString("20000000-0000-0000-0000-000000000001")
        val zetaId = UUID.fromString("20000000-0000-0000-0000-000000000002")

        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(alphaId, "Alpha Builders", acceptNotices = true),
                GroupInfo(zetaId, "Zeta Guild", acceptNotices = true),
            ),
        )
        setSessionFlow(app.host.session, "_activeGroupId", zetaId)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "roles")

        composeRule.setContent {
            GroupsScreen(app.host)
        }
        composeRule.waitForIdle()

        val zetaLeft = composeRule.onNodeWithTag("roles_group_chip_$zetaId").getUnclippedBoundsInRoot().left
        val alphaLeft = composeRule.onNodeWithTag("roles_group_chip_$alphaId").getUnclippedBoundsInRoot().left
        assertTrue("Active group chip must appear first in Roles picker", zetaLeft < alphaLeft)
    }

    @Test
    fun groupsChatDefaultsToRecentActivityAndSynchronizesStripAndListAcrossSortAndSearch() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val alphaId = UUID.fromString("30000000-0000-0000-0000-000000000001")
        val middleId = UUID.fromString("30000000-0000-0000-0000-000000000002")
        val zetaId = UUID.fromString("30000000-0000-0000-0000-000000000003")

        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(alphaId, "Alpha Silent", acceptNotices = true),
                GroupInfo(middleId, "Middle Unread", acceptNotices = true),
                GroupInfo(zetaId, "Zeta Active", acceptNotices = true),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_groupChat",
            mapOf(
                zetaId to listOf(
                    GroupChatEntry(
                        id = 1L,
                        groupId = zetaId,
                        fromId = UUID.randomUUID(),
                        fromName = "Alice",
                        text = "Latest chat",
                        timestampMs = 5_000L,
                    ),
                ),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_groupNotices",
            listOf(
                GroupNotice(
                    id = UUID.randomUUID(),
                    groupId = middleId,
                    groupName = "Middle Unread",
                    senderName = "Bob",
                    subject = "Event",
                    body = "Starting soon",
                    timestampMs = 2_000L,
                ),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_chatUnreadState",
            ChatUnreadState(groupCounts = mapOf(middleId to 3)),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")

        composeRule.setContent {
            ChatScreen(app.host)
        }
        composeRule.waitForIdle()

        // Default sort is Recent Activity: Zeta (t=5000) above Middle (t=2000) above Alpha (silent).
        val zetaTopRecent = composeRule.onNodeWithTag("group_chat_item_$zetaId").getUnclippedBoundsInRoot().top
        val middleTopRecent = composeRule.onNodeWithTag("group_chat_item_$middleId").getUnclippedBoundsInRoot().top
        val alphaTopRecent = composeRule.onNodeWithTag("group_chat_item_$alphaId").getUnclippedBoundsInRoot().top
        assertTrue("Recent Activity must place newest group first", zetaTopRecent < middleTopRecent)
        assertTrue("Recent Activity must place active groups above silent groups", middleTopRecent < alphaTopRecent)

        // Thread switcher strip matches the same Recent Activity order.
        val zetaLeftRecent = composeRule.onNodeWithTag("group_thread_chip_$zetaId").getUnclippedBoundsInRoot().left
        val alphaLeftRecent = composeRule.onNodeWithTag("group_thread_chip_$alphaId").getUnclippedBoundsInRoot().left
        assertTrue("Thread switcher strip must match Recent Activity order", zetaLeftRecent < alphaLeftRecent)

        // Switch to Unread First: Middle (3 unread) moves above Zeta (0 unread).
        val unreadChip = composeRule.onNodeWithTag("group_chat_sort_chip_unread_first")
        val _ = unreadChip.assertHeightIsAtLeast(48.dp)
        val _ = unreadChip.performClick()
        composeRule.waitForIdle()

        val middleTopUnread = composeRule.onNodeWithTag("group_chat_item_$middleId").getUnclippedBoundsInRoot().top
        val zetaTopUnread = composeRule.onNodeWithTag("group_chat_item_$zetaId").getUnclippedBoundsInRoot().top
        assertTrue("Unread First must place unread group above read group", middleTopUnread < zetaTopUnread)

        // Switch to Alphabetical: Alpha moves above Middle and Zeta in both list and strip.
        val alphaChip = composeRule.onNodeWithTag("group_chat_sort_chip_alphabetical")
        val _ = alphaChip.assertHeightIsAtLeast(48.dp)
        val _ = alphaChip.performClick()
        composeRule.waitForIdle()

        val alphaTopAlpha = composeRule.onNodeWithTag("group_chat_item_$alphaId").getUnclippedBoundsInRoot().top
        val zetaTopAlpha = composeRule.onNodeWithTag("group_chat_item_$zetaId").getUnclippedBoundsInRoot().top
        assertTrue("Alphabetical must place Alpha before Zeta in list", alphaTopAlpha < zetaTopAlpha)

        val alphaLeftAlpha = composeRule.onNodeWithTag("group_thread_chip_$alphaId").getUnclippedBoundsInRoot().left
        val zetaLeftAlpha = composeRule.onNodeWithTag("group_thread_chip_$zetaId").getUnclippedBoundsInRoot().left
        assertTrue("Alphabetical must place Alpha before Zeta in thread strip", alphaLeftAlpha < zetaLeftAlpha)

        // Filter query updates both thread strip and conversation list.
        val searchInput = composeRule.onNodeWithTag("group_chat_search_input")
        searchInput.performTextInput("zeta")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_chat_item_$zetaId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_thread_chip_$zetaId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_chat_item_$alphaId").assertDoesNotExist()
        composeRule.onNodeWithTag("group_thread_chip_$alphaId").assertDoesNotExist()

        // Zero matches shows empty filter state and reset restores all groups.
        val clearBtn = composeRule.onNodeWithTag("group_chat_search_clear")
        val _ = clearBtn.assertWidthIsAtLeast(48.dp)
        val _ = clearBtn.assertHeightIsAtLeast(48.dp)
        val _ = clearBtn.performClick()
        composeRule.waitForIdle()

        searchInput.performTextInput("no-such-group")
        composeRule.waitForIdle()

        val resetBtn = composeRule.onNodeWithTag("group_chat_filter_reset_button")
        val _ = resetBtn.assertIsDisplayed()
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_chat_item_$alphaId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_thread_chip_$alphaId").assertIsDisplayed()
    }
}
