package app.linkpoint.viewer.notifications

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.linkpoint.viewer.calendar.EventReminderScheduler

/**
 * Reschedules persisted future event teleport reminders and prunes expired reminders
 * after device reboot (`BOOT_COMPLETED`), app package update (`MY_PACKAGE_REPLACED`),
 * or Android 12+ exact-alarm permission changes (`SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`).
 */
class EventReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val shouldReschedule =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
                    )
        if (shouldReschedule) {
            val _ = EventReminderScheduler.rescheduleAllFutureReminders(context)
        }
    }
}
