package app.linkpoint.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.diagnostics.LagCause
import app.linkpoint.core.diagnostics.LagMeterAssessment
import app.linkpoint.core.diagnostics.LagMeterEvaluator
import app.linkpoint.core.diagnostics.LagSeverity
import app.linkpoint.core.diagnostics.ServerSubsystem
import app.linkpoint.core.model.SimStatId
import app.linkpoint.core.model.SimStatsFreshness
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.hudSurfaceColors
import app.linkpoint.viewer.world.WorldStats
import kotlinx.coroutines.delay

/**
 * Unified in-world Lag Meter pill and expandable Statistics HUD rendered in Slot 1 (Top-Start)
 * of [WorldScreen].
 *
 * - Collapsed state: compact clickable pill (`>= 48.dp`) showing Client, Network, and Server
 *   status lamps alongside live FPS, ping, and simulator FPS.
 * - Expanded state: collapsible Statistics HUD with four sections (Lag Cause, Client, Network,
 *   and Simulator with per-subsystem server time breakdown).
 * - Freshness rule (C.17): stale or missing simulator samples never use `LocalLinkpoint.current.ok`
 *   green styling; instead they render muted neutral indicators and an explicit stale/no-sample label.
 */
@Composable
internal fun WorldLagMeterOverlay(
    worldStats: WorldStats,
    simTelemetry: SimTelemetry,
    regionName: String?,
    vramBudgetMb: Int,
    onDisableOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = HUD_PERF_OVERLAY_MAX_WIDTH,
    initialExpanded: Boolean = false,
    nowMsOverride: Long? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalLinkpointLook.current.densityTokens
    var expanded by rememberSaveable { mutableStateOf(initialExpanded) }
    var clientExpanded by rememberSaveable { mutableStateOf(false) }
    var networkExpanded by rememberSaveable { mutableStateOf(true) }
    var simulatorExpanded by rememberSaveable { mutableStateOf(true) }

    var liveNowMs by remember { mutableLongStateOf(nowMsOverride ?: System.currentTimeMillis()) }
    if (nowMsOverride == null) {
        LaunchedEffect(Unit) {
            while (true) {
                liveNowMs = System.currentTimeMillis()
                delay(SimStatId.MIN_TELEMETRY_INTERVAL_MS)
            }
        }
    }
    val effectiveNowMs = nowMsOverride ?: liveNowMs

    val trackedGpuMb = if (worldStats.trackedGpuMemoryMb > 0) worldStats.trackedGpuMemoryMb else worldStats.vramUsedMb
    val assessment = remember(
        worldStats.fps,
        worldStats.texturesPending,
        worldStats.meshesPending,
        trackedGpuMb,
        vramBudgetMb,
        simTelemetry,
        effectiveNowMs,
        regionName,
    ) {
        LagMeterEvaluator.evaluate(
            clientFps = worldStats.fps,
            simTelemetry = simTelemetry,
            nowMs = effectiveNowMs,
            texturesPending = worldStats.texturesPending,
            meshesPending = worldStats.meshesPending,
            vramUsedMb = trackedGpuMb,
            vramBudgetMb = vramBudgetMb,
            regionName = regionName,
        )
    }

    val accentColor = lagSeverityColor(assessment.overallSeverity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)
    val effectiveMaxWidth = maxWidth.coerceIn(HUD_PERF_OVERLAY_MIN_WIDTH, HUD_PERF_OVERLAY_MAX_WIDTH)

    ThemedHudSurface(
        modifier = modifier
            .widthIn(min = HUD_PERF_OVERLAY_MIN_WIDTH, max = effectiveMaxWidth)
            .testTag("world_lag_meter_overlay"),
        accentColor = accentColor,
        showTopStrip = true,
    ) {
        Column {
            LagMeterHeaderRow(
                worldStats = worldStats,
                simTelemetry = simTelemetry,
                assessment = assessment,
                expanded = expanded,
                onToggleExpanded = { expanded = !expanded },
                onClose = onDisableOverlay,
            )
            if (expanded) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = density.cardPadding, vertical = density.listSpacing)
                        .testTag("world_lag_meter_expanded_body"),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    LagMeterCauseSection(
                        assessment = assessment,
                        simTelemetry = simTelemetry,
                        nowMs = effectiveNowMs,
                        regionName = regionName,
                    )
                    LagMeterClientSection(
                        worldStats = worldStats,
                        trackedGpuMb = trackedGpuMb,
                        expanded = clientExpanded,
                        onToggle = { clientExpanded = !clientExpanded },
                    )
                    LagMeterNetworkSection(
                        simTelemetry = simTelemetry,
                        freshness = assessment.freshness,
                        nowMs = effectiveNowMs,
                        expanded = networkExpanded,
                        onToggle = { networkExpanded = !networkExpanded },
                    )
                    LagMeterSimulatorSection(
                        simTelemetry = simTelemetry,
                        assessment = assessment,
                        expanded = simulatorExpanded,
                        onToggle = { simulatorExpanded = !simulatorExpanded },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LagMeterHeaderRow(
    worldStats: WorldStats,
    simTelemetry: SimTelemetry,
    assessment: LagMeterAssessment,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalLinkpointLook.current.densityTokens
    val clientColor = lagSeverityColor(assessment.client.severity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)
    val networkColor = lagSeverityColor(assessment.network.severity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)
    val serverColor = lagSeverityColor(assessment.server.severity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)

    val clientMetric = if (worldStats.fps > 0) {
        stringResource(R.string.world_lag_meter_fps_value, "${worldStats.fps}")
    } else {
        "—"
    }
    val isLive = assessment.freshness == SimStatsFreshness.LIVE
    val pingMetric = simTelemetry.pingRttMs?.takeIf { it >= 0L }?.let { "$it ms" } ?: "—"
    val simFpsMetric = simTelemetry.simFps?.let {
        stringResource(R.string.world_lag_meter_fps_value, LocaleFormatters.formatDecimal(it, decimals = 1))
    } ?: "—"

    val expandCd = if (expanded) {
        stringResource(R.string.world_lag_meter_collapse_cd)
    } else {
        stringResource(R.string.world_lag_meter_expand_cd)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onToggleExpanded)
            .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
            .testTag("world_lag_meter_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            LagStatusIndicator(
                text = stringResource(R.string.world_lag_meter_client_chip, clientMetric),
                lampColor = clientColor,
                textColor = if (assessment.client.severity == LagSeverity.WARNING || assessment.client.severity == LagSeverity.CRITICAL) {
                    clientColor
                } else {
                    cs.onSurface
                },
                testTag = "world_lag_meter_client_indicator",
                severityLabel = assessment.client.severity.name,
            )
            LagStatusIndicator(
                text = stringResource(R.string.world_lag_meter_network_chip, pingMetric),
                lampColor = networkColor,
                textColor = if (isLive && (assessment.network.severity == LagSeverity.WARNING || assessment.network.severity == LagSeverity.CRITICAL)) {
                    networkColor
                } else if (!isLive) {
                    cs.onSurfaceVariant
                } else {
                    cs.onSurface
                },
                testTag = "world_lag_meter_network_indicator",
                severityLabel = assessment.network.severity.name,
            )
            LagStatusIndicator(
                text = stringResource(R.string.world_lag_meter_server_chip, simFpsMetric),
                lampColor = serverColor,
                textColor = if (isLive && (assessment.server.severity == LagSeverity.WARNING || assessment.server.severity == LagSeverity.CRITICAL)) {
                    serverColor
                } else if (!isLive) {
                    cs.onSurfaceVariant
                } else {
                    cs.onSurface
                },
                testTag = "world_lag_meter_server_indicator",
                severityLabel = assessment.server.severity.name,
            )
        }
        ThemedIconButton(
            onClick = onToggleExpanded,
            stateDescription = if (expanded) {
                stringResource(R.string.a11y_state_expanded)
            } else {
                stringResource(R.string.a11y_state_collapsed)
            },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_lag_meter_expand_button"),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = expandCd,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        ThemedIconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_lag_meter_close_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.world_lag_meter_close_cd),
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun LagStatusIndicator(
    text: String,
    lampColor: Color,
    textColor: Color,
    testTag: String,
    severityLabel: String,
) {
    val badgeShape = LocalLinkpointLook.current.badgeShape
    Row(
        modifier = Modifier
            .semantics(mergeDescendants = true) { stateDescription = severityLabel }
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(badgeShape)
                .background(lampColor),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LagMeterCauseSection(
    assessment: LagMeterAssessment,
    simTelemetry: SimTelemetry,
    nowMs: Long,
    regionName: String?,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val resolvedLook = LocalLinkpointLook.current
    val borderWidth = layout.borderWidth.coerceAtLeast(1.dp)
    val primary = assessment.primaryCause
    val severity = primary?.severity ?: assessment.overallSeverity
    val accentColor = lagSeverityColor(severity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)
    val (_, hudParentSurface) = hudSurfaceColors(
        pack = layout,
        accentColor = accentColor,
        colorScheme = cs,
        typography = MaterialTheme.typography,
        extra = lp,
        resolvedLook = resolvedLook,
    )
    val tintedColors = when (severity) {
        LagSeverity.CRITICAL -> AccessibleControlsDefaults.resolveStatusBadgeColors(
            tone = StatusBadgeTone.ERROR,
            surface = hudParentSurface,
            surfaceVariant = cs.surfaceVariant,
            onSurface = cs.onSurface,
            onSurfaceVariant = cs.onSurfaceVariant,
            primary = cs.primary,
            error = cs.error,
            ok = lp.ok,
            warn = lp.warn,
            outlineVariant = cs.outlineVariant,
            blendFraction = 0.14f,
        )

        LagSeverity.WARNING -> AccessibleControlsDefaults.resolveStatusBadgeColors(
            tone = StatusBadgeTone.WARNING,
            surface = hudParentSurface,
            surfaceVariant = cs.surfaceVariant,
            onSurface = cs.onSurface,
            onSurfaceVariant = cs.onSurfaceVariant,
            primary = cs.primary,
            error = cs.error,
            ok = lp.ok,
            warn = lp.warn,
            outlineVariant = cs.outlineVariant,
            blendFraction = 0.14f,
        )

        LagSeverity.NORMAL, LagSeverity.UNKNOWN -> null
    }
    val bgColor = tintedColors?.containerColor ?: cs.surfaceContainerLow
    val effectiveBg = tintedColors?.effectiveBackground ?: cs.surfaceContainerLow
    val borderColor = tintedColors?.borderColor ?: cs.outlineVariant.copy(alpha = 0.45f)
    val headingColor = tintedColors?.textTint ?: ColorContrast.ensureMinContrast(
        fg = cs.onSurfaceVariant,
        bg = effectiveBg,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val iconTint = tintedColors?.iconTint ?: accentColor
    val bodyTextColor = ColorContrast.ensureMinContrast(
        fg = cs.onSurface,
        bg = effectiveBg,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    val regionLabel = regionName?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.world_lag_meter_region_fallback)
    val ageLabel = lagMeterAgeLabel(simTelemetry.ageMs(nowMs))
    val causeText = localizedLagCauseMessage(
        cause = primary?.cause ?: LagCause.NONE,
        regionLabel = regionLabel,
        ageLabel = ageLabel,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(bgColor)
            .border(width = borderWidth, color = borderColor, shape = MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("world_lag_meter_causes_section"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (severity == LagSeverity.WARNING || severity == LagSeverity.CRITICAL) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = stringResource(R.string.world_lag_meter_section_causes),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = headingColor,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = causeText,
            style = MaterialTheme.typography.bodySmall,
            color = bodyTextColor,
            modifier = Modifier.testTag("world_lag_meter_cause_text"),
        )
    }
}

@Composable
private fun LagMeterClientSection(
    worldStats: WorldStats,
    trackedGpuMb: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val fpsText = if (worldStats.fps > 0) "${worldStats.fps}" else "—"
    val frameTimeText = if (worldStats.frameTimeMs > 0f && worldStats.fps > 0) {
        LocaleFormatters.formatMilliseconds(worldStats.frameTimeMs)
    } else {
        "—"
    }
    val hasPacing = worldStats.frameSampleCount > 0
    val p50Text = if (hasPacing && worldStats.p50FrameMs > 0f) LocaleFormatters.formatMilliseconds(worldStats.p50FrameMs) else "—"
    val p95Text = if (hasPacing && worldStats.p95FrameMs > 0f) LocaleFormatters.formatMilliseconds(worldStats.p95FrameMs) else "—"
    val hasDraw = hasPacing || worldStats.drawCalls > 0 || worldStats.triangleCount > 0
    val drawCallsText = if (hasDraw) LocaleFormatters.formatInteger(worldStats.drawCalls) else "—"
    val kTrisText = if (hasDraw) LocaleFormatters.formatDecimal(worldStats.triangleCount / 1000f, decimals = 1) else "—"

    LagMeterCollapsibleSection(
        title = stringResource(R.string.world_lag_meter_section_client),
        subtitle = stringResource(
            R.string.world_lag_meter_client_summary,
            fpsText,
            worldStats.targetFps,
            frameTimeText,
            trackedGpuMb,
        ),
        expanded = expanded,
        onToggle = onToggle,
        sectionTag = "world_lag_meter_client_section",
        headerTag = "world_lag_meter_client_header",
    ) {
        Text(
            text = stringResource(
                R.string.world_lag_meter_client_details,
                drawCallsText,
                kTrisText,
                worldStats.drawn,
                worldStats.objectsInRegion,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
        )
        Text(
            text = stringResource(
                R.string.world_lag_meter_client_pacing,
                p50Text,
                p95Text,
                worldStats.avatars,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
        )
        if (worldStats.meshesPending > 0 || worldStats.texturesPending > 0) {
            Text(
                text = pluralStringResource(
                    R.plurals.world_lag_meter_client_pending,
                    worldStats.meshesPending,
                    worldStats.meshesPending,
                    worldStats.texturesPending,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LagMeterNetworkSection(
    simTelemetry: SimTelemetry,
    freshness: SimStatsFreshness,
    nowMs: Long,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val pingText = simTelemetry.pingRttMs?.takeIf { it >= 0L }?.let { "$it ms" } ?: "—"
    val lossText = if (simTelemetry.hasLiveSample) {
        "${LocaleFormatters.formatDecimal((simTelemetry.packetLossRatio * 100f).coerceIn(0f, 100f), decimals = 1)}%"
    } else {
        "—"
    }
    val ageLabel = lagMeterAgeLabel(simTelemetry.ageMs(nowMs))
    val freshnessLabel = when (freshness) {
        SimStatsFreshness.LIVE -> stringResource(R.string.world_lag_meter_status_live_label, ageLabel)
        SimStatsFreshness.STALE -> stringResource(R.string.world_lag_meter_status_stale_label, ageLabel)
        SimStatsFreshness.NO_SAMPLE -> stringResource(R.string.world_lag_meter_status_no_sample_label)
    }
    val freshnessColor = when (freshness) {
        SimStatsFreshness.LIVE -> lp.ok
        SimStatsFreshness.STALE, SimStatsFreshness.NO_SAMPLE -> cs.onSurfaceVariant
    }

    LagMeterCollapsibleSection(
        title = stringResource(R.string.world_lag_meter_section_network),
        subtitle = null,
        expanded = expanded,
        onToggle = onToggle,
        sectionTag = "world_lag_meter_network_section",
        headerTag = "world_lag_meter_network_header",
    ) {
        Text(
            text = stringResource(R.string.world_lag_meter_network_summary, pingText, lossText),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurface,
        )
        Text(
            text = freshnessLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = freshnessColor,
            modifier = Modifier.testTag("world_lag_meter_freshness_label"),
        )
    }
}

@Composable
private fun LagMeterSimulatorSection(
    simTelemetry: SimTelemetry,
    assessment: LagMeterAssessment,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalLinkpointLook.current.densityTokens
    val simFpsText = simTelemetry.simFps?.let { LocaleFormatters.formatDecimal(it, decimals = 1) } ?: "—"
    val dilationText = simTelemetry.timeDilation?.let { LocaleFormatters.formatDecimal(it, decimals = 2) } ?: "—"
    val physicsFpsText = simTelemetry.physicsFps?.let {
        stringResource(R.string.world_lag_meter_fps_value, LocaleFormatters.formatDecimal(it, decimals = 1))
    } ?: "—"
    val agentsText = simTelemetry.activeAgents?.let { LocaleFormatters.formatInteger(it) } ?: "—"
    val scriptsText = simTelemetry.activeScripts?.let { LocaleFormatters.formatInteger(it) } ?: "—"
    val dominant = assessment.server.dominantSubsystem
    val highlightColor = lagSeverityColor(assessment.server.severity, cs.error, lp.warn, lp.ok, cs.onSurfaceVariant)

    LagMeterCollapsibleSection(
        title = stringResource(R.string.world_lag_meter_section_simulator),
        subtitle = null,
        expanded = expanded,
        onToggle = onToggle,
        sectionTag = "world_lag_meter_simulator_section",
        headerTag = "world_lag_meter_simulator_header",
    ) {
        Text(
            text = stringResource(R.string.world_lag_meter_sim_summary, simFpsText, dilationText, physicsFpsText),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurface,
        )
        Text(
            text = stringResource(R.string.world_lag_meter_sim_counts, agentsText, scriptsText),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
        Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_scripts),
                    valueMs = simTelemetry.scriptsTimeMs,
                    highlighted = dominant == ServerSubsystem.SCRIPTS,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_scripts"),
                )
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_physics),
                    valueMs = simTelemetry.physicsTimeMs,
                    highlighted = dominant == ServerSubsystem.PHYSICS,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_physics"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_agent),
                    valueMs = simTelemetry.agentTimeMs,
                    highlighted = dominant == ServerSubsystem.AGENT,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_agent"),
                )
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_net),
                    valueMs = simTelemetry.netTimeMs,
                    highlighted = dominant == ServerSubsystem.NET,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_net"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_image),
                    valueMs = simTelemetry.imageTimeMs,
                    highlighted = dominant == ServerSubsystem.IMAGE,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_image"),
                )
                LagSubsystemTile(
                    label = stringResource(R.string.world_lag_meter_sub_frame),
                    valueMs = simTelemetry.frameTimeMs,
                    highlighted = false,
                    highlightColor = highlightColor,
                    modifier = Modifier.weight(1f).testTag("world_lag_meter_sub_frame"),
                )
            }
        }
    }
}

@Composable
private fun LagSubsystemTile(
    label: String,
    valueMs: Float?,
    highlighted: Boolean,
    highlightColor: Color,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val borderWidth = layout.borderWidth.coerceAtLeast(1.dp)
    val valueText = valueMs?.let { LocaleFormatters.formatMilliseconds(it) } ?: "—"
    val highlightedColors = if (highlighted) {
        AccessibleControlsDefaults.resolveTintedSurfaceColors(
            parentSurface = cs.surfaceContainerLow,
            tintSource = highlightColor,
            blendFraction = 0.14f,
        )
    } else {
        null
    }
    val bgColor = highlightedColors?.containerColor ?: cs.surfaceContainer
    val tileModifier = modifier
        .clip(MaterialTheme.shapes.extraSmall)
        .background(bgColor)
        .then(
            if (highlightedColors != null) {
                Modifier.border(
                    width = borderWidth,
                    color = highlightedColors.borderColor,
                    shape = MaterialTheme.shapes.extraSmall,
                )
            } else {
                Modifier
            },
        )
        .padding(horizontal = 6.dp, vertical = 4.dp)

    Row(
        modifier = tileModifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = highlightedColors?.textTint ?: cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = highlightedColors?.textTint ?: cs.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun LagMeterCollapsibleSection(
    title: String,
    subtitle: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    sectionTag: String,
    headerTag: String,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val density = LocalLinkpointLook.current.densityTokens
    val borderWidth = layout.borderWidth.coerceAtLeast(1.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(cs.surfaceContainerLow)
            .border(
                width = borderWidth,
                color = cs.outlineVariant.copy(alpha = 0.4f),
                shape = MaterialTheme.shapes.small,
            )
            .testTag(sectionTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag(headerTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
            ) {
                content()
            }
        }
    }
}

private fun lagSeverityColor(
    severity: LagSeverity,
    errorColor: Color,
    warnColor: Color,
    okColor: Color,
    mutedColor: Color,
): Color = when (severity) {
    LagSeverity.CRITICAL -> errorColor
    LagSeverity.WARNING -> warnColor
    LagSeverity.NORMAL -> okColor
    LagSeverity.UNKNOWN -> mutedColor
}

@Composable
private fun lagMeterAgeLabel(ageMs: Long?): String {
    if (ageMs == null) return stringResource(R.string.world_lag_meter_age_unknown)
    val sec = (ageMs / 1_000L).coerceAtLeast(0L)
    return when {
        sec < 60L -> stringResource(R.string.world_lag_meter_age_seconds, sec)
        sec < 3_600L -> stringResource(R.string.world_lag_meter_age_minutes, sec / 60L)
        sec < 86_400L -> stringResource(R.string.world_lag_meter_age_hours, sec / 3_600L)
        else -> stringResource(R.string.world_lag_meter_age_days, sec / 86_400L)
    }
}

@Composable
private fun localizedLagCauseMessage(
    cause: LagCause,
    regionLabel: String,
    ageLabel: String,
): String = when (cause) {
    LagCause.NONE -> stringResource(R.string.world_lag_meter_status_healthy)
    LagCause.CLIENT_UNMEASURED -> stringResource(R.string.world_lag_meter_cause_client_unmeasured)
    LagCause.CLIENT_LOADING_ASSETS -> stringResource(R.string.world_lag_meter_cause_client_loading_assets)
    LagCause.CLIENT_HIGH_VRAM -> stringResource(R.string.world_lag_meter_cause_client_high_vram)
    LagCause.CLIENT_LOW_FPS -> stringResource(R.string.world_lag_meter_cause_client_low_fps)
    LagCause.TELEMETRY_STALE -> stringResource(R.string.world_lag_meter_cause_telemetry_stale, ageLabel)
    LagCause.TELEMETRY_NO_SAMPLE -> stringResource(R.string.world_lag_meter_cause_telemetry_no_sample)
    LagCause.NETWORK_NO_PING -> stringResource(R.string.world_lag_meter_cause_network_no_ping)
    LagCause.NETWORK_PACKET_LOSS -> stringResource(R.string.world_lag_meter_cause_network_packet_loss)
    LagCause.NETWORK_HIGH_PING -> stringResource(R.string.world_lag_meter_cause_network_high_ping)
    LagCause.SERVER_NO_DATA -> stringResource(R.string.world_lag_meter_cause_server_no_data)
    LagCause.SERVER_SCRIPTS -> stringResource(R.string.world_lag_meter_cause_server_scripts, regionLabel)
    LagCause.SERVER_PHYSICS -> stringResource(R.string.world_lag_meter_cause_server_physics, regionLabel)
    LagCause.SERVER_AGENTS -> stringResource(R.string.world_lag_meter_cause_server_agents, regionLabel)
    LagCause.SERVER_NET -> stringResource(R.string.world_lag_meter_cause_server_net, regionLabel)
    LagCause.SERVER_IMAGES -> stringResource(R.string.world_lag_meter_cause_server_images, regionLabel)
    LagCause.SERVER_GENERAL -> stringResource(R.string.world_lag_meter_cause_server_general, regionLabel)
}
