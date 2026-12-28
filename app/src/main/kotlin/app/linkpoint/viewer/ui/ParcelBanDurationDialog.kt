package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import java.util.UUID

internal const val PARCEL_BAN_MIN_HOURS = 1
internal const val PARCEL_BAN_MAX_HOURS = 8766
internal const val PARCEL_BAN_DEFAULT_TEMPORARY_HOURS = 24
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L

enum class ParcelBanDurationMode {
    ALWAYS,
    TEMPORARY,
}

data class PendingParcelBanTarget(
    val agentId: UUID,
    val displayName: String,
    val entryName: String = displayName,
    val clearManualInputs: Boolean = false,
)

private data class ParcelBanDurationPreset(
    val hours: Int,
    val labelResId: Int,
    val testTag: String,
)

private val PARCEL_BAN_DURATION_PRESETS = listOf(
    ParcelBanDurationPreset(
        hours = 1,
        labelResId = R.string.settings_parcel_admin_ban_duration_preset_1h,
        testTag = "parcel_ban_duration_preset_1h",
    ),
    ParcelBanDurationPreset(
        hours = 24,
        labelResId = R.string.settings_parcel_admin_ban_duration_preset_24h,
        testTag = "parcel_ban_duration_preset_24h",
    ),
    ParcelBanDurationPreset(
        hours = 168,
        labelResId = R.string.settings_parcel_admin_ban_duration_preset_7d,
        testTag = "parcel_ban_duration_preset_7d",
    ),
)

/**
 * Parses temporary ban duration hours from user input, accepting whole numbers in
 * [PARCEL_BAN_MIN_HOURS]..[PARCEL_BAN_MAX_HOURS] and rejecting blank or out-of-range inputs.
 */
fun parseParcelBanHours(rawText: String): Int? {
    val parsed = rawText.trim().toIntOrNull() ?: return null
    return parsed.takeIf { it in PARCEL_BAN_MIN_HOURS..PARCEL_BAN_MAX_HOURS }
}

/**
 * Computes the `ParcelAccessEntry.time` Unix epoch seconds value matching Official Second Life
 * Viewer and Firestorm `LLFloaterBanDuration::onClickBan`: `0` for permanent bans, or
 * `(nowEpochSeconds + hours * 3600).toInt()` for temporary bans (1..8766 hours).
 */
fun computeParcelBanExpiryEpochSeconds(
    mode: ParcelBanDurationMode,
    hours: Int,
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): Int {
    if (mode == ParcelBanDurationMode.ALWAYS) return 0
    val clampedHours = hours.coerceIn(PARCEL_BAN_MIN_HOURS, PARCEL_BAN_MAX_HOURS)
    return (nowEpochSeconds + clampedHours.toLong() * SECONDS_PER_HOUR)
        .coerceIn(1L, Int.MAX_VALUE.toLong())
        .toInt()
}

/**
 * Replaces any existing ban entry for [agentId] with a new [ParcelAccessEntry] carrying
 * [expiryEpochSeconds], ensuring re-banning updates the resident's expiry timestamp.
 */
fun upsertParcelBanEntry(
    existing: List<ParcelAccessEntry>,
    agentId: UUID,
    expiryEpochSeconds: Int,
    name: String,
): List<ParcelAccessEntry> = existing.filterNot { it.agentId == agentId } +
    ParcelAccessEntry(
        agentId = agentId,
        time = expiryEpochSeconds,
        name = name,
    )

/**
 * Formats a parcel ban entry's `time` field for display in the parcel banned list:
 * - `<= 0` -> "Always"
 * - positive `<= nowEpochSeconds` -> "Expired"
 * - positive future timestamp -> remaining hours/minutes/seconds (e.g. "23h 45m left", "45m left", "30s left")
 */
fun formatParcelBanRemainingDuration(
    context: Context,
    expiryEpochSeconds: Int,
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): String {
    if (expiryEpochSeconds <= 0) {
        return context.getString(R.string.settings_parcel_admin_ban_duration_always)
    }
    val remainingSeconds = expiryEpochSeconds.toLong() - nowEpochSeconds
    if (remainingSeconds <= 0L) {
        return context.getString(R.string.settings_parcel_admin_ban_duration_expired)
    }
    return when {
        remainingSeconds >= SECONDS_PER_HOUR -> {
            val hours = remainingSeconds / SECONDS_PER_HOUR
            val minutes = (remainingSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
            if (minutes > 0L) {
                context.getString(
                    R.string.settings_parcel_admin_ban_duration_remaining_hours_minutes,
                    hours,
                    minutes,
                )
            } else {
                context.getString(
                    R.string.settings_parcel_admin_ban_duration_remaining_hours,
                    hours,
                )
            }
        }

        remainingSeconds >= SECONDS_PER_MINUTE -> {
            val minutes = remainingSeconds / SECONDS_PER_MINUTE
            context.getString(
                R.string.settings_parcel_admin_ban_duration_remaining_minutes,
                minutes,
            )
        }

        else -> {
            context.getString(
                R.string.settings_parcel_admin_ban_duration_remaining_seconds,
                remainingSeconds,
            )
        }
    }
}

@Composable
fun ParcelBanDurationDialog(
    residentName: String,
    onConfirm: (expiryEpochSeconds: Int) -> Unit,
    onDismiss: () -> Unit,
    initialMode: ParcelBanDurationMode = ParcelBanDurationMode.TEMPORARY,
    initialHours: Int = PARCEL_BAN_DEFAULT_TEMPORARY_HOURS,
    nowEpochSecondsProvider: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    val cs = MaterialTheme.colorScheme
    val destructiveContent = ColorContrast.bestOnColor(
        container = cs.error,
        preferred = cs.onError,
        alternate = cs.onSurface,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    var mode by remember(residentName, initialMode) { mutableStateOf(initialMode) }
    var hoursText by remember(residentName, initialHours) {
        mutableStateOf(initialHours.coerceIn(PARCEL_BAN_MIN_HOURS, PARCEL_BAN_MAX_HOURS).toString())
    }
    val parsedHours = parseParcelBanHours(hoursText)
    val isTemporary = mode == ParcelBanDurationMode.TEMPORARY
    val showHoursError = isTemporary && parsedHours == null
    val canConfirm = !isTemporary || parsedHours != null

    ThemedDialog(
        title = stringResource(R.string.settings_parcel_admin_ban_duration_title),
        subtitle = stringResource(R.string.settings_parcel_admin_ban_duration_subtitle, residentName),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("parcel_ban_duration_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_ban_duration_cancel"),
            ) {
                Text(stringResource(R.string.settings_cache_settings_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    val expiry = when (mode) {
                        ParcelBanDurationMode.ALWAYS -> 0

                        ParcelBanDurationMode.TEMPORARY -> {
                            val validHours = parsedHours ?: return@ThemedButton
                            computeParcelBanExpiryEpochSeconds(
                                mode = ParcelBanDurationMode.TEMPORARY,
                                hours = validHours,
                                nowEpochSeconds = nowEpochSecondsProvider(),
                            )
                        }
                    }
                    onConfirm(expiry)
                },
                enabled = canConfirm,
                variant = ThemedButtonVariant.PRIMARY,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = destructiveContent,
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_ban_duration_confirm"),
            ) {
                Text(stringResource(R.string.group_action_ban))
            }
        },
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        ) {
            ThemedRadioRow(
                title = stringResource(R.string.settings_parcel_admin_ban_duration_always),
                summary = stringResource(R.string.settings_parcel_admin_ban_duration_always_summary),
                selected = mode == ParcelBanDurationMode.ALWAYS,
                onClick = { mode = ParcelBanDurationMode.ALWAYS },
                modifier = Modifier.testTag("parcel_ban_duration_always"),
            )
            ThemedRadioRow(
                title = stringResource(R.string.settings_parcel_admin_ban_duration_temporary),
                selected = isTemporary,
                onClick = { mode = ParcelBanDurationMode.TEMPORARY },
                modifier = Modifier.testTag("parcel_ban_duration_temporary"),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp),
            verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                for (preset in PARCEL_BAN_DURATION_PRESETS) {
                    ThemedChip(
                        selected = isTemporary && parsedHours == preset.hours,
                        enabled = isTemporary,
                        onClick = {
                            mode = ParcelBanDurationMode.TEMPORARY
                            hoursText = preset.hours.toString()
                        },
                        label = { Text(stringResource(preset.labelResId)) },
                        modifier = Modifier.testTag(preset.testTag),
                    )
                }
            }
            ThemedTextField(
                value = hoursText,
                onValueChange = { input ->
                    hoursText = input.filter { it.isDigit() }.take(5)
                },
                enabled = isTemporary,
                label = { Text(stringResource(R.string.settings_parcel_admin_ban_duration_hours_label)) },
                isError = showHoursError,
                errorMessage = if (showHoursError) {
                    stringResource(R.string.settings_parcel_admin_ban_duration_hours_invalid)
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("parcel_ban_duration_hours_input"),
            )
        }
    }
}
