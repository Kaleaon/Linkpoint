package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.ReminderLeadTime
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests verifying WCAG 2.2 accessibility semantics, initial header
 * focus, hardware Escape dismissal, radio group semantics, assertive permission live region, and
 * 320.dp / 200% font-scale scrollability in [EventReminderPickerDialog].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp")
class EventReminderDialogAccessibilityComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDraft(
        title: String = "Sunset Live Jazz Showcase",
    ): CalendarEventDraft = CalendarEventDraft(
        id = "evt-42",
        title = title,
        description = "Live quartet performance at the waterfront amphitheater.",
        startTimeUtcMs = 1_800_000_000_000L,
        endTimeUtcMs = 1_800_003_600_000L,
        regionName = "Caledon Oxbridge",
        localX = 128,
        localY = 128,
        localZ = 25,
        slurl = "secondlife://Caledon%20Oxbridge/128/128/25",
        webSlurl = "https://maps.secondlife.com/secondlife/Caledon%20Oxbridge/128/128/25",
    )

    private fun sampleReminder(
        leadTime: ReminderLeadTime = ReminderLeadTime.MINUTES_30,
    ): ScheduledEventReminder = ScheduledEventReminder(
        id = "evt-42",
        title = "Sunset Live Jazz Showcase",
        regionName = "Caledon Oxbridge",
        localX = 128,
        localY = 128,
        localZ = 25,
        slurl = "secondlife://Caledon%20Oxbridge/128/128/25",
        startTimeUtcMs = 1_800_000_000_000L,
        endTimeUtcMs = 1_800_003_600_000L,
        leadTimeMinutes = leadTime.minutes,
        triggerAtUtcMs = 1_800_000_000_000L - leadTime.minutes * 60_000L,
    )

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun dialogExposesOverlayPaneInitialHeadingFocusAndHardwareEscapeDismissal() {
        var dismissCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EventReminderPickerDialog(
                    draft = sampleDraft(),
                    existingReminder = null,
                    onSelectLeadTime = {},
                    onCancelReminder = {},
                    onDismiss = { dismissCount++ },
                    hasNotificationPermission = true,
                )
            }
        }

        composeRule.waitForIdle()

        val paneMatcher = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Schedule Teleport Reminder") and
            SemanticsMatcher.expectValue(SemanticsProperties.IsTraversalGroup, true)
        val _ = composeRule.onNode(paneMatcher).assertExists()

        val headingNode = composeRule.onNode(isHeading() and isFocusable())
        val _ = headingNode.assertIsFocused()

        val _ = headingNode.performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }

    @Test
    fun leadTimeOptionsExposeSelectableGroupRadioRolesAndSelectionWithoutExistingReminder() {
        val selectedLeadTimes = mutableListOf<ReminderLeadTime>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EventReminderPickerDialog(
                    draft = sampleDraft(),
                    existingReminder = null,
                    onSelectLeadTime = { selectedLeadTimes += it },
                    onCancelReminder = {},
                    onDismiss = {},
                    hasNotificationPermission = true,
                )
            }
        }

        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("event_reminder_lead_time_group")
            .assertExists()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val radioRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        for (tag in listOf("event_reminder_lead_15", "event_reminder_lead_30", "event_reminder_lead_60")) {
            val _ = composeRule.onNodeWithTag(tag)
                .assertExists()
                .assert(radioRoleMatcher)
                .assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp)
        }

        composeRule.onNodeWithTag("event_reminder_cancel_existing").assertDoesNotExist()
        composeRule.onNodeWithTag("event_reminder_permission_warning").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("event_reminder_lead_60")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(ReminderLeadTime.HOUR_1), selectedLeadTimes)
    }

    @Test
    fun existingReminderMarksMatchingRadioSelectedAndShowsAccessibleCancelFooterButton() {
        var cancelCount = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EventReminderPickerDialog(
                    draft = sampleDraft(),
                    existingReminder = sampleReminder(ReminderLeadTime.MINUTES_30),
                    onSelectLeadTime = {},
                    onCancelReminder = { cancelCount++ },
                    onDismiss = {},
                    hasNotificationPermission = true,
                )
            }
        }

        composeRule.waitForIdle()

        val radioRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val _ = composeRule.onNodeWithTag("event_reminder_lead_15")
            .assert(radioRoleMatcher)
            .assertIsNotSelected()
        val _ = composeRule.onNodeWithTag("event_reminder_lead_30")
            .assert(radioRoleMatcher)
            .assertIsSelected()
        val _ = composeRule.onNodeWithTag("event_reminder_lead_60")
            .assert(radioRoleMatcher)
            .assertIsNotSelected()

        val cancelBtn = composeRule.onNodeWithTag("event_reminder_cancel_existing")
        val _ = cancelBtn
            .assertExists()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, cancelCount)
    }

    @Test
    fun deniedNotificationPermissionUsesAssertiveLiveRegionAndKeepsLeadTimesOperable() {
        val selectedLeadTimes = mutableListOf<ReminderLeadTime>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EventReminderPickerDialog(
                    draft = sampleDraft(),
                    existingReminder = null,
                    onSelectLeadTime = { selectedLeadTimes += it },
                    onCancelReminder = {},
                    onDismiss = {},
                    hasNotificationPermission = false,
                )
            }
        }

        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("event_reminder_permission_warning")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        val _ = composeRule.onNodeWithTag("event_reminder_lead_15")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(ReminderLeadTime.MINUTES_15), selectedLeadTimes)
    }

    @Test
    @Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w320dp-h640dp-mdpi")
    fun dialogScrollsAndAvoidsControlClippingAt320dpAnd200PercentFontScale() {
        RuntimeEnvironment.setFontScale(2.0f)
        try {
            composeRule.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(
                        density = baseDensity.density,
                        fontScale = 2.0f,
                    ),
                ) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        EventReminderPickerDialog(
                            draft = sampleDraft(
                                title = "Community Builders Meetup and Weekend Architecture Showcase",
                            ),
                            existingReminder = sampleReminder(ReminderLeadTime.MINUTES_15),
                            onSelectLeadTime = {},
                            onCancelReminder = {},
                            onDismiss = {},
                            hasNotificationPermission = false,
                        )
                    }
                }
            }

            composeRule.waitForIdle()

            val dialogBounds = composeRule.onNodeWithTag("event_reminder_picker_dialog")
                .assertExists()
                .getUnclippedBoundsInRoot()

            for (tag in listOf("event_reminder_lead_15", "event_reminder_lead_30", "event_reminder_lead_60")) {
                val node = composeRule.onNodeWithTag(tag)
                val _ = node.performScrollTo()
                val _ = node
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue(
                    "$tag left (${bounds.left}) should be >= dialog left (${dialogBounds.left})",
                    bounds.left >= dialogBounds.left - 1.dp,
                )
                assertTrue(
                    "$tag right (${bounds.right}) should be <= dialog right (${dialogBounds.right})",
                    bounds.right <= dialogBounds.right + 1.dp,
                )
            }

            val cancelBtn = composeRule.onNodeWithTag("event_reminder_cancel_existing")
            val _ = cancelBtn
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val cancelBounds = cancelBtn.getUnclippedBoundsInRoot()
            assertTrue(
                "Cancel button left (${cancelBounds.left}) should be >= dialog left (${dialogBounds.left})",
                cancelBounds.left >= dialogBounds.left - 1.dp,
            )
            assertTrue(
                "Cancel button right (${cancelBounds.right}) should be <= dialog right (${dialogBounds.right})",
                cancelBounds.right <= dialogBounds.right + 1.dp,
            )
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }
}
