package app.linkpoint.viewer.ui

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.calendar.EventCalendarIntents
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class CalendarScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        EventReminderStore.clearAllForTesting(app)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        EventReminderStore.clearAllForTesting(app)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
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

    @Test
    fun calendarScreenShowsOnlyRemindersForActiveGrid() {
        val nowMs = System.currentTimeMillis()
        val agniReminder = ScheduledEventReminder(
            id = "event_agni_101",
            title = "Agni Concert",
            regionName = "Harbor Bay",
            localX = 128,
            localY = 64,
            localZ = 25,
            slurl = "secondlife://Harbor%20Bay/128/64/25",
            startTimeUtcMs = nowMs + 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 2L * 60L * 60_000L + 45L * 60_000L,
            gridScope = "agni",
        )
        val osgridReminder = ScheduledEventReminder(
            id = "event_osgrid_202",
            title = "OSgrid Meetup",
            regionName = "Welcome",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Welcome/128/128/25",
            startTimeUtcMs = nowMs + 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 2L * 60L * 60_000L + 45L * 60_000L,
            gridScope = "osgrid",
        )
        val _ = EventReminderStore.upsert(app, agniReminder)
        val _ = EventReminderStore.upsert(app, osgridReminder)

        app.host.activeGridCacheKey.value = "osgrid"
        composeRule.setContent {
            CalendarScreen(host = app.host)
        }

        val _ = composeRule.onNodeWithTag("calendar_reminder_card_event_osgrid_202").assertIsDisplayed()
        composeRule.onNodeWithTag("calendar_reminder_card_event_agni_101").assertDoesNotExist()
    }

    @Test
    fun pickerDialogShowsExactAlarmWarningAndClearsOnResumeAfterGrant() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val lifecycleOwner = object : LifecycleOwner {
            val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        var settingsClicks = 0
        val draft = EventCalendarIntents.fromManualEvent(
            title = "Sunset Ball",
            startAt = Instant.now().plusSeconds(7200),
            durationMinutes = 60L,
            where = "secondlife://Sunset%20Isle/128/128/25",
            details = "Formal attire",
            id = "event_exact_dialog",
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                EventReminderPickerDialog(
                    draft = draft,
                    existingReminder = null,
                    onSelectLeadTime = {},
                    onCancelReminder = {},
                    onDismiss = {},
                    onOpenExactAlarmSettings = { settingsClicks++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("event_reminder_exact_alarm_warning").assertIsDisplayed()
        val settingsBtn = composeRule.onNodeWithTag("event_reminder_exact_alarm_settings_button")
        val _ = settingsBtn.assertIsDisplayed()
        val _ = settingsBtn.performClick()
        assertEquals(1, settingsClicks)

        // Simulate user granting Alarms & reminders in system settings and returning to the dialog.
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("event_reminder_exact_alarm_warning").assertDoesNotExist()
        composeRule.onNodeWithTag("event_reminder_exact_alarm_settings_button").assertDoesNotExist()
    }

    @Test
    fun resolveReminderScheduleFeedbackDistinguishesExactApproximateAndDenied() {
        val exact = resolveReminderScheduleFeedback(
            usedExactAlarm = true,
            hasNotificationPermission = true,
            exactScheduledMessage = "exact",
            approximateScheduledMessage = "approx",
            permissionDeniedMessage = "denied",
        )
        assertEquals("exact", exact.message)
        assertFalse(exact.isError)
        assertFalse(exact.showExactAlarmSettingsAction)

        val approx = resolveReminderScheduleFeedback(
            usedExactAlarm = false,
            hasNotificationPermission = true,
            exactScheduledMessage = "exact",
            approximateScheduledMessage = "approx",
            permissionDeniedMessage = "denied",
        )
        assertEquals("approx", approx.message)
        assertFalse(approx.isError)
        assertTrue(approx.showExactAlarmSettingsAction)

        val denied = resolveReminderScheduleFeedback(
            usedExactAlarm = false,
            hasNotificationPermission = false,
            exactScheduledMessage = "exact",
            approximateScheduledMessage = "approx",
            permissionDeniedMessage = "denied",
        )
        assertEquals("denied", denied.message)
        assertTrue(denied.isError)
        assertFalse(denied.showExactAlarmSettingsAction)
    }

    @Test
    fun calendarScreenShowsApproximateTimingFeedbackAndSettingsShortcutWhenExactDenied() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        composeRule.setContent {
            CalendarScreen(host = app.host)
        }

        composeRule.onNodeWithTag("calendar_title_input").performScrollTo().performTextInput("Grid Gala")
        composeRule.onNodeWithTag("calendar_start_input").performScrollTo().performTextInput("2027-06-15 20:00")
        val _ = composeRule.onNodeWithTag("calendar_remind_me_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("event_reminder_exact_alarm_warning").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("event_reminder_lead_15").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("calendar_status_feedback")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.event_reminder_scheduled_approximate_feedback))
        val _ = composeRule.onNodeWithTag("calendar_exact_alarm_settings_button")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun calendarScreenDisplaysRawLocationFallbackAndUpdatesCountdownEveryMinute() {
        var fakeNowMs = 1_800_000_000_000L
        val upcoming = ScheduledEventReminder(
            id = "raw_556",
            title = "Courtyard Acoustic Set",
            regionName = "",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "",
            startTimeUtcMs = fakeNowMs + 5L * 60_000L,
            endTimeUtcMs = fakeNowMs + 20L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = fakeNowMs + 60_000L,
            rawLocation = "Main Stage Courtyard",
        )
        val expiringSoon = ScheduledEventReminder(
            id = "expiring_557",
            title = "Ending Soon Show",
            regionName = "Stage Island",
            localX = 64,
            localY = 64,
            localZ = 25,
            slurl = "secondlife://Stage%20Island/64/64/25",
            startTimeUtcMs = fakeNowMs - 10L * 60_000L,
            endTimeUtcMs = fakeNowMs + 30_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = fakeNowMs - 25L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, upcoming)
        val _ = EventReminderStore.upsert(app, expiringSoon)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CalendarScreen(host = app.host, clock = { fakeNowMs })
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("calendar_reminder_location_raw_556")
            .assertIsDisplayed()
            .assertTextEquals("Main Stage Courtyard")
        val _ = composeRule.onNodeWithTag("calendar_reminder_countdown_raw_556")
            .assertTextEquals(app.getString(R.string.event_reminder_countdown_minutes, 5))
        val _ = composeRule.onNodeWithTag("calendar_reminder_card_expiring_557").assertIsDisplayed()

        // Advance the fake clock and Compose ticker by 1 minute.
        fakeNowMs += 60_000L
        composeRule.mainClock.advanceTimeBy(60_000L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("calendar_reminder_countdown_raw_556")
            .assertTextEquals(app.getString(R.string.event_reminder_countdown_minutes, 4))
        assertEquals(listOf("raw_556"), EventReminderStore.loadAll(app).map { it.id })
        composeRule.onNodeWithTag("calendar_reminder_card_expiring_557").assertDoesNotExist()
    }
}
