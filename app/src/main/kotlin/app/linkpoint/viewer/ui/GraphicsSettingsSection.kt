package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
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
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.xr.OpenXrSessionManager
import kotlin.math.roundToInt

private enum class GraphicsSettingsTab(val label: String) {
    GENERAL("General"),
    MESH_AVATARS("Mesh & Avatars"),
    LIGHTING("Lighting & Shadows"),
    HARDWARE("Hardware & XR"),
}

private const val FILAMENT_ONLY_BADGE = "Filament only"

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

internal typealias ShadowBackendCapability = RenderBackendCapabilities

internal fun resolveShadowBackendCapability(status: RenderBackendStatus): RenderBackendCapabilities = resolveRenderBackendCapabilities(status)

internal fun resolveRenderBackendCapabilities(status: RenderBackendStatus): RenderBackendCapabilities {
    val isGles = status.activeBackend == RenderEngineBackend.OPENGL_ES
    val isEs2Only = isGles && status.detectedGlesMajor in 1..2
    val sunMoonEnabled = !isEs2Only
    val projectorsEnabled = !isGles
    val sunMoonSummary = when {
        isEs2Only -> "Requires OpenGL ES 3.0+ (unavailable on OpenGL ES 2.0)"
        isGles -> "Single-map PCF directional Sun/Moon shadows on OpenGL ES 3.0"
        else -> "4-cascade PCF directional Sun/Moon shadow maps"
    }
    val projectorsSummary = if (isGles) {
        "Spot projector shadow maps require the Filament PBR engine"
    } else {
        "Directional CSM + contact shadows + spot projectors"
    }
    val statusLine = if (isGles) {
        val capabilitySuffix = if (isEs2Only) "OpenGL ES 2.0 fallback (shadows off)" else "glTF 2.0 PBR active"
        "Detected GPU: ${status.detectedGlesLabel} · Active: ${status.activeBackend.shortLabel} · $capabilitySuffix"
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
            "Dynamic resolution scaling requires OpenGL ES 3.0+ (unavailable on OpenGL ES 2.0)"
        } else {
            null
        },
        dynamicSkyIblEnabled = !isGles,
        dynamicSkyIblBadge = filamentBadge,
        dynamicSkyIblUnsupportedSummary = if (isGles) {
            "Dynamic sky image-based lighting (IBL) requires the Filament PBR engine"
        } else {
            null
        },
        auroraWeatherEnabled = true,
        auroraWeatherBadge = null,
        cinematicLookEnabled = !isEs2Only,
        cinematicLookBadge = if (isEs2Only) "ES 3.0+" else null,
        phototoolsGlesNotice = when {
            isEs2Only -> "OpenGL ES 2.0 active · Dynamic resolution requires ES 3.0+; Sky IBL and spot projectors require Filament PBR"
            isGles -> "OpenGL ES active · Sky IBL and spot projectors require Filament PBR"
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

internal fun bindLifecycleStartStop(
    lifecycle: Lifecycle,
    onStart: () -> Unit,
    onStop: () -> Unit,
): () -> Unit {
    var isStarted = false
    fun startIfNeeded() {
        if (!isStarted) {
            isStarted = true
            onStart()
        }
    }
    fun stopIfNeeded() {
        if (isStarted) {
            isStarted = false
            onStop()
        }
    }
    val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> startIfNeeded()
            Lifecycle.Event.ON_STOP -> stopIfNeeded()
            else -> Unit
        }
    }
    lifecycle.addObserver(observer)
    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        startIfNeeded()
    }
    return {
        lifecycle.removeObserver(observer)
        stopIfNeeded()
    }
}

/**
 * Second Life–style Preferences → Graphics panel with:
 * - 7-step **Quality and Speed** slider (`Low` → `Ultra`) + quick-jump tier chips
 * - User-saved named **Graphics Presets** (Save / Load / Delete / Reset to Mid)
 * - Categorized custom tuning (**General**, **Mesh & Avatars**, **Lighting & Shadows**, **Hardware & XR**)
 * Styled automatically for the active Layout Pack and Palette Preset Group.
 */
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
    val pictureInPictureEnabled by host.pictureInPictureEnabled.collectAsState()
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
    val displayTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
    val previewVSyncDecision = remember(vsyncMode, frameRateCap, displayTelemetry) {
        AdaptiveVSyncController().resolve(
            mode = vsyncMode,
            displayRefreshHz = displayTelemetry.refreshRateHz,
            power = displayTelemetry.powerState,
            userFrameRateCap = frameRateCap,
        )
    }

    var selectedTab by rememberSaveable { mutableStateOf(GraphicsSettingsTab.GENERAL) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }

    val deviceTier by host.deviceTierState.collectAsState()
    val deviceHardwareProfile by host.deviceHardwareProfile.collectAsState()
    val controlCap = remember(renderBackendStatus, deviceTier, batterySaver) {
        resolveGraphicsControlCapabilities(
            status = renderBackendStatus,
            deviceTier = deviceTier,
            batterySaverEnabled = batterySaver,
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
        activeSavedPreset != null -> "Preset: ${activeSavedPreset.name}"
        exactPreset != null -> exactPreset.label
        else -> "Custom (~${GraphicsPreset.byLevel(sliderLevel).label})"
    }

    val panelAccent = SettingsThemeStyle.sectionAccent(SettingsSectionRole.GRAPHICS, presetGroup, cs, lp)
    val performHaptic = app.linkpoint.viewer.ui.components.rememberHapticPerformer()

    val batterySuffix = if (batterySaver) " · Battery Saver (30 FPS)" else ""

    ThemedToolPanel(
        title = stringResource(R.string.settings_graphics_panel_title),
        subtitle = "$statusLabel · ${drawDistanceMeters.roundToInt()}m draw · $maxDrawnObjects objs · ${"%.2fx".format(lodFactor)} LOD$batterySuffix",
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
                        recommendedPreset.label,
                    ),
                )
            }
        },
    ) {
        // ---- 0. Mobile Power Efficiency & Adaptive V-Sync ----
        ThemedSwitchRow(
            title = "Battery Saver",
            summary = if (batterySaver) {
                "Active — 3D resolution reduced (50%–72% scale) and framerate capped at 30 FPS to extend mobile battery life"
            } else {
                "Off — reduces 3D render resolution and caps framerate to 30 FPS for mobile power efficiency"
            },
            checked = batterySaver,
            onCheckedChange = { host.setBatterySaverEnabled(it) },
            modifier = Modifier.testTag("settings_battery_saver_toggle"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle("V-Sync & Frame Pacing")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (mode in VSyncMode.entries) {
                    ThemedHudChip(
                        label = mode.shortLabel,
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
                text = stringResource(R.string.settings_graphics_settings_live_target, vsyncMode.summary, previewVSyncDecision.statusBadge, powerLabel),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("settings_vsync_live_summary"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle(stringResource(R.string.frame_rate_cap_title))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
        ThemedSectionTitle("Quality and Speed (Low to Ultra)")
        Text(
            text = stringResource(
                R.string.settings_graphics_settings_detected_tier,
                detectedTierLabel,
                recommendedPreset.label,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("settings_graphics_detected_tier"),
        )

        ThemedLabeledSlider(
            label = "Performance vs. Quality",
            summary = exactPreset?.summary
                ?: "Custom settings — move slider or pick a tier to apply a standard Second Life quality profile",
            value = sliderLevel.toFloat(),
            onValueChange = { raw ->
                val target = GraphicsPreset.byLevel(raw.roundToInt())
                host.applyGraphicsPreset(target)
            },
            valueRange = 0f..GraphicsPreset.entries.lastIndex.toFloat(),
            steps = GraphicsPreset.entries.size - 2,
            unit = SliderValueUnit.INTEGER,
            valueFormatter = { v ->
                val p = GraphicsPreset.byLevel(v.roundToInt())
                if (exactPreset == null) "Custom (${p.label})" else p.label
            },
            sliderModifier = Modifier.testTag("settings_graphics_quality_slider"),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (preset in GraphicsPreset.entries) {
                ThemedHudChip(
                    label = preset.shortLabel,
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
                title = "Saved Graphics Presets (${savedPresets.size}/${SavedGraphicsPresetCodec.MAX_SAVED_PRESETS})",
                modifier = Modifier.weight(1f),
            )
            ThemedHudChip(
                label = "Save",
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
                        color = if (isCurrent) cs.primaryContainer.copy(alpha = 0.4f) else cs.surfaceContainerLow,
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
                                    contentDescription = "Delete saved preset ${preset.name}",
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
        ThemedSectionTitle("Custom Graphics Settings")

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (tab in GraphicsSettingsTab.entries) {
                ThemedHudChip(
                    label = tab.label,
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
                ThemedSectionTitle("3D Render Engine")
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (renderBackendStatus.fallbackOccurred) {
                        cs.tertiaryContainer.copy(alpha = 0.85f)
                    } else {
                        cs.surfaceVariant.copy(alpha = 0.55f)
                    },
                    contentColor = if (renderBackendStatus.fallbackOccurred) {
                        cs.onTertiaryContainer
                    } else {
                        cs.onSurfaceVariant
                    },
                    border = BorderStroke(
                        1.dp,
                        if (renderBackendStatus.fallbackOccurred) {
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
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val activeBackendLabel = if (renderBackendStatus.activeBackend == RenderEngineBackend.FILAMENT) {
                            renderBackendStatus.activeGraphicsApiLabel
                        } else {
                            stringResource(renderBackendStatus.activeBackend.displayNameRes)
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
                        val fallbackReason = renderBackendStatus.fallbackReason
                        if (renderBackendStatus.fallbackOccurred && fallbackReason != null) {
                            Text(
                                text = fallbackReason.formatLocalized(),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedLabeledSlider(
                    label = "Draw Distance",
                    summary = "Visibility horizon for prims, meshes, and residents (32m–512m, SL standard)",
                    value = drawDistanceMeters,
                    onValueChange = { host.setDrawDistanceMeters(it) },
                    valueRange = WorldRenderOptimization.MIN_DRAW_DISTANCE_METERS..WorldRenderOptimization.MAX_DRAW_DISTANCE_METERS,
                    unit = SliderValueUnit.METERS,
                    sliderModifier = Modifier.testTag("settings_draw_distance_slider"),
                )
                ThemedLabeledSlider(
                    label = "Max Rendered Objects",
                    summary = "Caps simultaneous visible objects closest to the camera to prevent CPU/GPU stalls",
                    value = maxDrawnObjects.toFloat(),
                    onValueChange = { host.setMaxDrawnObjects(it.roundToInt()) },
                    valueRange = WorldRenderOptimization.MIN_DRAWN_OBJECTS.toFloat()..WorldRenderOptimization.MAX_DRAWN_OBJECTS.toFloat(),
                    unit = SliderValueUnit.INTEGER,
                    sliderModifier = Modifier.testTag("settings_max_objects_slider"),
                )
                val dynamicResBadgeLabel = backendCap.dynamicResolutionBadge
                    ?: controlCap.dynamicResolutionBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = "Dynamic resolution scaling",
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
                    title = "Predictive Texture Preloading",
                    summary = if (predictivePreloading) {
                        val statsSuffix = if (predictiveTelemetry.totalMipsDecoded > 0L || predictiveTelemetry.totalMipsUpgraded > 0L) {
                            " · ${predictiveTelemetry.totalMipsDecoded} preview mips preloaded, ${predictiveTelemetry.totalMipsUpgraded} upgraded"
                        } else {
                            ""
                        }
                        "Active — preloads low-res mipmaps (32–128px) in the expanded frustum before objects enter view$statsSuffix"
                    } else {
                        "Off — textures load only after objects enter the active viewport"
                    },
                    checked = predictivePreloading,
                    onCheckedChange = { host.setPredictiveTexturePreloading(it) },
                    modifier = Modifier.testTag("settings_predictive_preload_toggle"),
                )
                ThemedSwitchRow(
                    title = "Keep 3D World Ready in Background",
                    summary = if (keepWorldInBackground) {
                        "Active — pauses GPU drawing when swapping to IMs, Chat, Map, or More without rebuilding the 3D scene"
                    } else {
                        "Off — destroys and rebuilds the 3D view every time you leave the World tab (saves RAM on low-memory devices)"
                    },
                    checked = keepWorldInBackground,
                    onCheckedChange = { host.setKeepWorldSceneInBackground(it) },
                    modifier = Modifier.testTag("settings_keep_world_background_toggle"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_pip_title),
                    summary = if (pictureInPictureEnabled) {
                        stringResource(R.string.settings_pip_summary_on)
                    } else {
                        stringResource(R.string.settings_pip_summary_off)
                    },
                    checked = pictureInPictureEnabled,
                    onCheckedChange = { host.setPictureInPictureEnabled(it) },
                    modifier = Modifier.testTag("settings_pip_mode_toggle"),
                )
            }

            GraphicsSettingsTab.MESH_AVATARS -> {
                ThemedLabeledSlider(
                    label = "Object & Mesh Detail (LOD Factor)",
                    summary = "Matches RenderVolumeLODFactor (0.5x–4.0x). Higher keeps distant mesh detail; lower boosts FPS",
                    value = lodFactor,
                    onValueChange = { host.setLodFactor(it) },
                    valueRange = WorldRenderOptimization.MIN_LOD_FACTOR..WorldRenderOptimization.MAX_LOD_FACTOR,
                    unit = SliderValueUnit.MULTIPLIER,
                    sliderModifier = Modifier.testTag("settings_lod_factor_slider"),
                )
                ThemedLabeledSlider(
                    label = "Max Avatar Complexity (ARC)",
                    summary = "Residents exceeding this score render as tinted JellyDoll silhouettes to protect framerate",
                    value = maxArc.toFloat(),
                    onValueChange = { host.setMaxAvatarComplexity(it.toInt()) },
                    valueRange = 20_000f..350_000f,
                    unit = SliderValueUnit.INTEGER,
                    valueFormatter = { "${it.roundToInt()} ARC" },
                    sliderModifier = Modifier.testTag("settings_arc_slider"),
                )
                ThemedSwitchRow(
                    title = "Hardware Bone Skinning (GPU)",
                    summary = if (gpuSkinning) {
                        "Rigged avatars & Animesh skin on GPU via Filament's core prim materials"
                    } else {
                        "Off — CPU vertex skinning fallback for all rigged meshes"
                    },
                    checked = gpuSkinning,
                    onCheckedChange = { host.setGpuSkinningEnabled(it) },
                    modifier = Modifier.testTag("settings_gpu_skinning_toggle"),
                )
                ThemedSwitchRow(
                    title = "Progressive Avatar Load-In",
                    summary = "Streams your avatar, nearby residents, and worn attachments ahead of world scenery",
                    checked = auroraSettings.progressiveAvatarStreaming,
                    onCheckedChange = host::setAuroraProgressiveAvatarStreaming,
                    modifier = Modifier.testTag("settings_progressive_avatar_toggle"),
                )
            }

            GraphicsSettingsTab.LIGHTING -> {
                val effectiveShadowDetail = backendCap.effectiveSelectedDetail(shadowDetail)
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
                    title = "Atmospheric / Dynamic Sky Lighting",
                    summary = when {
                        !backendCap.dynamicSkyIblEnabled -> backendCap.dynamicSkyIblUnsupportedSummary
                        skyIbl -> "Sky, reflections and IBL lighting follow the region's EEP day cycle"
                        else -> "Off — flat sky and legacy ambient lighting"
                    },
                    checked = if (backendCap.dynamicSkyIblEnabled) skyIbl else false,
                    enabled = backendCap.dynamicSkyIblEnabled,
                    onCheckedChange = { host.setDynamicSkyIbl(it) },
                    titleAccessory = backendCap.dynamicSkyIblBadge?.let { badgeLabel ->
                        { BackendCapabilityBadge(badgeLabel) }
                    },
                    modifier = Modifier.testTag("settings_sky_ibl_toggle"),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = SettingsThemeStyle.formatTitle("Shadows", layout),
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
                            Triple(0, "None", "No shadow maps (fastest)"),
                            Triple(1, "Sun / Moon", backendCap.sunMoonSummary),
                            Triple(2, "Sun / Moon + Projectors", backendCap.projectorsSummary),
                        )
                        for ((v, label, note) in shadowOptions) {
                            val optionEnabled = when (v) {
                                0 -> true
                                1 -> backendCap.sunMoonEnabled
                                else -> backendCap.projectorsEnabled
                            }
                            val badge = when (v) {
                                1 -> backendCap.sunMoonBadge
                                2 -> backendCap.projectorsBadge
                                else -> null
                            }
                            ThemedRadioRow(
                                title = label,
                                summary = note,
                                selected = effectiveShadowDetail == v,
                                enabled = optionEnabled,
                                onClick = { host.setShadowDetail(v) },
                                titleAccessory = badge?.let { badgeLabel ->
                                    { BackendCapabilityBadge(badgeLabel) }
                                },
                                modifier = Modifier.testTag("settings_shadow_detail_$v"),
                            )
                        }
                    }
                    if (effectiveShadowDetail >= 1 && backendCap.sunMoonEnabled) {
                        Spacer(Modifier.height(4.dp))
                        ThemedLabeledSlider(
                            label = "Shadow Map Resolution Scale",
                            value = shadowScale,
                            onValueChange = { host.setShadowResolutionScale(it) },
                            valueRange = 0.5f..1.5f,
                            unit = SliderValueUnit.MULTIPLIER,
                            sliderModifier = Modifier.testTag("settings_shadow_scale_slider"),
                        )
                    }
                }
                val glowBadgeLabel = controlCap.glowBloomBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = "Glow / Bloom",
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val effectiveAaMode = controlCap.effectiveAntiAliasingMode(antiAliasingMode)
                        for (mode in AntiAliasingMode.entries) {
                            ThemedHudChip(
                                label = mode.shortLabel,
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val effectiveSsao = controlCap.effectiveSsaoQuality(ssaoQuality)
                        for (quality in SsaoQuality.entries) {
                            ThemedHudChip(
                                label = quality.shortLabel,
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
                ThemedSectionTitle("Aurora Atmosphere & Shaders")
                val godRaysChecked = controlCap.effectiveGodRaysChecked(auroraSettings.godRaysEnabled)
                val godRaysBadgeLabel = controlCap.godRaysBadgeKey?.localizedLabel()
                ThemedSwitchRow(
                    title = "Sun & Moon God Rays",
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
                        label = "God-Ray Intensity",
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
                    title = "Night & Twilight Sky Aurora",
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
                        label = "Sky Aurora Intensity",
                        value = auroraSettings.skyAuroraIntensity,
                        onValueChange = host::setAuroraSkyIntensity,
                        valueRange = 0f..1f,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("settings_sky_aurora_intensity"),
                    )
                }
                ThemedLabeledSlider(
                    label = "Atmospheric Fog Density",
                    summary = "Scales height-aware atmospheric haze and directional sun inscatter",
                    value = auroraSettings.fogDensityMultiplier,
                    onValueChange = host::setAuroraFogDensityMultiplier,
                    valueRange = 0f..2f,
                    unit = SliderValueUnit.MULTIPLIER,
                    sliderModifier = Modifier.testTag("settings_fog_density_slider"),
                )
                val bloomStrengthBadgeLabel = controlCap.bloomStrengthBadgeKey?.localizedLabel()
                ThemedLabeledSlider(
                    label = "Bloom Glow Strength",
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
                    label = "GPU Texture Memory (VRAM Budget)",
                    summary = "Caps decoded GPU texture memory with LRU eviction for smooth mobile performance",
                    value = vramBudgetMb.toFloat(),
                    onValueChange = { host.setVramBudgetMb(it.toInt()) },
                    valueRange = 64f..1024f,
                    unit = SliderValueUnit.MEGABYTES,
                    sliderModifier = Modifier.testTag("settings_vram_slider"),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ThemedSectionTitle(stringResource(R.string.settings_graphics_max_texture_res_title))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    title = "OpenXR / Stereo Dual-Eye Mode",
                    summary = "Runtime: ${xrStatus.runtimeName}" +
                        if (stereoPreview) " · Active (%.0f mm IPD)".format(xrIpdMm) else " · Off",
                    checked = stereoPreview,
                    onCheckedChange = { host.setStereoPreviewEnabled(it) },
                    modifier = Modifier.testTag("settings_stereo_toggle"),
                )
                if (stereoPreview) {
                    ThemedLabeledSlider(
                        label = "Interpupillary Distance (IPD)",
                        value = xrIpdMm,
                        onValueChange = { host.setXrIpdMm(it) },
                        valueRange = 55f..74f,
                        unit = SliderValueUnit.MILLIMETERS,
                        sliderModifier = Modifier.testTag("settings_xr_ipd_slider"),
                    )
                    ThemedSwitchRow(
                        title = "Hardware IMU Head Tracking",
                        summary = if (xrStatus.hasRotationSensor) {
                            "Uses device rotation sensor to steer stereo view"
                        } else {
                            "No rotation-vector sensor detected on this device"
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
            Text(stringResource(R.string.settings_graphics_settings_reset_graphics_to_recommended, recommendedPreset.label))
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

@androidx.annotation.StringRes
internal fun FrameRateCap.labelRes(): Int = when (this) {
    FrameRateCap.AUTO -> R.string.frame_rate_cap_auto
    FrameRateCap.FPS_24 -> R.string.frame_rate_cap_24
    FrameRateCap.FPS_30 -> R.string.frame_rate_cap_30
    FrameRateCap.FPS_45 -> R.string.frame_rate_cap_45
    FrameRateCap.FPS_60 -> R.string.frame_rate_cap_60
}
