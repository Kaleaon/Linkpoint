package app.linkpoint.viewer.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.linkpoint.viewer.calendar.EventReminderNotification
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ReminderLeadTime
import app.linkpoint.viewer.calendar.ScheduledEventReminder

/**
 * Non-exported broadcast receiver that delivers scheduled event teleport reminder alerts
 * and handles inline **Snooze 10 min** notification actions.
 */
class EventReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID)?.trim().orEmpty()
        if (reminderId.isEmpty()) return

        when (intent.action) {
            ACTION_FIRE_REMINDER -> {
                val persisted = EventReminderStore.findById(context, reminderId)
                val reminder = persisted ?: buildFallbackReminder(intent, reminderId) ?: return
                val posted = EventReminderNotification.post(context, reminder)
                if (posted && persisted != null) {
                    val _ = EventReminderStore.markDelivered(context, reminderId)
                }
            }

            ACTION_SNOOZE_REMINDER -> {
                val _ = EventReminderScheduler.snoozeReminder(
                    context = context,
                    reminderId = reminderId,
                    snoozeMinutes = EventReminderScheduler.SNOOZE_DURATION_MINUTES,
                )
            }
        }
    }

    private fun buildFallbackReminder(intent: Intent, reminderId: String): ScheduledEventReminder? {
        val title = intent.getStringExtra(EXTRA_EVENT_TITLE)?.trim().orEmpty()
        val startMs = intent.getLongExtra(EXTRA_START_TIME_UTC_MS, 0L)
        if (title.isEmpty() || startMs <= 0L) return null
        return ScheduledEventReminder(
            id = reminderId,
            title = title,
            regionName = intent.getStringExtra(EXTRA_REGION_NAME).orEmpty(),
            localX = 128,
            localY = 128,
            localZ = 25,
            slurl = intent.getStringExtra(EXTRA_SLURL).orEmpty(),
            startTimeUtcMs = startMs,
            endTimeUtcMs = startMs + 60L * 60_000L,
            leadTimeMinutes = ReminderLeadTime.MINUTES_15.minutes,
            triggerAtUtcMs = System.currentTimeMillis(),
        )
    }

    companion object {
        const val ACTION_FIRE_REMINDER = "app.linkpoint.viewer.action.FIRE_EVENT_REMINDER"
        const val ACTION_SNOOZE_REMINDER = "app.linkpoint.viewer.action.SNOOZE_EVENT_REMINDER"

        const val EXTRA_REMINDER_ID = "event_reminder_id"
        const val EXTRA_EVENT_TITLE = "event_reminder_title"
        const val EXTRA_REGION_NAME = "event_reminder_region"
        const val EXTRA_SLURL = "event_reminder_slurl"
        const val EXTRA_START_TIME_UTC_MS = "event_reminder_start_utc_ms"
    }
}
