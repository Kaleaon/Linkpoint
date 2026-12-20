package app.linkpoint.viewer.calendar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LiveUpdateNotificationSupport
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.notifications.EventReminderReceiver
import app.linkpoint.viewer.ui.components.LocaleFormatters
import java.time.ZoneId
import java.util.Locale

/** Outcome of evaluating audio & delivery policy for a firing [ScheduledEventReminder]. */
enum class EventReminderDeliveryResult {
    SUPPRESSED_DISABLED,
    SUPPRESSED_BUSY,
    FOREGROUND_CHIME,
    BACKGROUND_NOTIFICATION,
    PERMISSION_DENIED,
}

/**
 * Builds and posts local event teleport reminder notifications on
 * [BackgroundNotificationChannel.EVENT_REMINDERS].
 */
object EventReminderNotification {
    private const val NOTIFICATION_ID_BASE = 40_000
    private const val NOTIFICATION_ID_MASK = 0x3FFF
    private const val TELEPORT_REQUEST_CODE_BASE = 650_000
    private const val SNOOZE_REQUEST_CODE_BASE = 700_000

    /** Intent extra carrying the reminder's canonical grid scope so cross-grid teleports require confirmation. */
    const val EXTRA_REMINDER_GRID_SCOPE = "event_reminder_grid_scope"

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
     * with [NotificationManager], including during cold-start alarm delivery, applying the user's
     * stored tri-state tone preference (`null` = Default, [Prefs.NOTIFICATION_TONE_SILENT] = Silent,
     * or custom URI) via [AndroidBackgroundNotificationPoster.applyChannelSound].
     */
    fun ensureChannel(
        context: Context,
        resolveSound: (String?) -> Uri? = { uri -> AndroidBackgroundNotificationPoster.resolveSoundUri(context, uri) },
    ): String {
        val prefs = runCatching { Prefs(context) }.getOrNull()
        val revision = (
            runCatching {
                prefs?.notificationChannelRevision(BackgroundNotificationChannel.EVENT_REMINDERS.channelId)
            }.getOrNull() ?: 1
            ).coerceAtLeast(1)
        val storedToneUri = runCatching {
            prefs?.notificationToneUri(BackgroundNotificationChannel.EVENT_REMINDERS.channelId)
        }.getOrNull()
        val currentChannelId = BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(revision)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return currentChannelId
        val localized = LocalizedContextProvider.wrap(context)
        val existing = runCatching { nm.getNotificationChannel(currentChannelId) }.getOrNull()
        val expectedSound: Uri? = if (Prefs.isSilentNotificationTone(storedToneUri)) {
            null
        } else {
            resolveSound(storedToneUri)
        }
        val soundMismatched = existing != null && existing.sound != expectedSound
        val targetRevision = if (soundMismatched) revision + 1 else revision
        val targetChannelId = BackgroundNotificationChannel.EVENT_REMINDERS.versionedChannelId(targetRevision)
        val priorChannel = if (soundMismatched) existing else null
        val channel = NotificationChannel(
            targetChannelId,
            localized.getString(BackgroundNotificationChannel.EVENT_REMINDERS.displayNameRes),
            priorChannel?.importance ?: BackgroundNotificationChannel.EVENT_REMINDERS.importance,
        ).apply {
            description = localized.getString(BackgroundNotificationChannel.EVENT_REMINDERS.descriptionRes)
            if (priorChannel != null) {
                val shouldVibrate = priorChannel.shouldVibrate()
                enableVibration(shouldVibrate)
                val pattern = priorChannel.vibrationPattern
                if (shouldVibrate && pattern != null && pattern.isNotEmpty()) {
                    vibrationPattern = pattern.copyOf()
                }
                lightColor = priorChannel.lightColor
                enableLights(priorChannel.shouldShowLights())
                lockscreenVisibility = priorChannel.lockscreenVisibility
                setShowBadge(priorChannel.canShowBadge())
                setBypassDnd(priorChannel.canBypassDnd())
                setAllowBubbles(priorChannel.canBubble())
            } else {
                setShowBadge(BackgroundNotificationChannel.EVENT_REMINDERS.showBadge)
            }
            AndroidBackgroundNotificationPoster.applyChannelSound(
                toneUri = storedToneUri,
                setSound = { soundUri, attrs -> setSound(soundUri, attrs) },
                resolveSound = resolveSound,
                audioAttributes = AndroidBackgroundNotificationPoster::notificationAudioAttributes,
            )
        }
        nm.createNotificationChannel(channel)
        if (soundMismatched) {
            val _ = runCatching { nm.deleteNotificationChannel(currentChannelId) }
            val _ = runCatching {
                prefs?.setNotificationChannelRevision(BackgroundNotificationChannel.EVENT_REMINDERS.channelId, targetRevision)
            }
            (context.applicationContext as? LinkpointApp)?.hostOrNull?.syncNotificationChannelRevision(
                BackgroundNotificationChannel.EVENT_REMINDERS,
                targetRevision,
            )
        }
        return targetChannelId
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
            if (reminder.gridScope.isNotBlank()) {
                putExtra(EXTRA_REMINDER_GRID_SCOPE, reminder.gridScope)
            }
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
        silent: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        sdkInt: Int = Build.VERSION.SDK_INT,
        canPostPromoted: Boolean = LiveUpdateNotificationSupport.canPostPromotedNotifications(context, sdkInt),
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
        val remainingMs = reminder.startTimeUtcMs - nowMs
        val promoteLiveUpdate = sdkInt >= LiveUpdateNotificationSupport.MIN_PROMOTED_API_LEVEL &&
            canPostPromoted &&
            remainingMs > 0L

        val builder = NotificationCompat.Builder(localized, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(reminder.title)
            .setContentText(bodyText)
            .setSilent(silent)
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
        if (promoteLiveUpdate) {
            val _ = builder
                .setRequestPromotedOngoing(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(reminder.startTimeUtcMs)
                .setShowWhen(true)
                .setTimeoutAfter(remainingMs)
            LiveUpdateNotificationSupport.formatShortCriticalText(
                localized.getString(R.string.service_live_update_chip_event),
            )?.let { chipText ->
                val _ = builder.setShortCriticalText(chipText)
            }
        } else {
            val _ = builder.setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
        }
        return builder.build()
    }

    /** Posts the reminder notification if `POST_NOTIFICATIONS` is permitted. */
    fun post(
        context: Context,
        reminder: ScheduledEventReminder,
        zoneId: ZoneId = ZoneId.systemDefault(),
        silent: Boolean = false,
        allowLiveUpdatePromotion: Boolean = true,
    ): Boolean {
        if (!EventReminderScheduler.hasNotificationPermission(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val notification = buildNotification(
            context = context,
            reminder = reminder,
            zoneId = zoneId,
            silent = silent,
            canPostPromoted = allowLiveUpdatePromotion &&
                LiveUpdateNotificationSupport.canPostPromotedNotifications(context),
        )
        return try {
            nm.notify(notificationIdFor(reminder), notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * Evaluates the unified reminder audio & delivery policy for a firing [reminder]:
     * - Suppresses delivery when [isEnabled] is `false` or [isBusy] (Busy / Do Not Disturb) is `true`.
     * - When [isInForeground] is `true`, plays the foreground UI chime via [playForegroundChime]
     *   and posts a silent notification (no duplicate OS heads-up chime) if permitted.
     * - When backgrounded or cold-started, posts an audible notification on the versioned
     *   `event_reminders_v<rev>` channel with Teleport Now and Snooze actions intact.
     */
    fun deliver(
        context: Context,
        reminder: ScheduledEventReminder,
        isEnabled: Boolean,
        isBusy: Boolean,
        isInForeground: Boolean,
        playForegroundChime: () -> Unit = {},
        zoneId: ZoneId = ZoneId.systemDefault(),
        allowLiveUpdatePromotion: Boolean = true,
    ): EventReminderDeliveryResult {
        if (!isEnabled) return EventReminderDeliveryResult.SUPPRESSED_DISABLED
        if (isBusy) return EventReminderDeliveryResult.SUPPRESSED_BUSY
        if (isInForeground) {
            playForegroundChime()
            val _ = post(
                context = context,
                reminder = reminder,
                zoneId = zoneId,
                silent = true,
                allowLiveUpdatePromotion = allowLiveUpdatePromotion,
            )
            return EventReminderDeliveryResult.FOREGROUND_CHIME
        }
        return if (
            post(
                context = context,
                reminder = reminder,
                zoneId = zoneId,
                silent = false,
                allowLiveUpdatePromotion = allowLiveUpdatePromotion,
            )
        ) {
            EventReminderDeliveryResult.BACKGROUND_NOTIFICATION
        } else {
            EventReminderDeliveryResult.PERMISSION_DENIED
        }
    }

    /** Cancels any active notification for [reminderId]. */
    fun cancel(context: Context, reminderId: String, numericId: Int = 0) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val _ = runCatching { nm.cancel(notificationIdFor(reminderId, numericId)) }
    }
}
