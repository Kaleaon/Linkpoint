package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PspXmbShellAccessibilityRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun wideRailExposesLocalizedNamesOnAllInactiveTabsWithoutDuplicatingActiveLabel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val selected = NavDestination.WORLD
        val unreadCount = 3
        val expectedUnreadSemantics = app.resources.getQuantityString(
            R.plurals.shell_tab_unread_count,
            unreadCount,
            unreadCount,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(960.dp).height(720.dp)) {
                    PspXmbShell(
                        state = ShellChromeState(
                            title = "World",
                            subtitle = "Region",
                            balance = "L$ 0",
                            isWide = true,
                            snack = remember { SnackbarHostState() },
                            host = app.host,
                            destinationBadges = mapOf(NavDestination.CHAT to unreadCount),
                            onOpenBalance = {},
                            onOpenMyProfile = {},
                            onOpenAppearance = {},
                            onLogout = {},
                            selectedDestination = selected,
                            onSelectDestination = {},
                        ),
                    ) {
                        Text("Content")
                    }
                }
            }
        }

        val activeNode = composeRule.onNodeWithTag("nav_tab_${selected.testTagKey}").fetchSemanticsNode()
        val activeLabel = app.getString(selected.railLabelRes)
        assertEquals(Role.Tab, activeNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(true, activeNode.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf(activeLabel), activeNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
        assertNull(
            "Active wide-rail tab must not set duplicate contentDescription",
            activeNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val inactiveDestinations = NavDestination.ALL_ITEMS.filterNot { it == selected }
        assertEquals(11, inactiveDestinations.size)

        for (dest in inactiveDestinations) {
            val node = composeRule.onNodeWithTag("nav_tab_${dest.testTagKey}").fetchSemanticsNode()
            val expectedLabel = app.getString(dest.railLabelRes)
            assertEquals(Role.Tab, node.config.getOrNull(SemanticsProperties.Role))
            assertEquals(false, node.config.getOrNull(SemanticsProperties.Selected))
            assertNull(
                "Inactive PSP XMB wide-rail tab ${dest.name} should keep icon-only layout without Text",
                node.config.getOrNull(SemanticsProperties.Text),
            )

            val contentDescriptions = node.config.getOrNull(SemanticsProperties.ContentDescription)
            if (dest == NavDestination.CHAT) {
                assertEquals(
                    "Inactive tab with unread badge must expose tab label followed by unread count",
                    listOf(expectedLabel, expectedUnreadSemantics),
                    contentDescriptions,
                )
            } else {
                assertEquals(
                    "Inactive tab ${dest.name} must expose localized rail label via contentDescription",
                    listOf(expectedLabel),
                    contentDescriptions,
                )
            }
        }
    }

    @Test
    fun selectingInactiveWideRailTabTransfersSemanticsBetweenTextAndContentDescription() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            var selected by remember { mutableStateOf(NavDestination.WORLD) }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(960.dp).height(720.dp)) {
                    PspXmbShell(
                        state = ShellChromeState(
                            title = "World",
                            subtitle = "Region",
                            balance = "L$ 0",
                            isWide = true,
                            snack = remember { SnackbarHostState() },
                            host = app.host,
                            onOpenBalance = {},
                            onOpenMyProfile = {},
                            onOpenAppearance = {},
                            onLogout = {},
                            selectedDestination = selected,
                            onSelectDestination = { selected = it },
                        ),
                    ) {
                        Text("Content")
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("nav_tab_${NavDestination.MAP.testTagKey}").performClick()
        composeRule.waitForIdle()

        val mapNode = composeRule.onNodeWithTag("nav_tab_${NavDestination.MAP.testTagKey}").fetchSemanticsNode()
        assertEquals(
            listOf(app.getString(NavDestination.MAP.railLabelRes)),
            mapNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
        assertNull(mapNode.config.getOrNull(SemanticsProperties.ContentDescription))

        val worldNode = composeRule.onNodeWithTag("nav_tab_${NavDestination.WORLD.testTagKey}").fetchSemanticsNode()
        assertNull(worldNode.config.getOrNull(SemanticsProperties.Text))
        assertEquals(
            listOf(app.getString(NavDestination.WORLD.railLabelRes)),
            worldNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    @Test
    fun dockedWideRailDestinationAvoidsDuplicateContentDescriptionWhilePreservingUnreadBadge() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val unreadCount = 2
        val expectedUnreadSemantics = app.resources.getQuantityString(
            R.plurals.shell_tab_unread_count,
            unreadCount,
            unreadCount,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(960.dp).height(720.dp)) {
                    PspXmbShell(
                        state = ShellChromeState(
                            title = "World",
                            subtitle = "Region",
                            balance = "L$ 0",
                            isWide = true,
                            snack = remember { SnackbarHostState() },
                            host = app.host,
                            destinationBadges = mapOf(NavDestination.CHAT to unreadCount),
                            onOpenBalance = {},
                            onOpenMyProfile = {},
                            onOpenAppearance = {},
                            onLogout = {},
                            selectedDestination = NavDestination.WORLD,
                            dockedDestination = NavDestination.CHAT,
                            onSelectDestination = {},
                        ),
                    ) {
                        Text("Content")
                    }
                }
            }
        }

        val dockedChatNode = composeRule.onNodeWithTag("nav_tab_${NavDestination.CHAT.testTagKey}").fetchSemanticsNode()
        val chatLabel = app.getString(NavDestination.CHAT.railLabelRes)
        assertEquals(listOf(chatLabel), dockedChatNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
        val dockedDescriptions = dockedChatNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(dockedDescriptions.contains(expectedUnreadSemantics))
        assertFalse(dockedDescriptions.contains(chatLabel))
    }
}
