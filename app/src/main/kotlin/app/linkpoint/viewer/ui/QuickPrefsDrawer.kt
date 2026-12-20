package app.linkpoint.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.Sky
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.ThumbstickPlacement
import app.linkpoint.viewer.localizedShortLabel
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.world.FrameRateCap
import kotlin.math.roundToInt

/**
 * Compact, theme-adapted in-world **Quick-Prefs** sheet (inspired by Firestorm Quick Preferences),
 * directly accessible from the World HUD cockpit bar without duplicating movement, flight, hover,
 * or camera controls owned by the thumb-zone HUD and Cam bottom sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickPrefsDrawer(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
    hasGyroSensor: Boolean = true,
    stereoEnabled: Boolean = false,
    onRecenterGyro: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val thumbstickPlacement by host.thumbstickPlacement.collectAsState()
    val joystickHorizontalMode by host.joystickHorizontalMode.collectAsState()
    val doubleTapLandAction by host.doubleTapLandAction.collectAsState()
    val hudOverlayLayout by host.hudOverlayLayoutSettings.collectAsState()
    val handheldGyroEnabled by host.handheldGyroEnabled.collectAsState()
    val disableCameraConstraints by host.disableCameraConstraints.collectAsState()
    val drawDistance by host.drawDistanceMeters.collectAsState()
    val maxComplexity by host.maxAvatarComplexity.collectAsState()
    val glowOn by host.glowOn.collectAsState()
    val batterySaver by host.batterySaverEnabled.collectAsState()
    val frameRateCap by host.frameRateCap.collectAsState()
    val showHoverText by host.showHoverText.collectAsState()
    val showAvatarNameplates by host.showAvatarNameplates.collectAsState()
    val showPropertyLines by host.showPropertyLines.collectAsState()
    val showLandOwners by host.showLandOwners.collectAsState()
    val banLineMode by host.banLineMode.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()
    val renderDebugFilter by host.renderDebugFilter.collectAsState()
    val presenceCfg by host.session.presenceConfig.collectAsState()
    val phototoolsSky by host.phototoolsSkyState.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val envLockedByRlva = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canSetEnvironment()
    }
    var showMyEnvironments by remember { mutableStateOf(false) }
    val audioCfg by host.audioSettings.collectAsState()
    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    ThemedToolPanel(
        title = stringResource(R.string.world_quick_prefs_panel_title),
        subtitle = stringResource(R.string.world_quick_prefs_subtitle),
        accentColor = cs.primary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "quick_prefs_collapse_toggle",
            )
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        playCloseSound = false,
        modifier = modifier.testTag("world_quick_prefs_drawer"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Curated on-device Quick Routines strip
            QuickRoutinesSection(host = host)

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Unified Privacy Shield one-tap toggle
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_privacy_section))
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_privacy_shield_title),
                summary = if (privacyShield.screenRecordingActive) {
                    stringResource(R.string.world_quick_prefs_privacy_shield_recording_summary)
                } else {
                    stringResource(R.string.world_quick_prefs_privacy_shield_summary)
                },
                checked = privacyShield.isActive,
                enabled = !privacyShield.screenRecordingActive,
                onCheckedChange = host::setPrivacyShieldManualEnabled,
                modifier = Modifier.testTag("quick_prefs_privacy_shield"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Global HUD Overlays Scaling & Viewport Edge Padding
            ThemedSectionTitle(stringResource(R.string.hud_layout_section_title))
            HudOverlayLayoutControls(
                settings = hudOverlayLayout,
                onGlobalScaleChange = host::setGlobalHudScale,
                onHorizontalPaddingChange = host::setHudHorizontalPadding,
                onTopPaddingChange = host::setHudTopPadding,
                onBottomPaddingChange = host::setHudBottomPadding,
                onSelectPreset = host::applyHudPaddingPreset,
                onReset = host::resetHudOverlayLayoutSettings,
                tagPrefix = "quick_prefs_hud_layout",
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Presence quick bar
            ThemedSectionTitle(stringResource(R.string.automation_step_presence))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (status in PresenceStatus.entries) {
                    ThemedChip(
                        selected = presenceCfg.status == status,
                        onClick = { host.setPresenceStatus(status) },
                        label = { Text(status.localizedShortLabel()) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_presence_${status.name.lowercase()}"),
                    )
                }
            }
            ThemedChip(
                selected = presenceCfg.autoResponseEnabled,
                onClick = { host.setAutoResponseEnabled(!presenceCfg.autoResponseEnabled) },
                label = { Text(stringResource(R.string.world_quick_prefs_presence_auto_response)) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("quick_prefs_presence_auto_response"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Camera Motion (Handheld Gyroscope Look + Recenter)
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_camera_motion_section))
            val gyroSummary = when {
                !hasGyroSensor -> stringResource(R.string.world_quick_prefs_gyro_unavailable)
                stereoEnabled -> stringResource(R.string.world_quick_prefs_gyro_paused_stereo)
                else -> stringResource(R.string.world_quick_prefs_gyro_look_summary)
            }
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_gyro_look_title),
                summary = gyroSummary,
                checked = handheldGyroEnabled && hasGyroSensor,
                enabled = hasGyroSensor,
                onCheckedChange = host::setHandheldGyroEnabled,
                modifier = Modifier.testTag("quick_prefs_gyro_look"),
            )
            if (hasGyroSensor) {
                ThemedChip(
                    onClick = onRecenterGyro,
                    enabled = handheldGyroEnabled && !stereoEnabled,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.MyLocation,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.world_gyro_recenter_chip)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("quick_prefs_gyro_recenter"),
                )
            }
            val constraintsShape = look.tileShape
            val constraintsRowModifier = if (disableCameraConstraints) {
                Modifier
                    .clip(constraintsShape)
                    .background(cs.primaryContainer.copy(alpha = 0.14f), constraintsShape)
                    .border(1.dp, cs.primary.copy(alpha = 0.35f), constraintsShape)
            } else {
                Modifier
            }.padding(horizontal = 10.dp, vertical = 2.dp)
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_disable_camera_constraints_title),
                summary = stringResource(R.string.world_quick_prefs_disable_camera_constraints_summary),
                checked = disableCameraConstraints,
                onCheckedChange = host::setDisableCameraConstraints,
                modifier = constraintsRowModifier.testTag("quick_prefs_disable_camera_constraints"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Audio & Chimes quick mute controls
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_audio_section))
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_audio_master_mute),
                checked = audioCfg.masterMuted,
                onCheckedChange = { muted -> host.setAudio { it.copy(masterMuted = muted) } },
                invertAudioCue = true,
                modifier = Modifier.testTag("quick_prefs_audio_master_mute"),
            )
            SoundRadarModeSelector(
                selectedMode = audioCfg.soundRadarMode,
                onSelectMode = { mode -> host.setAudio { it.copy(soundRadarMode = mode) } },
                tagPrefix = "quick_prefs_sound_radar",
                showSummary = false,
            )
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_audio_ui_chimes),
                checked = audioCfg.uiSoundsOn,
                onCheckedChange = { enabled -> host.setAudio { it.copy(uiSoundsOn = enabled) } },
                modifier = Modifier.testTag("quick_prefs_audio_ui_chimes"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.sound_ui_interaction_cues_title),
                summary = stringResource(R.string.sound_ui_interaction_cues_summary),
                checked = audioCfg.uiInteractionSoundsOn,
                enabled = audioCfg.effectiveUiOn,
                onCheckedChange = { enabled -> host.setAudio { it.copy(uiInteractionSoundsOn = enabled) } },
                modifier = Modifier.testTag("quick_prefs_audio_ui_interaction"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_audio_spoken_readout),
                summary = stringResource(R.string.world_quick_prefs_audio_spoken_readout_summary),
                checked = audioCfg.spokenReadoutEnabled,
                onCheckedChange = { enabled -> host.setAudio { it.copy(spokenReadoutEnabled = enabled) } },
                modifier = Modifier.testTag("quick_prefs_audio_spoken_readout"),
            )
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                val quickAudioCategories = listOf(
                    Triple(UiSoundCategory.CHAT, R.string.world_quick_prefs_audio_chat, "chat"),
                    Triple(UiSoundCategory.IM_AND_GROUPS, R.string.world_quick_prefs_audio_im_groups, "im_groups"),
                    Triple(UiSoundCategory.INVENTORY_AND_COMMERCE, R.string.world_quick_prefs_audio_offers, "inventory_commerce"),
                    Triple(UiSoundCategory.WORLD_EVENTS, R.string.world_quick_prefs_audio_world, "world_events"),
                    Triple(UiSoundCategory.CAMERA_AND_UI, R.string.world_quick_prefs_audio_camera, "camera_ui"),
                )
                for ((category, labelRes, tagSuffix) in quickAudioCategories) {
                    val categoryEnabled = audioCfg.isCategoryEnabled(category)
                    ThemedChip(
                        selected = categoryEnabled && audioCfg.uiSoundsOn,
                        enabled = audioCfg.uiSoundsOn,
                        onClick = { host.setAudio { it.withCategoryEnabled(category, !categoryEnabled) } },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_audio_$tagSuffix"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Thumbstick Placement (Left / Right / Auto-Hide)
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_thumbstick_section))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (placement in ThumbstickPlacement.entries) {
                    ThemedChip(
                        selected = thumbstickPlacement == placement,
                        onClick = { host.setThumbstickPlacement(placement) },
                        label = { Text(stringResource(placement.labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_thumbstick_${placement.name.lowercase()}"),
                    )
                }
            }

            // Joystick Horizontal Mode (Turn / Strafe)
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_joystick_horizontal_section))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (mode in JoystickHorizontalMode.entries) {
                    ThemedChip(
                        selected = joystickHorizontalMode == mode,
                        onClick = { host.setJoystickHorizontalMode(mode) },
                        label = {
                            Text(
                                stringResource(
                                    if (mode == JoystickHorizontalMode.STRAFE) {
                                        R.string.world_joystick_mode_strafe
                                    } else {
                                        R.string.world_joystick_mode_turn
                                    },
                                ),
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_joystick_horizontal_${mode.name.lowercase()}"),
                    )
                }
            }

            // Double-Tap on Land (None / Auto-pilot Walk / Local Teleport)
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_double_tap_land_section))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (action in DoubleTapLandAction.entries) {
                    ThemedChip(
                        selected = doubleTapLandAction == action,
                        onClick = { host.setDoubleTapLandAction(action) },
                        label = { Text(stringResource(action.labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_double_tap_land_${action.name.lowercase()}"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // EEP Sky Quick Presets
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_sky_lighting))
            if (envLockedByRlva) {
                Text(
                    text = stringResource(R.string.world_phototools_sky_env_locked_rlva),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    modifier = Modifier.testTag("quick_prefs_rlva_env_locked"),
                )
            }
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                ThemedChip(
                    selected = phototoolsSky.activeAssetId != null,
                    enabled = !envLockedByRlva,
                    onClick = { if (!envLockedByRlva) showMyEnvironments = true },
                    label = {
                        Text(
                            if (phototoolsSky.activeAssetId != null) {
                                phototoolsSky.activePreset
                            } else {
                                stringResource(R.string.phototools_action_my_environments)
                            },
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("quick_prefs_my_environments"),
                )
                for (preset in listOf("Region", "Midday", "Golden Hour", "Portrait", "Sunset", "Midnight")) {
                    ThemedChip(
                        selected = phototoolsSky.activeAssetId == null && phototoolsSky.activePreset == preset,
                        enabled = !envLockedByRlva,
                        onClick = {
                            if (!envLockedByRlva) applyQuickSkyPreset(host, preset)
                        },
                        label = { Text(preset) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_sky_${preset.lowercase().replace(' ', '_')}"),
                    )
                }
            }
            if (showMyEnvironments) {
                MyEnvironmentsPickerSheet(
                    host = host,
                    onDismiss = { showMyEnvironments = false },
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Graphics & Performance Sliders
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_graphics_perf))
            ThemedLabeledSlider(
                label = stringResource(R.string.settings_graphics_draw_distance_label),
                value = drawDistance,
                onValueChange = { host.setDrawDistanceMeters(it) },
                valueRange = 64f..256f,
                unit = SliderValueUnit.METERS,
                valueFormatter = { "${it.roundToInt()} m" },
                sliderModifier = Modifier.testTag("quick_prefs_draw_distance"),
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.world_quick_prefs_max_avatar_complexity_label),
                value = maxComplexity.toFloat(),
                onValueChange = { host.setMaxAvatarComplexity((it / 5_000f).roundToInt() * 5_000) },
                valueRange = 20_000f..350_000f,
                unit = SliderValueUnit.INTEGER,
                valueFormatter = { "${(it / 1_000f).roundToInt()}k ARC" },
                sliderModifier = Modifier.testTag("quick_prefs_max_complexity"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_graphics_glow_bloom),
                checked = glowOn,
                onCheckedChange = host::setGlowOn,
                modifier = Modifier.testTag("quick_prefs_glow"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_battery_saver_30fps),
                checked = batterySaver,
                onCheckedChange = host::setBatterySaverEnabled,
                modifier = Modifier.testTag("quick_prefs_battery_saver"),
            )
            ThemedSectionTitle(stringResource(R.string.frame_rate_cap_title))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (cap in FrameRateCap.entries) {
                    ThemedChip(
                        selected = frameRateCap == cap,
                        onClick = { host.setFrameRateCap(cap) },
                        label = { Text(stringResource(cap.labelRes())) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_frame_rate_cap_${cap.key}"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_labels_section))
            val labelsHiddenByPrivacyShield = privacyShield.isActive
            val labelsOverrideSummary = if (labelsHiddenByPrivacyShield) {
                stringResource(R.string.world_quick_prefs_labels_hidden_by_privacy_shield)
            } else {
                null
            }
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_hover_text),
                summary = labelsOverrideSummary,
                checked = privacyShield.effectiveShowHoverText(showHoverText),
                enabled = !labelsHiddenByPrivacyShield,
                onCheckedChange = host::setShowHoverText,
                modifier = Modifier.testTag("quick_prefs_hover_text"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_avatar_nameplates),
                summary = labelsOverrideSummary,
                checked = privacyShield.effectiveShowAvatarNameplates(
                    savedShowAvatarNameplates = showAvatarNameplates,
                    rlvaAllowsNames = true,
                ),
                enabled = !labelsHiddenByPrivacyShield,
                onCheckedChange = host::setShowAvatarNameplates,
                modifier = Modifier.testTag("quick_prefs_avatar_nameplates"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_parcel_section))
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_property_lines),
                checked = showPropertyLines,
                onCheckedChange = host::setShowPropertyLines,
                modifier = Modifier.testTag("quick_prefs_property_lines"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.world_quick_prefs_land_owners),
                checked = showLandOwners,
                onCheckedChange = host::setShowLandOwners,
                modifier = Modifier.testTag("quick_prefs_land_owners"),
            )
            ThemedSectionTitle(stringResource(R.string.world_quick_prefs_ban_lines_title))
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val banLineOptions = listOf(
                    BanLineMode.HIDE to R.string.world_quick_prefs_ban_lines_hide,
                    BanLineMode.ON_COLLISION to R.string.world_quick_prefs_ban_lines_collision,
                    BanLineMode.ON_PROXIMITY to R.string.world_quick_prefs_ban_lines_proximity,
                )
                for ((mode, labelRes) in banLineOptions) {
                    ThemedChip(
                        selected = banLineMode == mode,
                        onClick = { host.setBanLineMode(mode) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_ban_line_mode_${mode.key}"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            ThemedSectionTitle(stringResource(R.string.world_beacons_highlights_section))
            ThemedSwitchRow(
                title = stringResource(R.string.world_highlight_transparent_title),
                summary = stringResource(R.string.world_highlight_transparent_summary),
                checked = renderDebugFilter.highlightTransparent,
                onCheckedChange = host::setHighlightTransparent,
                modifier = Modifier.testTag("quick_prefs_highlight_transparent"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val beaconCategories = listOf(
                    BeaconCategory.SCRIPTED to R.string.world_beacon_scripted,
                    BeaconCategory.TOUCH_SCRIPTED to R.string.world_beacon_touch_scripted,
                    BeaconCategory.PHYSICAL to R.string.world_beacon_physical,
                    BeaconCategory.SOUND to R.string.world_beacon_sound,
                    BeaconCategory.PARTICLE to R.string.world_beacon_particle,
                    BeaconCategory.MEDIA to R.string.world_beacon_media,
                )
                for ((category, labelRes) in beaconCategories) {
                    val enabled = renderDebugFilter.isBeaconCategoryEnabled(category)
                    ThemedChip(
                        selected = enabled,
                        onClick = { host.setBeaconCategoryEnabled(category, !enabled) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_prefs_beacon_${category.name.lowercase()}"),
                    )
                }
            }
            if (renderDebugFilter.hasActiveDiagnosticOverlays) {
                ThemedChip(
                    selected = false,
                    onClick = { host.clearDiagnosticOverlays() },
                    label = { Text(stringResource(R.string.world_clear_overlays_chip)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("quick_prefs_clear_overlays"),
                )
            }
        }
    }
}

private fun applyQuickSkyPreset(host: ViewerHost, preset: String) {
    when (preset) {
        "Region" -> {
            host.setPhototoolsSkyPreset("Region")
            host.session.clearFixedEnvironment()
        }

        "Midday" -> {
            host.setPhototoolsSkyPreset("Midday", azimuthDeg = 20f, elevationDeg = 76f)
            host.session.setFixedEnvironment(
                buildPhototoolsSky(
                    base = Env.DEFAULT_SKY,
                    azimuthDeg = 20.0,
                    elevationDeg = 76.0,
                    sunlight = doubleArrayOf(0.95, 0.96, 1.0),
                    ambient = doubleArrayOf(0.32, 0.34, 0.38),
                    blueHorizon = doubleArrayOf(0.45, 0.56, 0.78),
                    blueDensity = doubleArrayOf(0.22, 0.48, 0.84),
                    hazeHorizon = 0.14,
                    starBrightness = 0.0,
                ),
                Env.DEFAULT_WATER,
            )
        }

        "Golden Hour" -> {
            host.setPhototoolsSkyPreset("Golden Hour", azimuthDeg = 245f, elevationDeg = 18f)
            host.session.setFixedEnvironment(
                buildPhototoolsSky(
                    base = Env.DEFAULT_SKY,
                    azimuthDeg = 245.0,
                    elevationDeg = 18.0,
                    sunlight = doubleArrayOf(1.0, 0.72, 0.42),
                    ambient = doubleArrayOf(0.28, 0.22, 0.20),
                    blueHorizon = doubleArrayOf(0.88, 0.55, 0.34),
                    blueDensity = doubleArrayOf(0.32, 0.42, 0.64),
                    hazeHorizon = 0.34,
                    starBrightness = 20.0,
                ),
                Env.DEFAULT_WATER,
            )
        }

        "Portrait" -> {
            host.setPhototoolsSkyPreset("Portrait", azimuthDeg = 42f, elevationDeg = 52f)
            host.session.setFixedEnvironment(
                buildPortraitCalWlSky(),
                Env.DEFAULT_WATER,
            )
        }

        "Sunset" -> {
            host.setPhototoolsSkyPreset("Sunset", azimuthDeg = 265f, elevationDeg = 6f)
            host.session.setFixedEnvironment(
                buildPhototoolsSky(
                    base = Env.DEFAULT_SKY,
                    azimuthDeg = 265.0,
                    elevationDeg = 6.0,
                    sunlight = doubleArrayOf(0.98, 0.44, 0.24),
                    ambient = doubleArrayOf(0.22, 0.16, 0.22),
                    blueHorizon = doubleArrayOf(0.84, 0.34, 0.28),
                    blueDensity = doubleArrayOf(0.22, 0.24, 0.48),
                    hazeHorizon = 0.46,
                    starBrightness = 120.0,
                ),
                Env.DEFAULT_WATER,
            )
        }

        "Midnight" -> {
            host.setPhototoolsSkyPreset("Midnight", azimuthDeg = 180f, elevationDeg = -28f)
            host.session.setFixedEnvironment(
                buildPhototoolsSky(
                    base = Env.DEFAULT_SKY,
                    azimuthDeg = 180.0,
                    elevationDeg = -28.0,
                    sunlight = doubleArrayOf(0.08, 0.10, 0.16),
                    ambient = doubleArrayOf(0.08, 0.10, 0.16),
                    blueHorizon = doubleArrayOf(0.06, 0.09, 0.18),
                    blueDensity = doubleArrayOf(0.04, 0.07, 0.16),
                    hazeHorizon = 0.20,
                    starBrightness = 500.0,
                ),
                Env.DEFAULT_WATER,
            )
        }
    }
}

/** Soft, even, shadow-flattering avatar portrait lighting (CalWL-inspired). */
private fun buildPortraitCalWlSky(): Sky = buildPhototoolsSky(
    base = Env.DEFAULT_SKY,
    azimuthDeg = 42.0,
    elevationDeg = 52.0,
    sunlight = doubleArrayOf(0.92, 0.91, 0.90),
    ambient = doubleArrayOf(0.56, 0.56, 0.58),
    blueHorizon = doubleArrayOf(0.62, 0.72, 0.86),
    blueDensity = doubleArrayOf(0.28, 0.46, 0.72),
    hazeHorizon = 0.12,
    starBrightness = 0.0,
)
