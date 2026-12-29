package app.linkpoint.viewer.ui

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkService
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseLocalTlsPolicy
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridService
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.EventCalendarIntents
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.PreviewCardChrome
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.math.roundToInt

internal data class CalendarFormValidation(
    val titleError: UiText? = null,
    val startError: UiText? = null,
    val minutesError: UiText? = null,
    val startAt: java.time.Instant? = null,
    val durationMinutes: Long? = null,
) {
    val isValid: Boolean
        get() =
            titleError == null && startError == null && minutesError == null &&
                startAt != null && durationMinutes != null
}

internal fun validateCalendarForm(
    title: String,
    start: String,
    minutes: String,
    zoneId: ZoneId = ZoneId.systemDefault(),
): CalendarFormValidation {
    val titleError = if (title.isBlank()) UiText.StringResource(R.string.social_calendar_error_title_required) else null
    var startError: UiText? = null
    val startAt =
        if (start.isBlank()) {
            startError = UiText.StringResource(R.string.social_calendar_error_start_format)
            null
        } else {
            try {
                LocalDateTime.parse(start.trim().replace(' ', 'T')).atZone(zoneId).toInstant()
            } catch (_: DateTimeParseException) {
                startError = UiText.StringResource(R.string.social_calendar_error_start_format)
                null
            }
        }
    val duration = minutes.toLongOrNull()?.takeIf { it > 0 }
    val minutesError = if (duration == null) UiText.StringResource(R.string.social_calendar_error_minutes_required) else null
    return CalendarFormValidation(
        titleError = titleError,
        startError = startError,
        minutesError = minutesError,
        startAt = startAt,
        durationMinutes = duration,
    )
}

@Composable
internal fun CalendarScreen(
    host: ViewerHost? = null,
    clock: () -> Long = System::currentTimeMillis,
) {
    val ctx = LocalContext.current
    val activeGridScope by remember(host, ctx) {
        host?.activeGridCacheKey
            ?: kotlinx.coroutines.flow.MutableStateFlow(app.linkpoint.viewer.data.Prefs(ctx).activeGridCacheKey)
    }.collectAsState()
    var nowMs by remember(clock) { mutableLongStateOf(clock()) }
    val reminders by remember(ctx, activeGridScope) {
        EventReminderStore.observe(ctx, gridScope = activeGridScope, nowMs = nowMs)
    }.collectAsState()
    var pendingCrossGridReminder by remember { mutableStateOf<ScheduledEventReminder?>(null) }
    LaunchedEffect(ctx, clock) {
        while (true) {
            delay(60_000L)
            val updatedNow = clock()
            nowMs = updatedNow
            val _ = EventReminderStore.pruneExpired(ctx, updatedNow)
        }
    }
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    var title by remember { mutableStateOf("") }
    var where by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("60") }
    var titleError by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var minutesError by remember { mutableStateOf<String?>(null) }
    var statusFeedback by remember { mutableStateOf<String?>(null) }
    var showExactAlarmSettingsAction by remember { mutableStateOf(false) }
    var reminderDraft by remember { mutableStateOf<CalendarEventDraft?>(null) }
    val reminderScheduledLabel = stringResource(R.string.event_reminder_scheduled_feedback)
    val reminderApproximateLabel = stringResource(R.string.event_reminder_scheduled_approximate_feedback)
    val reminderCanceledLabel = stringResource(R.string.event_reminder_canceled_feedback)
    val reminderPermissionDeniedLabel = stringResource(R.string.event_reminder_permission_denied_notice)
    var isExporting by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }

    fun validateAndBuildDraft(): CalendarEventDraft? {
        val validation = validateCalendarForm(title = title, start = start, minutes = minutes)
        titleError = validation.titleError?.asString(ctx)
        startError = validation.startError?.asString(ctx)
        minutesError = validation.minutesError?.asString(ctx)
        exportError = null
        val startAt = validation.startAt
        val len = validation.durationMinutes
        if (!validation.isValid || startAt == null || len == null) return null
        return EventCalendarIntents.fromManualEvent(
            title = title,
            startAt = startAt,
            durationMinutes = len,
            where = where,
            details = details,
            gridScope = activeGridScope,
        )
    }

    ResponsiveScreenContainer(
        modifier = Modifier.fillMaxSize(),
        contentModifier = Modifier.testTag("calendar_screen_content"),
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(density.cardPadding),
        ) {
            ThemedSectionTitle(
                title = stringResource(R.string.event_planner_upcoming_title),
            )
            if (reminders.isEmpty()) {
                ThemedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_upcoming_empty"),
                ) {
                    Text(
                        text = stringResource(R.string.event_planner_upcoming_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calendar_upcoming_events_section"),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    reminders.forEach { reminder ->
                        UpcomingReminderCard(
                            reminder = reminder,
                            nowMs = nowMs,
                            onTeleportNow = {
                                if (reminder.slurl.isNotBlank()) {
                                    if (host != null) {
                                        val _ = host.handleReminderSlurl(reminder.slurl, reminder.gridScope)
                                    } else if (
                                        reminder.gridScope.isNotBlank() &&
                                        !reminder.gridScope.equals(activeGridScope, ignoreCase = true)
                                    ) {
                                        pendingCrossGridReminder = reminder
                                    } else {
                                        val viewIntent = Intent(
                                            Intent.ACTION_VIEW,
                                            reminder.slurl.toUri(),
                                            ctx,
                                            app.linkpoint.viewer.MainActivity::class.java,
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
                                            if (reminder.gridScope.isNotBlank()) {
                                                putExtra(
                                                    app.linkpoint.viewer.calendar.EventReminderNotification.EXTRA_REMINDER_GRID_SCOPE,
                                                    reminder.gridScope,
                                                )
                                            }
                                        }
                                        val _ = runCatching { ctx.startActivity(viewIntent) }
                                    }
                                }
                            },
                            onSaveToCalendar = {
                                val draft = EventCalendarIntents.fromReminder(reminder)
                                scope.launch {
                                    val _ = EventCalendarIntents.openNativeCalendarOrFallbackIcs(ctx, draft)
                                }
                            },
                            onCancel = {
                                EventReminderScheduler.cancelReminder(ctx, reminder.id)
                                statusFeedback = reminderCanceledLabel
                                showExactAlarmSettingsAction = false
                            },
                        )
                    }
                }
            }

            statusFeedback?.let { feedback ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = feedback,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("calendar_status_feedback"),
                    )
                    if (showExactAlarmSettingsAction) {
                        ThemedButton(
                            onClick = { val _ = EventReminderScheduler.openExactAlarmSettings(ctx) },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("calendar_exact_alarm_settings_button"),
                        ) {
                            Text(stringResource(R.string.event_reminder_exact_alarm_settings_action))
                        }
                    }
                }
            }

            HorizontalDivider()
            ThemedSectionTitle(
                title = stringResource(R.string.event_planner_manual_form_title),
            )
            Text(stringResource(R.string.shell_more_turn_an_event_you_read), style = MaterialTheme.typography.bodyMedium)
            ThemedTextField(
                value = title,
                onValueChange = {
                    title = it
                    titleError = null
                },
                label = { Text(stringResource(R.string.shell_more_title)) },
                isError = titleError != null,
                supportingText = titleError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(titleError)
                    .testTag("calendar_title_input"),
            )
            ThemedTextField(
                value = start,
                onValueChange = {
                    start = it
                    startError = null
                },
                label = { Text(stringResource(R.string.shell_more_start_local_e_g_2026)) },
                isError = startError != null,
                supportingText = startError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(startError)
                    .testTag("calendar_start_input"),
            )
            ThemedTextField(
                value = minutes,
                onValueChange = {
                    minutes = it.filter(Char::isDigit).take(4)
                    minutesError = null
                },
                label = { Text(stringResource(R.string.shell_more_length_in_minutes)) },
                isError = minutesError != null,
                supportingText = minutesError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(minutesError)
                    .testTag("calendar_minutes_input"),
            )
            ThemedTextField(where, {
                where = it
            }, label = {
                Text(stringResource(R.string.shell_more_where_region_slurl))
            }, singleLine = true, modifier = Modifier.fillMaxWidth())
            ThemedTextField(details, {
                details = it
            }, label = { Text(stringResource(R.string.shell_bug_report_details)) }, modifier = Modifier.fillMaxWidth())

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        val draft = validateAndBuildDraft() ?: return@ThemedButton
                        scope.launch {
                            val _ = EventCalendarIntents.openNativeCalendarOrFallbackIcs(ctx, draft)
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_save_native_button"),
                ) {
                    Text(stringResource(R.string.event_action_save_to_calendar))
                }
                ThemedButton(
                    onClick = {
                        val draft = validateAndBuildDraft() ?: return@ThemedButton
                        reminderDraft = draft
                    },
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_remind_me_button"),
                ) {
                    Text(stringResource(R.string.event_action_remind_me))
                }
                ThemedButton(
                    enabled = !isExporting,
                    onClick = {
                        if (isExporting) return@ThemedButton
                        val draft = validateAndBuildDraft() ?: return@ThemedButton
                        val ics = Ics.build(draft.toIcsEvent(reminders = listOf(15)))
                        val fileName = Ics.fileName(draft.title)
                        isExporting = true
                        scope.launch {
                            try {
                                val result = shareCalendarIcs(ctx, fileName, ics)
                                val _ =
                                    result.onFailure {
                                        val msg = ctx.getString(R.string.event_error_share_failed)
                                        exportError = msg
                                        hostSnack?.showSnackbar(msg)
                                    }
                            } finally {
                                isExporting = false
                            }
                        }
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_export_ics_button"),
                ) {
                    Text(stringResource(R.string.shell_more_create_and_share_ics))
                }
            }
            exportError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.linkpointAssertiveAlert().testTag("calendar_export_error"),
                )
            }
        }
    }

    reminderDraft?.let { draft ->
        val existing = reminders.firstOrNull { it.id == draft.id }
        EventReminderPickerDialog(
            draft = draft,
            existingReminder = existing,
            onSelectLeadTime = { lead ->
                val reminder = ScheduledEventReminder.fromDraft(draft, lead)
                val usedExact = EventReminderScheduler.scheduleReminder(ctx, reminder)
                val feedback = resolveReminderScheduleFeedback(
                    usedExactAlarm = usedExact,
                    hasNotificationPermission = EventReminderScheduler.hasNotificationPermission(ctx),
                    exactScheduledMessage = reminderScheduledLabel,
                    approximateScheduledMessage = reminderApproximateLabel,
                    permissionDeniedMessage = reminderPermissionDeniedLabel,
                )
                statusFeedback = feedback.message
                showExactAlarmSettingsAction = feedback.showExactAlarmSettingsAction
                reminderDraft = null
            },
            onCancelReminder = {
                EventReminderScheduler.cancelReminder(ctx, draft.id)
                statusFeedback = reminderCanceledLabel
                showExactAlarmSettingsAction = false
                reminderDraft = null
            },
            onDismiss = { reminderDraft = null },
        )
    }

    pendingCrossGridReminder?.let { mismatch ->
        ThemedDialog(
            title = stringResource(R.string.event_reminder_cross_grid_title),
            accentColor = MaterialTheme.colorScheme.error,
            onDismissRequest = { pendingCrossGridReminder = null },
            modifier = Modifier.testTag("calendar_cross_grid_teleport_dialog"),
            dismissButton = {
                ThemedButton(
                    onClick = { pendingCrossGridReminder = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_login_cancel))
                }
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        pendingCrossGridReminder = null
                        val viewIntent = Intent(
                            Intent.ACTION_VIEW,
                            mismatch.slurl.toUri(),
                            ctx,
                            app.linkpoint.viewer.MainActivity::class.java,
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        val _ = runCatching { ctx.startActivity(viewIntent) }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.event_reminder_cross_grid_confirm))
                }
            },
        ) {
            Text(
                text = stringResource(
                    R.string.event_reminder_cross_grid_body,
                    mismatch.gridScope,
                    activeGridScope,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun UpcomingReminderCard(
    reminder: ScheduledEventReminder,
    nowMs: Long,
    onTeleportNow: () -> Unit,
    onSaveToCalendar: () -> Unit,
    onCancel: () -> Unit,
) {
    val localStart = formatEventLocalDateTime(reminder.startTimeUtcMs)
    val countdown = formatReminderCountdownLabel(reminder.startTimeUtcMs, nowMs = nowMs)
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("calendar_reminder_card_${reminder.id}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = reminder.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = countdown,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("calendar_reminder_countdown_${reminder.id}"),
                )
            }
            Text(
                text = stringResource(
                    R.string.event_planner_reminder_meta,
                    localStart,
                    reminder.leadTimeMinutes,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val locationLabel = when {
                reminder.regionName.isNotBlank() ->
                    "${reminder.regionName} (${reminder.localX}, ${reminder.localY}, ${reminder.localZ})"

                reminder.rawLocation.isNotBlank() -> reminder.rawLocation.trim()

                else -> ""
            }
            if (locationLabel.isNotBlank()) {
                Text(
                    text = locationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("calendar_reminder_location_${reminder.id}"),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onTeleportNow,
                    enabled = reminder.slurl.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_reminder_teleport_${reminder.id}"),
                ) {
                    Text(stringResource(R.string.event_reminder_action_teleport_now))
                }
                ThemedButton(
                    onClick = onSaveToCalendar,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_reminder_calendar_${reminder.id}"),
                ) {
                    Text(stringResource(R.string.event_action_save_to_calendar))
                }
                ThemedButton(
                    onClick = onCancel,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("calendar_reminder_cancel_${reminder.id}"),
                ) {
                    Text(stringResource(R.string.event_reminder_cancel_short))
                }
            }
        }
    }
}

internal fun buildCalendarShareIntent(
    ctx: Context,
    uri: Uri,
    chooserTitle: CharSequence = ctx.getString(R.string.social_calendar_save_event_chooser_title),
    addNewTaskFlag: Boolean = ctx !is Activity,
): Intent {
    val sendIntent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/calendar"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(ctx.contentResolver, chooserTitle, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    return Intent.createChooser(sendIntent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (addNewTaskFlag) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

private fun uniqueCalendarIcsFileName(name: String): String {
    val withoutExt =
        if (name.endsWith(".ics", ignoreCase = true)) {
            name.dropLast(4)
        } else {
            name
        }
    val stem =
        withoutExt
            .replace(Regex("[^A-Za-z0-9._-]+"), "-")
            .trim('-', '.')
            .take(40)
            .ifEmpty { "notice" }
    return "$stem-${UUID.randomUUID()}.ics"
}

internal suspend fun shareCalendarIcs(
    ctx: Context,
    name: String,
    ics: String,
): Result<Unit> {
    val uriResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(ctx.cacheDir, "shared").apply { val _ = mkdirs() }
                val _ = app.linkpoint.viewer.diagnostics.AutoBugReporter.sweepExpiredSharedExports(dir)
                val file = File(dir, uniqueCalendarIcsFileName(name)).apply { writeText(ics) }
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            }
        }
    val uri =
        uriResult.getOrElse { error ->
            if (error is CancellationException) throw error
            return Result.failure(error)
        }
    val chooser = buildCalendarShareIntent(ctx = ctx, uri = uri)
    return runCatching {
        ctx.startActivity(chooser)
    }.onFailure { error ->
        if (error is CancellationException) throw error
    }
}
