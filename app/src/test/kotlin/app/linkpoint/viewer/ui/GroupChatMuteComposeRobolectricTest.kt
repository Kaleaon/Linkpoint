package app.linkpoint.viewer.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.GroupSilenceRule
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GroupChatMuteComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun groupPreferencesRowUpdatesSilenceStateWith48dpTarget() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.randomUUID()
        val fixedNow = 1_700_000_000_000L

        composeRule.setContent {
            val silenceState by app.host.groupChatSilence.collectAsState()
            val rule = silenceState.activeRuleFor(groupId, fixedNow)
            GroupChatSilencePreferenceRow(
                groupName = "Builders Guild",
                activeRule = rule,
                nowMs = fixedNow,
                onSilence = { duration -> app.host.silenceGroup(groupId, duration, nowMs = fixedNow) },
                onUnmute = { app.host.unmuteGroup(groupId, nowMs = fixedNow) },
            )
        }

        val prefSelector = composeRule.onNodeWithTag("group_pref_mute_selector")
        val _ = prefSelector.assertIsDisplayed()
        val _ = prefSelector.assertWidthIsAtLeast(48.dp)
        val _ = prefSelector.assertHeightIsAtLeast(48.dp)

        // Two taps from Group Preferences row: select 1 hour snooze.
        val _ = prefSelector.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_pref_mute_option_1h").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            GroupSilenceRule.SnoozedUntil(fixedNow + 3_600_000L),
            app.host.groupSilenceRule(groupId, nowMs = fixedNow),
        )
        assertTrue(app.host.isGroupMuted(groupId, nowMs = fixedNow))
        assertFalse(app.host.isGroupMuted(groupId, nowMs = fixedNow + 3_600_000L))

        // Switch to indefinite mute from Group Preferences row.
        val _ = prefSelector.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_pref_mute_option_indefinite").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(GroupSilenceRule.Indefinite, app.host.groupSilenceRule(groupId, nowMs = fixedNow))

        // Switch to until-relog and verify disconnect/logout clears it.
        val _ = prefSelector.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_pref_mute_option_until_relog").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(GroupSilenceRule.UntilRelog, app.host.groupSilenceRule(groupId, nowMs = fixedNow))
        app.host.clearUntilRelogGroupSnoozes()
        composeRule.waitForIdle()
        assertNull(app.host.groupSilenceRule(groupId, nowMs = fixedNow))

        // Mute indefinitely then unmute from Group Preferences row.
        val _ = prefSelector.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_pref_mute_option_indefinite").performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.isGroupMuted(groupId, nowMs = fixedNow))

        val _ = prefSelector.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_pref_mute_option_unmute").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.isGroupMuted(groupId, nowMs = fixedNow))
    }

    @Test
    fun groupPreferencesDropdownItemsAcceptFocusAndMeet48DpMinimum() {
        val fixedNow = 1_700_000_000_000L

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupChatSilencePreferenceRow(
                    groupName = "Builders Guild",
                    activeRule = GroupSilenceRule.Indefinite,
                    nowMs = fixedNow,
                    onSilence = {},
                    onUnmute = {},
                )
            }
        }

        // Verify all 5 GroupChatSilencePreferenceRow menu items accept focus and meet 48.dp height.
        val _ = composeRule.onNodeWithTag("group_pref_mute_selector").performClick()
        composeRule.waitForIdle()
        val prefOptionTags = listOf(
            "group_pref_mute_option_unmute",
            "group_pref_mute_option_15m",
            "group_pref_mute_option_1h",
            "group_pref_mute_option_until_relog",
            "group_pref_mute_option_indefinite",
        )
        for (tag in prefOptionTags) {
            val item = composeRule.onNodeWithTag(tag)
            val _ = item.assertIsDisplayed()
            val _ = item.assertHeightIsAtLeast(48.dp)
            val _ = item.performSemanticsAction(SemanticsActions.RequestFocus)
            composeRule.waitForIdle()
            val _ = item.assertIsFocused()
        }
    }
}
