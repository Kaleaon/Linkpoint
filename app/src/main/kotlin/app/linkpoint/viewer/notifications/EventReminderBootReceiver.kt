package app.linkpoint.viewer.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.linkpoint.viewer.calendar.EventReminderScheduler

/**
 * Reschedules persisted future event teleport reminders and prunes expired reminders
 * after device reboot (`BOOT_COMPLETED`) or app package update (`MY_PACKAGE_REPLACED`).
 */
class EventReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val _ = EventReminderScheduler.rescheduleAllFutureReminders(context)
        }
    }
}
