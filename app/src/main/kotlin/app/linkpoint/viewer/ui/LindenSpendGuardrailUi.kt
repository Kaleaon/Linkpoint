package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.SpendGuardrailEvaluation
import app.linkpoint.viewer.data.SpendGuardrailMode
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import java.util.Locale

/**
 * Shared spend-guardrail warning / hard-block banner used by [LindenPaymentModal] and
 * [ObjectBuySheet] to surface daily cap, single-payment threshold, and rapid duplicate-payment
 * alerts with an accessible explicit confirmation toggle.
 */
@Composable
internal fun SpendGuardrailBanner(
    evaluation: SpendGuardrailEvaluation,
    paymentAmount: Int,
    acknowledged: Boolean,
    onAcknowledgedChange: (Boolean) -> Unit,
    bannerTestTag: String,
    ackToggleTestTag: String,
    modifier: Modifier = Modifier,
    onAdjustGuardrails: (() -> Unit)? = null,
    adjustGuardrailsTestTag: String = "guardrail_adjust_button",
) {
    if (!evaluation.hasAnyAlert) return
    val cs = MaterialTheme.colorScheme
    val isHardBlock = evaluation.isHardBlocked
    val containerColor = if (isHardBlock) cs.errorContainer else cs.tertiaryContainer
    val contentColor = if (isHardBlock) cs.onErrorContainer else cs.onTertiaryContainer
    val borderColor = if (isHardBlock) cs.error else cs.tertiary

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.7f)),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(bannerTestTag),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = borderColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(
                        if (isHardBlock) {
                            R.string.commerce_guardrail_hard_block_title
                        } else {
                            R.string.commerce_guardrail_warning_title
                        },
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                )
            }

            if (evaluation.exceedsDailyCap) {
                Text(
                    text = stringResource(
                        R.string.commerce_guardrail_daily_cap_exceeded,
                        evaluation.projectedDailyOutflowLinden,
                        evaluation.dailyCapLinden,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
            }
            if (evaluation.exceedsSinglePaymentThreshold) {
                Text(
                    text = stringResource(
                        R.string.commerce_guardrail_single_limit_exceeded,
                        paymentAmount,
                        evaluation.singlePaymentThresholdLinden,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
            }
            evaluation.recentDuplicate?.let { dup ->
                val currentLocale = Locale.getDefault()
                val priorTime = remember(dup.timestampMs, currentLocale) {
                    LocaleFormatters.formatLocalizedTime(dup.timestampMs, locale = currentLocale)
                }
                Text(
                    text = stringResource(
                        R.string.commerce_guardrail_duplicate_detected,
                        dup.amount,
                        LocaleFormatters.isolateBidi(dup.targetName.ifBlank { "—" }),
                        LocaleFormatters.isolateLtr(priorTime),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
            }

            if (isHardBlock) {
                Text(
                    text = stringResource(R.string.commerce_guardrail_hard_block_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                )
                if (onAdjustGuardrails != null) {
                    ThemedButton(
                        onClick = onAdjustGuardrails,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag(adjustGuardrailsTestTag),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.commerce_guardrail_adjust_button))
                    }
                }
            } else if (evaluation.requiresExplicitConfirmation) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .audioToggleable(
                            value = acknowledged,
                            role = Role.Switch,
                            onValueChange = onAcknowledgedChange,
                        )
                        .testTag(ackToggleTestTag),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.commerce_guardrail_ack_label),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = contentColor,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    ThemedSwitch(
                        checked = acknowledged,
                        onCheckedChange = null,
                    )
                }
            }
        }
    }
}

internal enum class GuardrailInputError {
    NONE,
    EXCEEDS_MAX_LINDEN,
    EXCEEDS_MAX_DUPLICATE_WINDOW,
}

internal data class SpendGuardrailsValidationState(
    val dailyCapValue: Int?,
    val singleLimitValue: Int?,
    val duplicateWindowValue: Int?,
    val dailyCapError: GuardrailInputError,
    val singleLimitError: GuardrailInputError,
    val duplicateWindowError: GuardrailInputError,
) {
    val isValid: Boolean
        get() = dailyCapError == GuardrailInputError.NONE &&
            singleLimitError == GuardrailInputError.NONE &&
            duplicateWindowError == GuardrailInputError.NONE
}

internal fun validateSpendGuardrailsInput(
    dailyCapText: String,
    singleLimitText: String,
    duplicateWindowText: String,
): SpendGuardrailsValidationState {
    fun parseRange(raw: String, maxValue: Int, overflowError: GuardrailInputError): Pair<Int?, GuardrailInputError> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0 to GuardrailInputError.NONE
        val parsed = trimmed.toLongOrNull()
        return if (parsed == null || parsed < 0L || parsed > maxValue.toLong()) {
            null to overflowError
        } else {
            parsed.toInt() to GuardrailInputError.NONE
        }
    }

    val (dailyCapValue, dailyCapError) = parseRange(
        raw = dailyCapText,
        maxValue = LindenSpendGuardrailConfig.MAX_LINDEN_LIMIT,
        overflowError = GuardrailInputError.EXCEEDS_MAX_LINDEN,
    )
    val (singleLimitValue, singleLimitError) = parseRange(
        raw = singleLimitText,
        maxValue = LindenSpendGuardrailConfig.MAX_LINDEN_LIMIT,
        overflowError = GuardrailInputError.EXCEEDS_MAX_LINDEN,
    )
    val (duplicateWindowValue, duplicateWindowError) = parseRange(
        raw = duplicateWindowText,
        maxValue = LindenSpendGuardrailConfig.MAX_DUPLICATE_WINDOW_SECONDS,
        overflowError = GuardrailInputError.EXCEEDS_MAX_DUPLICATE_WINDOW,
    )
    return SpendGuardrailsValidationState(
        dailyCapValue = dailyCapValue,
        singleLimitValue = singleLimitValue,
        duplicateWindowValue = duplicateWindowValue,
        dailyCapError = dailyCapError,
        singleLimitError = singleLimitError,
        duplicateWindowError = duplicateWindowError,
    )
}

/** Per-account spend guardrail settings dialog launched from [TransactionsScreen] or commerce flows. */
@Composable
internal fun SpendGuardrailsConfigDialog(
    host: ViewerHost,
    initialConfig: LindenSpendGuardrailConfig,
    onDismiss: () -> Unit,
    onSave: (LindenSpendGuardrailConfig) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var dailyCapText by remember(initialConfig) {
        mutableStateOf(initialConfig.dailyCapLinden.toString())
    }
    var singleLimitText by remember(initialConfig) {
        mutableStateOf(initialConfig.singlePaymentThresholdLinden.toString())
    }
    var duplicateWindowText by remember(initialConfig) {
        mutableStateOf(initialConfig.duplicateWindowSeconds.toString())
    }
    var selectedMode by remember(initialConfig) {
        mutableStateOf(initialConfig.mode)
    }

    val validation = remember(dailyCapText, singleLimitText, duplicateWindowText) {
        validateSpendGuardrailsInput(
            dailyCapText = dailyCapText,
            singleLimitText = singleLimitText,
            duplicateWindowText = duplicateWindowText,
        )
    }
    val lindenRangeError = stringResource(
        R.string.transactions_guardrails_limit_range_error,
        LindenSpendGuardrailConfig.MAX_LINDEN_LIMIT,
    )
    val duplicateRangeError = stringResource(
        R.string.transactions_guardrails_duplicate_window_range_error,
        LindenSpendGuardrailConfig.MAX_DUPLICATE_WINDOW_SECONDS,
    )

    ThemedAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Shield, contentDescription = null, tint = cs.primary) },
        title = { Text(stringResource(R.string.transactions_guardrails_title)) },
        text = {
            // No inner verticalScroll: ThemedAlertDialog's body already
            // scrolls (scrollableBody), and nesting a second vertical
            // scrollable inside it measures with infinite height.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ThemedTextField(
                    value = dailyCapText,
                    onValueChange = { dailyCapText = it.filter(Char::isDigit).take(9) },
                    label = { Text(stringResource(R.string.transactions_guardrails_daily_cap_label)) },
                    errorMessage = if (validation.dailyCapError != GuardrailInputError.NONE) lindenRangeError else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("guardrails_daily_cap_input"),
                )
                ThemedTextField(
                    value = singleLimitText,
                    onValueChange = { singleLimitText = it.filter(Char::isDigit).take(9) },
                    label = { Text(stringResource(R.string.transactions_guardrails_single_limit_label)) },
                    errorMessage = if (validation.singleLimitError != GuardrailInputError.NONE) lindenRangeError else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("guardrails_single_limit_input"),
                )
                ThemedTextField(
                    value = duplicateWindowText,
                    onValueChange = { duplicateWindowText = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.transactions_guardrails_duplicate_window_label)) },
                    errorMessage = if (validation.duplicateWindowError != GuardrailInputError.NONE) duplicateRangeError else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("guardrails_duplicate_window_input"),
                )
                Text(
                    text = stringResource(R.string.transactions_guardrails_mode_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                ThemedFlowActionRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp,
                ) {
                    ThemedChip(
                        selected = selectedMode == SpendGuardrailMode.SOFT_WARNING,
                        onClick = { selectedMode = SpendGuardrailMode.SOFT_WARNING },
                        label = { Text(stringResource(R.string.transactions_guardrails_mode_soft)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("guardrails_mode_soft"),
                    )
                    ThemedChip(
                        selected = selectedMode == SpendGuardrailMode.HARD_BLOCK,
                        onClick = { selectedMode = SpendGuardrailMode.HARD_BLOCK },
                        label = { Text(stringResource(R.string.transactions_guardrails_mode_hard)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("guardrails_mode_hard"),
                    )
                }
            }
        },
        confirmButton = {
            ThemedButton(
                enabled = validation.isValid,
                onClick = {
                    if (!validation.isValid) return@ThemedButton
                    val config = LindenSpendGuardrailConfig(
                        dailyCapLinden = validation.dailyCapValue ?: 0,
                        singlePaymentThresholdLinden = validation.singleLimitValue ?: 0,
                        mode = selectedMode,
                        duplicateWindowSeconds = validation.duplicateWindowValue ?: 0,
                    )
                    onSave(config)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("guardrails_save_button"),
            ) {
                Text(stringResource(R.string.transactions_guardrails_save))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.commerce_grid_search_cancel))
            }
        },
    )
}
