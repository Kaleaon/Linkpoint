package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PanoramaPhotosphere
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.SavedLookPreset
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CameraBookmarkCodec
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SavedVideoClip
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoResolution
import app.linkpoint.viewer.world.ViewportVideoMediaStore
import app.linkpoint.viewer.xr.GyroViewfinderState
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import kotlinx.coroutines.CancellationException
import java.util.UUID
import kotlin.math.roundToInt

enum class PhototoolsCaptureMode {
    PHOTO,
    VIDEO,
}

enum class PhototoolsTab(
    val label: String,
) {
    CAPTURE("Capture"),
    ENVIRONMENT("Sky"),
    LOOK("Look"),
    CAMERA("Camera"),
}

internal enum class PhototoolsCapabilityMode {
    FILAMENT_FULL,
    GLES3_FULL,
    GLES2_DIRECT,
    BATTERY_SAVER,
}

internal data class PhototoolsBackendCapability(
    val mode: PhototoolsCapabilityMode,
    val backendLabel: String,
    val gradingAndDofEnabled: Boolean,
)

internal fun resolvePhototoolsBackendCapability(
    status: RenderBackendStatus,
    batterySaverEnabled: Boolean,
): PhototoolsBackendCapability {
    val isFilament = status.activeBackend == RenderEngineBackend.FILAMENT
    val backendLabel = if (isFilament) "Filament" else status.detectedGlesLabel
    return when {
        batterySaverEnabled -> {
            PhototoolsBackendCapability(
                mode = PhototoolsCapabilityMode.BATTERY_SAVER,
                backendLabel = backendLabel,
                gradingAndDofEnabled = false,
            )
        }

        isFilament -> {
            PhototoolsBackendCapability(
                mode = PhototoolsCapabilityMode.FILAMENT_FULL,
                backendLabel = backendLabel,
                gradingAndDofEnabled = true,
            )
        }

        status.detectedGlesMajor in 1..2 -> {
            PhototoolsBackendCapability(
                mode = PhototoolsCapabilityMode.GLES2_DIRECT,
                backendLabel = backendLabel,
                gradingAndDofEnabled = false,
            )
        }

        else -> {
            PhototoolsBackendCapability(
                mode = PhototoolsCapabilityMode.GLES3_FULL,
                backendLabel = backendLabel,
                gradingAndDofEnabled = true,
            )
        }
    }
}

/**
 * **Phototools Studio** floating/docked drawer offering live EEP sky presets, sun azimuth &
 * elevation sliders, FOV & camera mode controls, camera bookmarks, 2D JPEG/PNG snapshots,
 * direct SL Inventory snapshot upload, and 360-degree equirectangular panoramic snapshots (`GPano` XMP).
 * Adapts to all 6+ Layout Packs.
 */
@Composable
fun PhototoolsDrawer(
    host: ViewerHost,
    cameraRig: CameraRig?,
    modifier: Modifier = Modifier,
    capturing: Boolean = false,
    captureStatus: String? = null,
    selectedFormat: SnapshotFormat = SnapshotFormat.JPEG,
    selectedResolution: SnapshotResolution = SnapshotResolution.NATIVE,
    onSelectFormat: (SnapshotFormat) -> Unit = {},
    onSelectResolution: (SnapshotResolution) -> Unit = {},
    onCapture2d: () -> Unit = {},
    onUploadSnapshotToSl: () -> Unit = {},
    onCapture360: () -> Unit = {},
    onOpenEepEditor: () -> Unit = {},
    onHideHud: () -> Unit = {},
    onCameraChanged: () -> Unit = {},
    onClose: (() -> Unit)? = null,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
    gyroViewfinderState: GyroViewfinderState = GyroViewfinderState(),
    onToggleGyroViewfinder: (Boolean) -> Unit = {},
    onRecenterGyroViewfinder: () -> Unit = {},
    onToggleGyroLock: () -> Unit = {},
    onGyroSensitivityChange: (Float) -> Unit = {},
    onGyroDutchRollChange: (Boolean) -> Unit = {},
    captureMode: PhototoolsCaptureMode = PhototoolsCaptureMode.PHOTO,
    onSelectCaptureMode: (PhototoolsCaptureMode) -> Unit = {},
    videoRecordingSupported: Boolean = true,
    videoRecordingState: VideoRecordingSnapshot = VideoRecordingSnapshot(),
    selectedVideoResolution: VideoResolution = VideoResolution.HD_720P,
    onSelectVideoResolution: (VideoResolution) -> Unit = {},
    onStartVideoRecording: () -> Unit = {},
    onStopVideoRecording: () -> Unit = {},
    onShareVideoClip: (SavedVideoClip) -> Unit = {},
) {
    val bookmarks by host.cameraBookmarks.collectAsState()
    val auroraSettings by host.auroraSettings.collectAsState()
    val weatherSettings by host.weatherSettings.collectAsState()
    val cinematicLook by host.cinematicLook.collectAsState()
    val savedLookPresets by host.savedLookPresets.collectAsState()
    val skyState by host.phototoolsSkyState.collectAsState()
    val glowOn by host.glowOn.collectAsState()
    val dynamicSkyIbl by host.dynamicSkyIbl.collectAsState()
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    val ssaoQuality by host.ssaoQuality.collectAsState()
    val ssrEnabled by host.ssrEnabled.collectAsState()
    val renderBackendStatus by host.renderBackendStatus.collectAsState()
    val deviceTier by host.deviceTierState.collectAsState()
    val allowedSnapshotResolutions = remember(deviceTier) {
        SnapshotCapture.allowedResolutions(deviceTier)
    }
    val effectiveSnapshotResolution = remember(selectedResolution, deviceTier) {
        SnapshotCapture.clampResolutionForTier(selectedResolution, deviceTier)
    }
    val allowedVideoResolutions = remember(deviceTier) {
        VideoResolution.allowedForTier(deviceTier)
    }
    val effectiveVideoResolution = remember(selectedVideoResolution, deviceTier) {
        VideoResolution.clampForTier(selectedVideoResolution, deviceTier)
    }
    val batterySaverEnabled by host.batterySaverEnabled.collectAsState()
    val controlCap =
        remember(renderBackendStatus, deviceTier, batterySaverEnabled) {
            resolveGraphicsControlCapabilities(
                status = renderBackendStatus,
                deviceTier = deviceTier,
                batterySaverEnabled = batterySaverEnabled,
            )
        }
    val backendCap = controlCap.backend
    val backendCapability =
        remember(renderBackendStatus, batterySaverEnabled) {
            resolvePhototoolsBackendCapability(renderBackendStatus, batterySaverEnabled)
        }
    val offscreenPostEnabled = backendCapability.gradingAndDofEnabled
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val envLockedByRlva =
        remember(rlvaEnabled, rlvaRestrictions) {
            rlvaEnabled && !host.session.rlva.canSetEnvironment()
        }
    val cs = MaterialTheme.colorScheme

    var fovDeg by remember(cameraRig) { mutableFloatStateOf(cameraRig?.fovDegrees ?: 60f) }
    var rollDeg by remember(cameraRig) { mutableFloatStateOf(cameraRig?.rollDegrees ?: 0f) }
    var camMode by remember(cameraRig) { mutableStateOf(cameraRig?.mode ?: CameraMode.ORBIT) }
    LaunchedEffect(cameraRig, gyroViewfinderState.enabled, gyroViewfinderState.dutchRollEnabled, gyroViewfinderState.deltaRollDeg) {
        if (cameraRig != null && gyroViewfinderState.enabled && gyroViewfinderState.dutchRollEnabled) {
            rollDeg = cameraRig.rollDegrees
        }
    }

    fun applyCustomSun(
        azimuthDeg: Float,
        elevationDeg: Float,
        base: Sky = Env.DEFAULT_SKY,
    ) {
        val sky =
            buildPhototoolsSky(
                base = base,
                azimuthDeg = azimuthDeg.toDouble(),
                elevationDeg = elevationDeg.toDouble(),
            )
        host.session.setFixedEnvironment(sky, Env.DEFAULT_WATER)
    }

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }
    var lookPresetName by rememberSaveable { mutableStateOf("") }
    var cameraPresetName by rememberSaveable { mutableStateOf("") }
    var activeTab by rememberSaveable { mutableStateOf(PhototoolsTab.CAPTURE) }
    val availableTabs = remember(cameraRig != null) {
        if (cameraRig != null) {
            PhototoolsTab.entries
        } else {
            PhototoolsTab.entries.filter { it != PhototoolsTab.CAMERA }
        }
    }
    LaunchedEffect(cameraRig) {
        if (cameraRig == null && activeTab == PhototoolsTab.CAMERA) {
            activeTab = PhototoolsTab.CAPTURE
        }
    }
    val effectiveTab = if (cameraRig == null && activeTab == PhototoolsTab.CAMERA) {
        PhototoolsTab.CAPTURE
    } else {
        activeTab
    }
    val tabScrollState = rememberScrollState()
    LaunchedEffect(effectiveTab) {
        tabScrollState.scrollTo(0)
    }
    var showMyEnvironments by remember { mutableStateOf(false) }

    ThemedToolPanel(
        title = "Phototools Studio",
        subtitle = captureStatus ?: "EEP Lighting · Camera Rig · 2D & 360° Snapshots",
        accentColor = cs.secondary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "phototools_collapse_toggle",
            )
        },
        scrollableBody = false,
        bodySpacingOverride = 8.dp,
        embeddedInSheet = embeddedInSheet,
        playCloseSound = false,
        modifier = modifier.testTag("phototools_drawer"),
    ) {
        val tabEntries = availableTabs.mapIndexed { idx, tab ->
            val tabLabel = when (tab) {
                PhototoolsTab.CAPTURE -> stringResource(R.string.world_phototools_tab_capture)
                PhototoolsTab.ENVIRONMENT -> stringResource(R.string.world_phototools_tab_environment)
                PhototoolsTab.LOOK -> stringResource(R.string.world_phototools_tab_look)
                PhototoolsTab.CAMERA -> stringResource(R.string.world_phototools_tab_camera)
            }
            SubViewEntry(
                id = tab.name.lowercase(),
                label = tabLabel,
                shortLabel = tab.label.take(3).uppercase(),
                code = "0${idx + 1}",
            )
        }
        ThemedSegmentedSubViewBar(
            entries = tabEntries,
            selectedId = effectiveTab.name.lowercase(),
            onSelect = { id ->
                availableTabs.firstOrNull { it.name.lowercase() == id }?.let { activeTab = it }
            },
            hideOnLcars = false,
            testTagProvider = { entry -> "phototools_tab_${entry.id}" },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(tabScrollState)
                .testTag("phototools_tab_body"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (effectiveTab) {
                PhototoolsTab.CAPTURE -> {
                    val capabilityLabel =
                        when (backendCapability.mode) {
                            PhototoolsCapabilityMode.FILAMENT_FULL -> {
                                stringResource(R.string.phototools_backend_filament_full)
                            }

                            PhototoolsCapabilityMode.GLES3_FULL -> {
                                stringResource(
                                    R.string.phototools_backend_gles_full,
                                    backendCapability.backendLabel,
                                )
                            }

                            PhototoolsCapabilityMode.GLES2_DIRECT -> {
                                stringResource(
                                    R.string.phototools_backend_gles2_direct,
                                    backendCapability.backendLabel,
                                )
                            }

                            PhototoolsCapabilityMode.BATTERY_SAVER -> {
                                stringResource(
                                    R.string.phototools_backend_battery_saver,
                                    backendCapability.backendLabel,
                                )
                            }
                        }
                    // Snapshot & video capture settings
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedSectionTitle(
                            title = "Capture & Export",
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = LocalLinkpointLook.current.badgeShape,
                            color =
                            if (offscreenPostEnabled) {
                                cs.primaryContainer.copy(alpha = 0.18f)
                            } else {
                                cs.surfaceVariant.copy(alpha = 0.7f)
                            },
                            border =
                            BorderStroke(
                                width = 1.dp,
                                color =
                                if (offscreenPostEnabled) {
                                    cs.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    cs.outlineVariant
                                },
                            ),
                            modifier = Modifier.testTag("phototools_backend_capability_chip"),
                        ) {
                            Text(
                                text = capabilityLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (offscreenPostEnabled) cs.primary else cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    if (!captureStatus.isNullOrBlank()) {
                        Text(
                            text = captureStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemedChip(
                            selected = captureMode == PhototoolsCaptureMode.PHOTO,
                            enabled = !videoRecordingState.isRecording && !videoRecordingState.isBusy,
                            onClick = { onSelectCaptureMode(PhototoolsCaptureMode.PHOTO) },
                            label = { Text(stringResource(R.string.phototools_mode_photo)) },
                            modifier = Modifier.testTag("phototools_mode_photo"),
                        )
                        ThemedChip(
                            selected = captureMode == PhototoolsCaptureMode.VIDEO,
                            enabled = !capturing,
                            onClick = { onSelectCaptureMode(PhototoolsCaptureMode.VIDEO) },
                            label = { Text(stringResource(R.string.phototools_mode_video)) },
                            modifier = Modifier.testTag("phototools_mode_video"),
                        )
                    }
                    if (captureMode == PhototoolsCaptureMode.PHOTO) {
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SnapshotFormat.entries.forEach { fmt ->
                                    ThemedChip(
                                        selected = selectedFormat == fmt,
                                        onClick = { onSelectFormat(fmt) },
                                        label = { Text(fmt.label) },
                                        modifier = Modifier.testTag("phototools_fmt_${fmt.name.lowercase()}"),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                allowedSnapshotResolutions.forEach { res ->
                                    ThemedChip(
                                        selected = effectiveSnapshotResolution == res,
                                        onClick = { onSelectResolution(res) },
                                        label = { Text(res.label) },
                                        modifier = Modifier.testTag("phototools_res_${res.name.lowercase()}"),
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            allowedVideoResolutions.forEach { res ->
                                ThemedChip(
                                    selected = effectiveVideoResolution == res,
                                    enabled = videoRecordingSupported && !videoRecordingState.isRecording && !videoRecordingState.isBusy,
                                    onClick = { onSelectVideoResolution(res) },
                                    label = { Text(res.label) },
                                    modifier = Modifier.testTag("phototools_video_res_${res.key}"),
                                )
                            }
                        }
                        if (!videoRecordingSupported) {
                            Text(
                                text = stringResource(R.string.phototools_video_unsupported),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("phototools_video_unsupported"),
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.phototools_video_fps_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        val savedClip = videoRecordingState.lastSavedClip
                        if (savedClip != null && !videoRecordingState.isRecording && !videoRecordingState.isBusy) {
                            ThemedHudChip(
                                label = stringResource(R.string.phototools_video_share_clip),
                                icon = Icons.Filled.Share,
                                onClick = { onShareVideoClip(savedClip) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("phototools_video_share"),
                            )
                        }
                    }
                }

                PhototoolsTab.ENVIRONMENT -> {
                    // Live EEP Sky Presets & Sun Positioning
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedSectionTitle("EEP Sky & Lighting")
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedHudChip(
                                label = stringResource(R.string.phototools_action_my_environments),
                                icon = Icons.Filled.WbSunny,
                                selected = skyState.activeAssetId != null,
                                enabled = !envLockedByRlva,
                                onClick = { if (!envLockedByRlva) showMyEnvironments = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("phototools_my_environments"),
                            )
                            ThemedHudChip(
                                label =
                                stringResource(
                                    if (envLockedByRlva) {
                                        R.string.phototools_action_locked_rlva
                                    } else {
                                        R.string.phototools_action_full_eep_studio
                                    },
                                ),
                                icon = Icons.Filled.Tune,
                                enabled = !envLockedByRlva,
                                onClick = { if (!envLockedByRlva) onOpenEepEditor() },
                                modifier = Modifier.testTag("phototools_open_eep_studio"),
                            )
                        }
                    }
                    if (envLockedByRlva) {
                        Text(
                            text = stringResource(R.string.world_phototools_sky_env_locked_rlva),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.tertiary,
                            modifier = Modifier.testTag("phototools_rlva_env_locked"),
                        )
                    }
                    if (skyState.activeAssetId != null) {
                        ThemedChip(
                            selected = true,
                            enabled = !envLockedByRlva,
                            onClick = { if (!envLockedByRlva) showMyEnvironments = true },
                            label = { Text(skyState.activePreset) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("phototools_active_inventory_preset"),
                        )
                    }
                    if (showMyEnvironments) {
                        MyEnvironmentsPickerSheet(
                            host = host,
                            onDismiss = { showMyEnvironments = false },
                        )
                    }
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in listOf("Region", "Midday", "Golden Hour", "Sunset", "Midnight")) {
                            ThemedChip(
                                selected = skyState.activeAssetId == null && skyState.activePreset == preset,
                                enabled = !envLockedByRlva,
                                onClick = {
                                    if (envLockedByRlva) return@ThemedChip
                                    when (preset) {
                                        "Region" -> {
                                            host.setPhototoolsSkyPreset("Region")
                                            host.session.clearFixedEnvironment()
                                        }

                                        "Midday" -> {
                                            host.setPhototoolsSkyPreset("Midday", azimuthDeg = 20f, elevationDeg = 76f)
                                            host.session.setFixedEnvironment(middaySky(), Env.DEFAULT_WATER)
                                        }

                                        "Golden Hour" -> {
                                            host.setPhototoolsSkyPreset("Golden Hour", azimuthDeg = 245f, elevationDeg = 18f)
                                            host.session.setFixedEnvironment(goldenHourSky(), Env.DEFAULT_WATER)
                                        }

                                        "Sunset" -> {
                                            host.setPhototoolsSkyPreset("Sunset", azimuthDeg = 265f, elevationDeg = 6f)
                                            host.session.setFixedEnvironment(sunsetSky(), Env.DEFAULT_WATER)
                                        }

                                        "Midnight" -> {
                                            host.setPhototoolsSkyPreset("Midnight", azimuthDeg = 180f, elevationDeg = -28f)
                                            host.session.setFixedEnvironment(midnightSky(), Env.DEFAULT_WATER)
                                        }
                                    }
                                },
                                label = { Text(preset) },
                                modifier = Modifier.testTag("phototools_eep_${preset.lowercase().replace(' ', '_')}"),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_sun_azimuth),
                            value = skyState.sunAzimuthDeg,
                            enabled = !envLockedByRlva,
                            onValueChange = {
                                if (envLockedByRlva) return@ThemedLabeledSlider
                                host.setPhototoolsSkyPreset("Custom", azimuthDeg = it, elevationDeg = skyState.sunElevationDeg)
                                applyCustomSun(it, skyState.sunElevationDeg)
                            },
                            valueRange = 0f..360f,
                            unit = SliderValueUnit.DEGREES,
                            sliderModifier = Modifier.testTag("phototools_sun_azimuth"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_sun_elevation),
                            value = skyState.sunElevationDeg,
                            enabled = !envLockedByRlva,
                            onValueChange = {
                                if (envLockedByRlva) return@ThemedLabeledSlider
                                host.setPhototoolsSkyPreset("Custom", azimuthDeg = skyState.sunAzimuthDeg, elevationDeg = it)
                                applyCustomSun(skyState.sunAzimuthDeg, it)
                            },
                            valueRange = -35f..88f,
                            unit = SliderValueUnit.DEGREES,
                            sliderModifier = Modifier.testTag("phototools_sun_elevation"),
                        )
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.world_phototools_atmosphere_aurora))
                        controlCap.optionalPostFxBadgeKey?.let { badgeKey ->
                            BackendCapabilityBadge(badgeKey.localizedLabel())
                        }
                    }
                    controlCap.phototoolsPostFxNoticeKey?.let { noticeKey ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainerLow.copy(alpha = 0.85f),
                            contentColor = cs.onSurfaceVariant,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {}
                                .testTag("phototools_postfx_cap_notice"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = cs.secondary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(
                                        when (noticeKey) {
                                            PhototoolsPostFxNoticeKey.BATTERY_SAVER ->
                                                R.string.settings_graphics_phototools_postfx_battery_saver_notice

                                            PhototoolsPostFxNoticeKey.CONSTRAINED_TIER ->
                                                R.string.settings_graphics_phototools_postfx_constrained_notice
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    ThemedChip(
                        selected = controlCap.skyAuroraEnabled && auroraSettings.skyAuroraForcePreview,
                        enabled = controlCap.skyAuroraEnabled,
                        onClick = { host.setAuroraSkyForcePreview(!auroraSettings.skyAuroraForcePreview) },
                        label = { Text(stringResource(R.string.world_phototools_force_sky_aurora_preview)) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_aurora_preview"),
                    )
                    val phototoolsGodRaysBadgeLabel = controlCap.godRaysBadgeKey?.localizedLabel()
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_phototools_god_rays),
                        summary = when (controlCap.godRaysSummaryKey) {
                            OptionalPostFxSummaryKey.BATTERY_SAVER ->
                                stringResource(R.string.settings_graphics_god_rays_summary_battery_saver)

                            OptionalPostFxSummaryKey.CONSTRAINED_TIER ->
                                stringResource(R.string.settings_graphics_god_rays_summary_constrained)

                            OptionalPostFxSummaryKey.AVAILABLE -> null
                        },
                        value = auroraSettings.godRaysIntensity,
                        enabled = controlCap.godRaysEnabled,
                        onValueChange = {
                            if (!auroraSettings.godRaysEnabled && it > 0.01f) {
                                host.setAuroraGodRaysEnabled(true)
                            }
                            host.setAuroraGodRaysIntensity(it)
                        },
                        valueRange = 0f..1f,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("phototools_god_rays_slider"),
                        titleAccessory = phototoolsGodRaysBadgeLabel?.let { badgeLabel ->
                            { BackendCapabilityBadge(badgeLabel) }
                        },
                    )
                    val phototoolsSkyAuroraBadgeLabel = controlCap.skyAuroraBadgeKey?.localizedLabel()
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_phototools_sky_aurora),
                        summary = when (controlCap.skyAuroraSummaryKey) {
                            OptionalPostFxSummaryKey.BATTERY_SAVER ->
                                stringResource(R.string.settings_graphics_sky_aurora_summary_battery_saver)

                            OptionalPostFxSummaryKey.CONSTRAINED_TIER ->
                                stringResource(R.string.settings_graphics_sky_aurora_summary_constrained)

                            OptionalPostFxSummaryKey.AVAILABLE -> null
                        },
                        value = auroraSettings.skyAuroraIntensity,
                        enabled = controlCap.skyAuroraEnabled,
                        onValueChange = {
                            if (!auroraSettings.skyAuroraEnabled && it > 0.01f) {
                                host.setAuroraSkyEnabled(true)
                            }
                            host.setAuroraSkyIntensity(it)
                        },
                        valueRange = 0f..1f,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("phototools_aurora_intensity"),
                        titleAccessory = phototoolsSkyAuroraBadgeLabel?.let { badgeLabel ->
                            { BackendCapabilityBadge(badgeLabel) }
                        },
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_phototools_fog_density),
                        value = auroraSettings.fogDensityMultiplier,
                        onValueChange = host::setAuroraFogDensityMultiplier,
                        valueRange = 0f..2f,
                        unit = SliderValueUnit.MULTIPLIER,
                        sliderModifier = Modifier.testTag("phototools_fog_density"),
                    )
                    val phototoolsBloomBadgeLabel = controlCap.bloomStrengthBadgeKey?.localizedLabel()
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_phototools_bloom_strength),
                        summary = when (controlCap.bloomStrengthSummaryKey(glowOn)) {
                            BloomStrengthSummaryKey.BATTERY_SAVER ->
                                stringResource(R.string.settings_graphics_bloom_strength_summary_battery_saver)

                            BloomStrengthSummaryKey.CONSTRAINED_TIER ->
                                stringResource(R.string.settings_graphics_bloom_strength_summary_constrained)

                            BloomStrengthSummaryKey.NEEDS_GLOW ->
                                stringResource(R.string.settings_graphics_bloom_strength_summary_needs_glow)

                            BloomStrengthSummaryKey.ENABLED -> null
                        },
                        value = auroraSettings.bloomStrength,
                        onValueChange = host::setAuroraBloomStrength,
                        valueRange = 0f..1.5f,
                        enabled = controlCap.isBloomStrengthEnabled(glowOn),
                        unit = SliderValueUnit.MULTIPLIER,
                        sliderModifier = Modifier.testTag("phototools_bloom_strength"),
                        titleAccessory = phototoolsBloomBadgeLabel?.let { badgeLabel ->
                            { BackendCapabilityBadge(badgeLabel) }
                        },
                    )

                    if (backendCap.phototoolsGlesNotice != null) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainerLow.copy(alpha = 0.85f),
                            contentColor = cs.onSurfaceVariant,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("phototools_gles_notice"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = cs.secondary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.world_phototools_gles_notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.world_phototools_aurora_dynamic_weather))
                        backendCap.auroraWeatherBadge?.let { BackendCapabilityBadge(it) }
                    }
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in WeatherPreset.entries) {
                            ThemedChip(
                                selected = weatherSettings.preset == preset,
                                onClick = { host.setWeatherPreset(preset) },
                                label = { Text(preset.label) },
                                modifier = Modifier.testTag("phototools_weather_${preset.name.lowercase()}"),
                            )
                        }
                    }
                    if (weatherSettings.preset != WeatherPreset.CLEAR) {
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_precipitation_intensity),
                            value = weatherSettings.intensity,
                            onValueChange = { host.updateWeatherSettings(weatherSettings.copy(intensity = it)) },
                            valueRange = 0f..1f,
                            unit = SliderValueUnit.PERCENT,
                            sliderModifier = Modifier.testTag("phototools_weather_intensity"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_wind_strength),
                            value = weatherSettings.windSpeed,
                            onValueChange = { host.updateWeatherSettings(weatherSettings.copy(windSpeed = it)) },
                            valueRange = 0f..1f,
                            unit = SliderValueUnit.PERCENT,
                            sliderModifier = Modifier.testTag("phototools_weather_wind"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_lightning_activity),
                            value = weatherSettings.lightningFrequency,
                            onValueChange = { host.updateWeatherSettings(weatherSettings.copy(lightningFrequency = it)) },
                            valueRange = 0f..1f,
                            unit = SliderValueUnit.PERCENT,
                            sliderModifier = Modifier.testTag("phototools_weather_lightning"),
                        )
                        ThemedSwitchRow(
                            title = "Indoor Roof Shelter Culling",
                            summary = "Hide precipitation under solid ceilings and underwater",
                            checked = weatherSettings.shelterCullingEnabled,
                            onCheckedChange = {
                                host.updateWeatherSettings(weatherSettings.copy(shelterCullingEnabled = it))
                            },
                            modifier = Modifier.testTag("phototools_weather_shelter"),
                        )
                    }
                }

                PhototoolsTab.LOOK -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedSectionTitle(stringResource(R.string.world_phototools_cinematic_look_studio))
                            backendCap.cinematicLookBadge?.let { BackendCapabilityBadge(it) }
                        }
                        ThemedHudChip(
                            label = stringResource(R.string.world_phototools_reset_look),
                            icon = Icons.Filled.RestartAlt,
                            onClick = { host.resetCinematicLook() },
                            modifier = Modifier.testTag("phototools_reset_cinematic"),
                        )
                    }
                    if (!offscreenPostEnabled) {
                        val disabledReason =
                            when (backendCapability.mode) {
                                PhototoolsCapabilityMode.BATTERY_SAVER -> {
                                    stringResource(R.string.phototools_offscreen_disabled_battery_saver)
                                }

                                else -> {
                                    stringResource(R.string.phototools_offscreen_disabled_es2)
                                }
                            }
                        Text(
                            text = disabledReason,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("phototools_offscreen_disabled_note"),
                        )
                    }
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .alpha(if (offscreenPostEnabled) 1f else 0.55f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (filter in PhotoLookFilter.entries) {
                                ThemedChip(
                                    selected = cinematicLook.lookFilter == filter,
                                    enabled = offscreenPostEnabled,
                                    onClick = { host.updateCinematicLook(cinematicLook.copy(lookFilter = filter)) },
                                    label = { Text(filter.label) },
                                    modifier = Modifier.testTag("phototools_look_${filter.name.lowercase()}"),
                                )
                            }
                        }
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (tm in ToneMapperCurve.entries) {
                                ThemedChip(
                                    selected = cinematicLook.toneMapper == tm,
                                    enabled = offscreenPostEnabled,
                                    onClick = { host.updateCinematicLook(cinematicLook.copy(toneMapper = tm)) },
                                    label = { Text(stringResource(R.string.world_phototools_tone, tm.label)) },
                                    modifier = Modifier.testTag("phototools_tone_${tm.name.lowercase()}"),
                                )
                            }
                        }
                        ThemedLabeledSlider(
                            label = "Exposure",
                            value = cinematicLook.exposureEv,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(exposureEv = it)) },
                            valueRange = -2.0f..2.0f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> "%+.2f EV".format(v) },
                            sliderModifier = Modifier.testTag("phototools_exposure"),
                        )
                        ThemedLabeledSlider(
                            label = "Contrast",
                            value = cinematicLook.contrast,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(contrast = it)) },
                            valueRange = 0.5f..1.6f,
                            enabled = offscreenPostEnabled,
                            unit = SliderValueUnit.MULTIPLIER,
                            sliderModifier = Modifier.testTag("phototools_contrast"),
                        )
                        ThemedLabeledSlider(
                            label = "Saturation",
                            value = cinematicLook.saturation,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(saturation = it)) },
                            valueRange = 0f..1.8f,
                            enabled = offscreenPostEnabled,
                            unit = SliderValueUnit.MULTIPLIER,
                            sliderModifier = Modifier.testTag("phototools_saturation"),
                        )
                        Text(
                            text = stringResource(R.string.world_phototools_white_balance),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_temperature),
                            value = cinematicLook.temperature,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(temperature = it)) },
                            valueRange = -1f..1f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> formatSignedPercent(v) },
                            sliderModifier = Modifier.testTag("phototools_temperature"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_tint),
                            value = cinematicLook.tint,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(tint = it)) },
                            valueRange = -1f..1f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> formatSignedPercent(v) },
                            sliderModifier = Modifier.testTag("phototools_tint"),
                        )
                        Text(
                            text = stringResource(R.string.world_phototools_three_way_color_grading),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_shadows),
                            value = cinematicLook.shadowsBalance,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(shadowsBalance = it)) },
                            valueRange = -1f..1f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> formatSignedPercent(v) },
                            sliderModifier = Modifier.testTag("phototools_shadows"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_midtones),
                            value = cinematicLook.midtonesBalance,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(midtonesBalance = it)) },
                            valueRange = -1f..1f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> formatSignedPercent(v) },
                            sliderModifier = Modifier.testTag("phototools_midtones"),
                        )
                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_highlights),
                            value = cinematicLook.highlightsBalance,
                            onValueChange = { host.updateCinematicLook(cinematicLook.copy(highlightsBalance = it)) },
                            valueRange = -1f..1f,
                            enabled = offscreenPostEnabled,
                            valueFormatter = { v -> formatSignedPercent(v) },
                            sliderModifier = Modifier.testTag("phototools_highlights"),
                        )
                        ThemedSwitchRow(
                            title = "Depth of Field (Bokeh)",
                            summary = stringResource(R.string.phototools_dof_summary),
                            checked = cinematicLook.dofEnabled,
                            enabled = offscreenPostEnabled,
                            onCheckedChange = { host.updateCinematicLook(cinematicLook.copy(dofEnabled = it)) },
                            modifier = Modifier.testTag("phototools_dof_switch"),
                        )
                        if (cinematicLook.dofEnabled) {
                            ThemedLabeledSlider(
                                label = "Focus Distance",
                                value = cinematicLook.dofFocusDistanceMeters,
                                onValueChange = { host.updateCinematicLook(cinematicLook.copy(dofFocusDistanceMeters = it)) },
                                valueRange = 0.8f..40f,
                                enabled = offscreenPostEnabled,
                                unit = SliderValueUnit.METERS,
                                sliderModifier = Modifier.testTag("phototools_dof_focus"),
                            )
                            ThemedLabeledSlider(
                                label = "Aperture (f-stop)",
                                value = cinematicLook.dofApertureFStop,
                                onValueChange = { host.updateCinematicLook(cinematicLook.copy(dofApertureFStop = it)) },
                                valueRange = 1.4f..11f,
                                enabled = offscreenPostEnabled,
                                valueFormatter = { v -> "f/%.1f".format(v) },
                                sliderModifier = Modifier.testTag("phototools_dof_aperture"),
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    Text(
                        text = stringResource(R.string.world_phototools_saved_looks),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedTextField(
                            value = lookPresetName,
                            onValueChange = { lookPresetName = it.take(SavedLookPreset.MAX_NAME_LENGTH) },
                            label = { Text(stringResource(R.string.world_phototools_look_name)) },
                            singleLine = true,
                            modifier =
                            Modifier
                                .weight(1f)
                                .worldTextInputFocus(host.worldInput)
                                .testTag("phototools_look_name_input"),
                        )
                        ThemedButton(
                            onClick = {
                                host.saveCurrentLookPreset(lookPresetName)
                                lookPresetName = ""
                            },
                            enabled = lookPresetName.isNotBlank(),
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("phototools_save_look_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.world_phototools_save_look))
                        }
                    }
                    for (preset in savedLookPresets) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedHudChip(
                                label = preset.name,
                                selected = cinematicLook == preset.settings,
                                onClick = { host.applySavedLookPreset(preset) },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .testTag("phototools_saved_look_${preset.id}"),
                            )
                            ThemedEntityIconButton(
                                actionLabel = stringResource(R.string.world_phototools_delete_look),
                                entityName = preset.name,
                                icon = Icons.Filled.Delete,
                                iconSize = 18.dp,
                                onClick = { host.deleteSavedLookPreset(preset.id) },
                                modifier = Modifier.testTag("phototools_delete_look_${preset.id}"),
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phototools_studio_portrait_section"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.world_phototools_studio_portrait_backdrop))
                        ThemedSwitchRow(
                            title = "Isolate Self Avatar Only",
                            summary = "Hide other avatars for clean studio portraits",
                            checked = cinematicLook.isolateSelfOnly,
                            onCheckedChange = { host.updateCinematicLook(cinematicLook.copy(isolateSelfOnly = it)) },
                            modifier = Modifier.testTag("phototools_isolate_self"),
                        )
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (backdrop in StudioBackdropMode.entries) {
                                ThemedChip(
                                    selected = cinematicLook.studioBackdrop == backdrop,
                                    onClick = { host.updateCinematicLook(cinematicLook.copy(studioBackdrop = backdrop)) },
                                    label = { Text(backdrop.label) },
                                    modifier = Modifier.testTag("phototools_backdrop_${backdrop.name.lowercase()}"),
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSectionTitle(stringResource(R.string.world_phototools_quality_overrides))
                        controlCap.ssaoBadgeKey?.let { badgeKey ->
                            BackendCapabilityBadge(badgeKey.localizedLabel())
                        }
                    }
                    controlCap.phototoolsQualityNoteKey?.let { noteKey ->
                        Text(
                            text = stringResource(
                                when (noteKey) {
                                    PhototoolsQualityNoteKey.GLES -> R.string.world_phototools_quality_gles_note
                                    PhototoolsQualityNoteKey.BATTERY_SAVER -> R.string.world_phototools_quality_battery_saver_note
                                    PhototoolsQualityNoteKey.CONSTRAINED_TIER -> R.string.settings_graphics_phototools_quality_constrained_note
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("phototools_quality_overrides_note"),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (controlCap.filamentQualityEnabled) 1f else 0.55f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.world_phototools_quality_aa_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val effectiveAaMode = controlCap.effectiveAntiAliasingMode(antiAliasingMode)
                            for (mode in AntiAliasingMode.entries) {
                                ThemedChip(
                                    selected = effectiveAaMode == mode,
                                    enabled = controlCap.isAntiAliasingModeEnabled(mode),
                                    onClick = { host.setAntiAliasingMode(mode) },
                                    label = { Text(mode.shortLabel) },
                                    modifier = Modifier.testTag("phototools_aa_${mode.key}"),
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.world_phototools_quality_ssao_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val effectiveSsao = controlCap.effectiveSsaoQuality(ssaoQuality)
                            for (quality in SsaoQuality.entries) {
                                ThemedChip(
                                    selected = effectiveSsao == quality,
                                    enabled = controlCap.ssaoEnabled,
                                    onClick = { host.setSsaoQuality(quality) },
                                    label = { Text(quality.shortLabel) },
                                    modifier = Modifier.testTag("phototools_ssao_${quality.key}"),
                                )
                            }
                        }
                        ThemedSwitchRow(
                            title = stringResource(R.string.world_phototools_quality_ssr_title),
                            summary = stringResource(
                                when (controlCap.ssrSummaryKey(ssrEnabled, dynamicSkyIbl)) {
                                    SsrSummaryKey.GLES -> R.string.settings_graphics_ssr_summary_gles

                                    SsrSummaryKey.BATTERY_SAVER -> R.string.settings_graphics_ssr_summary_battery_saver

                                    SsrSummaryKey.CONSTRAINED_TIER -> R.string.settings_graphics_ssr_summary_constrained

                                    SsrSummaryKey.NEEDS_IBL -> R.string.world_phototools_quality_ssr_summary

                                    SsrSummaryKey.ENABLED,
                                    SsrSummaryKey.DISABLED,
                                    -> R.string.world_phototools_quality_ssr_summary
                                },
                            ),
                            checked = controlCap.effectiveSsrChecked(ssrEnabled, dynamicSkyIbl),
                            enabled = controlCap.isSsrEnabled(dynamicSkyIbl),
                            onCheckedChange = { host.setSsrEnabled(it) },
                            modifier = Modifier.testTag("phototools_ssr_switch"),
                        )
                    }
                }

                PhototoolsTab.CAMERA -> {
                    if (cameraRig != null) {
                        ThemedSectionTitle("Camera Lens & Rig")

                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (m in CameraMode.entries) {
                                ThemedChip(
                                    selected = camMode == m,
                                    onClick = {
                                        camMode = m
                                        cameraRig.mode = m
                                        onCameraChanged()
                                    },
                                    label = { Text(m.label) },
                                    modifier = Modifier.testTag("phototools_cam_${m.name.lowercase()}"),
                                )
                            }
                        }

                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_fov),
                            value = fovDeg,
                            onValueChange = {
                                fovDeg = it
                                cameraRig.fovDegrees = it
                                onCameraChanged()
                            },
                            valueRange = CameraRig.MIN_FOV_DEGREES..CameraRig.MAX_FOV_DEGREES,
                            unit = SliderValueUnit.DEGREES,
                            sliderModifier = Modifier.testTag("phototools_fov_slider"),
                        )

                        ThemedLabeledSlider(
                            label = stringResource(R.string.world_phototools_camera_roll),
                            value = rollDeg,
                            onValueChange = {
                                val clamped = it.coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES)
                                rollDeg = clamped
                                cameraRig.rollDegrees = clamped
                                onCameraChanged()
                            },
                            valueRange = CameraRig.MIN_ROLL_DEGREES..CameraRig.MAX_ROLL_DEGREES,
                            unit = SliderValueUnit.DEGREES,
                            valueFormatter = { v -> formatSignedDegrees(v) },
                            sliderModifier = Modifier.testTag("phototools_roll_slider"),
                        )

                        ThemedHudChip(
                            label = stringResource(R.string.phototools_gyro_viewfinder),
                            icon = Icons.Filled.ScreenRotation,
                            checked = gyroViewfinderState.enabled,
                            enabled = gyroViewfinderState.hasSensor,
                            accent = cs.secondary,
                            onClick = { onToggleGyroViewfinder(!gyroViewfinderState.enabled) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("phototools_gyro_toggle"),
                        )
                        if (!gyroViewfinderState.hasSensor) {
                            Text(
                                text = stringResource(R.string.phototools_gyro_unavailable),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("phototools_gyro_unavailable"),
                            )
                        } else if (gyroViewfinderState.enabled) {
                            Text(
                                text = stringResource(
                                    if (gyroViewfinderState.locked) {
                                        R.string.phototools_gyro_status_locked
                                    } else {
                                        R.string.phototools_gyro_status_live
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (gyroViewfinderState.locked) cs.tertiary else cs.primary,
                                modifier = Modifier
                                    .linkpointPoliteStatus()
                                    .testTag("phototools_gyro_status"),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedHudChip(
                                    label = stringResource(R.string.phototools_gyro_recenter),
                                    icon = Icons.Filled.CenterFocusStrong,
                                    enabled = !gyroViewfinderState.locked,
                                    onClick = onRecenterGyroViewfinder,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("phototools_gyro_recenter"),
                                )
                                ThemedHudChip(
                                    label = stringResource(
                                        if (gyroViewfinderState.locked) {
                                            R.string.phototools_gyro_locked
                                        } else {
                                            R.string.phototools_gyro_lock_framing
                                        },
                                    ),
                                    icon = if (gyroViewfinderState.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                                    checked = gyroViewfinderState.locked,
                                    accent = cs.tertiary,
                                    onClick = onToggleGyroLock,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("phototools_gyro_lock"),
                                )
                            }
                            ThemedLabeledSlider(
                                label = stringResource(R.string.phototools_gyro_sensitivity),
                                value = gyroViewfinderState.sensitivity,
                                onValueChange = onGyroSensitivityChange,
                                valueRange = HandheldGyroViewfinderController.MIN_SENSITIVITY..HandheldGyroViewfinderController.MAX_SENSITIVITY,
                                unit = SliderValueUnit.MULTIPLIER,
                                sliderModifier = Modifier.testTag("phototools_gyro_sensitivity"),
                            )
                            ThemedSwitchRow(
                                title = stringResource(R.string.phototools_gyro_dutch_roll_title),
                                summary = stringResource(R.string.phototools_gyro_dutch_roll_summary),
                                checked = gyroViewfinderState.dutchRollEnabled,
                                onCheckedChange = onGyroDutchRollChange,
                                modifier = Modifier.testTag("phototools_gyro_dutch_roll"),
                            )
                        }

                        ThemedTextField(
                            value = cameraPresetName,
                            onValueChange = { cameraPresetName = it.take(CameraBookmarkCodec.MAX_NAME_LENGTH) },
                            label = { Text(stringResource(R.string.world_phototools_camera_preset_name)) },
                            singleLine = true,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("phototools_camera_preset_name_input"),
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_phototools_save_preset),
                                icon = Icons.Filled.BookmarkAdd,
                                onClick = {
                                    val resolvedName = resolveCameraPresetName(
                                        rawInput = cameraPresetName,
                                        existingBookmarks = bookmarks,
                                        fovDeg = fovDeg,
                                        rollDeg = rollDeg,
                                    )
                                    host.addCameraBookmark(
                                        captureCameraBookmark(
                                            cameraRig = cameraRig,
                                            name = resolvedName,
                                        ),
                                    )
                                    cameraPresetName = ""
                                },
                                modifier = Modifier.weight(1f).testTag("phototools_save_bookmark"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_phototools_reset_cam),
                                icon = Icons.Filled.RestartAlt,
                                onClick = {
                                    cameraRig.resetToDefault(host.session.bodyYawRadians)
                                    cameraRig.fovDegrees = 60f
                                    cameraRig.rollDegrees = 0f
                                    fovDeg = 60f
                                    rollDeg = 0f
                                    camMode = cameraRig.mode
                                    if (gyroViewfinderState.enabled) {
                                        onRecenterGyroViewfinder()
                                    }
                                    onCameraChanged()
                                },
                                modifier = Modifier.testTag("phototools_reset_cam"),
                            )
                        }

                        if (bookmarks.isNotEmpty()) {
                            ThemedSectionTitle(stringResource(R.string.world_phototools_saved_camera_presets))
                            for (b in bookmarks) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ThemedHudChip(
                                        label = b.name,
                                        onClick = {
                                            cameraRig.applyBookmark(b)
                                            fovDeg = cameraRig.fovDegrees
                                            rollDeg = cameraRig.rollDegrees
                                            camMode = cameraRig.mode
                                            if (gyroViewfinderState.enabled) {
                                                onRecenterGyroViewfinder()
                                            }
                                            onCameraChanged()
                                        },
                                        modifier = Modifier.weight(1f).testTag("phototools_saved_bookmark_${b.id}"),
                                    )
                                    ThemedEntityIconButton(
                                        actionLabel = stringResource(R.string.world_phototools_overwrite_preset),
                                        entityName = b.name,
                                        icon = Icons.Filled.Save,
                                        iconSize = 18.dp,
                                        onClick = {
                                            host.addCameraBookmark(
                                                captureCameraBookmark(
                                                    cameraRig = cameraRig,
                                                    name = b.name,
                                                    id = b.id,
                                                ),
                                            )
                                        },
                                        modifier = Modifier.testTag("phototools_overwrite_bookmark_${b.id}"),
                                    )
                                    ThemedEntityIconButton(
                                        actionLabel = "Delete preset",
                                        entityName = b.name,
                                        icon = Icons.Filled.Delete,
                                        iconSize = 18.dp,
                                        onClick = { host.removeCameraBookmark(b.name) },
                                        modifier = Modifier.testTag("phototools_delete_bookmark_${b.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phototools_pinned_capture_bar"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            if (captureMode == PhototoolsCaptureMode.PHOTO) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedHudChip(
                        label =
                        stringResource(
                            if (capturing) R.string.phototools_action_saving else R.string.phototools_action_2d_photo,
                        ),
                        icon = Icons.Filled.CameraAlt,
                        active = true,
                        onClick = { if (!capturing) onCapture2d() },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_capture_2d"),
                    )
                    ThemedHudChip(
                        label =
                        stringResource(
                            if (capturing) {
                                R.string.phototools_action_stitching
                            } else {
                                R.string.phototools_action_360_pano
                            },
                        ),
                        icon = Icons.Filled.PanoramaPhotosphere,
                        active = true,
                        accent = cs.tertiary,
                        onClick = { if (!capturing) onCapture360() },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_capture_360"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedHudChip(
                        label =
                        stringResource(
                            if (capturing) {
                                R.string.snapshot_preview_capturing
                            } else {
                                R.string.phototools_action_upload_sl
                            },
                        ),
                        icon = Icons.Filled.CloudUpload,
                        onClick = { if (!capturing) onUploadSnapshotToSl() },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_upload_sl"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.phototools_action_hide_hud),
                        icon = Icons.Filled.VisibilityOff,
                        onClick = onHideHud,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_hide_hud"),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val recordLabel = when {
                        videoRecordingState.isBusy -> stringResource(R.string.phototools_video_stopping)
                        videoRecordingState.isRecording -> stringResource(R.string.phototools_video_stop)
                        else -> stringResource(R.string.phototools_video_record)
                    }
                    ThemedHudChip(
                        label = recordLabel,
                        icon = if (videoRecordingState.isRecording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                        checked = videoRecordingState.isRecording,
                        enabled = videoRecordingSupported && !videoRecordingState.isBusy,
                        accent = if (videoRecordingState.isRecording) cs.error else cs.primary,
                        onClick = {
                            if (videoRecordingState.isRecording) {
                                onStopVideoRecording()
                            } else if (!videoRecordingState.isBusy) {
                                onStartVideoRecording()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_video_record_toggle"),
                    )
                    Surface(
                        shape = LocalLinkpointLook.current.badgeShape,
                        color = if (videoRecordingState.isRecording) {
                            cs.errorContainer.copy(alpha = 0.35f)
                        } else {
                            cs.surfaceVariant.copy(alpha = 0.65f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (videoRecordingState.isRecording) cs.error else cs.outlineVariant,
                        ),
                    ) {
                        Text(
                            text = ViewportVideoMediaStore.formatDurationLabel(videoRecordingState.elapsedMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (videoRecordingState.isRecording) cs.error else cs.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .linkpointPoliteStatus()
                                .testTag("phototools_video_timer"),
                        )
                    }
                    ThemedHudChip(
                        label = stringResource(R.string.phototools_action_hide_hud),
                        icon = Icons.Filled.VisibilityOff,
                        onClick = onHideHud,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_hide_hud"),
                    )
                }
            }
        }
    }
}

private fun formatSignedDegrees(value: Float): String {
    val rounded = value.roundToInt()
    return if (rounded > 0) "+$rounded°" else "$rounded°"
}

internal fun resolveCameraPresetName(
    rawInput: String,
    existingBookmarks: List<CameraBookmark>,
    fovDeg: Float,
    rollDeg: Float,
): String {
    val sanitized = CameraBookmarkCodec.sanitizeName(rawInput)
    if (sanitized.isNotEmpty()) return sanitized
    val existingNames = existingBookmarks.mapTo(HashSet(existingBookmarks.size)) {
        CameraBookmarkCodec.sanitizeName(it.name)
    }
    val suffix = "(${fovDeg.roundToInt()}°, ${formatSignedDegrees(rollDeg)})"
    var idx = 1
    while (true) {
        val candidate = "Shot #$idx $suffix"
        if (candidate !in existingNames) return candidate
        idx++
    }
}

internal fun captureCameraBookmark(
    cameraRig: CameraRig,
    name: String,
    id: String = UUID.randomUUID().toString(),
): CameraBookmark = CameraBookmark(
    id = id,
    name = name,
    yaw = cameraRig.yaw,
    pitch = cameraRig.pitch,
    distance = cameraRig.distance,
    fovDegrees = cameraRig.fovDegrees,
    mode = cameraRig.mode,
    focusTarget = cameraRig.focusTarget?.fallbackPosition,
    freeOffset = cameraRig.freeOffset,
    rollDegrees = cameraRig.rollDegrees,
)

internal fun formatSignedPercent(value: Float): String {
    val pct = (value * 100f).roundToInt()
    return if (pct > 0) "+$pct%" else "$pct%"
}

internal fun buildPhototoolsSky(
    base: Sky,
    azimuthDeg: Double,
    elevationDeg: Double,
    sunlight: DoubleArray = base.sunlightColor,
    ambient: DoubleArray = base.ambient,
    blueHorizon: DoubleArray = base.blueHorizon,
    blueDensity: DoubleArray = base.blueDensity,
    hazeHorizon: Double = base.hazeHorizon,
    starBrightness: Double = base.starBrightness,
): Sky = EnvironmentSerializer.withSunAngles(
    base = base,
    azimuthDeg = azimuthDeg,
    elevationDeg = elevationDeg,
    sunlight = sunlight,
    ambient = ambient,
    blueHorizon = blueHorizon,
    starBrightness = starBrightness,
    blueDensity = blueDensity,
    hazeHorizon = hazeHorizon,
)

private fun middaySky(): Sky = buildPhototoolsSky(
    base = Env.DEFAULT_SKY,
    azimuthDeg = 20.0,
    elevationDeg = 76.0,
    sunlight = doubleArrayOf(0.95, 0.96, 1.0),
    ambient = doubleArrayOf(0.32, 0.34, 0.38),
    blueHorizon = doubleArrayOf(0.45, 0.56, 0.78),
    blueDensity = doubleArrayOf(0.22, 0.48, 0.84),
    hazeHorizon = 0.14,
    starBrightness = 0.0,
)

private fun goldenHourSky(): Sky = buildPhototoolsSky(
    base = Env.DEFAULT_SKY,
    azimuthDeg = 245.0,
    elevationDeg = 18.0,
    sunlight = doubleArrayOf(1.0, 0.72, 0.42),
    ambient = doubleArrayOf(0.28, 0.22, 0.20),
    blueHorizon = doubleArrayOf(0.88, 0.55, 0.34),
    blueDensity = doubleArrayOf(0.32, 0.42, 0.64),
    hazeHorizon = 0.34,
    starBrightness = 20.0,
)

private fun sunsetSky(): Sky = buildPhototoolsSky(
    base = Env.DEFAULT_SKY,
    azimuthDeg = 265.0,
    elevationDeg = 6.0,
    sunlight = doubleArrayOf(0.98, 0.44, 0.24),
    ambient = doubleArrayOf(0.22, 0.16, 0.22),
    blueHorizon = doubleArrayOf(0.84, 0.34, 0.28),
    blueDensity = doubleArrayOf(0.22, 0.24, 0.48),
    hazeHorizon = 0.46,
    starBrightness = 120.0,
)

private fun midnightSky(): Sky = buildPhototoolsSky(
    base = Env.DEFAULT_SKY,
    azimuthDeg = 180.0,
    elevationDeg = -28.0,
    sunlight = doubleArrayOf(0.08, 0.10, 0.16),
    ambient = doubleArrayOf(0.08, 0.10, 0.16),
    blueHorizon = doubleArrayOf(0.06, 0.09, 0.18),
    blueDensity = doubleArrayOf(0.04, 0.07, 0.16),
    hazeHorizon = 0.20,
    starBrightness = 500.0,
)

internal fun canOpenEepEditor(
    rlvaEnabled: Boolean,
    canSetEnvironment: Boolean,
): Boolean = !rlvaEnabled || canSetEnvironment

internal suspend fun runPhototools2dSnapshot(
    format: SnapshotFormat,
    resolution: SnapshotResolution,
    saveSnapshot: suspend (SnapshotFormat, SnapshotResolution) -> String?,
    onCapturingChanged: (Boolean) -> Unit,
    onHaptic: (HapticEffect) -> Unit,
    onStatus: (String) -> Unit,
    statusCapturing: String,
    statusSaved: (String) -> String,
    statusFailed: String,
    onShutterSound: () -> Unit = {},
) {
    onCapturingChanged(true)
    onStatus(statusCapturing)
    try {
        val saved = saveSnapshot(format, resolution)
        if (saved != null) {
            onShutterSound()
        }
        onHaptic(if (saved != null) HapticEffect.CONFIRM else HapticEffect.REJECT)
        onStatus(if (saved != null) statusSaved(saved) else statusFailed)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        onHaptic(HapticEffect.REJECT)
        onStatus(statusFailed)
    } finally {
        onCapturingChanged(false)
    }
}

internal suspend fun runPhototoolsUploadSnapshot(
    format: SnapshotFormat,
    resolution: SnapshotResolution,
    captureBytes: suspend (SnapshotFormat, SnapshotResolution) -> ByteArray?,
    uploadTexture: suspend (String, ByteArray) -> UUID,
    assetNameFactory: () -> String,
    onCapturingChanged: (Boolean) -> Unit,
    onHaptic: (HapticEffect) -> Unit,
    onStatus: (String) -> Unit,
    statusUploading: String,
    statusCaptureFailed: String,
    statusUploaded: (UUID) -> String,
    statusUploadFailed: (String) -> String,
    unknownError: String,
) {
    onCapturingChanged(true)
    onStatus(statusUploading)
    try {
        val bytes = captureBytes(format, resolution)
        if (bytes == null) {
            onHaptic(HapticEffect.REJECT)
            onStatus(statusCaptureFailed)
            return
        }
        val assetId = uploadTexture(assetNameFactory(), bytes)
        onHaptic(HapticEffect.CONFIRM)
        onStatus(statusUploaded(assetId))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onHaptic(HapticEffect.REJECT)
        val reason = e.message?.takeIf { it.isNotBlank() } ?: unknownError
        onStatus(statusUploadFailed(reason))
    } finally {
        onCapturingChanged(false)
    }
}
