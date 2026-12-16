package app.linkpoint.viewer.calendar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.notifications.EventReminderReceiver
import app.linkpoint.viewer.ui.components.LocaleFormatters
import java.time.ZoneId
import java.util.Locale

/**
 * Builds and posts local event teleport reminder notifications on
 * [BackgroundNotificationChannel.EVENT_REMINDERS].
 */
object EventReminderNotification {
    private const val NOTIFICATION_ID_BASE = 40_000
    private const val NOTIFICATION_ID_MASK = 0x3FFF
    private const val TELEPORT_REQUEST_CODE_BASE = 650_000
    private const val SNOOZE_REQUEST_CODE_BASE = 700_000

    fun notificationIdFor(reminder: ScheduledEventReminder): Int = notificationIdFor(reminder.id, reminder.numericId)

    fun notificationIdFor(reminderId: String, numericId: Int = 0): Int = if (numericId > 0) {
        NOTIFICATION_ID_BASE + numericId
    } else {
        NOTIFICATION_ID_BASE + (reminderId.hashCode() and NOTIFICATION_ID_MASK)
    }

    private fun teleportRequestCode(reminder: ScheduledEventReminder): Int = if (reminder.numericId > 0) {
        TELEPORT_REQUEST_CODE_BASE + reminder.numericId
    } else {
        TELEPORT_REQUEST_CODE_BASE + (reminder.id.hashCode() and NOTIFICATION_ID_MASK)
    }

    private fun snoozeRequestCode(reminder: ScheduledEventReminder): Int = if (reminder.numericId > 0) {
        SNOOZE_REQUEST_CODE_BASE + reminder.numericId
    } else {
        SNOOZE_REQUEST_CODE_BASE + (reminder.id.hashCode() and NOTIFICATION_ID_MASK)
    }

    /**
     * Ensures the versioned [BackgroundNotificationChannel.EVENT_REMINDERS] channel is registered
     * with [NotificationManager], including during cold-start alarm delivery.
     */
    fun ensureChannel(context: Context): String {
        val revision = runCatching {
            Prefs(context).notificationChannelRevision(BackgroundNotificationChannel.EVENT_REMINDERS.channelId)
        }.getOrDefault(1)
        val channelId = BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(revision)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return channelId
        val localized = LocalizedContextProvider.wrap(context)
        val channel = NotificationChannel(
            channelId,
            localized.getString(BackgroundNotificationChannel.EVENT_REMINDERS.displayNameRes),
            BackgroundNotificationChannel.EVENT_REMINDERS.importance,
        ).apply {
            description = localized.getString(BackgroundNotificationChannel.EVENT_REMINDERS.descriptionRes)
            setShowBadge(BackgroundNotificationChannel.EVENT_REMINDERS.showBadge)
        }
        nm.createNotificationChannel(channel)
        return channelId
    }

    /**
     * Builds the `ACTION_VIEW` SLURL [PendingIntent] targeting [MainActivity] so tapping
     * **Teleport Now** routes through [app.linkpoint.viewer.ViewerUriRouter] for both connected
     * teleport confirmation and disconnected cold-start login.
     */
    fun buildTeleportNowPendingIntent(
        context: Context,
        reminder: ScheduledEventReminder,
    ): PendingIntent {
        val intent = if (reminder.slurl.isNotBlank()) {
            Intent(Intent.ACTION_VIEW, reminder.slurl.toUri(), context, MainActivity::class.java)
        } else {
            Intent(context, MainActivity::class.java).apply {
                data = EventReminderScheduler.reminderIntentUri(reminder.id)
            }
        }.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        return PendingIntent.getActivity(
            context,
            teleportRequestCode(reminder),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Builds the broadcast [PendingIntent] for the **Snooze 10 min** notification action. */
    fun buildSnoozePendingIntent(
        context: Context,
        reminder: ScheduledEventReminder,
    ): PendingIntent {
        val intent = Intent(context, EventReminderReceiver::class.java).apply {
            action = EventReminderReceiver.ACTION_SNOOZE_REMINDER
            data = EventReminderScheduler.reminderIntentUri(reminder.id)
            putExtra(EventReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
        }
        return PendingIntent.getBroadcast(
            context,
            snoozeRequestCode(reminder),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Builds the [Notification] for a firing [ScheduledEventReminder]. */
    fun buildNotification(
        context: Context,
        reminder: ScheduledEventReminder,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Notification {
        val channelId = ensureChannel(context)
        val localized = LocalizedContextProvider.wrap(context)
        val locales = localized.resources.configuration.locales
        val locale = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        val startTimeFormatted = LocaleFormatters.formatLocalizedShortTime(
            timestampMs = reminder.startTimeUtcMs,
            zoneId = zoneId,
            locale = locale,
        )
        val regionLabel = reminder.regionName.ifBlank {
            localized.getString(R.string.event_reminder_unknown_region)
        }
        val bodyText = localized.getString(
            R.string.event_reminder_notification_body,
            startTimeFormatted,
            regionLabel,
        )
        val teleportPi = buildTeleportNowPendingIntent(context, reminder)
        val snoozePi = buildSnoozePendingIntent(context, reminder)

        return NotificationCompat.Builder(localized, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(reminder.title)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(teleportPi)
            .addAction(
                android.R.drawable.ic_menu_directions,
                localized.getString(R.string.event_reminder_action_teleport_now),
                teleportPi,
            )
            .addAction(
                android.R.drawable.ic_menu_recent_history,
                localized.getString(R.string.event_reminder_action_snooze_10_min),
                snoozePi,
            )
            .build()
    }

    /** Posts the reminder notification if `POST_NOTIFICATIONS` is permitted. */
    fun post(
        context: Context,
        reminder: ScheduledEventReminder,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (!EventReminderScheduler.hasNotificationPermission(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val notification = buildNotification(context, reminder, zoneId)
        return try {
            nm.notify(notificationIdFor(reminder), notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /** Cancels any active notification for [reminderId]. */
    fun cancel(context: Context, reminderId: String, numericId: Int = 0) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val _ = runCatching { nm.cancel(notificationIdFor(reminderId, numericId)) }
    }
}
