package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineStep
import app.linkpoint.viewer.R

/**
 * Typed `@StringRes` mappings for [BuiltInRoutines] names, summaries, and step labels.
 *
 * Custom user-authored routines and steps fall back to their stored [QuickRoutine.name],
 * [QuickRoutine.summary], and [QuickRoutineStep.label].
 */
object LocalizedQuickRoutines {

    @StringRes
    fun nameResOrNull(routineId: String): Int? = when (routineId) {
        BuiltInRoutines.PHOTO_STUDIO.id -> R.string.quick_routine_photo_studio_name
        BuiltInRoutines.CLUB_ARRIVAL.id -> R.string.quick_routine_club_arrival_name
        BuiltInRoutines.BATTERY_SAVER.id -> R.string.quick_routine_battery_saver_name
        BuiltInRoutines.STEALTH_AWAY.id -> R.string.quick_routine_stealth_away_name
        BuiltInRoutines.SAFETY_CHECK.id -> R.string.quick_routine_safety_check_name
        BuiltInRoutines.PRIVACY_SHIELD.id -> R.string.quick_routine_privacy_shield_name
        else -> null
    }

    @StringRes
    fun summaryResOrNull(routineId: String): Int? = when (routineId) {
        BuiltInRoutines.PHOTO_STUDIO.id -> R.string.quick_routine_photo_studio_summary
        BuiltInRoutines.CLUB_ARRIVAL.id -> R.string.quick_routine_club_arrival_summary
        BuiltInRoutines.BATTERY_SAVER.id -> R.string.quick_routine_battery_saver_summary
        BuiltInRoutines.STEALTH_AWAY.id -> R.string.quick_routine_stealth_away_summary
        BuiltInRoutines.SAFETY_CHECK.id -> R.string.quick_routine_safety_check_summary
        BuiltInRoutines.PRIVACY_SHIELD.id -> R.string.quick_routine_privacy_shield_summary
        else -> null
    }

    /**
     * Maps each of the 17 built-in [QuickRoutineStep] entries by `(routineId, stepIndex)`
     * to its localized `@StringRes` label.
     */
    @StringRes
    fun stepLabelResOrNull(routineId: String, stepIndex: Int): Int? = when (routineId) {
        BuiltInRoutines.PHOTO_STUDIO.id -> when (stepIndex) {
            0 -> R.string.quick_routine_photo_studio_step_0
            1 -> R.string.quick_routine_photo_studio_step_1
            2 -> R.string.quick_routine_photo_studio_step_2
            3 -> R.string.quick_routine_photo_studio_step_3
            else -> null
        }

        BuiltInRoutines.CLUB_ARRIVAL.id -> when (stepIndex) {
            0 -> R.string.quick_routine_club_arrival_step_0
            1 -> R.string.quick_routine_club_arrival_step_1
            2 -> R.string.quick_routine_club_arrival_step_2
            else -> null
        }

        BuiltInRoutines.BATTERY_SAVER.id -> when (stepIndex) {
            0 -> R.string.quick_routine_battery_saver_step_0
            1 -> R.string.quick_routine_battery_saver_step_1
            2 -> R.string.quick_routine_battery_saver_step_2
            else -> null
        }

        BuiltInRoutines.STEALTH_AWAY.id -> when (stepIndex) {
            0 -> R.string.quick_routine_stealth_away_step_0
            1 -> R.string.quick_routine_stealth_away_step_1
            2 -> R.string.quick_routine_stealth_away_step_2
            else -> null
        }

        BuiltInRoutines.SAFETY_CHECK.id -> when (stepIndex) {
            0 -> R.string.quick_routine_safety_check_step_0
            1 -> R.string.quick_routine_safety_check_step_1
            2 -> R.string.quick_routine_safety_check_step_2
            else -> null
        }

        BuiltInRoutines.PRIVACY_SHIELD.id -> when (stepIndex) {
            0 -> R.string.quick_routine_privacy_shield_step_0
            else -> null
        }

        else -> null
    }

    /**
     * Fallback step label lookup by `(toolName, rawLabel)` for built-in steps displayed
     * inside duplicated custom routines or running banners.
     */
    @StringRes
    fun builtInStepLabelResOrNull(toolName: String, rawLabel: String): Int? {
        for (builtIn in BuiltInRoutines.ALL) {
            val idx = builtIn.steps.indexOfFirst { it.toolName == toolName && it.label == rawLabel }
            if (idx >= 0) {
                return stepLabelResOrNull(builtIn.id, idx)
            }
        }
        return null
    }

    fun localizedName(context: Context, routine: QuickRoutine): String {
        val res = if (routine.isBuiltIn) nameResOrNull(routine.id) else null
        return if (res != null) context.getString(res) else routine.name
    }

    fun localizedName(context: Context, routineId: String, fallbackName: String): String {
        val res = nameResOrNull(routineId)
        return if (res != null) context.getString(res) else fallbackName
    }

    fun localizedSummary(context: Context, routine: QuickRoutine): String {
        val res = if (routine.isBuiltIn) summaryResOrNull(routine.id) else null
        return if (res != null) context.getString(res) else routine.summary
    }

    fun localizedStepLabel(
        context: Context,
        step: QuickRoutineStep,
        routineId: String? = null,
        stepIndex: Int = -1,
    ): String {
        val byIndex = if (routineId != null && stepIndex >= 0) stepLabelResOrNull(routineId, stepIndex) else null
        val res = byIndex ?: builtInStepLabelResOrNull(step.toolName, step.label)
        return if (res != null) context.getString(res) else step.label
    }

    fun localizedStepLabelByRunningBanner(
        context: Context,
        routineId: String,
        oneBasedStepIndex: Int,
        fallbackLabel: String,
    ): String {
        val res = stepLabelResOrNull(routineId, oneBasedStepIndex - 1)
        return if (res != null) context.getString(res) else fallbackLabel
    }

    fun localizedStepsSummary(context: Context, routine: QuickRoutine): String {
        if (routine.isBuiltIn) {
            summaryResOrNull(routine.id)?.let { return context.getString(it) }
        }
        if (routine.steps.isEmpty()) return ""
        return routine.steps.mapIndexed { idx, step ->
            localizedStepLabel(context, step, routine.id.takeIf { routine.isBuiltIn }, idx)
        }.joinToString(" · ")
    }
}

@Composable
internal fun QuickRoutine.localizedName(): String {
    val res = if (isBuiltIn) LocalizedQuickRoutines.nameResOrNull(id) else null
    return if (res != null) stringResource(res) else name
}

@Composable
internal fun QuickRoutine.localizedSummary(): String {
    val res = if (isBuiltIn) LocalizedQuickRoutines.summaryResOrNull(id) else null
    return if (res != null) stringResource(res) else summary
}

@Composable
internal fun QuickRoutineStep.localizedLabel(routineId: String? = null, stepIndex: Int = -1): String {
    val byIndex = if (routineId != null && stepIndex >= 0) {
        LocalizedQuickRoutines.stepLabelResOrNull(routineId, stepIndex)
    } else {
        null
    }
    val res = byIndex ?: LocalizedQuickRoutines.builtInStepLabelResOrNull(toolName, label)
    return if (res != null) stringResource(res) else label
}
