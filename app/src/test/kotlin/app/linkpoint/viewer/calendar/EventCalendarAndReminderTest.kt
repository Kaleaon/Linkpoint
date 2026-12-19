package app.linkpoint.viewer.calendar

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.EventDirectoryInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerUriRouteTarget
import app.linkpoint.viewer.ViewerUriRouter
import app.linkpoint.viewer.notifications.EventReminderBootReceiver
import app.linkpoint.viewer.notifications.EventReminderReceiver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class EventCalendarAndReminderTest {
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
    fun buildCalendarInsertIntentEncodesUtcTimestampsAndDualSlurls() {
        val dateUtcSec = 1_800_000_000L
        val info = EventDirectoryInfo(
            eventId = 4242L,
            creator = "DJ Nova",
            name = "Sunset Jazz Concert",
            category = "Live Music",
            description = "Live sax and piano on the pier.",
            date = "2027-01-15 08:00:00",
            dateUtc = dateUtcSec,
            durationMinutes = 90L,
            cover = 1L,
            amount = 50L,
            simName = "Jazz Bay",
            globalX = 256.0 * 1000 + 120.4,
            globalY = 256.0 * 1000 + 45.8,
            globalZ = 32.0,
            eventFlags = 0L,
        )

        val draft = requireNotNull(EventCalendarIntents.fromEventDirectoryInfo(info))
        val intent = EventCalendarIntents.buildCalendarInsertIntent(draft)

        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals(dateUtcSec * 1_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals(
            dateUtcSec * 1_000L + 90L * 60_000L,
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L),
        )
        assertEquals("Sunset Jazz Concert", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Jazz Bay (120, 45, 32)", intent.getStringExtra(CalendarContract.Events.EVENT_LOCATION))

        val description = intent.getStringExtra(CalendarContract.Events.DESCRIPTION).orEmpty()
        assertTrue(description.contains("https://maps.secondlife.com/secondlife/Jazz%20Bay/120/45/32"))
        assertTrue(description.contains("secondlife://Jazz%20Bay/120/45/32"))
        assertTrue(description.contains("Live sax and piano on the pier."))
    }

    @Test
    fun openNativeCalendarFallsBackToIcsWhenNoCalendarAppInstalled() = kotlinx.coroutines.runBlocking {
        val draft = EventCalendarIntents.fromManualEvent(
            title = "Grid Meetup",
            startAt = Instant.parse("2027-02-01T20:00:00Z"),
            durationMinutes = 60L,
            where = "secondlife://SandBox%20Island/128/128/25",
            details = "Bring builds",
        )
        var fallbackFileName: String? = null
        var fallbackIcs: String? = null

        val usedNative = EventCalendarIntents.openNativeCalendarOrFallbackIcs(
            context = app,
            draft = draft,
            fallbackIcs = { _, name, ics ->
                fallbackFileName = name
                fallbackIcs = ics
                Result.success(Unit)
            },
        )

        assertFalse(usedNative)
        assertEquals("Grid-Meetup.ics", fallbackFileName)
        assertTrue(fallbackIcs.orEmpty().contains("BEGIN:VCALENDAR"))
        assertTrue(fallbackIcs.orEmpty().contains("SUMMARY:Grid Meetup"))
    }

    @Test
    fun fromGroupNoticeExtractsSlurlAndDualUrls() {
        val notice = GroupNotice(
            id = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            groupName = "SL Jazz Club",
            senderName = "Host Resident",
            subject = "Live Show 2027-03-10 19:00 UTC",
            body = "Join us at secondlife://Blue%20Note/64/192/28 for live music!",
            timestampMs = 1_700_000_000_000L,
        )

        val draft = EventCalendarIntents.fromGroupNotice(
            notice = notice,
            defaultZone = ZoneOffset.UTC,
            now = Instant.parse("2027-03-01T00:00:00Z"),
        )

        assertEquals("notice_11111111-2222-3333-4444-555555555555", draft.id)
        assertEquals("Blue Note", draft.regionName)
        assertEquals(64, draft.localX)
        assertEquals(192, draft.localY)
        assertEquals(28, draft.localZ)
        assertEquals("secondlife://Blue%20Note/64/192/28", draft.slurl)
        assertEquals("https://maps.secondlife.com/secondlife/Blue%20Note/64/192/28", draft.webSlurl)
        assertEquals(Instant.parse("2027-03-10T19:00:00Z").toEpochMilli(), draft.startTimeUtcMs)
    }

    @Test
    fun reminderPersistenceSchedulingCancellationAndSnoozeWorkEndToEnd() {
        val nowMs = 1_800_000_000_000L
        val startMs = nowMs + 2L * 60L * 60_000L
        val draft = EventCalendarIntents.fromManualEvent(
            title = "Rooftop DJ Set",
            startAt = Instant.ofEpochMilli(startMs),
            durationMinutes = 60L,
            where = "secondlife://Neon%20Plaza/100/200/35",
            details = "Electronic set",
            id = "event_9001",
        )
        val reminder = ScheduledEventReminder.fromDraft(draft, ReminderLeadTime.MINUTES_15, nowMs = nowMs)

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)

        val usedExact = EventReminderScheduler.scheduleReminder(app, reminder, nowMs = nowMs)
        assertFalse(usedExact)
        assertEquals(1, EventReminderStore.loadAll(app).size)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertEquals(startMs - 15L * 60_000L, shadowAlarm.scheduledAlarms.first().triggerAtMs)

        // Upgrade to exact alarm when system grants canScheduleExactAlarms()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val updated30 = ScheduledEventReminder.fromDraft(draft, ReminderLeadTime.MINUTES_30, nowMs = nowMs)
        val usedExactAfterGrant = EventReminderScheduler.scheduleReminder(app, updated30, nowMs = nowMs)
        assertTrue(usedExactAfterGrant)
        assertEquals(30, EventReminderStore.findById(app, "event_9001")?.leadTimeMinutes)

        // Snooze 10 minutes
        val snoozed = EventReminderScheduler.snoozeReminder(app, "event_9001", snoozeMinutes = 10, nowMs = nowMs)
        assertNotNull(snoozed)
        assertEquals(nowMs + 10L * 60_000L, snoozed?.triggerAtUtcMs)

        // Cancel removes from store and cancels alarm
        EventReminderScheduler.cancelReminder(app, "event_9001")
        assertNull(EventReminderStore.findById(app, "event_9001"))
        assertTrue(EventReminderStore.loadAll(app).isEmpty())
    }

    @Test
    fun bootReceiverReschedulesFutureRemindersAndPrunesExpiredOnes() {
        val nowMs = System.currentTimeMillis()
        val expired = ScheduledEventReminder(
            id = "expired_1",
            title = "Past Event",
            regionName = "Old Region",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Old%20Region/128/128/25",
            startTimeUtcMs = nowMs - 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs - 2L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 3L * 60L * 60_000L - 15L * 60_000L,
        )
        val future = ScheduledEventReminder(
            id = "future_2",
            title = "Upcoming Gala",
            regionName = "Grand Ballroom",
            localX = 128,
            localY = 128,
            localZ = 30,
            slurl = "secondlife://Grand%20Ballroom/128/128/30",
            startTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 5L * 60L * 60_000L,
            leadTimeMinutes = 30,
            triggerAtUtcMs = nowMs + 3L * 60L * 60_000L + 30L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, expired)
        val _ = EventReminderStore.upsert(app, future)

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        assertTrue(shadowAlarm.scheduledAlarms.isEmpty())

        EventReminderBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        val remaining = EventReminderStore.loadAll(app)
        assertEquals(listOf("future_2"), remaining.map { it.id })
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
    }

    @Test
    fun exactAlarmSchedulingOnApi29And30SucceedsWithoutSpecialPermission() {
        val nowMs = 1_800_000_000_000L
        val startMs = nowMs + 2L * 60L * 60_000L
        val draft = EventCalendarIntents.fromManualEvent(
            title = "Legacy Exact Alarm Party",
            startAt = Instant.ofEpochMilli(startMs),
            durationMinutes = 60L,
            where = "secondlife://Classic%20Plains/128/128/25",
            details = "API 29 and 30 exact alarm test",
            id = "event_api_29_30",
        )
        val reminder = ScheduledEventReminder.fromDraft(draft, ReminderLeadTime.MINUTES_15, nowMs = nowMs)

        // Even when API 31+ canScheduleExactAlarms() would report false, API 29 and 30 must schedule exact alarms.
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertTrue(EventReminderScheduler.canScheduleExactAlarms(app, Build.VERSION_CODES.Q))
        assertTrue(EventReminderScheduler.canScheduleExactAlarms(app, Build.VERSION_CODES.R))

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)

        val usedExactApi29 = EventReminderScheduler.scheduleReminder(
            context = app,
            reminder = reminder,
            nowMs = nowMs,
            sdkInt = Build.VERSION_CODES.Q,
        )
        assertTrue(usedExactApi29)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertTrue(shadowAlarm.scheduledAlarms.last().isAllowWhileIdle)
        assertEquals(0L, shadowAlarm.scheduledAlarms.last().windowLengthMs)

        val usedExactApi30 = EventReminderScheduler.scheduleReminder(
            context = app,
            reminder = reminder,
            nowMs = nowMs,
            sdkInt = Build.VERSION_CODES.R,
        )
        assertTrue(usedExactApi30)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertTrue(shadowAlarm.scheduledAlarms.last().isAllowWhileIdle)
        assertEquals(0L, shadowAlarm.scheduledAlarms.last().windowLengthMs)
    }

    @Test
    fun exactAlarmSettingsIntentScopesToPackageAndFallsBackSafely() {
        val expectedUri = Uri.fromParts("package", app.packageName, null)

        val api35Intent = EventReminderScheduler.buildExactAlarmSettingsIntent(app)
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, api35Intent.action)
        assertEquals(expectedUri, api35Intent.data)

        val api30Intent = EventReminderScheduler.buildExactAlarmSettingsIntent(app, Build.VERSION_CODES.R)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, api30Intent.action)
        assertEquals(expectedUri, api30Intent.data)

        // When no settings activity resolves on an OEM device, openExactAlarmSettings is a safe no-op.
        assertFalse(EventReminderScheduler.openExactAlarmSettings(app))

        // When only ACTION_APPLICATION_DETAILS_SETTINGS resolves, openExactAlarmSettings falls back to it.
        val shadowPm = shadowOf(app.packageManager)
        val fallbackComponent = ComponentName("com.android.settings", "com.android.settings.AppDetails")
        val activityInfo = ActivityInfo().apply {
            packageName = fallbackComponent.packageName
            name = fallbackComponent.className
        }
        shadowPm.addOrUpdateActivity(activityInfo)
        shadowPm.addIntentFilterForActivity(
            fallbackComponent,
            IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("package")
            },
        )
        assertTrue(EventReminderScheduler.openExactAlarmSettings(app))
        val launched = shadowOf(app).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched.action)
        assertEquals(expectedUri, launched.data)
    }

    @Test
    fun bootReceiverUpgradesPendingRemindersOnExactAlarmPermissionStateChanged() {
        val nowMs = System.currentTimeMillis()
        val expired = ScheduledEventReminder(
            id = "expired_upgrade_1",
            title = "Past Concert",
            regionName = "Old Stage",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Old%20Stage/128/128/25",
            startTimeUtcMs = nowMs - 3L * 60L * 60_000L,
            endTimeUtcMs = nowMs - 2L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 3L * 60L * 60_000L - 15L * 60_000L,
        )
        val future = ScheduledEventReminder(
            id = "future_upgrade_2",
            title = "Skyline Symphony",
            regionName = "Skyline Isle",
            localX = 128,
            localY = 128,
            localZ = 30,
            slurl = "secondlife://Skyline%20Isle/128/128/30",
            startTimeUtcMs = nowMs + 4L * 60L * 60_000L,
            endTimeUtcMs = nowMs + 5L * 60L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 3L * 60L * 60_000L + 45L * 60_000L,
        )
        val _ = EventReminderStore.upsert(app, expired)

        // Schedule initially while exact alarms are denied on API 35.
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(EventReminderScheduler.canScheduleExactAlarms(app))
        assertFalse(EventReminderScheduler.scheduleReminder(app, future, nowMs = nowMs))

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertTrue(shadowAlarm.scheduledAlarms.first().isAllowWhileIdle)
        assertTrue(shadowAlarm.scheduledAlarms.first().windowLengthMs != 0L)

        // Clear recorded alarms, grant exact-alarm permission, and deliver system broadcast.
        shadowAlarm.scheduledAlarms.clear()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(EventReminderScheduler.canScheduleExactAlarms(app))

        EventReminderBootReceiver().onReceive(
            app,
            Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED),
        )

        val remaining = EventReminderStore.loadAll(app)
        assertEquals(listOf("future_upgrade_2"), remaining.map { it.id })
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertTrue(shadowAlarm.scheduledAlarms.first().isAllowWhileIdle)
        assertEquals(0L, shadowAlarm.scheduledAlarms.first().windowLengthMs)
        assertEquals(future.triggerAtUtcMs, shadowAlarm.scheduledAlarms.first().triggerAtMs)
    }

    @Test
    fun reminderNotificationPostsOnEventRemindersChannelAndRoutesTeleportNowThroughViewerUriRouter() {
        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val nowMs = System.currentTimeMillis()
        val reminder = ScheduledEventReminder(
            id = "event_777",
            title = "Midnight Concert",
            regionName = "Music Island",
            localX = 90,
            localY = 140,
            localZ = 22,
            slurl = "secondlife://Music%20Island/90/140/22",
            startTimeUtcMs = nowMs + 15L * 60_000L,
            endTimeUtcMs = nowMs + 75L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs,
        )
        val _ = EventReminderStore.upsert(app, reminder)

        val receiverIntent = Intent(app, EventReminderReceiver::class.java).apply {
            action = EventReminderReceiver.ACTION_FIRE_REMINDER
            putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
        }
        EventReminderReceiver().onReceive(app, receiverIntent)

        val nm = app.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(nm)
        assertEquals(1, shadowNm.allNotifications.size)
        val posted = shadowNm.allNotifications.first()
        assertEquals(
            BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(1),
            posted.channelId,
        )
        assertEquals(2, posted.actions.size)

        // Verify Teleport Now PendingIntent targets MainActivity with ACTION_VIEW + SLURL
        val teleportAction = posted.actions[0]
        val teleportIntent = shadowOf(teleportAction.actionIntent).savedIntent
        assertEquals(Intent.ACTION_VIEW, teleportIntent.action)
        assertEquals(MainActivity::class.java.name, teleportIntent.component?.className)
        assertEquals("secondlife://Music%20Island/90/140/22", teleportIntent.dataString)

        // Verify Snooze 10 min PendingIntent targets EventReminderReceiver with ACTION_SNOOZE_REMINDER
        val snoozeAction = posted.actions[1]
        val snoozeIntent = shadowOf(snoozeAction.actionIntent).savedIntent
        assertEquals(EventReminderReceiver.ACTION_SNOOZE_REMINDER, snoozeIntent.action)
        assertEquals(reminder.id, snoozeIntent.getStringExtra(EventReminderReceiver.EXTRA_REMINDER_ID))

        // Verify ViewerUriRouter routes the Teleport Now SLURL to onConfirmTeleport when connected
        // and onDisconnectedTeleport when logged out.
        var confirmedDest: SlurlDestination? = null
        var disconnectedDest: SlurlDestination? = null
        var connected = true
        val router = ViewerUriRouter(
            object : ViewerUriRouteTarget {
                override val isConnected: Boolean get() = connected
                override val customGrids = emptyList<app.linkpoint.core.login.Grid>()
                override fun onRecordBreadcrumb(category: String, message: String) {}
                override fun onDisconnectedTeleport(destination: SlurlDestination, resolvedGridKey: String?) {
                    disconnectedDest = destination
                }
                override fun onConfirmTeleport(destination: SlurlDestination) {
                    confirmedDest = destination
                }
                override fun onOpenWorldMap(destination: SlurlDestination) {}
                override fun onOpenProfile(agentId: UUID) {}
                override fun onOpenIm(agentId: UUID) {}
                override fun onOpenGroupProfile(groupId: UUID) {}
                override fun onOpenGroupChat(groupId: UUID) {}
                override fun onOpenParcelInfo(parcelId: UUID) {}
                override fun onConfirmChatCommand(channel: Int, message: String) {}
                override fun onOpenWebUrlCaution(url: String, host: String, sourceLabel: String?) {}
            },
        )

        val slurl = requireNotNull(teleportIntent.dataString)
        assertTrue(router.route(slurl))
        assertEquals("Music Island", confirmedDest?.region)
        assertEquals(90, confirmedDest?.x)
        assertNull(disconnectedDest)

        connected = false
        assertTrue(router.route(slurl))
        assertEquals("Music Island", disconnectedDest?.region)
        assertEquals(140, disconnectedDest?.y)
    }

    @Test
    fun collidingReminderIdsGetDistinctNumericIdsPendingIntentsAndNotifications() {
        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Confirm these two IDs collide under legacy 15-bit/14-bit hash masks.
        assertEquals("event_1000".hashCode() and 0x7FFF, "event_2331".hashCode() and 0x7FFF)
        assertEquals("event_1000".hashCode() and 0x3FFF, "event_2331".hashCode() and 0x3FFF)

        val nowMs = 1_800_000_000_000L
        val r1 = ScheduledEventReminder(
            id = "event_1000",
            title = "Event One Thousand",
            regionName = "Alpha",
            localX = 100,
            localY = 100,
            localZ = 25,
            slurl = "secondlife://Alpha/100/100/25",
            startTimeUtcMs = nowMs + 60L * 60_000L,
            endTimeUtcMs = nowMs + 120L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 45L * 60_000L,
        )
        val r2 = ScheduledEventReminder(
            id = "event_2331",
            title = "Event Two Three Three One",
            regionName = "Beta",
            localX = 120,
            localY = 120,
            localZ = 30,
            slurl = "secondlife://Beta/120/120/30",
            startTimeUtcMs = nowMs + 90L * 60_000L,
            endTimeUtcMs = nowMs + 150L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs + 75L * 60_000L,
        )

        val _ = EventReminderScheduler.scheduleReminder(app, r1, nowMs = nowMs)
        val _ = EventReminderScheduler.scheduleReminder(app, r2, nowMs = nowMs)

        val stored1 = requireNotNull(EventReminderStore.findById(app, "event_1000"))
        val stored2 = requireNotNull(EventReminderStore.findById(app, "event_2331"))
        assertTrue(stored1.numericId > 0)
        assertTrue(stored2.numericId > 0)
        assertNotEquals(stored1.numericId, stored2.numericId)
        assertNotEquals(EventReminderScheduler.alarmRequestCode(stored1), EventReminderScheduler.alarmRequestCode(stored2))
        assertNotEquals(EventReminderNotification.notificationIdFor(stored1), EventReminderNotification.notificationIdFor(stored2))

        val alarmPi1 = EventReminderScheduler.buildAlarmPendingIntent(app, stored1)
        val alarmPi2 = EventReminderScheduler.buildAlarmPendingIntent(app, stored2)
        assertEquals("linkpoint://event-reminder/event_1000", shadowOf(alarmPi1).savedIntent.dataString)
        assertEquals("linkpoint://event-reminder/event_2331", shadowOf(alarmPi2).savedIntent.dataString)

        val snoozePi1 = EventReminderNotification.buildSnoozePendingIntent(app, stored1)
        val snoozePi2 = EventReminderNotification.buildSnoozePendingIntent(app, stored2)
        assertEquals("linkpoint://event-reminder/event_1000", shadowOf(snoozePi1).savedIntent.dataString)
        assertEquals("linkpoint://event-reminder/event_2331", shadowOf(snoozePi2).savedIntent.dataString)

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)
        assertEquals(2, shadowAlarm.scheduledAlarms.size)

        assertTrue(EventReminderNotification.post(app, stored1))
        assertTrue(EventReminderNotification.post(app, stored2))
        val nm = app.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(nm)
        assertEquals(2, shadowNm.allNotifications.size)

        // Canceling event_1000 must leave event_2331's alarm, store record, and notification intact.
        EventReminderScheduler.cancelReminder(app, "event_1000")
        assertNull(EventReminderStore.findById(app, "event_1000"))
        assertNotNull(EventReminderStore.findById(app, "event_2331"))
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertEquals(1, shadowNm.allNotifications.size)
    }

    @Test
    fun legacyJsonMigrationAssignsMonotonicNumericIdsAndDefaultsRawLocation() {
        val nowMs = 1_800_000_000_000L
        val legacyArray = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("id", "event_1000")
                    put("title", "Legacy One")
                    put("regionName", "LegacySim")
                    put("localX", 128)
                    put("localY", 128)
                    put("localZ", 25)
                    put("slurl", "secondlife://LegacySim/128/128/25")
                    put("startTimeUtcMs", nowMs + 60L * 60_000L)
                    put("endTimeUtcMs", nowMs + 120L * 60_000L)
                    put("leadTimeMinutes", 15)
                    put("triggerAtUtcMs", nowMs + 45L * 60_000L)
                },
            )
            put(
                JSONObject().apply {
                    put("id", "event_2331")
                    put("title", "Legacy Two")
                    put("regionName", "LegacySim")
                    put("localX", 64)
                    put("localY", 64)
                    put("localZ", 25)
                    put("slurl", "secondlife://LegacySim/64/64/25")
                    put("startTimeUtcMs", nowMs + 90L * 60_000L)
                    put("endTimeUtcMs", nowMs + 150L * 60_000L)
                    put("leadTimeMinutes", 15)
                    put("triggerAtUtcMs", nowMs + 75L * 60_000L)
                },
            )
        }
        app.getSharedPreferences(EventReminderStore.PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(EventReminderStore.KEY_REMINDERS_JSON, legacyArray.toString())
        }

        val migrated = EventReminderStore.loadAll(app)
        assertEquals(2, migrated.size)
        assertTrue(migrated.all { it.numericId > 0 })
        assertNotEquals(migrated[0].numericId, migrated[1].numericId)
        assertTrue(migrated.all { it.rawLocation.isEmpty() && it.deliveredAtUtcMs == 0L })

        val next = EventReminderStore.upsertAndReturn(
            app,
            ScheduledEventReminder(
                id = "event_3000",
                title = "New Event",
                regionName = "NewSim",
                localX = 10,
                localY = 20,
                localZ = 30,
                slurl = "secondlife://NewSim/10/20/30",
                startTimeUtcMs = nowMs + 120L * 60_000L,
                endTimeUtcMs = nowMs + 180L * 60_000L,
                leadTimeMinutes = 15,
                triggerAtUtcMs = nowMs + 105L * 60_000L,
            ),
        )
        assertTrue(next.numericId > migrated.maxOf { it.numericId })
    }

    @Test
    fun bootRecoveryDeliversOverdueUpcomingRemindersOnceAndFallsBackToCatchUpAlarmWithoutPermission() {
        val nowMs = 1_800_000_000_000L
        val overdue = ScheduledEventReminder(
            id = "overdue_1",
            title = "Starting Soon Concert",
            regionName = "Stage Island",
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = "secondlife://Stage%20Island/128/128/25",
            startTimeUtcMs = nowMs + 10L * 60_000L,
            endTimeUtcMs = nowMs + 70L * 60_000L,
            leadTimeMinutes = 15,
            triggerAtUtcMs = nowMs - 5L * 60_000L,
        )

        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val _ = EventReminderStore.upsert(app, overdue)

        val nm = app.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(nm)

        val handledFirst = EventReminderScheduler.rescheduleAllFutureReminders(app, nowMs = nowMs)
        assertEquals(1, handledFirst)
        assertEquals(1, shadowNm.allNotifications.size)
        val afterFirst = requireNotNull(EventReminderStore.findById(app, "overdue_1"))
        assertEquals(nowMs, afterFirst.deliveredAtUtcMs)

        // Second boot recovery must not post a duplicate notification.
        val handledSecond = EventReminderScheduler.rescheduleAllFutureReminders(app, nowMs = nowMs + 10_000L)
        assertEquals(0, handledSecond)
        assertEquals(1, shadowNm.allNotifications.size)

        // Without POST_NOTIFICATIONS, boot recovery schedules an immediate catch-up alarm fallback.
        EventReminderStore.clearAllForTesting(app)
        shadowApp.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val _ = EventReminderStore.upsert(app, overdue.copy(id = "overdue_no_perm"))
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val shadowAlarm = shadowOf(alarmManager)

        val handledFallback = EventReminderScheduler.rescheduleAllFutureReminders(app, nowMs = nowMs)
        assertEquals(1, handledFallback)
        assertEquals(1, shadowAlarm.scheduledAlarms.size)
        assertEquals(nowMs + 1_000L, shadowAlarm.scheduledAlarms.first().triggerAtMs)
    }

    @Test
    fun openSimGridHostIsPreservedInManualGroupNoticeAndReminderDrafts() {
        val manualDraft = EventCalendarIntents.fromManualEvent(
            title = "OSGrid Builder Jam",
            startAt = Instant.parse("2027-04-01T18:00:00Z"),
            durationMinutes = 45L,
            where = "hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/25",
            details = "OpenSim meetup",
            id = "osgrid_1",
        )
        assertEquals("Wright Plaza", manualDraft.regionName)
        assertEquals("hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/25", manualDraft.slurl)
        assertEquals("", manualDraft.webSlurl)
        assertFalse(manualDraft.descriptionWithSlurls().contains("maps.secondlife.com"))

        val notice = GroupNotice(
            id = UUID.fromString("22222222-3333-4444-5555-666666666666"),
            groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            groupName = "OpenSim Builders",
            senderName = "Host",
            subject = "OSGrid Workshop 2027-04-02 19:00 UTC",
            body = "Join us on OSGrid at hop://grid.osgrid.org:8002/Wright%20Plaza/64/96/30!",
            timestampMs = 1_700_000_000_000L,
        )
        val noticeDraft = EventCalendarIntents.fromGroupNotice(
            notice = notice,
            defaultZone = ZoneOffset.UTC,
            now = Instant.parse("2027-04-01T00:00:00Z"),
        )
        assertEquals("Wright Plaza", noticeDraft.regionName)
        assertEquals("hop://grid.osgrid.org:8002/Wright%20Plaza/64/96/30", noticeDraft.slurl)
        assertEquals("", noticeDraft.webSlurl)

        val reminder = ScheduledEventReminder.fromDraft(manualDraft, ReminderLeadTime.MINUTES_15, nowMs = 1_700_000_000_000L)
        val restored = EventCalendarIntents.fromReminder(reminder)
        assertEquals("hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/25", restored.slurl)
        assertEquals("", restored.webSlurl)

        var resolvedGrid: String? = null
        val router = ViewerUriRouter(
            object : ViewerUriRouteTarget {
                override val isConnected: Boolean = false
                override val customGrids = emptyList<app.linkpoint.core.login.Grid>()
                override fun onRecordBreadcrumb(category: String, message: String) {}
                override fun onDisconnectedTeleport(destination: SlurlDestination, resolvedGridKey: String?) {
                    resolvedGrid = resolvedGridKey
                }
                override fun onConfirmTeleport(destination: SlurlDestination) {}
                override fun onOpenWorldMap(destination: SlurlDestination) {}
                override fun onOpenProfile(agentId: UUID) {}
                override fun onOpenIm(agentId: UUID) {}
                override fun onOpenGroupProfile(groupId: UUID) {}
                override fun onOpenGroupChat(groupId: UUID) {}
                override fun onOpenParcelInfo(parcelId: UUID) {}
                override fun onConfirmChatCommand(channel: Int, message: String) {}
                override fun onOpenWebUrlCaution(url: String, host: String, sourceLabel: String?) {}
            },
        )
        assertTrue(router.route(restored.slurl))
        assertEquals("osgrid", resolvedGrid)
    }

    @Test
    fun fromGroupNoticeExtractsInlineHttpsMapAndWorldMapLinksFromMultiWordProse() {
        val httpsMapNotice = GroupNotice(
            id = UUID.fromString("33333333-4444-5555-6666-777777777777"),
            groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            groupName = "Reef Explorers",
            senderName = "Guide",
            subject = "Dive Trip 2027-05-01 20:00 UTC",
            body = "Read notes at https://example.com/schedule then teleport via https://maps.secondlife.com/secondlife/Coral%20Reef/50/60/25.",
            timestampMs = 1_700_000_000_000L,
        )
        val mapDraft = EventCalendarIntents.fromGroupNotice(
            notice = httpsMapNotice,
            defaultZone = ZoneOffset.UTC,
            now = Instant.parse("2027-04-20T00:00:00Z"),
        )
        assertEquals("Coral Reef", mapDraft.regionName)
        assertEquals(50, mapDraft.localX)
        assertEquals(60, mapDraft.localY)
        assertEquals(25, mapDraft.localZ)
        assertEquals("secondlife://Coral%20Reef/50/60/25", mapDraft.slurl)
        assertEquals("https://maps.secondlife.com/secondlife/Coral%20Reef/50/60/25", mapDraft.webSlurl)

        val worldMapNotice = GroupNotice(
            id = UUID.fromString("44444444-5555-6666-7777-888888888888"),
            groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            groupName = "Starlight Club",
            senderName = "Host",
            subject = "Stargazing 2027-05-02 21:00 UTC",
            body = "Find us on the map at secondlife:///app/worldmap/Starlight%20Bay/10/20/30!",
            timestampMs = 1_700_000_000_000L,
        )
        val worldMapDraft = EventCalendarIntents.fromGroupNotice(
            notice = worldMapNotice,
            defaultZone = ZoneOffset.UTC,
            now = Instant.parse("2027-04-20T00:00:00Z"),
        )
        assertEquals("Starlight Bay", worldMapDraft.regionName)
        assertEquals(10, worldMapDraft.localX)
        assertEquals(20, worldMapDraft.localY)
        assertEquals(30, worldMapDraft.localZ)
    }

    @Test
    fun fromEventDirectoryInfoReturnsNullWhenDateUtcIsMissing() {
        val unknownDateInfo = EventDirectoryInfo(
            eventId = 999L,
            creator = "Host",
            name = "TBD Event",
            category = "General",
            description = "Date not yet announced",
            date = "",
            dateUtc = 0L,
            durationMinutes = 60L,
            cover = 0L,
            amount = 0L,
            simName = "Mystery Sim",
            globalX = 256.0 * 1000 + 128.0,
            globalY = 256.0 * 1000 + 128.0,
            globalZ = 25.0,
            eventFlags = 0L,
        )
        assertNull(EventCalendarIntents.fromEventDirectoryInfo(unknownDateInfo))
    }

    @Test
    fun shortDurationsBelowFifteenMinutesArePreservedDownToOneMinute() {
        val start = Instant.parse("2027-06-01T15:00:00Z")
        val fiveMinDraft = EventCalendarIntents.fromManualEvent(
            title = "Quick Standup",
            startAt = start,
            durationMinutes = 5L,
            where = "Sandbox",
            details = "5 minute sync",
            id = "short_5",
        )
        assertEquals(5L * 60_000L, fiveMinDraft.endTimeUtcMs - fiveMinDraft.startTimeUtcMs)

        val icsEvent = fiveMinDraft.toIcsEvent()
        assertEquals(5L * 60_000L, icsEvent.end.toEpochMilli() - icsEvent.start.toEpochMilli())

        val reminder = ScheduledEventReminder.fromDraft(fiveMinDraft, ReminderLeadTime.MINUTES_15, nowMs = start.toEpochMilli() - 30L * 60_000L)
        assertEquals(5L * 60_000L, reminder.endTimeUtcMs - reminder.startTimeUtcMs)

        val roundTripped = requireNotNull(ScheduledEventReminder.fromJson(reminder.toJson()))
        assertEquals(5L * 60_000L, roundTripped.endTimeUtcMs - roundTripped.startTimeUtcMs)

        val dirInfo = EventDirectoryInfo(
            eventId = 55L,
            creator = "Host",
            name = "Lightning Talk",
            category = "Education",
            description = "5 minute talk",
            date = "2027-06-01 15:00:00",
            dateUtc = start.epochSecond,
            durationMinutes = 5L,
            cover = 0L,
            amount = 0L,
            simName = "Sandbox",
            globalX = 256.0 * 1000 + 128.0,
            globalY = 256.0 * 1000 + 128.0,
            globalZ = 25.0,
            eventFlags = 0L,
        )
        val dirDraft = requireNotNull(EventCalendarIntents.fromEventDirectoryInfo(dirInfo))
        assertEquals(5L * 60_000L, dirDraft.endTimeUtcMs - dirDraft.startTimeUtcMs)

        val zeroDraft = EventCalendarIntents.fromManualEvent(
            title = "Floor Check",
            startAt = start,
            durationMinutes = 0L,
            where = "Sandbox",
            details = "",
            id = "short_1",
        )
        assertEquals(60_000L, zeroDraft.endTimeUtcMs - zeroDraft.startTimeUtcMs)
    }

    @Test
    fun rawLocationRoundTripsThroughReminderPersistenceAndFromReminder() {
        val start = Instant.parse("2027-07-01T18:00:00Z")
        val draft = EventCalendarIntents.fromManualEvent(
            title = "Discord + In-World Afterparty",
            startAt = start,
            durationMinutes = 30L,
            where = "https://example.com/club-venue",
            details = "Free-form location",
            id = "raw_loc_1",
        )
        assertEquals("", draft.regionName)
        assertEquals("https://example.com/club-venue", draft.rawLocation)

        val reminder = ScheduledEventReminder.fromDraft(draft, ReminderLeadTime.MINUTES_15, nowMs = start.toEpochMilli() - 60L * 60_000L)
        val _ = EventReminderStore.upsert(app, reminder)
        val reloaded = requireNotNull(EventReminderStore.findById(app, "raw_loc_1"))
        assertEquals("https://example.com/club-venue", reloaded.rawLocation)

        val rebuilt = EventCalendarIntents.fromReminder(reloaded)
        assertEquals("https://example.com/club-venue", rebuilt.rawLocation)
        assertEquals("https://example.com/club-venue", rebuilt.locationLabel())
    }
}
