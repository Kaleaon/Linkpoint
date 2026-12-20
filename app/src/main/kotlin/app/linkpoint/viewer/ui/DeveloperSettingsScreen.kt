package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.diagnostics.BugReportExporter
import app.linkpoint.viewer.diagnostics.BugReportSaveResult
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlin.math.roundToInt

/**
 * Dedicated Developer Settings screen under the main Settings menu.
 *
 * Exposes persistent toggles and live controls for:
 * 1. 3D Diagnostic HUD (`developerModeEnabled` floating "Inspect 3D" tool & raycast inspector + Mouselook self-hide)
 * 2. File Log Export (`bugAutoSaveDownloadsEnabled` auto-export to `Downloads/Linkpoint` + manual session/report exports)
 * 3. Performance Monitor Overlay (`performanceMonitorEnabled` expanded live FPS/frame/VRAM/preloader overlay on 3D view)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeveloperSettingsScreen(
    host: ViewerHost,
    onOpenBugReports: () -> Unit = {},
    onOpenMcpAgent: () -> Unit = {},
    onOpenOfflineGrid: () -> Unit = {},
    onOpenGridConsole: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val paletteKey by host.palette.collectAsState()
    val group = Palettes.byKey(paletteKey).family()
    val buttonShape = SettingsThemeStyle.buttonShape(layout)

    val diagnosticHudEnabled by host.developerModeEnabled.collectAsState()
    val mouselookSelfVisibility by host.mouselookSelfVisibility.collectAsState()
    val renderDebugFilter by host.renderDebugFilter.collectAsState()
    val perfMonitorEnabled by host.performanceMonitorEnabled.collectAsState()
    val fileLogExportEnabled by host.bugReporter.autoSaveToDownloadsEnabled.collectAsState()
    val autoCaptureEnabled by host.bugReporter.autoCaptureEnabled.collectAsState()
    val reports by host.bugReporter.reports.collectAsState()
    val lastExport by host.bugReporter.lastDownloadsExport.collectAsState()

    val preloadStats by host.predictivePreloadTelemetry.collectAsState()
    val vramBudgetMb by host.vramBudgetMb.collectAsState()
    val drawDistanceMeters by host.drawDistanceMeters.collectAsState()
    val maxDrawnObjects by host.maxDrawnObjects.collectAsState()
    val vsyncMode by host.vsyncMode.collectAsState()
    val batterySaver by host.batterySaverEnabled.collectAsState()
    val dynamicResolution by host.dynamicResolutionEnabled.collectAsState()

    var exportFeedback by remember { mutableStateOf<String?>(null) }

    fun handleSaveResult(res: BugReportSaveResult) {
        when (res) {
            is BugReportSaveResult.Saved -> {
                exportFeedback = ctx.getString(R.string.settings_dev_export_saved, res.locationLabel)
            }

            is BugReportSaveResult.Failed -> {
                exportFeedback = ctx.getString(R.string.settings_dev_export_failed, res.reason)
            }
        }
    }

    val diagAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.DIAGNOSTICS, group, cs, lp)
    val perfAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.GRAPHICS, group, cs, lp)
    val exportAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.STORAGE, group, cs, lp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("developer_settings_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ResponsiveLazyColumn(
            modifier = Modifier.fillMaxSize(),
            maxWidth = 760.dp,
        ) {
            item(key = "dev_settings_overview_panel") {
                ThemedToolPanel(
                    title = stringResource(R.string.shell_dev_overlays_logging_title),
                    subtitle = stringResource(R.string.shell_dev_overlays_logging_subtitle),
                    accentColor = diagAccent,
                    modifier = Modifier.testTag("developer_settings_overview_panel"),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SettingsAccentBadge(
                            text = if (diagnosticHudEnabled) "3D HUD: ON" else "3D HUD: OFF",
                            accent = if (diagnosticHudEnabled) lp.ok else cs.outline,
                        )
                        SettingsAccentBadge(
                            text = if (fileLogExportEnabled) "File Log Export: ON" else "File Log Export: OFF",
                            accent = if (fileLogExportEnabled) lp.info else cs.outline,
                        )
                        SettingsAccentBadge(
                            text = if (perfMonitorEnabled) "Perf Overlay: ON" else "Perf Overlay: OFF",
                            accent = if (perfMonitorEnabled) cs.tertiary else cs.outline,
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_developer_settings_changes_apply_immediately_across_the),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedButton(
                        onClick = onOpenMcpAgent,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_open_mcp_cd) }
                            .testTag("dev_settings_open_mcp_agent_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.SmartToy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(text = stringResource(R.string.more_mcp_agent_label))
                    }
                }
            }

            item(key = "dev_settings_3d_hud_panel") {
                ThemedToolPanel(
                    title = stringResource(R.string.shell_dev_3d_hud_title),
                    subtitle = stringResource(
                        if (diagnosticHudEnabled) R.string.shell_dev_3d_hud_active_subtitle else R.string.shell_dev_3d_hud_hidden_subtitle,
                    ),
                    accentColor = diagAccent,
                    modifier = Modifier.testTag("dev_settings_3d_hud_panel"),
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_dev_activate_3d_hud),
                        summary = stringResource(
                            if (diagnosticHudEnabled) R.string.shell_dev_3d_hud_enabled_summary else R.string.shell_dev_3d_hud_disabled_summary,
                        ),
                        checked = diagnosticHudEnabled,
                        onCheckedChange = { host.setDeveloperModeEnabled(it) },
                        modifier = Modifier.testTag("dev_settings_3d_hud_toggle"),
                    )
                    MouselookVisibilitySelector(
                        selected = mouselookSelfVisibility,
                        onSelect = host::setMouselookSelfVisibility,
                        testTagPrefix = "dev_settings_mouselook_visibility",
                    )
                }
            }

            item(key = "dev_settings_beacons_panel") {
                ThemedToolPanel(
                    title = stringResource(R.string.world_beacons_highlights_section),
                    subtitle = stringResource(R.string.world_beacons_highlights_subtitle),
                    accentColor = diagAccent,
                    modifier = Modifier.testTag("dev_settings_beacons_panel"),
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.world_highlight_transparent_title),
                        summary = stringResource(R.string.world_highlight_transparent_summary),
                        checked = renderDebugFilter.highlightTransparent,
                        onCheckedChange = host::setHighlightTransparent,
                        modifier = Modifier.testTag("dev_settings_highlight_transparent_toggle"),
                    )
                    val categoryRows = listOf(
                        BeaconCategory.SCRIPTED to R.string.world_beacon_scripted_title,
                        BeaconCategory.TOUCH_SCRIPTED to R.string.world_beacon_touch_scripted_title,
                        BeaconCategory.PHYSICAL to R.string.world_beacon_physical_title,
                        BeaconCategory.SOUND to R.string.world_beacon_sound_title,
                        BeaconCategory.PARTICLE to R.string.world_beacon_particle_title,
                        BeaconCategory.MEDIA to R.string.world_beacon_media_title,
                    )
                    for ((category, titleRes) in categoryRows) {
                        ThemedSwitchRow(
                            title = stringResource(titleRes),
                            checked = renderDebugFilter.isBeaconCategoryEnabled(category),
                            onCheckedChange = { enabled -> host.setBeaconCategoryEnabled(category, enabled) },
                            modifier = Modifier.testTag("dev_settings_beacon_${category.name.lowercase()}_toggle"),
                        )
                    }
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_beacon_range_label),
                        value = renderDebugFilter.beaconRangeMeters,
                        onValueChange = host::setBeaconRangeMeters,
                        valueRange = RenderDebugFilter.MIN_BEACON_RANGE_METERS..RenderDebugFilter.MAX_BEACON_RANGE_METERS,
                        unit = SliderValueUnit.METERS,
                        valueFormatter = { "${it.roundToInt()} m" },
                        sliderModifier = Modifier.testTag("dev_settings_beacon_range_slider"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_beacon_width_label),
                        value = renderDebugFilter.beaconWidthMeters,
                        onValueChange = host::setBeaconWidthMeters,
                        valueRange = RenderDebugFilter.MIN_BEACON_WIDTH_METERS..RenderDebugFilter.MAX_BEACON_WIDTH_METERS,
                        unit = SliderValueUnit.METERS,
                        valueFormatter = { "${(it * 100f).roundToInt()} cm" },
                        sliderModifier = Modifier.testTag("dev_settings_beacon_width_slider"),
                    )
                    if (renderDebugFilter.hasActiveDiagnosticOverlays) {
                        val clearOverlaysCd = stringResource(R.string.world_clear_overlays_cd)
                        ThemedButton(
                            onClick = { host.clearDiagnosticOverlays() },
                            shape = buttonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = clearOverlaysCd }
                                .testTag("dev_settings_clear_overlays_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(text = stringResource(R.string.world_clear_overlays_chip))
                        }
                    }
                }
            }

            item(key = "dev_settings_perf_panel") {
                ThemedToolPanel(
                    title = stringResource(R.string.shell_dev_perf_overlay_title),
                    subtitle = stringResource(
                        if (perfMonitorEnabled) R.string.shell_dev_perf_overlay_enabled_subtitle else R.string.shell_dev_perf_overlay_disabled_subtitle,
                    ),
                    accentColor = perfAccent,
                    modifier = Modifier.testTag("dev_settings_perf_panel"),
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_dev_activate_perf_overlay),
                        summary = stringResource(
                            if (perfMonitorEnabled) R.string.shell_dev_perf_overlay_enabled_summary else R.string.shell_dev_perf_overlay_disabled_summary,
                        ),
                        checked = perfMonitorEnabled,
                        onCheckedChange = { host.setPerformanceMonitorEnabled(it) },
                        modifier = Modifier.testTag("dev_settings_perf_monitor_toggle"),
                    )
                    Surface(
                        color = cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.65f)),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dev_settings_perf_live_summary"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_developer_settings_configured_render_profile),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.settings_developer_settings_v_sync_draw_m_objs, vsyncMode.label, drawDistanceMeters.toInt(), maxDrawnObjects, vramBudgetMb),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant,
                            )
                            val onLabel = stringResource(R.string.world_always_run_state_on)
                            val offLabel = stringResource(R.string.settings_cellular_data_saver_mode_off)
                            Text(
                                text = stringResource(
                                    R.string.settings_developer_settings_dynres_eco_preload_queued_ready,
                                    if (dynamicResolution) onLabel else offLabel,
                                    if (batterySaver) onLabel else offLabel,
                                    preloadStats.totalMipsQueued,
                                    preloadStats.totalMipsDecoded,
                                    preloadStats.totalMipsUpgraded,
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "dev_settings_file_log_panel") {
                val exportModeLabel = stringResource(
                    if (fileLogExportEnabled) R.string.shell_dev_auto_export_on else R.string.shell_dev_manual_export,
                )
                ThemedToolPanel(
                    title = stringResource(R.string.shell_dev_file_log_export_title),
                    subtitle = pluralStringResource(R.plurals.shell_dev_file_log_export_subtitle, reports.size, reports.size, exportModeLabel),
                    accentColor = exportAccent,
                    modifier = Modifier.testTag("dev_settings_file_log_panel"),
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_dev_activate_file_log_export),
                        summary = if (fileLogExportEnabled) {
                            stringResource(R.string.shell_dev_file_log_enabled_summary, BugReportExporter.DOWNLOADS_SUBFOLDER)
                        } else {
                            stringResource(R.string.shell_dev_file_log_disabled_summary)
                        },
                        checked = fileLogExportEnabled,
                        onCheckedChange = { host.bugReporter.setAutoSaveToDownloadsEnabled(it) },
                        modifier = Modifier.testTag("dev_settings_file_log_export_toggle"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_dev_auto_crash_capture),
                        summary = stringResource(
                            if (autoCaptureEnabled) R.string.shell_dev_auto_capture_enabled_summary else R.string.shell_dev_auto_capture_disabled_summary,
                        ),
                        checked = autoCaptureEnabled,
                        onCheckedChange = { host.bugReporter.setAutoCaptureEnabled(it) },
                        modifier = Modifier.testTag("dev_settings_auto_capture_toggle"),
                    )
                    ThemedButton(
                        onClick = {
                            val extraLines = listOf(
                                "3D Diagnostic HUD=$diagnosticHudEnabled, Performance Overlay=$perfMonitorEnabled, Mouselook Self Visibility=${mouselookSelfVisibility.name}",
                                "DrawDistance=${drawDistanceMeters.toInt()}m, MaxDrawn=$maxDrawnObjects, VSync=${vsyncMode.label}, DynRes=$dynamicResolution, BatterySaver=$batterySaver",
                                "VRAMBudget=${vramBudgetMb}MB, Preload(queued=${preloadStats.totalMipsQueued}, ready=${preloadStats.totalMipsDecoded}, upgraded=${preloadStats.totalMipsUpgraded})",
                            )
                            handleSaveResult(host.bugReporter.exportSessionLogToDownloads(ctx, extraLines))
                        },
                        shape = buttonShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = cs.secondaryContainer,
                            contentColor = cs.onSecondaryContainer,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_export_session_log_cd) }
                            .testTag("dev_settings_export_session_log_button"),
                        variant = ThemedButtonVariant.TONAL,
                    ) {
                        Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_developer_settings_export_session_telemetry_log_to))
                    }
                    ThemedButton(
                        enabled = reports.isNotEmpty(),
                        onClick = {
                            handleSaveResult(host.bugReporter.saveAllReportsToDownloads(ctx))
                        },
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_export_bug_reports_cd) }
                            .testTag("dev_settings_export_all_reports_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_developer_settings_export_all_bug_reports_to, reports.size))
                    }
                    ThemedButton(
                        onClick = onOpenBugReports,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_open_bug_reports_cd) }
                            .testTag("dev_settings_open_bug_reports_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_developer_settings_open_full_bug_reports_filamat))
                    }
                    ThemedButton(
                        onClick = onOpenOfflineGrid,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_open_offline_grid_cd) }
                            .testTag("dev_open_offline_grid_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Dns, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.dev_open_offline_grid))
                    }
                    ThemedButton(
                        onClick = onOpenGridConsole,
                        shape = buttonShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = ctx.getString(R.string.settings_dev_open_telemetry_console_cd) }
                            .testTag("dev_open_grid_console_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.dev_open_grid_console))
                    }

                    val statusMsg = exportFeedback ?: lastExport
                    if (!statusMsg.isNullOrBlank()) {
                        val statusColors = cs.opaqueContainerColors(ContainerTone.SECONDARY)
                        Surface(
                            color = statusColors.container,
                            contentColor = statusColors.content,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .linkpointPoliteStatus(statusMsg)
                                .testTag("dev_settings_export_status"),
                        ) {
                            Text(
                                text = statusMsg,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }

            item(key = "dev_settings_perf_hint_footer") {
                Surface(
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(0.75.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Speed,
                            contentDescription = null,
                            tint = perfAccent,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_developer_settings_tip_while_in_the_3d),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
