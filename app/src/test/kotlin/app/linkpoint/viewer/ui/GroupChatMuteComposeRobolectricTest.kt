package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.GroupSilenceRule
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
@Config(sdk = [35], application = TestLinkpointApp::class)
class GroupChatMuteComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun headerChipAndGroupPreferencesRowStaySynchronizedWith48dpTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.randomUUID()
        val fixedNow = 1_700_000_000_000L

        composeRule.setContent {
            val silenceState by app.host.groupChatSilence.collectAsState()
            val rule = silenceState.activeRuleFor(groupId, fixedNow)
            Column {
                GroupMuteSnoozeHeaderChip(
                    activeRule = rule,
                    nowMs = fixedNow,
                    onSilence = { duration -> app.host.silenceGroup(groupId, duration, nowMs = fixedNow) },
                    onUnmute = { app.host.unmuteGroup(groupId, nowMs = fixedNow) },
                )
                GroupChatSilencePreferenceRow(
                    groupName = "Builders Guild",
                    activeRule = rule,
                    nowMs = fixedNow,
                    onSilence = { duration -> app.host.silenceGroup(groupId, duration, nowMs = fixedNow) },
                    onUnmute = { app.host.unmuteGroup(groupId, nowMs = fixedNow) },
                )
            }
        }

        val headerChip = composeRule.onNodeWithTag("group_mute_snooze_chip")
        val _ = headerChip.assertIsDisplayed()
        val _ = headerChip.assertWidthIsAtLeast(48.dp)
        val _ = headerChip.assertHeightIsAtLeast(48.dp)

        val prefSelector = composeRule.onNodeWithTag("group_pref_mute_selector")
        val _ = prefSelector.assertIsDisplayed()
        val _ = prefSelector.assertWidthIsAtLeast(48.dp)
        val _ = prefSelector.assertHeightIsAtLeast(48.dp)

        // Two taps from header chip: select 1 hour snooze.
        val _ = headerChip.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_mute_option_1h").assertIsDisplayed().performClick()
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
        val _ = headerChip.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_mute_option_until_relog").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(GroupSilenceRule.UntilRelog, app.host.groupSilenceRule(groupId, nowMs = fixedNow))
        app.host.clearUntilRelogGroupSnoozes()
        composeRule.waitForIdle()
        assertNull(app.host.groupSilenceRule(groupId, nowMs = fixedNow))

        // Mute indefinitely then unmute from header chip.
        val _ = headerChip.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_mute_option_indefinite").performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.isGroupMuted(groupId, nowMs = fixedNow))

        val _ = headerChip.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_mute_option_unmute").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.isGroupMuted(groupId, nowMs = fixedNow))
    }
}
