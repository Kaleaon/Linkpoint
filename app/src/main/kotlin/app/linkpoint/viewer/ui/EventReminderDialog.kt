package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.R
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.ReminderLeadTime
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedToolPanel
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

/**
 * Shared modal dialog letting residents choose a teleport reminder lead time
 * (15 minutes, 30 minutes, or 1 hour before start) or cancel an existing reminder.
 * Displays clear inline feedback when Android 13+ notification permission is denied.
 */
@Composable
internal fun EventReminderPickerDialog(
    draft: CalendarEventDraft,
    existingReminder: ScheduledEventReminder?,
    onSelectLeadTime: (ReminderLeadTime) -> Unit,
    onCancelReminder: () -> Unit,
    onDismiss: () -> Unit,
    hasNotificationPermission: Boolean = EventReminderScheduler.hasNotificationPermission(LocalContext.current),
) {
    val localStart = formatEventLocalDateTime(draft.startTimeUtcMs)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.event_reminder_picker_title),
            subtitle = draft.title,
            onClose = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .padding(16.dp)
                .testTag("event_reminder_picker_dialog"),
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
                if (!hasNotificationPermission) {
                    Text(
                        text = stringResource(R.string.event_reminder_permission_denied_notice),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("event_reminder_permission_warning"),
                    )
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
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { onSelectLeadTime(ReminderLeadTime.MINUTES_15) },
                        variant = if (existingReminder?.leadTimeMinutes == ReminderLeadTime.MINUTES_15.minutes) {
                            ThemedButtonVariant.PRIMARY
                        } else {
                            ThemedButtonVariant.TONAL
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("event_reminder_lead_15"),
                    ) {
                        Text(stringResource(R.string.event_reminder_lead_15_min))
                    }
                    ThemedButton(
                        onClick = { onSelectLeadTime(ReminderLeadTime.MINUTES_30) },
                        variant = if (existingReminder?.leadTimeMinutes == ReminderLeadTime.MINUTES_30.minutes) {
                            ThemedButtonVariant.PRIMARY
                        } else {
                            ThemedButtonVariant.TONAL
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("event_reminder_lead_30"),
                    ) {
                        Text(stringResource(R.string.event_reminder_lead_30_min))
                    }
                    ThemedButton(
                        onClick = { onSelectLeadTime(ReminderLeadTime.HOUR_1) },
                        variant = if (existingReminder?.leadTimeMinutes == ReminderLeadTime.HOUR_1.minutes) {
                            ThemedButtonVariant.PRIMARY
                        } else {
                            ThemedButtonVariant.TONAL
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("event_reminder_lead_60"),
                    ) {
                        Text(stringResource(R.string.event_reminder_lead_1_hour))
                    }
                }
                if (existingReminder != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                }
            }
        }
    }
}
