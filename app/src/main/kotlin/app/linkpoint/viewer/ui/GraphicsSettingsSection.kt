package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.world.AdaptiveVSyncController
import app.linkpoint.viewer.world.AndroidGameMode
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SavedGraphicsPresetCodec
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.VulkanAutoSelectionReason
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.xr.OpenXrSessionManager
import kotlin.math.roundToInt

private enum class GraphicsSettingsTab(val label: String, @param:StringRes val labelRes: Int) {
    GENERAL("General", labelRes = R.string.enum_graphics_settings_tab_general),
    MESH_AVATARS("Mesh & Avatars", labelRes = R.string.enum_graphics_settings_tab_mesh_avatars),
    LIGHTING("Lighting & Shadows", labelRes = R.string.enum_graphics_settings_tab_lighting),
    HARDWARE("Hardware & XR", labelRes = R.string.enum_graphics_settings_tab_hardware),
}

private const val FILAMENT_ONLY_BADGE = "Filament only"

/** User-visible backend-capability copy; English defaults keep the pure resolver testable. */
internal data class RenderBackendLabels(
    val sunMoonSummaryEs2: String = "Requires OpenGL ES 3.0+ (unavailable on OpenGL ES 2.0)",
    val sunMoonSummaryGles: String = "Single-map PCF directional Sun/Moon shadows on OpenGL ES 3.0",
    val sunMoonSummaryFilament: String = "4-cascade PCF directional Sun/Moon shadow maps",
    val projectorsSummaryGles: String = "Spot projector shadow maps require the Filament PBR engine",
    val projectorsSummaryFilament: String = "Directional CSM + contact shadows + spot projectors",
    val statusLine: String = "Detected GPU: %1\$s \u00b7 Active: %2\$s \u00b7 %3\$s",
    val statusSuffixEs2: String = "OpenGL ES 2.0 fallback (shadows off)",
    val statusSuffixGles: String = "glTF 2.0 PBR active",
    val dynamicResolutionUnsupported: String =
        "Dynamic resolution scaling requires OpenGL ES 3.0+ (unavailable on OpenGL ES 2.0)",
    val dynamicSkyIblUnsupported: String =
        "Dynamic sky image-based lighting (IBL) requires the Filament PBR engine",
    val phototoolsNoticeEs2: String =
        "OpenGL ES 2.0 active \u00b7 Dynamic resolution requires ES 3.0+; Sky IBL and spot projectors require Filament PBR",
    val phototoolsNoticeGles: String =
        "OpenGL ES active \u00b7 Sky IBL and spot projectors require Filament PBR",
)

@Composable
internal fun rememberRenderBackendLabels(): RenderBackendLabels = RenderBackendLabels(
    sunMoonSummaryEs2 = stringResource(R.string.settings_graphics_backend_sun_moon_summary_es2),
    sunMoonSummaryGles = stringResource(R.string.settings_graphics_backend_sun_moon_summary_gles),
    sunMoonSummaryFilament = stringResource(R.string.settings_graphics_backend_sun_moon_summary_filament),
    projectorsSummaryGles = stringResource(R.string.settings_graphics_backend_projectors_summary_gles),
    projectorsSummaryFilament = stringResource(R.string.settings_graphics_backend_projectors_summary_filament),
    statusLine = stringResource(R.string.settings_graphics_backend_status_line),
    statusSuffixEs2 = stringResource(R.string.settings_graphics_backend_status_suffix_es2),
    statusSuffixGles = stringResource(R.string.settings_graphics_backend_status_suffix_gles),
    dynamicResolutionUnsupported = stringResource(R.string.settings_graphics_backend_dynamic_res_unsupported),
    dynamicSkyIblUnsupported = stringResource(R.string.settings_graphics_backend_dynamic_sky_ibl_unsupported),
    phototoolsNoticeEs2 = stringResource(R.string.settings_graphics_backend_phototools_notice_es2),
    phototoolsNoticeGles = stringResource(R.string.settings_graphics_backend_phototools_notice_gles),
)

internal fun resolveDetectedTierLabelRes(
    tier: DeviceTier,
    isLowRamDevice: Boolean,
): Int = when (tier) {
    DeviceTier.CONSTRAINED -> if (isLowRamDevice) {
        R.string.settings_graphics_tier_low_ram
    } else {
        R.string.settings_graphics_tier_budget
    }

    DeviceTier.STANDARD -> R.string.settings_graphics_tier_mid_range

    DeviceTier.HIGH_END -> R.string.settings_graphics_tier_high_end
}

/**
 * Pure-Kotlin render-backend capability gating for Filament PBR, OpenGL ES 3.0+, and OpenGL ES 2.0.
 * Shared by [GraphicsSettingsPanel] and [PhototoolsDrawer] so unsupported OpenGL ES controls render
 * disabled with explanatory badges instead of accepting silent no-op input.
 */
internal data class RenderBackendCapabilities(
    val isGlesActive: Boolean,
    val isGles2Only: Boolean,
    val sunMoonEnabled: Boolean,
    val projectorsEnabled: Boolean,
    val sunMoonSummary: String,
    val projectorsSummary: String,
    val sunMoonBadge: String?,
    val projectorsBadge: String?,
    val statusLine: String?,
    val dynamicResolutionEnabled: Boolean,
    val dynamicResolutionBadge: String?,
    val dynamicResolutionUnsupportedSummary: String?,
    val dynamicSkyIblEnabled: Boolean,
    val dynamicSkyIblBadge: String?,
    val dynamicSkyIblUnsupportedSummary: String?,
    val auroraWeatherEnabled: Boolean,
    val auroraWeatherBadge: String?,
    val cinematicLookEnabled: Boolean,
    val cinematicLookBadge: String?,
    val phototoolsGlesNotice: String?,
) {
    fun effectiveSelectedDetail(rawDetail: Int): Int = when {
        !sunMoonEnabled -> 0
        !projectorsEnabled && rawDetail >= 2 -> 1
        else -> rawDetail.coerceIn(0, 2)
    }
}

internal fun resolveRenderBackendCapabilities(
    status: RenderBackendStatus,
    labels: RenderBackendLabels = RenderBackendLabels(),
): RenderBackendCapabilities {
    val isGles = status.activeBackend == RenderEngineBackend.OPENGL_ES
    val isEs2Only = isGles && status.detectedGlesMajor in 1..2
    val sunMoonEnabled = !isEs2Only
    val projectorsEnabled = !isGles
    val sunMoonSummary = when {
        isEs2Only -> labels.sunMoonSummaryEs2
        isGles -> labels.sunMoonSummaryGles
        else -> labels.sunMoonSummaryFilament
    }
    val projectorsSummary = if (isGles) {
        labels.projectorsSummaryGles
    } else {
        labels.projectorsSummaryFilament
    }
    val statusLine = if (isGles) {
        val capabilitySuffix = if (isEs2Only) labels.statusSuffixEs2 else labels.statusSuffixGles
        labels.statusLine.format(status.detectedGlesLabel, status.activeBackend.shortLabel, capabilitySuffix)
    } else {
        null
    }
    val filamentBadge = if (isGles) FILAMENT_ONLY_BADGE else null
    return RenderBackendCapabilities(
        isGlesActive = isGles,
        isGles2Only = isEs2Only,
        sunMoonEnabled = sunMoonEnabled,
        projectorsEnabled = projectorsEnabled,
        sunMoonSummary = sunMoonSummary,
        projectorsSummary = projectorsSummary,
        sunMoonBadge = if (isEs2Only) "ES 3.0+" else null,
        projectorsBadge = filamentBadge,
        statusLine = statusLine,
        dynamicResolutionEnabled = !isEs2Only,
        dynamicResolutionBadge = if (isEs2Only) "ES 3.0+" else null,
        dynamicResolutionUnsupportedSummary = if (isEs2Only) {
            labels.dynamicResolutionUnsupported
        } else {
            null
        },
        dynamicSkyIblEnabled = !isGles,
        dynamicSkyIblBadge = filamentBadge,
        dynamicSkyIblUnsupportedSummary = if (isGles) {
            labels.dynamicSkyIblUnsupported
        } else {
            null
        },
        auroraWeatherEnabled = true,
        auroraWeatherBadge = null,
        cinematicLookEnabled = !isEs2Only,
        cinematicLookBadge = if (isEs2Only) "ES 3.0+" else null,
        phototoolsGlesNotice = when {
            isEs2Only -> labels.phototoolsNoticeEs2
            isGles -> labels.phototoolsNoticeGles
            else -> null
        },
    )
}

@Composable
internal fun GraphicsCapabilityBadgeKey.localizedLabel(): String = when (this) {
    GraphicsCapabilityBadgeKey.ES_3_0_PLUS -> "ES 3.0+"
    GraphicsCapabilityBadgeKey.FILAMENT_ONLY -> stringResource(R.string.settings_graphics_badge_filament_only)
    GraphicsCapabilityBadgeKey.BATTERY_SAVER -> stringResource(R.string.settings_graphics_badge_battery_saver)
    GraphicsCapabilityBadgeKey.CONSTRAINED_TIER -> stringResource(R.string.settings_graphics_badge_constrained_tier)
    GraphicsCapabilityBadgeKey.VULKAN_BELOW_1_2 -> stringResource(R.string.settings_graphics_badge_vulkan_below_1_2)
}

@Composable
internal fun BackendCapabilityBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = cs.surfaceVariant,
        contentColor = cs.onSurfaceVariant,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
        modifier = modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Second Life–style Preferences → Graphics panel with:
 * - 7-step **Quality and Speed** slider (`Low` → `Ultra`) + quick-jump tier chips
 * - User-saved named **Graphics Presets** (Save / Load / Delete / Reset to Mid)
 * - Categorized custom tuning (**General**, **Mesh & Avatars**, **Lighting & Shadows**, **Hardware & XR**)
 * Styled automatically for the active Layout Pack and Palette Preset Group.
 */
@Composable
private fun predictivePreloadStatsSuffix(totalMipsDecoded: Long, totalMipsUpgraded: Long): String = if (totalMipsDecoded > 0L || totalMipsUpgraded > 0L) {
    pluralStringResource(
        R.plurals.settings_graphics_predictive_preload_stats_suffix,
        totalMipsDecoded.toInt(),
        totalMipsDecoded,
        totalMipsUpgraded,
    )
} else {
    ""
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GraphicsSettingsPanel(
    host: ViewerHost,
    presetGroup: PaletteFamily,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current

    val skyIbl by host.dynamicSkyIbl.collectAsState()
    val shadowDetail by host.shadowDetail.collectAsState()
    val shadowScale by host.shadowResolutionScale.collectAsState()
    val gpuSkinning by host.gpuSkinningEnabled.collectAsState()
    val glowOn by host.glowOn.collectAsState()
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    val ssaoQuality by host.ssaoQuality.collectAsState()
    val ssrEnabled by host.ssrEnabled.collectAsState()
    val pbrMaterialsEnabled by host.pbrMaterialsEnabled.collectAsState()
    val bounceLightLevel by host.bounceLightLevel.collectAsState()
    val adaptiveExposure by host.adaptiveExposure.collectAsState()
    val auroraSettings by host.auroraSettings.collectAsState()
    val drawDistanceMeters by host.drawDistanceMeters.collectAsState()
    val maxDrawnObjects by host.maxDrawnObjects.collectAsState()
    val lodFactor by host.lodFactor.collectAsState()
    val dynamicResolution by host.dynamicResolutionEnabled.collectAsState()
    val batterySaver by host.batterySaverEnabled.collectAsState()
    val vsyncMode by host.vsyncMode.collectAsState()
    val frameRateCap by host.frameRateCap.collectAsState()
    val predictivePreloading by host.predictiveTexturePreloading.collectAsState()
    val keepWorldInBackground by host.keepWorldSceneInBackground.collectAsState()
    val renderEngineBackend by host.renderEngineBackend.collectAsState()
    val filamentGraphicsApi by host.filamentGraphicsApi.collectAsState()
    val renderBackendStatus by host.renderBackendStatus.collectAsState()
    val predictiveTelemetry by host.predictivePreloadTelemetry.collectAsState()
    val vramBudgetMb by host.vramBudgetMb.collectAsState()
    val maxTextureDimension by host.maxTextureDimension.collectAsState()
    val maxArc by host.maxAvatarComplexity.collectAsState()
    val savedPresets by host.savedGraphicsPresets.collectAsState()
    val stereoPreview by host.stereoPreviewEnabled.collectAsState()
    val xrIpdMm by host.xrIpdMm.collectAsState()
    val xrHeadTracking by host.xrHeadTrackingEnabled.collectAsState()
    val xrStatus = remember(ctx) { OpenXrSessionManager(ctx).status.value }
    val deviceTier by host.deviceTierState.collectAsState()
    val displayTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
    val previewVSyncDecision = remember(vsyncMode, frameRateCap, displayTelemetry, deviceTier) {
        AdaptiveVSyncController().resolve(
            mode = vsyncMode,
            displayRefreshHz = displayTelemetry.refreshRateHz,
            power = displayTelemetry.powerState,
            userFrameRateCap = frameRateCap,
            deviceTier = deviceTier,
        )
    }

    var selectedTab by rememberSaveable { mutableStateOf(GraphicsSettingsTab.GENERAL) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }

    val deviceHardwareProfile by host.deviceHardwareProfile.collectAsState()
    val backendLabels = rememberRenderBackendLabels()
    val controlCap = remember(renderBackendStatus, deviceTier, batterySaver, backendLabels) {
        resolveGraphicsControlCapabilities(
            status = renderBackendStatus,
            deviceTier = deviceTier,
            batterySaverEnabled = batterySaver,
            labels = backendLabels,
        )
    }
    val backendCap = controlCap.backend
    val recommendedPreset = remember(deviceTier) {
        GraphicsPreset.byKey(DeviceTierDefaults.forTier(deviceTier).recommendedGraphicsPresetKey)
    }
    val detectedTierLabel = stringResource(
        resolveDetectedTierLabelRes(
            tier = deviceTier,
            isLowRamDevice = deviceHardwareProfile.isLowRamDevice,
        ),
    )

    val snapshot = remember(
        drawDistanceMeters,
        maxDrawnObjects,
        lodFactor,
        dynamicResolution,
        shadowDetail,
        shadowScale,
        glowOn,
        bounceLightLevel,
        adaptiveExposure,
        skyIbl,
        gpuSkinning,
        vramBudgetMb,
        maxTextureDimension,
        maxArc,
        antiAliasingMode,
        ssaoQuality,
        ssrEnabled,
        keepWorldInBackground,
        predictivePreloading,
        auroraSettings.godRaysEnabled,
        auroraSettings.skyAuroraEnabled,
    ) {
        GraphicsQualitySnapshot(
            drawDistanceMeters = drawDistanceMeters,
            maxDrawnObjects = maxDrawnObjects,
            lodFactor = lodFactor,
            dynamicResolutionEnabled = dynamicResolution,
            shadowDetail = shadowDetail,
            shadowResolutionScale = shadowScale,
            glowOn = glowOn,
            bounceLightLevel = bounceLightLevel,
            adaptiveExposure = adaptiveExposure,
            dynamicSkyIbl = skyIbl,
            gpuSkinningEnabled = gpuSkinning,
            vramBudgetMb = vramBudgetMb,
            maxAvatarComplexity = maxArc,
            antiAliasingMode = antiAliasingMode,
            ssaoQuality = ssaoQuality,
            ssrEnabled = ssrEnabled,
            maxTextureDimension = maxTextureDimension,
            keepWorldSceneInBackground = keepWorldInBackground,
            predictiveTexturePreloading = predictivePreloading,
            auroraGodRaysEnabled = auroraSettings.godRaysEnabled,
            auroraSkyEnabled = auroraSettings.skyAuroraEnabled,
        )
    }

    val exactPreset = remember(snapshot) { WorldRenderOptimization.matchingPreset(snapshot) }
    val sliderLevel = remember(snapshot) { WorldRenderOptimization.nearestPresetLevel(snapshot) }
    val activeSavedPreset = remember(snapshot, savedPresets) {
        savedPresets.firstOrNull { it.snapshot.approxEquals(snapshot) }
    }
    val statusLabel = when {
        activeSavedPreset != null -> stringResource(R.string.settings_graphics_status_preset, activeSavedPreset.name)
        exactPreset != null -> stringResource(exactPreset.labelRes)
        else -> stringResource(R.string.settings_graphics_status_custom, stringResource(GraphicsPreset.byLevel(sliderLevel).labelRes))
    }

    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.GRAPHICS, presetGroup, cs, lp)
    val performHaptic = app.linkpoint.viewer.ui.components.rememberHapticPerformer()

    val batterySuffix = if (batterySaver) stringResource(R.string.settings_graphics_battery_saver_suffix) else ""

    ThemedToolPanel(
        title = stringResource(R.string.settings_graphics_panel_title),
        subtitle = pluralStringResource(
            R.plurals.settings_graphics_panel_subtitle,
            maxDrawnObjects,
            statusLabel,
            drawDistanceMeters.roundToInt(),
            maxDrawnObjects,
            LocaleFormatters.formatDecimal(lodFactor, decimals = 2),
            batterySuffix,
        ),
        accentColor = panelAccent,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        headerActions = {
            ThemedIconButton(
                onClick = {
                    performHaptic(app.linkpoint.viewer.ui.components.HapticEffect.CONFIRM)
                    host.resetGraphicsToRecommended()
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("settings_graphics_reset"),
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = stringResource(
                        R.string.settings_graphics_settings_reset_graphics_to_recommended_cd,
                        stringResource(recommendedPreset.labelRes),
                    ),
                )
            }
        },
    ) {
        // ---- 0. Mobile Power Efficiency & Adaptive V-Sync ----
        ThemedSwitchRow(
            title = stringResource(R.string.settings_graphics_badge_battery_saver),
            summary = if (batterySaver) {
                stringResource(R.string.settings_graphics_battery_saver_summary_active)
            } else {
                stringResource(R.string.settings_graphics_battery_saver_summary_off)
            },
            checked = batterySaver,
            onCheckedChange = { host.setBatterySaverEnabled(it) },
            modifier = Modifier.testTag("settings_battery_saver_toggle"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle(stringResource(R.string.settings_graphics_section_vsync))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (mode in VSyncMode.entries) {
                    ThemedHudChip(
                        label = stringResource(mode.shortLabelRes),
                        selected = vsyncMode == mode,
                        accent = panelAccent,
                        role = Role.RadioButton,
                        onClick = { host.setVSyncMode(mode) },
                        modifier = Modifier.testTag("settings_vsync_${mode.key}"),
                    )
                }
            }
            val powerLabel = buildString {
                append("${displayTelemetry.refreshRateHz.roundToInt()} Hz display")
                append(" · ")
                append(if (displayTelemetry.powerState.isCharging) "Charging" else "${displayTelemetry.powerState.batteryPercent}% battery")
                if (displayTelemetry.powerState.osPowerSaveMode) append(" · OS Power Saver")
                if (displayTelemetry.powerState.thermalThrottling) append(" · Thermal limit")
            }
            val gameModeLabelRes = when (displayTelemetry.powerState.gameMode) {
                AndroidGameMode.STANDARD -> R.string.settings_graphics_game_mode_standard
                AndroidGameMode.PERFORMANCE -> R.string.settings_graphics_game_mode_performance
                AndroidGameMode.BATTERY -> R.string.settings_graphics_game_mode_battery
                AndroidGameMode.CUSTOM -> R.string.settings_graphics_game_mode_custom
                AndroidGameMode.UNSUPPORTED -> null
            }
            if (gameModeLabelRes != null) {
                val gameModeName = stringResource(gameModeLabelRes)
                val badgeBg = when (displayTelemetry.powerState.gameMode) {
                    AndroidGameMode.PERFORMANCE -> cs.primaryContainer
                    AndroidGameMode.BATTERY -> cs.tertiaryContainer
                    else -> cs.secondaryContainer
                }
                val badgeFg = when (displayTelemetry.powerState.gameMode) {
                    AndroidGameMode.PERFORMANCE -> cs.onPrimaryContainer
                    AndroidGameMode.BATTERY -> cs.onTertiaryContainer
                    else -> cs.onSecondaryContainer
                }
                Surface(
                    color = badgeBg,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.testTag("settings_game_mode_badge"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_graphics_game_mode_badge, gameModeName),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_graphics_settings_live_target, stringResource(vsyncMode.summaryRes), previewVSyncDecision.statusBadge, powerLabel),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("settings_vsync_live_summary"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle(stringResource(R.string.frame_rate_cap_title))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (cap in FrameRateCap.entries) {
                    ThemedHudChip(
                        label = stringResource(cap.labelRes()),
                        selected = frameRateCap == cap,
                        accent = panelAccent,
                        role = Role.RadioButton,
                        onClick = { host.setFrameRateCap(cap) },
                        modifier = Modifier.testTag("settings_frame_rate_cap_${cap.key}"),
                    )
                }
            }
            Text(
                text = stringResource(R.string.frame_rate_cap_summary),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("settings_frame_rate_cap_summary"),
            )
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))

        // ---- 1. Second Life 7-step Quality & Speed Master Slider ----
        ThemedSectionTitle(stringResource(R.string.settings_graphics_section_quality_speed))
        Text(
            text = stringResource(
                R.string.settings_graphics_settings_detected_tier,
                detectedTierLabel,
                stringResource(recommendedPreset.labelRes),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("settings_graphics_detected_tier"),
        )

        GraphicsQualityMasterSlider(
            exactPreset = exactPreset,
            sliderLevel = sliderLevel,
            onApplyPreset = host::applyGraphicsPreset,
        )

        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (preset in GraphicsPreset.entries) {
                ThemedHudChip(
                    label = stringResource(preset.shortLabelRes),
                    selected = exactPreset == preset,
                    accent = panelAccent,
                    role = Role.RadioButton,
                    onClick = { host.applyGraphicsPreset(preset) },
                    modifier = Modifier.testTag("settings_graphics_preset_${preset.key}"),
                )
            }
        }

        // ---- 2. Saved Custom Graphics Presets (SL / Firestorm parity) ----
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ThemedSectionTitle(
                title = stringResource(
                    R.string.settings_graphics_section_saved_presets,
                    savedPresets.size,
                    SavedGraphicsPresetCodec.MAX_SAVED_PRESETS,
                ),
                modifier = Modifier.weight(1f),
            )
            ThemedHudChip(
                label = stringResource(R.string.settings_graphics_settings_save),
                icon = Icons.Filled.BookmarkAdd,
                accent = cs.secondary,
                onClick = {
                    newPresetName = activeSavedPreset?.name ?: ""
                    showSavePresetDialog = true
                },
                modifier = Modifier.testTag("settings_graphics_save_preset"),
            )
        }

        if (savedPresets.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_graphics_settings_save_custom_graphics_profiles_e),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        } else {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (preset in savedPresets) {
                    val isCurrent = activeSavedPreset?.name.equals(preset.name, ignoreCase = true)
                    Surface(
                        shape = SettingsThemeStyle.badgeShape(layout),
                        color = if (isCurrent) cs.subtleContainerTint(ContainerTone.PRIMARY) else cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, if (isCurrent) panelAccent else cs.outlineVariant),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 4.dp),
                        ) {
                            ThemedHudChip(
                                label = preset.name,
                                selected = isCurrent,
                                role = Role.RadioButton,
                                accent = panelAccent,
                                onClick = { host.applyGraphicsSnapshot(preset.snapshot) },
                                modifier = Modifier.testTag("settings_saved_preset_${preset.name.lowercase().replace(' ', '_')}"),
                            )
                            ThemedIconButton(
                                onClick = { host.deleteSavedGraphicsPreset(preset.name) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("settings_delete_preset_${preset.name.lowercase().replace(' ', '_')}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.settings_graphics_delete_preset_cd, preset.name),
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- 3. Categorized Custom Graphics Tuning Tabs ----
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        ThemedSectionTitle(stringResource(R.string.settings_graphics_section_custom))

        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
        ) {
            for (tab in GraphicsSettingsTab.entries) {
                ThemedHudChip(
                    label = stringResource(tab.labelRes),
                    selected = selectedTab == tab,
                    accent = panelAccent,
                    role = Role.Tab,
                    onClick = { selectedTab = tab },
                    modifier = Modifier.testTag("settings_graphics_tab_${tab.name.lowercase()}"),
                )
            }
        }

        Spacer(Modifier.height(2.dp))

        when (selectedTab) {
            GraphicsSettingsTab.GENERAL -> {
                ThemedSectionTitle(stringResource(R.string.settings_graphics_section_render_engine))
                Text(
                    text = stringResource(R.string.settings_graphics_settings_switch_between_filament_pbr_and),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (engine in RenderEngineBackend.entries) {
                        ThemedRadioRow(
                            title = stringResource(engine.displayNameRes),
                            summary = stringResource(engine.subtitleRes),
                            selected = renderEngineBackend == engine,
                            onClick = { host.setRenderEngineBackend(engine) },
                            modifier = Modifier.testTag("settings_render_engine_${engine.key}"),
                        )
                    }
                }
                if (renderEngineBackend == RenderEngineBackend.FILAMENT) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemedSectionTitle(stringResource(R.string.filament_api_section_title))
                        ThemedFlowActionRow(
                            modifier = Modifier.selectableGroup(),
                            horizontalSpacing = 6.dp,
                        ) {
                            for (api in FilamentGraphicsApi.entries) {
                                ThemedHudChip(
                                    label = stringResource(api.displayNameRes),
                                    selected = filamentGraphicsApi == api,
                                    accent = panelAccent,
                                    role = Role.RadioButton,
                                    onClick = { host.setFilamentGraphicsApi(api) },
                                    modifier = Modifier.testTag("settings_filament_api_${api.key}"),
                                )
                            }
                        }
                        Text(
                            text = stringResource(filamentGraphicsApi.subtitleRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_filament_api_summary"),
                        )
                    }
                }
                RenderEngineStatusCard(
                    renderBackendStatus = renderBackendStatus,
                    onRetryRenderer = { host.retryFilamentOrVulkanRenderer() },
                    onDismissNotice = { host.dismissPersistedRenderFallbackNotice() },
                )
                val pbrBadgeLabel = controlCap.pbrMaterialsBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_pbr_materials_title),
                    summary = when (controlCap.pbrMaterialsSummaryKey(pbrMaterialsEnabled)) {
                        PbrMaterialsSummaryKey.VULKAN_BELOW_1_2 -> stringResource(
                            R.string.settings_graphics_pbr_materials_summary_vulkan_below_1_2,
                            renderBackendStatus.vulkanCapability.versionLabel,
                        )

                        PbrMaterialsSummaryKey.ENABLED -> stringResource(
                            R.string.settings_graphics_pbr_materials_summary_on,
                        )

                        PbrMaterialsSummaryKey.DISABLED -> stringResource(
                            R.string.settings_graphics_pbr_materials_summary_off,
                        )
                    },
                    checked = controlCap.effectivePbrMaterialsChecked(pbrMaterialsEnabled),
                    enabled = controlCap.pbrMaterialsControlEnabled,
                    onCheckedChange = { host.setPbrMaterialsEnabled(it) },
                    titleAccessory = pbrBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_pbr_materials_toggle"),
                )
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_draw_distance_label),
                    summary = stringResource(R.string.settings_graphics_draw_distance_summary),
                    value = drawDistanceMeters,
                    onValueChange = { host.setDrawDistanceMeters(it) },
                    valueRange = WorldRenderOptimization.MIN_DRAW_DISTANCE_METERS..WorldRenderOptimization.MAX_DRAW_DISTANCE_METERS,
                    unit = SliderValueUnit.METERS,
                    sliderModifier = Modifier.testTag("settings_draw_distance_slider"),
                )
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_max_objects_label),
                    summary = stringResource(R.string.settings_graphics_max_objects_summary),
                    value = maxDrawnObjects.toFloat(),
                    onValueChange = { host.setMaxDrawnObjects(it.roundToInt()) },
                    valueRange = WorldRenderOptimization.MIN_DRAWN_OBJECTS.toFloat()..WorldRenderOptimization.MAX_DRAWN_OBJECTS.toFloat(),
                    unit = SliderValueUnit.INTEGER,
                    sliderModifier = Modifier.testTag("settings_max_objects_slider"),
                )
                val dynamicResBadgeLabel = backendCap.dynamicResolutionBadge
                    ?: controlCap.dynamicResolutionBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_dynamic_res_scaling),
                    summary = when (controlCap.dynamicResolutionSummaryKey(dynamicResolution)) {
                        DynamicResolutionSummaryKey.UNSUPPORTED_ES2 -> backendCap.dynamicResolutionUnsupportedSummary

                        DynamicResolutionSummaryKey.BATTERY_SAVER -> stringResource(
                            R.string.settings_graphics_dynamic_res_summary_battery_saver,
                        )

                        DynamicResolutionSummaryKey.CONSTRAINED_TIER -> stringResource(
                            R.string.settings_graphics_dynamic_res_summary_constrained,
                            controlCap.dynamicResolutionMinScalePercent,
                            controlCap.dynamicResolutionMaxScalePercent,
                        )

                        DynamicResolutionSummaryKey.ENABLED -> stringResource(
                            R.string.settings_graphics_dynamic_res_summary_on,
                        )

                        DynamicResolutionSummaryKey.DISABLED -> stringResource(
                            R.string.settings_graphics_dynamic_res_summary_off,
                        )
                    },
                    checked = controlCap.effectiveDynamicResolutionChecked(dynamicResolution),
                    enabled = backendCap.dynamicResolutionEnabled && controlCap.dynamicResolutionEnabled,
                    onCheckedChange = { host.setDynamicResolutionEnabled(it) },
                    titleAccessory = dynamicResBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_dynamic_res_toggle"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_predictive_preload),
                    summary = predictivePreloadSummaryText(
                        summaryKey = controlCap.predictivePreloadSummaryKey(predictivePreloading),
                        totalMipsDecoded = predictiveTelemetry.totalMipsDecoded,
                        totalMipsUpgraded = predictiveTelemetry.totalMipsUpgraded,
                    ),
                    checked = controlCap.effectivePredictivePreloadChecked(predictivePreloading),
                    enabled = controlCap.predictivePreloadEnabled,
                    onCheckedChange = { host.setPredictiveTexturePreloading(it) },
                    titleAccessory = controlCap.predictivePreloadBadgeKey?.localizedLabel()?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_predictive_preload_toggle"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_keep_world_bg),
                    summary = if (keepWorldInBackground) {
                        stringResource(R.string.settings_graphics_keep_world_bg_summary_active)
                    } else {
                        stringResource(R.string.settings_graphics_keep_world_bg_summary_off)
                    },
                    checked = keepWorldInBackground,
                    onCheckedChange = { host.setKeepWorldSceneInBackground(it) },
                    modifier = Modifier.testTag("settings_keep_world_background_toggle"),
                )
            }

            GraphicsSettingsTab.MESH_AVATARS -> {
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_lod_factor_label),
                    summary = stringResource(R.string.settings_graphics_lod_factor_summary),
                    value = lodFactor,
                    onValueChange = { host.setLodFactor(it) },
                    valueRange = WorldRenderOptimization.MIN_LOD_FACTOR..WorldRenderOptimization.MAX_LOD_FACTOR,
                    unit = SliderValueUnit.MULTIPLIER,
                    sliderModifier = Modifier.testTag("settings_lod_factor_slider"),
                )
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_max_arc_label),
                    summary = stringResource(R.string.settings_graphics_max_arc_summary),
                    value = maxArc.toFloat(),
                    onValueChange = { host.setMaxAvatarComplexity(it.toInt()) },
                    valueRange = 20_000f..350_000f,
                    unit = SliderValueUnit.INTEGER,
                    valueFormatter = { "${it.roundToInt()} ARC" },
                    sliderModifier = Modifier.testTag("settings_arc_slider"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_hw_bone_skinning),
                    summary = if (gpuSkinning) {
                        stringResource(R.string.settings_graphics_hw_bone_skinning_summary_active)
                    } else {
                        stringResource(R.string.settings_graphics_hw_bone_skinning_summary_off)
                    },
                    checked = gpuSkinning,
                    onCheckedChange = { host.setGpuSkinningEnabled(it) },
                    modifier = Modifier.testTag("settings_gpu_skinning_toggle"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_progressive_avatar_title),
                    summary = stringResource(R.string.settings_graphics_progressive_avatar_summary),
                    checked = auroraSettings.progressiveAvatarStreaming,
                    onCheckedChange = host::setAuroraProgressiveAvatarStreaming,
                    modifier = Modifier.testTag("settings_progressive_avatar_toggle"),
                )
                AvatarLoadingSilhouetteSection(
                    selectedMode = auroraSettings.avatarLoadingSilhouetteMode,
                    onSelectMode = host::setAuroraAvatarLoadingSilhouetteMode,
                )
            }

            GraphicsSettingsTab.LIGHTING -> {
                val effectiveShadowDetail = controlCap.effectiveShadowDetail(shadowDetail)
                backendCap.statusLine?.let { statusText ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceVariant.copy(alpha = 0.55f),
                        contentColor = cs.primary,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_lighting_gles_status"),
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_atmospheric_sky),
                    summary = when {
                        !backendCap.dynamicSkyIblEnabled -> backendCap.dynamicSkyIblUnsupportedSummary
                        skyIbl -> stringResource(R.string.settings_graphics_atmospheric_sky_summary_active)
                        else -> stringResource(R.string.settings_graphics_atmospheric_sky_summary_off)
                    },
                    checked = if (backendCap.dynamicSkyIblEnabled) skyIbl else false,
                    enabled = backendCap.dynamicSkyIblEnabled,
                    onCheckedChange = { host.setDynamicSkyIbl(it) },
                    titleAccessory = backendCap.dynamicSkyIblBadge?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_sky_ibl_toggle"),
                )
                ShadowDetailSettingsBlock(
                    backendCap = backendCap,
                    controlCap = controlCap,
                    effectiveShadowDetail = effectiveShadowDetail,
                    shadowScale = shadowScale,
                    onSelectShadowDetail = { host.setShadowDetail(it) },
                    onShadowScaleChange = { host.setShadowResolutionScale(it) },
                )
                val glowBadgeLabel = controlCap.glowBloomBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_glow_bloom),
                    summary = stringResource(
                        when (controlCap.glowBloomSummaryKey(glowOn)) {
                            GlowBloomSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_glow_summary_battery_saver
                            GlowBloomSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_glow_summary_constrained
                            GlowBloomSummaryKey.ENABLED -> R.string.settings_graphics_glow_summary_on
                            GlowBloomSummaryKey.DISABLED -> R.string.settings_graphics_glow_summary_off
                        },
                    ),
                    checked = controlCap.effectiveGlowBloomChecked(glowOn),
                    enabled = controlCap.glowBloomEnabled,
                    onCheckedChange = { host.setGlowOn(it) },
                    titleAccessory = glowBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_glow_toggle"),
                )
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.settings_graphics_aa_title))
                        controlCap.antiAliasingBadgeKey?.let { badgeKey ->
                            BackendCapabilityBadge(badgeKey.localizedLabel())
                        }
                    }
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        val effectiveAaMode = controlCap.effectiveAntiAliasingMode(antiAliasingMode)
                        for (mode in AntiAliasingMode.entries) {
                            ThemedHudChip(
                                label = stringResource(mode.shortLabelRes),
                                selected = effectiveAaMode == mode,
                                enabled = controlCap.isAntiAliasingModeEnabled(mode),
                                accent = panelAccent,
                                role = Role.RadioButton,
                                onClick = { host.setAntiAliasingMode(mode) },
                                modifier = Modifier.testTag("settings_aa_${mode.key}"),
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            when (controlCap.antiAliasingSummaryKey) {
                                AntiAliasingSummaryKey.GLES -> R.string.settings_graphics_aa_summary_gles
                                AntiAliasingSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_aa_summary_battery_saver
                                AntiAliasingSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_aa_summary_constrained
                                AntiAliasingSummaryKey.AVAILABLE -> R.string.settings_graphics_aa_summary
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.settings_graphics_ssao_title))
                        controlCap.ssaoBadgeKey?.let { badgeKey ->
                            BackendCapabilityBadge(badgeKey.localizedLabel())
                        }
                    }
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        val effectiveSsao = controlCap.effectiveSsaoQuality(ssaoQuality)
                        for (quality in SsaoQuality.entries) {
                            ThemedHudChip(
                                label = stringResource(quality.shortLabelRes),
                                selected = effectiveSsao == quality,
                                enabled = controlCap.ssaoEnabled,
                                accent = panelAccent,
                                role = Role.RadioButton,
                                onClick = { host.setSsaoQuality(quality) },
                                modifier = Modifier.testTag("settings_ssao_${quality.key}"),
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            when (controlCap.ssaoSummaryKey) {
                                SsaoSummaryKey.GLES -> R.string.settings_graphics_ssao_summary_gles
                                SsaoSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_ssao_summary_battery_saver
                                SsaoSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_ssao_summary_constrained
                                SsaoSummaryKey.AVAILABLE -> R.string.settings_graphics_ssao_summary
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                val ssrBadgeLabel = controlCap.ssrBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_ssr_title),
                    summary = stringResource(
                        when (controlCap.ssrSummaryKey(ssrEnabled, skyIbl)) {
                            SsrSummaryKey.GLES -> R.string.settings_graphics_ssr_summary_gles
                            SsrSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_ssr_summary_battery_saver
                            SsrSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_ssr_summary_constrained
                            SsrSummaryKey.NEEDS_IBL -> R.string.settings_graphics_ssr_summary_needs_ibl
                            SsrSummaryKey.ENABLED -> R.string.settings_graphics_ssr_summary_on
                            SsrSummaryKey.DISABLED -> R.string.settings_graphics_ssr_summary_off
                        },
                    ),
                    checked = controlCap.effectiveSsrChecked(ssrEnabled, skyIbl),
                    enabled = controlCap.isSsrEnabled(skyIbl),
                    onCheckedChange = { host.setSsrEnabled(it) },
                    titleAccessory = ssrBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_ssr_toggle"),
                )
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle(stringResource(R.string.settings_graphics_section_aurora_shaders))
                val godRaysChecked = controlCap.effectiveGodRaysChecked(auroraSettings.godRaysEnabled)
                val godRaysBadgeLabel = controlCap.godRaysBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_god_rays),
                    summary = stringResource(
                        when (controlCap.godRaysSummaryKey) {
                            OptionalPostFxSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_god_rays_summary_battery_saver
                            OptionalPostFxSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_god_rays_summary_constrained
                            OptionalPostFxSummaryKey.AVAILABLE -> R.string.settings_graphics_god_rays_summary
                        },
                    ),
                    checked = godRaysChecked,
                    enabled = controlCap.godRaysEnabled,
                    onCheckedChange = host::setAuroraGodRaysEnabled,
                    titleAccessory = godRaysBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_god_rays_toggle"),
                )
                if (godRaysChecked) {
                    ThemedLabeledSlider(
                        label = stringResource(R.string.settings_graphics_god_rays_intensity_label),
                        value = auroraSettings.godRaysIntensity,
                        onValueChange = host::setAuroraGodRaysIntensity,
                        valueRange = 0f..1f,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("settings_god_rays_intensity"),
                    )
                }
                val skyAuroraChecked = controlCap.effectiveSkyAuroraChecked(auroraSettings.skyAuroraEnabled)
                val skyAuroraBadgeLabel = controlCap.skyAuroraBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_sky_aurora),
                    summary = stringResource(
                        when (controlCap.skyAuroraSummaryKey) {
                            OptionalPostFxSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_sky_aurora_summary_battery_saver
                            OptionalPostFxSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_sky_aurora_summary_constrained
                            OptionalPostFxSummaryKey.AVAILABLE -> R.string.settings_graphics_sky_aurora_summary
                        },
                    ),
                    checked = skyAuroraChecked,
                    enabled = controlCap.skyAuroraEnabled,
                    onCheckedChange = host::setAuroraSkyEnabled,
                    titleAccessory = skyAuroraBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_sky_aurora_toggle"),
                )
                if (skyAuroraChecked) {
                    ThemedLabeledSlider(
                        label = stringResource(R.string.settings_graphics_sky_aurora_intensity_label),
                        value = auroraSettings.skyAuroraIntensity,
                        onValueChange = host::setAuroraSkyIntensity,
                        valueRange = 0f..1f,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("settings_sky_aurora_intensity"),
                    )
                }
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_fog_density_label),
                    summary = stringResource(R.string.settings_graphics_fog_density_summary),
                    value = auroraSettings.fogDensityMultiplier,
                    onValueChange = host::setAuroraFogDensityMultiplier,
                    valueRange = 0f..2f,
                    unit = SliderValueUnit.MULTIPLIER,
                    sliderModifier = Modifier.testTag("settings_fog_density_slider"),
                )
                val bloomStrengthBadgeLabel = controlCap.bloomStrengthBadgeKey?.localizedLabel()
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_bloom_strength_label),
                    summary = stringResource(
                        when (controlCap.bloomStrengthSummaryKey(glowOn)) {
                            BloomStrengthSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_bloom_strength_summary_battery_saver
                            BloomStrengthSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_bloom_strength_summary_constrained
                            BloomStrengthSummaryKey.ENABLED -> R.string.settings_graphics_bloom_strength_summary_on
                            BloomStrengthSummaryKey.NEEDS_GLOW -> R.string.settings_graphics_bloom_strength_summary_needs_glow
                        },
                    ),
                    value = auroraSettings.bloomStrength,
                    onValueChange = host::setAuroraBloomStrength,
                    valueRange = 0f..1.5f,
                    enabled = controlCap.isBloomStrengthEnabled(glowOn),
                    unit = SliderValueUnit.MULTIPLIER,
                    sliderModifier = Modifier.testTag("settings_bloom_strength_slider"),
                    titleAccessory = bloomStrengthBadgeLabel?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                )
            }

            GraphicsSettingsTab.HARDWARE -> {
                ThemedLabeledSlider(
                    label = stringResource(R.string.settings_graphics_vram_budget_label),
                    summary = stringResource(R.string.settings_graphics_vram_budget_summary),
                    value = vramBudgetMb.toFloat(),
                    onValueChange = { host.setVramBudgetMb(it.toInt()) },
                    valueRange = 64f..1024f,
                    unit = SliderValueUnit.MEGABYTES,
                    sliderModifier = Modifier.testTag("settings_vram_slider"),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ThemedSectionTitle(stringResource(R.string.settings_graphics_max_texture_res_title))
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (dim in WorldRenderOptimization.TEXTURE_RESOLUTION_TIERS) {
                            ThemedHudChip(
                                label = "${dim}px",
                                selected = maxTextureDimension == dim,
                                accent = panelAccent,
                                role = Role.RadioButton,
                                onClick = { host.setMaxTextureDimension(dim) },
                                modifier = Modifier.testTag("settings_max_texture_dim_$dim"),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_graphics_max_texture_res_summary),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_graphics_openxr_stereo),
                    summary = if (stereoPreview) {
                        stringResource(
                            R.string.settings_graphics_openxr_stereo_summary_active,
                            xrStatus.runtimeName,
                            LocaleFormatters.formatDecimal(xrIpdMm, decimals = 0),
                        )
                    } else {
                        stringResource(
                            R.string.settings_graphics_openxr_stereo_summary_off,
                            xrStatus.runtimeName,
                        )
                    },
                    checked = stereoPreview,
                    onCheckedChange = { host.setStereoPreviewEnabled(it) },
                    modifier = Modifier.testTag("settings_stereo_toggle"),
                )
                if (stereoPreview) {
                    ThemedLabeledSlider(
                        label = stringResource(R.string.settings_graphics_ipd_label),
                        value = xrIpdMm,
                        onValueChange = { host.setXrIpdMm(it) },
                        valueRange = 55f..74f,
                        unit = SliderValueUnit.MILLIMETERS,
                        sliderModifier = Modifier.testTag("settings_xr_ipd_slider"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_graphics_imu_head_tracking),
                        summary = if (xrStatus.hasRotationSensor) {
                            stringResource(R.string.settings_graphics_imu_head_tracking_summary_available)
                        } else {
                            stringResource(R.string.settings_graphics_imu_head_tracking_summary_unavailable)
                        },
                        checked = xrHeadTracking,
                        onCheckedChange = { host.setXrHeadTrackingEnabled(it) },
                        enabled = xrStatus.hasRotationSensor,
                        modifier = Modifier.testTag("settings_xr_headtrack_toggle"),
                    )
                }
            }
        }

        ThemedButton(
            onClick = { host.resetGraphicsToRecommended() },
            shape = SettingsThemeStyle.buttonShape(layout),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_graphics_reset_button"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.settings_graphics_settings_reset_graphics_to_recommended, stringResource(recommendedPreset.labelRes)))
        }
    }

    if (showSavePresetDialog) {
        val sanitized = SavedGraphicsPresetCodec.sanitizeName(newPresetName)
        ThemedDialog(
            title = stringResource(R.string.settings_graphics_settings_save_graphics_preset),
            onDismissRequest = { showSavePresetDialog = false },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        if (host.saveGraphicsPreset(sanitized)) {
                            showSavePresetDialog = false
                        }
                    },
                    enabled = sanitized.isNotEmpty(),
                    shape = SettingsThemeStyle.buttonShape(layout),
                    modifier = Modifier.testTag("settings_save_preset_confirm"),
                ) {
                    Text(stringResource(R.string.settings_graphics_settings_save))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { showSavePresetDialog = false },
                    modifier = Modifier.testTag("settings_save_preset_cancel"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
            },
        ) {
            Text(
                text = stringResource(R.string.settings_graphics_settings_store_your_current_draw_distance),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            ThemedTextField(
                value = newPresetName,
                onValueChange = { newPresetName = it.take(SavedGraphicsPresetCodec.MAX_PRESET_NAME_LENGTH) },
                label = { Text(stringResource(R.string.settings_graphics_settings_preset_name_e_g_clubbing)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_save_preset_input"),
            )
        }
    }
}

@Composable
private fun RenderEngineStatusCard(
    renderBackendStatus: RenderBackendStatus,
    onRetryRenderer: () -> Unit,
    onDismissNotice: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val hasRendererExplanation = renderBackendStatus.fallbackOccurred ||
        renderBackendStatus.autoSelectionReason != null ||
        renderBackendStatus.isRequestedDifferentFromActive
    val fallbackColors = cs.opaqueContainerColors(ContainerTone.TERTIARY)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (hasRendererExplanation) {
            fallbackColors.container
        } else {
            cs.surfaceVariant.copy(alpha = 0.55f)
        },
        contentColor = if (hasRendererExplanation) {
            fallbackColors.content
        } else {
            cs.onSurfaceVariant
        },
        border = BorderStroke(
            1.dp,
            if (hasRendererExplanation) {
                cs.tertiary.copy(alpha = 0.45f)
            } else {
                cs.outlineVariant.copy(alpha = 0.55f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .linkpointPoliteStatus(mergeDescendants = true)
            .testTag("settings_render_engine_status"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val activeBackendLabel = if (renderBackendStatus.activeBackend == RenderEngineBackend.FILAMENT) {
                renderBackendStatus.activeGraphicsApiLabel
            } else {
                stringResource(renderBackendStatus.activeBackend.displayNameRes)
            }
            val requestedBackendLabel = if (renderBackendStatus.requestedBackend == RenderEngineBackend.FILAMENT) {
                renderBackendStatus.requestedGraphicsApiLabel
            } else {
                stringResource(renderBackendStatus.requestedBackend.displayNameRes)
            }
            Text(
                text = stringResource(
                    R.string.render_engine_status_gpu,
                    renderBackendStatus.detectedGpuLabel,
                    activeBackendLabel,
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(
                    R.string.render_engine_status_requested_active,
                    requestedBackendLabel,
                    activeBackendLabel,
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("settings_render_engine_requested_active"),
            )
            val fallbackReason = renderBackendStatus.fallbackReason
            val autoSelectionReason = renderBackendStatus.autoSelectionReason
            val reasonText = when {
                autoSelectionReason == VulkanAutoSelectionReason.RuntimeCrashLatched ->
                    autoSelectionReason.formatLocalized()

                renderBackendStatus.fallbackOccurred && fallbackReason != null ->
                    fallbackReason.formatLocalized()

                autoSelectionReason != null ->
                    autoSelectionReason.formatLocalized()

                else -> null
            }
            if (reasonText != null) {
                Text(
                    text = reasonText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings_render_engine_reason"),
                )
            }
            val canRetryRenderer = renderBackendStatus.crashRecoveryReverted ||
                autoSelectionReason == VulkanAutoSelectionReason.RuntimeCrashLatched ||
                (renderBackendStatus.fallbackOccurred && renderBackendStatus.activeBackend == RenderEngineBackend.OPENGL_ES)
            val canDismissNotice = renderBackendStatus.crashRecoveryReverted ||
                (renderBackendStatus.fallbackOccurred && !renderBackendStatus.noticeDismissed)
            if (canRetryRenderer || canDismissNotice) {
                ThemedFlowActionRow(horizontalSpacing = 8.dp) {
                    if (canRetryRenderer) {
                        val retryLabelRes = if (
                            autoSelectionReason == VulkanAutoSelectionReason.RuntimeCrashLatched ||
                            (renderBackendStatus.crashRecoveryReverted && renderBackendStatus.requestedFilamentApi == FilamentGraphicsApi.VULKAN)
                        ) {
                            R.string.render_fallback_retry_vulkan
                        } else {
                            R.string.render_fallback_retry_filament
                        }
                        ThemedButton(
                            onClick = onRetryRenderer,
                            shape = SettingsThemeStyle.buttonShape(layout),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_render_engine_retry_button"),
                        ) {
                            Text(stringResource(retryLabelRes))
                        }
                    }
                    if (canDismissNotice) {
                        ThemedButton(
                            onClick = onDismissNotice,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_render_engine_dismiss_notice_button"),
                        ) {
                            Text(stringResource(R.string.render_fallback_dismiss_action))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun predictivePreloadSummaryText(
    summaryKey: PredictivePreloadSummaryKey,
    totalMipsDecoded: Long,
    totalMipsUpgraded: Long,
): String = when (summaryKey) {
    PredictivePreloadSummaryKey.BATTERY_SAVER -> stringResource(
        R.string.settings_graphics_predictive_preload_summary_battery_saver,
    )

    PredictivePreloadSummaryKey.CONSTRAINED_TIER -> stringResource(
        R.string.settings_graphics_predictive_preload_summary_constrained,
    )

    PredictivePreloadSummaryKey.ENABLED -> {
        val statsSuffix = predictivePreloadStatsSuffix(totalMipsDecoded, totalMipsUpgraded)
        stringResource(R.string.settings_graphics_predictive_preload_summary_active, statsSuffix)
    }

    PredictivePreloadSummaryKey.DISABLED -> stringResource(
        R.string.settings_graphics_predictive_preload_summary_off,
    )
}

@Composable
private fun ShadowDetailSettingsBlock(
    backendCap: RenderBackendCapabilities,
    controlCap: GraphicsControlCapabilities,
    effectiveShadowDetail: Int,
    shadowScale: Float,
    onSelectShadowDetail: (Int) -> Unit,
    onShadowScaleChange: (Float) -> Unit,
) {
    val layout = LocalLinkpointLayout.current
    val sunMoonSummary = when (controlCap.sunMoonShadowSummaryKey) {
        SunMoonShadowSummaryKey.UNSUPPORTED_ES2,
        SunMoonShadowSummaryKey.AVAILABLE,
        -> backendCap.sunMoonSummary

        SunMoonShadowSummaryKey.BATTERY_SAVER -> stringResource(
            R.string.settings_graphics_shadow_sun_moon_summary_battery_saver,
        )

        SunMoonShadowSummaryKey.CONSTRAINED_TIER -> stringResource(
            R.string.settings_graphics_shadow_sun_moon_summary_constrained,
        )
    }
    val projectorsSummary = when (controlCap.projectorsShadowSummaryKey) {
        ProjectorsShadowSummaryKey.GLES,
        ProjectorsShadowSummaryKey.AVAILABLE,
        -> backendCap.projectorsSummary

        ProjectorsShadowSummaryKey.BATTERY_SAVER -> stringResource(
            R.string.settings_graphics_shadow_projectors_summary_battery_saver,
        )

        ProjectorsShadowSummaryKey.CONSTRAINED_TIER -> stringResource(
            R.string.settings_graphics_shadow_projectors_summary_constrained,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = SettingsThemeStyle.formatTitle(
                stringResource(R.string.settings_graphics_shadows_title),
                layout,
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val shadowOptions = listOf(
                Triple(
                    0,
                    stringResource(R.string.settings_graphics_shadow_option_none),
                    stringResource(R.string.settings_graphics_shadow_option_none_summary),
                ),
                Triple(1, stringResource(R.string.settings_graphics_shadow_option_sun_moon), sunMoonSummary),
                Triple(
                    2,
                    stringResource(R.string.settings_graphics_shadow_option_sun_moon_projectors),
                    projectorsSummary,
                ),
            )
            for ((v, label, note) in shadowOptions) {
                val optionEnabled = when (v) {
                    0 -> true
                    1 -> controlCap.sunMoonShadowEnabled
                    else -> controlCap.projectorsShadowEnabled
                }
                val badge = when (v) {
                    1 -> controlCap.sunMoonShadowBadgeKey?.localizedLabel()
                    2 -> controlCap.projectorsShadowBadgeKey?.localizedLabel()
                    else -> null
                }
                ThemedRadioRow(
                    title = label,
                    summary = note,
                    selected = effectiveShadowDetail == v,
                    enabled = optionEnabled,
                    onClick = { onSelectShadowDetail(v) },
                    titleAccessory = badge?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_shadow_detail_$v"),
                )
            }
        }
        if (effectiveShadowDetail >= 1 && controlCap.sunMoonShadowEnabled) {
            Spacer(Modifier.height(4.dp))
            ThemedLabeledSlider(
                label = stringResource(R.string.settings_graphics_shadow_scale_label),
                value = shadowScale,
                onValueChange = onShadowScaleChange,
                valueRange = 0.5f..1.5f,
                unit = SliderValueUnit.MULTIPLIER,
                sliderModifier = Modifier.testTag("settings_shadow_scale_slider"),
            )
        }
    }
}

@Composable
private fun AvatarLoadingSilhouetteSection(
    selectedMode: app.linkpoint.core.env.AvatarLoadingSilhouetteMode,
    onSelectMode: (app.linkpoint.core.env.AvatarLoadingSilhouetteMode) -> Unit,
) {
    val layout = LocalLinkpointLayout.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = SettingsThemeStyle.formatTitle(
                stringResource(R.string.settings_graphics_avatar_silhouette_title),
                layout,
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ThemedRadioRow(
                title = stringResource(R.string.settings_graphics_avatar_silhouette_fresnel_title),
                summary = stringResource(R.string.settings_graphics_avatar_silhouette_fresnel_summary),
                selected = selectedMode == app.linkpoint.core.env.AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
                onClick = { onSelectMode(app.linkpoint.core.env.AvatarLoadingSilhouetteMode.FRESNEL_REVEAL) },
                modifier = Modifier.testTag(
                    "settings_avatar_silhouette_${app.linkpoint.core.env.AvatarLoadingSilhouetteMode.FRESNEL_REVEAL.prefKey}",
                ),
            )
            ThemedRadioRow(
                title = stringResource(R.string.settings_graphics_avatar_silhouette_simple_title),
                summary = stringResource(R.string.settings_graphics_avatar_silhouette_simple_summary),
                selected = selectedMode == app.linkpoint.core.env.AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE,
                onClick = { onSelectMode(app.linkpoint.core.env.AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE) },
                modifier = Modifier.testTag(
                    "settings_avatar_silhouette_${app.linkpoint.core.env.AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE.prefKey}",
                ),
            )
            ThemedRadioRow(
                title = stringResource(R.string.settings_graphics_avatar_silhouette_off_title),
                summary = stringResource(R.string.settings_graphics_avatar_silhouette_off_summary),
                selected = selectedMode == app.linkpoint.core.env.AvatarLoadingSilhouetteMode.OFF,
                onClick = { onSelectMode(app.linkpoint.core.env.AvatarLoadingSilhouetteMode.OFF) },
                modifier = Modifier.testTag(
                    "settings_avatar_silhouette_${app.linkpoint.core.env.AvatarLoadingSilhouetteMode.OFF.prefKey}",
                ),
            )
        }
    }
}

@Composable
private fun GraphicsQualityMasterSlider(
    exactPreset: GraphicsPreset?,
    sliderLevel: Int,
    onApplyPreset: (GraphicsPreset) -> Unit,
) {
    val presetLabels = GraphicsPreset.entries.associateWith { stringResource(it.labelRes) }
    val customPresetPrefix = stringResource(R.string.settings_graphics_status_custom, "%1\$s")
    ThemedLabeledSlider(
        label = stringResource(R.string.settings_graphics_perf_vs_quality_label),
        summary = exactPreset?.let { stringResource(it.summaryRes) }
            ?: stringResource(R.string.settings_graphics_perf_vs_quality_custom_summary),
        value = sliderLevel.toFloat(),
        onValueChange = { raw ->
            onApplyPreset(GraphicsPreset.byLevel(raw.roundToInt()))
        },
        valueRange = 0f..GraphicsPreset.entries.lastIndex.toFloat(),
        steps = GraphicsPreset.entries.size - 2,
        unit = SliderValueUnit.INTEGER,
        valueFormatter = { v ->
            val p = GraphicsPreset.byLevel(v.roundToInt())
            val pLabel = presetLabels[p] ?: p.label
            if (exactPreset == null) customPresetPrefix.format(pLabel) else pLabel
        },
        sliderModifier = Modifier.testTag("settings_graphics_quality_slider"),
    )
}

@androidx.annotation.StringRes
internal fun FrameRateCap.labelRes(): Int = when (this) {
    FrameRateCap.AUTO -> R.string.frame_rate_cap_auto
    FrameRateCap.FPS_24 -> R.string.frame_rate_cap_24
    FrameRateCap.FPS_30 -> R.string.frame_rate_cap_30
    FrameRateCap.FPS_45 -> R.string.frame_rate_cap_45
    FrameRateCap.FPS_60 -> R.string.frame_rate_cap_60
}
