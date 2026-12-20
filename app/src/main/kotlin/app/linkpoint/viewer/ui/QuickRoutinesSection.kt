package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.mcp.BuiltInRoutines
import app.linkpoint.core.mcp.QuickRoutine
import app.linkpoint.core.mcp.QuickRoutineIcon
import app.linkpoint.core.mcp.QuickRoutineStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus

/**
 * Reusable horizontal **Quick Routines** strip with live step progress and Stop/Dismiss banner.
 *
 * Shared by [QuickPrefsDrawer] and [McpControlCenterScreen] so every mobile user has one-tap
 * access to Linkpoint's curated on-device routines without starting the external MCP server.
 */
@Composable
fun QuickRoutinesSection(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    showSectionTitle: Boolean = true,
) {
    val status by host.quickRoutineStatus.collectAsState()
    val killSwitchEngaged by host.mcpKillSwitchEngaged.collectAsState()
    val allRoutines by host.allRoutines.collectAsState()
    val cs = MaterialTheme.colorScheme
    val running = status as? QuickRoutineStatus.Running
    val isAnyRunning = running != null
    var showStudio by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("quick_routines_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (showSectionTitle) {
                ThemedSectionTitle(
                    title = stringResource(R.string.quick_routines_section_title),
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            ThemedButton(
                onClick = { showStudio = true },
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("quick_routines_manage_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.automation_studio_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("quick_routines_carousel"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (routine in allRoutines) {
                val isThisRunning = running?.routineId == routine.id
                QuickRoutineCard(
                    routine = routine,
                    isRunning = isThisRunning,
                    enabled = !isAnyRunning && !killSwitchEngaged,
                    onClick = { host.startQuickRoutine(routine) },
                )
            }
        }

        if (killSwitchEngaged && status is QuickRoutineStatus.Idle) {
            Surface(
                color = cs.opaqueContainerColors(ContainerTone.ERROR).container,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus(stringResource(R.string.quick_routines_kill_switch_notice))
                    .testTag("quick_routines_kill_switch_notice"),
            ) {
                Text(
                    text = stringResource(R.string.quick_routines_kill_switch_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        val context = LocalContext.current
        when (val st = status) {
            QuickRoutineStatus.Idle -> Unit

            is QuickRoutineStatus.Running -> {
                val progressText = stringResource(
                    R.string.quick_routines_running_banner,
                    LocalizedQuickRoutines.localizedName(context, st.routineId, st.routineName),
                    st.stepIndex,
                    st.totalSteps,
                    LocalizedQuickRoutines.localizedStepLabelByRunningBanner(
                        context = context,
                        routineId = st.routineId,
                        oneBasedStepIndex = st.stepIndex,
                        fallbackLabel = st.stepLabel,
                    ),
                )
                Surface(
                    color = cs.primaryContainer.copy(alpha = 0.22f),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(progressText)
                        .testTag("quick_routine_progress_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayCircle,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = { host.stopQuickRoutine() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.errorContainer,
                                contentColor = cs.onErrorContainer,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("quick_routine_stop_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.quick_routines_stop_button),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            is QuickRoutineStatus.Completed -> {
                Surface(
                    color = cs.subtleContainerTint(ContainerTone.SECONDARY),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.secondary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(st.summary)
                        .testTag("quick_routine_status_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = st.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = { host.dismissQuickRoutineStatus() },
                            variant = ThemedButtonVariant.TEXT,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("quick_routine_dismiss_button"),
                        ) {
                            Text(stringResource(R.string.quick_routines_dismiss_button))
                        }
                    }
                }
            }

            is QuickRoutineStatus.Cancelled -> {
                val cancelledText = stringResource(
                    R.string.quick_routines_cancelled_banner,
                    LocalizedQuickRoutines.localizedName(context, st.routineId, st.routineName),
                    st.reason,
                )
                Surface(
                    color = cs.subtleContainerTint(ContainerTone.ERROR),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(cancelledText)
                        .testTag("quick_routine_status_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = cs.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = cancelledText,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = { host.dismissQuickRoutineStatus() },
                            variant = ThemedButtonVariant.TEXT,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("quick_routine_dismiss_button"),
                        ) {
                            Text(stringResource(R.string.quick_routines_dismiss_button))
                        }
                    }
                }
            }

            is QuickRoutineStatus.Failed -> {
                val failedText = stringResource(
                    R.string.quick_routines_failed_banner,
                    LocalizedQuickRoutines.localizedName(context, st.routineId, st.routineName),
                    st.failedStepIndex,
                    LocalizedQuickRoutines.localizedStepLabelByRunningBanner(
                        context = context,
                        routineId = st.routineId,
                        oneBasedStepIndex = st.failedStepIndex,
                        fallbackLabel = st.failedStepLabel,
                    ),
                    st.errorMessage,
                )
                Surface(
                    color = cs.subtleContainerTint(ContainerTone.ERROR),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(failedText)
                        .testTag("quick_routine_status_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = cs.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = failedText,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = { host.dismissQuickRoutineStatus() },
                            variant = ThemedButtonVariant.TEXT,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("quick_routine_dismiss_button"),
                        ) {
                            Text(stringResource(R.string.quick_routines_dismiss_button))
                        }
                    }
                }
            }
        }
    }

    if (showStudio) {
        RoutinesAndRulesDialog(
            host = host,
            onDismiss = { showStudio = false },
        )
    }
}

@Composable
private fun QuickRoutineCard(
    routine: QuickRoutine,
    isRunning: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (isRunning) {
        cs.primaryContainer.copy(alpha = 0.22f)
    } else {
        cs.surfaceContainerHigh
    }
    val borderColor = if (isRunning) {
        cs.primary
    } else {
        cs.outlineVariant.copy(alpha = 0.5f)
    }
    val stepCountLabel = if (isRunning) {
        pluralStringResource(R.plurals.quick_routines_step_count_running, routine.steps.size, routine.steps.size)
    } else {
        pluralStringResource(R.plurals.quick_routines_step_count, routine.steps.size, routine.steps.size)
    }

    ThemedClickableSurface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .width(136.dp)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("quick_routine_card_${routine.id}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = routine.icon.toMaterialIcon(),
                contentDescription = null,
                tint = if (isRunning) cs.primary else cs.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = routine.localizedName(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled || isRunning) cs.onSurface else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stepCountLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (isRunning) cs.primary else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun QuickRoutineIcon.toMaterialIcon(): ImageVector = when (this) {
    QuickRoutineIcon.PHOTO_CAMERA -> Icons.Filled.PhotoCamera
    QuickRoutineIcon.MUSIC_NOTE -> Icons.Filled.MusicNote
    QuickRoutineIcon.BATTERY_SAVER -> Icons.Filled.BatterySaver
    QuickRoutineIcon.DARK_MODE -> Icons.Filled.DarkMode
    QuickRoutineIcon.SHIELD -> Icons.Filled.Shield
    QuickRoutineIcon.CHECKROOM -> Icons.Filled.Checkroom
    QuickRoutineIcon.ACCESSIBILITY -> Icons.Filled.AccessibilityNew
    QuickRoutineIcon.WB_SUNNY -> Icons.Filled.WbSunny
    QuickRoutineIcon.PLACE -> Icons.Filled.Place
    QuickRoutineIcon.TUNE -> Icons.Filled.Tune
    QuickRoutineIcon.AUTO_AWESOME -> Icons.Filled.AutoAwesome
}
