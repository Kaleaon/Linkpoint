package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class CalendarScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        EventReminderStore.clearAllForTesting(app)
    }

    @After
    fun tearDown() {
        EventReminderStore.clearAllForTesting(app)
    }

    @Test
    fun calendarScreenDisplaysSavedRemindersAndCancelsOnTap() {
        val nowMs = System.currentTimeMillis()
        val reminder = ScheduledEventReminder(
            id = "event_555",
            title = "Harbor Fireworks",
            regionName = "Harbor Bay",
            localX = 128,
            localY = 64,
            localZ = 25,
            slurl = "secondlife://Harbor%20Bay/128/64/25",
            startTimeUtcMs = nowMs + 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 2L * 60L * 60_000L + 45L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, reminder)

        composeRule.setContent {
            CalendarScreen(host = app.host)
        }

        val _ = composeRule.onNodeWithTag("calendar_upcoming_events_section").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("calendar_reminder_card_event_555").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("calendar_reminder_teleport_event_555").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("calendar_reminder_calendar_event_555").assertIsDisplayed()

        val cancelButton = composeRule.onNodeWithTag("calendar_reminder_cancel_event_555")
        val _ = cancelButton.performScrollTo()
        val _ = cancelButton.performClick()
        composeRule.waitForIdle()

        assertTrue(EventReminderStore.loadAll(app).isEmpty())
        val _ = composeRule.onNodeWithTag("calendar_upcoming_empty").assertIsDisplayed()
    }
}
