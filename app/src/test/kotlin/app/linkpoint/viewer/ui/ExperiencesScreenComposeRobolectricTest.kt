package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AgentExperiencesState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperienceSummary
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h2000dp", application = TestLinkpointApp::class)
class ExperiencesScreenComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun moreHubIncludesExperiencesUnderWorldSocialAndOpensExperiencesScreen() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("more_item_experiences")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("experiences_screen").assertIsDisplayed()
        assertEquals("EXPERIENCES", host.activeMoreSubscreen.value)
    }

    @Test
    fun experiencesScreenShowsReconnectingBannerAndAccessibleFilterControlsWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    ExperiencesScreen(host = host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("experiences_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("experiences_filter_allowed")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("experiences_filter_blocked")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("experiences_refresh_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("experiences_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_offline").assertIsDisplayed()
    }

    @Test
    fun avatarHealthSheetExperiencesShortcutRequestsNavigationToMoreExperiences() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var closed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    AvatarHealthSheet(
                        host = host,
                        onResetSkeleton = {},
                        onClose = { closed = true },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("avatar_health_open_experiences")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue("Expected AvatarHealthSheet to close before navigating", closed)
        assertEquals("MORE", host.pendingTabNavigation.value?.second)
        assertEquals("EXPERIENCES", host.pendingMoreNavigation.value?.second)
    }

    @Test
    fun filterExperienceItemsMatchesNameOwnerAndUuidWithCleanFallbacks() {
        val expA = UUID.fromString("11111111-2222-3333-4444-555555556666")
        val expB = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val itemA = ExperienceDisplayItem(
            experienceId = expA,
            summary = ExperienceSummary(
                experienceId = expA,
                name = "Skyrail Transit",
                ownerName = "Governor Linden",
                description = "Automated trains",
                maturity = 13,
                slurl = "secondlife://Skyrail/128/128/25",
            ),
            isAllowed = true,
        )
        val itemFallback = ExperienceDisplayItem(
            experienceId = expB,
            summary = null,
            isAllowed = false,
        )

        assertEquals(expB.toString(), itemFallback.displayTitle)
        assertEquals("—", itemFallback.displayOwner)
        assertEquals("—", itemFallback.displaySlurl)
        assertEquals("", itemFallback.displayDescription)

        val all = listOf(itemA, itemFallback)
        assertEquals(listOf(itemA), filterExperienceItems(all, "skyrail"))
        assertEquals(listOf(itemA), filterExperienceItems(all, "governor"))
        assertEquals(listOf(itemFallback), filterExperienceItems(all, "aaaaaaaa-bbbb"))
        assertEquals(all, filterExperienceItems(all, "   "))
    }

    @Test
    fun experiencesScreenProvidesSearchClearButtonClearSearchCtaAndOppositeTabSwitchCta() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val expId = UUID.fromString("11111111-2222-3333-4444-555555556666")
        val summary = ExperienceSummary(
            experienceId = expId,
            name = "Skyrail Transit",
            ownerName = "Governor Linden",
            description = "Automated trains",
            maturity = 13,
            slurl = "secondlife://Skyrail/128/128/25",
        )
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(host.session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        val expField = ViewerSession::class.java.getDeclaredField("_agentExperiences")
        expField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (expField.get(host.session) as MutableStateFlow<AgentExperiencesState>).value = AgentExperiencesState(
            allowedIds = listOf(expId),
            blockedIds = emptyList(),
            summaries = mapOf(expId to summary),
            loaded = true,
            capabilitiesAvailable = true,
            canManage = true,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    ExperiencesScreen(host = host)
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithText("Skyrail Transit").assertIsDisplayed()

        // Search to zero matches -> trailing clear icon >= 48dp and Clear search CTA restores list
        composeRule.onNodeWithTag("experiences_search_input").performTextInput("NoSuchExperience")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("experiences_search_clear_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("experiences_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Skyrail Transit").assertIsDisplayed()

        // Switch to empty Blocked tab -> Show allowed CTA switches back to Allowed tab
        val _ = composeRule.onNodeWithTag("experiences_filter_blocked").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("experiences_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Skyrail Transit").assertIsDisplayed()
    }
}
