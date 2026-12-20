package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.viewer.R
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.ReminderLeadTime
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Formats a UTC epoch timestamp as a localized date & time string in [zoneId]. */
internal fun formatEventLocalDateTime(
    epochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(zoneId)
    .format(Instant.ofEpochMilli(epochMs))

/**
 * Formats a concise relative countdown label for an upcoming event reminder.
 * Returns localized labels for days/hours/minutes remaining, starting soon, or in progress.
 */
@Composable
internal fun formatReminderCountdownLabel(
    startTimeUtcMs: Long,
    nowMs: Long = System.currentTimeMillis(),
): String {
    val diffMs = startTimeUtcMs - nowMs
    if (diffMs <= 0L) {
        return stringResource(R.string.event_reminder_countdown_in_progress)
    }
    val totalMinutes = (diffMs / 60_000L).toInt()
    if (totalMinutes < 1) {
        return stringResource(R.string.event_reminder_countdown_starting_soon)
    }
    val days = totalMinutes / (24 * 60)
    val hours = (totalMinutes % (24 * 60)) / 60
    val minutes = totalMinutes % 60
    return when {
        days > 0 -> stringResource(R.string.event_reminder_countdown_days_hours, days, hours)
        hours > 0 && minutes > 0 -> stringResource(R.string.event_reminder_countdown_hours_minutes, hours, minutes)
        hours > 0 -> stringResource(R.string.event_reminder_countdown_hours, hours)
        else -> stringResource(R.string.event_reminder_countdown_minutes, minutes)
    }
}

/** Resolved host-screen feedback after scheduling an event teleport reminder. */
internal data class ReminderScheduleFeedback(
    val message: String,
    val isError: Boolean,
    val showExactAlarmSettingsAction: Boolean,
)

/**
 * Selects distinct host-screen feedback for exact scheduling, approximate scheduling,
 * and denied notification permission.
 */
internal fun resolveReminderScheduleFeedback(
    usedExactAlarm: Boolean,
    hasNotificationPermission: Boolean,
    exactScheduledMessage: String,
    approximateScheduledMessage: String,
    permissionDeniedMessage: String,
): ReminderScheduleFeedback = when {
    !hasNotificationPermission -> ReminderScheduleFeedback(
        message = permissionDeniedMessage,
        isError = true,
        showExactAlarmSettingsAction = false,
    )

    usedExactAlarm -> ReminderScheduleFeedback(
        message = exactScheduledMessage,
        isError = false,
        showExactAlarmSettingsAction = false,
    )

    else -> ReminderScheduleFeedback(
        message = approximateScheduledMessage,
        isError = false,
        showExactAlarmSettingsAction = true,
    )
}

/**
 * Shared modal dialog letting residents choose a teleport reminder lead time
 * (15 minutes, 30 minutes, or 1 hour before start) or cancel an existing reminder.
 * Displays clear inline feedback when Android 13+ notification permission or Android 12+
 * exact-alarm permission is denied, and refreshes permission state on resume.
 */
@Composable
internal fun EventReminderPickerDialog(
    draft: CalendarEventDraft,
    existingReminder: ScheduledEventReminder?,
    onSelectLeadTime: (ReminderLeadTime) -> Unit,
    onCancelReminder: () -> Unit,
    onDismiss: () -> Unit,
    hasNotificationPermission: Boolean? = null,
    canScheduleExactAlarms: Boolean? = null,
    onOpenExactAlarmSettings: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var liveHasNotificationPermission by remember(ctx) {
        mutableStateOf(EventReminderScheduler.hasNotificationPermission(ctx))
    }
    var liveCanScheduleExactAlarms by remember(ctx) {
        mutableStateOf(EventReminderScheduler.canScheduleExactAlarms(ctx))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, ctx) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                liveHasNotificationPermission = EventReminderScheduler.hasNotificationPermission(ctx)
                liveCanScheduleExactAlarms = EventReminderScheduler.canScheduleExactAlarms(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val effectiveHasNotificationPermission = hasNotificationPermission ?: liveHasNotificationPermission
    val effectiveCanScheduleExactAlarms = canScheduleExactAlarms ?: liveCanScheduleExactAlarms
    val openSettingsAction = onOpenExactAlarmSettings ?: {
        val _ = EventReminderScheduler.openExactAlarmSettings(ctx)
    }

    val localStart = formatEventLocalDateTime(draft.startTimeUtcMs)
    ThemedDialog(
        title = stringResource(R.string.event_reminder_picker_title),
        subtitle = draft.title,
        onDismissRequest = onDismiss,
        maxWidth = 480.dp,
        scrollableBody = true,
        modifier = Modifier.testTag("event_reminder_picker_dialog"),
        dismissButton = if (existingReminder != null) {
            {
                ThemedButton(
                    onClick = onCancelReminder,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("event_reminder_cancel_existing"),
                ) {
                    Text(stringResource(R.string.event_reminder_cancel_action))
                }
            }
        } else {
            null
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.event_reminder_starts_at, localStart),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val location = draft.locationLabel()
            if (location.isNotBlank()) {
                Text(
                    text = location,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!effectiveHasNotificationPermission) {
                Text(
                    text = stringResource(R.string.event_reminder_permission_denied_notice),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("event_reminder_permission_warning"),
                )
            }
            if (!effectiveCanScheduleExactAlarms) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.event_reminder_exact_alarm_denied_notice),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.testTag("event_reminder_exact_alarm_warning"),
                    )
                    ThemedButton(
                        onClick = openSettingsAction,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("event_reminder_exact_alarm_settings_button"),
                    ) {
                        Text(stringResource(R.string.event_reminder_exact_alarm_settings_action))
                    }
                }
            }
            if (existingReminder != null) {
                Text(
                    text = stringResource(
                        R.string.event_reminder_existing_lead_time,
                        existingReminder.leadTimeMinutes,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = stringResource(R.string.event_reminder_choose_lead_time),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag("event_reminder_lead_time_group"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ThemedRadioRow(
                    title = stringResource(R.string.event_reminder_lead_15_min),
                    selected = existingReminder?.leadTimeMinutes == ReminderLeadTime.MINUTES_15.minutes,
                    onClick = { onSelectLeadTime(ReminderLeadTime.MINUTES_15) },
                    modifier = Modifier.testTag("event_reminder_lead_15"),
                )
                ThemedRadioRow(
                    title = stringResource(R.string.event_reminder_lead_30_min),
                    selected = existingReminder?.leadTimeMinutes == ReminderLeadTime.MINUTES_30.minutes,
                    onClick = { onSelectLeadTime(ReminderLeadTime.MINUTES_30) },
                    modifier = Modifier.testTag("event_reminder_lead_30"),
                )
                ThemedRadioRow(
                    title = stringResource(R.string.event_reminder_lead_1_hour),
                    selected = existingReminder?.leadTimeMinutes == ReminderLeadTime.HOUR_1.minutes,
                    onClick = { onSelectLeadTime(ReminderLeadTime.HOUR_1) },
                    modifier = Modifier.testTag("event_reminder_lead_60"),
                )
            }
        }
    }
}
