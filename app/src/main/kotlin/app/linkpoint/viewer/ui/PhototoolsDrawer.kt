package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PanoramaPhotosphere
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRail
import app.linkpoint.core.scene.CameraRailEasing
import app.linkpoint.core.scene.CameraRailPlaybackState
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.DofFocusMode
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.SavedLookPreset
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.StudioLightPlacement
import app.linkpoint.core.scene.StudioLightState
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.VideoRecordingPolicy
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CameraBookmarkCodec
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.CameraPassthroughLens
import app.linkpoint.viewer.world.CameraPassthroughPolicy
import app.linkpoint.viewer.world.CameraPassthroughState
import app.linkpoint.viewer.world.CustomSnapshotSize
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SavedVideoClip
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VideoAudioMode
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoResolution
import app.linkpoint.viewer.world.ViewportVideoMediaStore
import app.linkpoint.viewer.xr.GyroViewfinderState
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.math.roundToInt

enum class PhototoolsCaptureMode {
    PHOTO,
    VIDEO,
    LENS,
}

enum class PhototoolsTab(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    CAPTURE("Capture", labelRes = R.string.enum_phototools_tab_capture),
    ENVIRONMENT("Sky", labelRes = R.string.enum_phototools_tab_environment),
    LOOK("Look", labelRes = R.string.enum_phototools_tab_look),
    CAMERA("Camera", labelRes = R.string.enum_phototools_tab_camera),
}

enum class CompositionGuideMode(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    OFF("Off", labelRes = R.string.enum_composition_guide_off),
    RULE_OF_THIRDS("Thirds", labelRes = R.string.enum_composition_guide_thirds),
    GOLDEN_RATIO("Golden", labelRes = R.string.enum_composition_guide_golden),
    CENTER_CROSSHAIR("Crosshair", labelRes = R.string.enum_composition_guide_crosshair),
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
    compositionGuideMode: CompositionGuideMode = CompositionGuideMode.OFF,
    onSelectCompositionGuideMode: (CompositionGuideMode) -> Unit = {},
    showAspectFrameMask: Boolean = false,
    onToggleAspectFrameMask: (Boolean) -> Unit = {},
    customSnapshotSize: CustomSnapshotSize = CustomSnapshotSize(),
    onCustomSnapshotSizeChange: (CustomSnapshotSize) -> Unit = {},
    onCapture2d: () -> Unit = {},
    onUploadSnapshotToSl: () -> Unit = {},
    onCapture360: () -> Unit = {},
    onOpenVisualLens: () -> Unit = {},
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
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>? = null,
    selectedVideoResolution: VideoResolution = VideoResolution.HD_720P,
    onSelectVideoResolution: (VideoResolution) -> Unit = {},
    selectedVideoAudioMode: VideoAudioMode = VideoAudioMode.WORLD_AUDIO,
    onSelectVideoAudioMode: (VideoAudioMode) -> Unit = {},
    onStartVideoRecording: () -> Unit = {},
    onStopVideoRecording: () -> Unit = {},
    onShareVideoClip: (SavedVideoClip) -> Unit = {},
    selectedReplayWindowSeconds: Int = VideoRecordingPolicy.DEFAULT_REPLAY_WINDOW_SECONDS,
    onSelectReplayWindowSeconds: (Int) -> Unit = {},
    onArmReplayBuffer: () -> Unit = {},
    onDisarmReplayBuffer: () -> Unit = {},
    onSaveReplayClip: () -> Unit = {},
    onPreviewCameraRail: (CameraRail) -> Unit = {},
    onRecordCameraRail: (CameraRail) -> Unit = {},
    onStopCameraRail: () -> Unit = {},
    studioLightThermalCapActive: Boolean = false,
    liveDofFocusDistanceMeters: Float? = null,
    liveDofFocusDistanceMetersFlow: StateFlow<Float>? = null,
    freezeFrameEnabled: Boolean = false,
    onToggleFreezeFrame: (Boolean) -> Unit = {},
    cameraPassthroughState: CameraPassthroughState = CameraPassthroughState(),
    cameraPassthroughNotice: String? = null,
    onSelectStudioBackdrop: ((StudioBackdropMode) -> Unit)? = null,
    onToggleCameraPassthroughLens: () -> Unit = {},
    onRecenterCameraPassthrough: () -> Unit = {},
) {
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
    val allowedSnapshotFormats = remember(deviceTier, batterySaverEnabled) {
        SnapshotCapture.allowedFormats(deviceTier, batterySaverEnabled)
    }
    val effectiveSnapshotFormat = remember(selectedFormat, deviceTier, batterySaverEnabled) {
        SnapshotCapture.clampFormatForDevice(selectedFormat, deviceTier, batterySaverEnabled)
    }
    val backendLabels = rememberRenderBackendLabels()
    val controlCap =
        remember(renderBackendStatus, deviceTier, batterySaverEnabled, backendLabels) {
            resolveGraphicsControlCapabilities(
                status = renderBackendStatus,
                deviceTier = deviceTier,
                batterySaverEnabled = batterySaverEnabled,
                labels = backendLabels,
            )
        }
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
    val camMode by remember(cameraRig) {
        cameraRig?.modeFlow
    }?.collectAsState() ?: remember { mutableStateOf(CameraMode.ORBIT) }
    LaunchedEffect(cameraRig, gyroViewfinderState.enabled, gyroViewfinderState.dutchRollEnabled, gyroViewfinderState.deltaRollDeg) {
        if (cameraRig != null && gyroViewfinderState.enabled && gyroViewfinderState.dutchRollEnabled) {
            rollDeg = cameraRig.rollDegrees
        }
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
        title = stringResource(R.string.world_phototools_panel_title),
        subtitle = captureStatus ?: stringResource(R.string.world_phototools_panel_subtitle),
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
                shortLabel = tabLabel.take(3).uppercase(),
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
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            when (effectiveTab) {
                PhototoolsTab.CAPTURE -> {
                    PhototoolsCaptureTabContent(
                        host = host,
                        deviceTier = deviceTier,
                        backendCapability = backendCapability,
                        offscreenPostEnabled = offscreenPostEnabled,
                        capturing = capturing,
                        captureStatus = captureStatus,
                        captureMode = captureMode,
                        onSelectCaptureMode = onSelectCaptureMode,
                        allowedSnapshotFormats = allowedSnapshotFormats,
                        effectiveSnapshotFormat = effectiveSnapshotFormat,
                        onSelectFormat = onSelectFormat,
                        allowedSnapshotResolutions = allowedSnapshotResolutions,
                        effectiveSnapshotResolution = effectiveSnapshotResolution,
                        onSelectResolution = onSelectResolution,
                        compositionGuideMode = compositionGuideMode,
                        onSelectCompositionGuideMode = onSelectCompositionGuideMode,
                        showAspectFrameMask = showAspectFrameMask,
                        onToggleAspectFrameMask = onToggleAspectFrameMask,
                        customSnapshotSize = customSnapshotSize,
                        onCustomSnapshotSizeChange = onCustomSnapshotSizeChange,
                        videoRecordingSupported = videoRecordingSupported,
                        videoRecordingState = videoRecordingState,
                        videoRecordingStateFlow = videoRecordingStateFlow,
                        allowedVideoResolutions = allowedVideoResolutions,
                        effectiveVideoResolution = effectiveVideoResolution,
                        onSelectVideoResolution = onSelectVideoResolution,
                        selectedVideoAudioMode = selectedVideoAudioMode,
                        onSelectVideoAudioMode = onSelectVideoAudioMode,
                        selectedReplayWindowSeconds = selectedReplayWindowSeconds,
                        onSelectReplayWindowSeconds = onSelectReplayWindowSeconds,
                        onShareVideoClip = onShareVideoClip,
                    )
                }

                PhototoolsTab.ENVIRONMENT -> {
                    PhototoolsEnvironmentTabContent(
                        host = host,
                        controlCap = controlCap,
                        envLockedByRlva = envLockedByRlva,
                        showMyEnvironments = showMyEnvironments,
                        onShowMyEnvironmentsChange = { showMyEnvironments = it },
                        onOpenEepEditor = onOpenEepEditor,
                    )
                }

                PhototoolsTab.LOOK -> {
                    PhototoolsLookTabContent(
                        host = host,
                        controlCap = controlCap,
                        backendCapability = backendCapability,
                        offscreenPostEnabled = offscreenPostEnabled,
                        lookPresetName = lookPresetName,
                        onLookPresetNameChange = { lookPresetName = it },
                        studioLightThermalCapActive = studioLightThermalCapActive,
                        liveDofFocusDistanceMeters = liveDofFocusDistanceMeters,
                        liveDofFocusDistanceMetersFlow = liveDofFocusDistanceMetersFlow,
                        cameraPassthroughState = cameraPassthroughState,
                        cameraPassthroughNotice = cameraPassthroughNotice,
                        onSelectStudioBackdrop = onSelectStudioBackdrop,
                        onToggleCameraPassthroughLens = onToggleCameraPassthroughLens,
                        onRecenterCameraPassthrough = onRecenterCameraPassthrough,
                    )
                }

                PhototoolsTab.CAMERA -> {
                    PhototoolsCameraTabContent(
                        host = host,
                        cameraRig = cameraRig,
                        camMode = camMode,
                        fovDeg = fovDeg,
                        onFovDegChange = { fovDeg = it },
                        rollDeg = rollDeg,
                        onRollDegChange = { rollDeg = it },
                        cameraPresetName = cameraPresetName,
                        onCameraPresetNameChange = { cameraPresetName = it },
                        gyroViewfinderState = gyroViewfinderState,
                        onToggleGyroViewfinder = onToggleGyroViewfinder,
                        onRecenterGyroViewfinder = onRecenterGyroViewfinder,
                        onToggleGyroLock = onToggleGyroLock,
                        onGyroSensitivityChange = onGyroSensitivityChange,
                        onGyroDutchRollChange = onGyroDutchRollChange,
                        videoRecordingSupported = videoRecordingSupported,
                        videoRecordingState = videoRecordingState,
                        videoRecordingStateFlow = videoRecordingStateFlow,
                        onCameraChanged = onCameraChanged,
                        onPreviewCameraRail = onPreviewCameraRail,
                        onRecordCameraRail = onRecordCameraRail,
                        onStopCameraRail = onStopCameraRail,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phototools_pinned_capture_bar"),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            if (captureMode != PhototoolsCaptureMode.VIDEO) {
                PhototoolsFreezeFrameAndHideHudRow(
                    freezeFrameEnabled = freezeFrameEnabled,
                    videoRecordingState = videoRecordingState,
                    videoRecordingStateFlow = videoRecordingStateFlow,
                    onToggleFreezeFrame = onToggleFreezeFrame,
                    onHideHud = onHideHud,
                )
            }
            when (captureMode) {
                PhototoolsCaptureMode.PHOTO -> {
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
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
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("phototools_capture_360"),
                        )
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
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("phototools_upload_sl"),
                        )
                    }
                }

                PhototoolsCaptureMode.LENS -> {
                    ThemedHudChip(
                        label = stringResource(R.string.phototools_lens_capture),
                        icon = Icons.Filled.DocumentScanner,
                        active = true,
                        accent = cs.primary,
                        enabled = !capturing,
                        onClick = { if (!capturing) onOpenVisualLens() },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("phototools_lens_capture"),
                    )
                }

                PhototoolsCaptureMode.VIDEO -> {
                    PhototoolsVideoCaptureBarRow(
                        videoRecordingSupported = videoRecordingSupported,
                        videoRecordingState = videoRecordingState,
                        videoRecordingStateFlow = videoRecordingStateFlow,
                        onStartVideoRecording = onStartVideoRecording,
                        onStopVideoRecording = onStopVideoRecording,
                        onArmReplayBuffer = onArmReplayBuffer,
                        onDisarmReplayBuffer = onDisarmReplayBuffer,
                        onSaveReplayClip = onSaveReplayClip,
                        onHideHud = onHideHud,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhototoolsCaptureTabContent(
    host: ViewerHost,
    deviceTier: DeviceTier,
    backendCapability: PhototoolsBackendCapability,
    offscreenPostEnabled: Boolean,
    capturing: Boolean,
    captureStatus: String?,
    captureMode: PhototoolsCaptureMode,
    onSelectCaptureMode: (PhototoolsCaptureMode) -> Unit,
    allowedSnapshotFormats: List<SnapshotFormat>,
    effectiveSnapshotFormat: SnapshotFormat,
    onSelectFormat: (SnapshotFormat) -> Unit,
    allowedSnapshotResolutions: List<SnapshotResolution>,
    effectiveSnapshotResolution: SnapshotResolution,
    onSelectResolution: (SnapshotResolution) -> Unit,
    compositionGuideMode: CompositionGuideMode,
    onSelectCompositionGuideMode: (CompositionGuideMode) -> Unit,
    showAspectFrameMask: Boolean,
    onToggleAspectFrameMask: (Boolean) -> Unit,
    customSnapshotSize: CustomSnapshotSize,
    onCustomSnapshotSizeChange: (CustomSnapshotSize) -> Unit,
    videoRecordingSupported: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    allowedVideoResolutions: List<VideoResolution>,
    effectiveVideoResolution: VideoResolution,
    onSelectVideoResolution: (VideoResolution) -> Unit,
    selectedVideoAudioMode: VideoAudioMode,
    onSelectVideoAudioMode: (VideoAudioMode) -> Unit,
    selectedReplayWindowSeconds: Int,
    onSelectReplayWindowSeconds: (Int) -> Unit,
    onShareVideoClip: (SavedVideoClip) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
            title = stringResource(R.string.world_phototools_section_capture_export),
            modifier = Modifier.weight(1f),
        )
        ThemedSurface(
            role = ThemedSurfaceRole.BADGE,
            shape = LocalLinkpointLook.current.badgeShape,
            containerColor =
            if (offscreenPostEnabled) {
                cs.primaryContainer.copy(alpha = 0.18f)
            } else {
                cs.surfaceVariant.copy(alpha = 0.7f)
            },
            border =
            BorderStroke(
                width = LocalLinkpointLook.current.controlBorderWidth,
                color =
                if (offscreenPostEnabled) {
                    cs.subtleContainerTint(ContainerTone.PRIMARY)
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
    PhototoolsCaptureModeSection(
        host = host,
        deviceTier = deviceTier,
        captureMode = captureMode,
        capturing = capturing,
        onSelectCaptureMode = onSelectCaptureMode,
        allowedSnapshotFormats = allowedSnapshotFormats,
        effectiveSnapshotFormat = effectiveSnapshotFormat,
        onSelectFormat = onSelectFormat,
        allowedSnapshotResolutions = allowedSnapshotResolutions,
        effectiveSnapshotResolution = effectiveSnapshotResolution,
        onSelectResolution = onSelectResolution,
        compositionGuideMode = compositionGuideMode,
        onSelectCompositionGuideMode = onSelectCompositionGuideMode,
        showAspectFrameMask = showAspectFrameMask,
        onToggleAspectFrameMask = onToggleAspectFrameMask,
        customSnapshotSize = customSnapshotSize,
        onCustomSnapshotSizeChange = onCustomSnapshotSizeChange,
        videoRecordingSupported = videoRecordingSupported,
        videoRecordingState = videoRecordingState,
        videoRecordingStateFlow = videoRecordingStateFlow,
        allowedVideoResolutions = allowedVideoResolutions,
        effectiveVideoResolution = effectiveVideoResolution,
        onSelectVideoResolution = onSelectVideoResolution,
        selectedVideoAudioMode = selectedVideoAudioMode,
        onSelectVideoAudioMode = onSelectVideoAudioMode,
        selectedReplayWindowSeconds = selectedReplayWindowSeconds,
        onSelectReplayWindowSeconds = onSelectReplayWindowSeconds,
        onShareVideoClip = onShareVideoClip,
    )
}

@Composable
private fun PhototoolsEnvironmentTabContent(
    host: ViewerHost,
    controlCap: GraphicsControlCapabilities,
    envLockedByRlva: Boolean,
    showMyEnvironments: Boolean,
    onShowMyEnvironmentsChange: (Boolean) -> Unit,
    onOpenEepEditor: () -> Unit,
) {
    val auroraSettings by host.auroraSettings.collectAsState()
    val weatherSettings by host.weatherSettings.collectAsState()
    val skyState by host.phototoolsSkyState.collectAsState()
    val glowOn by host.glowOn.collectAsState()
    val cinematicLook by host.cinematicLook.collectAsState()
    val backendCap = controlCap.backend
    val cs = MaterialTheme.colorScheme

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
    // Live EEP Sky Presets & Sun Positioning
    ThemedSectionTitle(
        title = stringResource(R.string.world_phototools_section_eep_sky),
        fillMaxWidth = true,
    )
    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        ThemedHudChip(
            label = stringResource(R.string.phototools_action_my_environments),
            icon = Icons.Filled.WbSunny,
            selected = skyState.activeAssetId != null,
            enabled = !envLockedByRlva,
            onClick = { if (!envLockedByRlva) onShowMyEnvironmentsChange(true) },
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
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("phototools_open_eep_studio"),
        )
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
            onClick = { if (!envLockedByRlva) onShowMyEnvironmentsChange(true) },
            label = { Text(skyState.activePreset) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("phototools_active_inventory_preset"),
        )
    }
    if (showMyEnvironments) {
        MyEnvironmentsPickerSheet(
            host = host,
            onDismiss = { onShowMyEnvironmentsChange(false) },
        )
    }
    ThemedFlowActionRow(
        modifier = Modifier.selectableGroup(),
        horizontalSpacing = 6.dp,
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
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            containerColor = cs.surfaceContainerLow.copy(alpha = 0.85f),
            contentColor = cs.onSurfaceVariant,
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
    val filamentBloomEnabled = controlCap.isFilamentBloomOptionsEnabled(glowOn)
    val filamentBloomBadgeLabel = controlCap.filamentBloomOptionsBadgeKey?.localizedLabel()
    ThemedSwitchRow(
        title = stringResource(R.string.world_phototools_bloom_lens_flare),
        summary = stringResource(R.string.world_phototools_bloom_lens_flare_summary),
        checked = controlCap.effectiveBloomLensFlareChecked(glowOn, cinematicLook.bloomLensFlare),
        onCheckedChange = { host.updateCinematicLook(cinematicLook.copy(bloomLensFlare = it)) },
        enabled = filamentBloomEnabled,
        titleAccessory = filamentBloomBadgeLabel?.let { badgeLabel ->
            { BackendCapabilityBadge(badgeLabel) }
        },
        modifier = Modifier.testTag("phototools_bloom_lens_flare"),
    )

    if (backendCap.phototoolsGlesNotice != null) {
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            containerColor = cs.surfaceContainerLow.copy(alpha = 0.85f),
            contentColor = cs.onSurfaceVariant,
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
    ThemedFlowActionRow(
        modifier = Modifier.selectableGroup(),
        horizontalSpacing = 6.dp,
    ) {
        for (preset in WeatherPreset.entries) {
            ThemedChip(
                selected = weatherSettings.preset == preset,
                onClick = { host.setWeatherPreset(preset) },
                label = { Text(stringResource(preset.labelRes())) },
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
            title = stringResource(R.string.world_phototools_indoor_shelter_title),
            summary = stringResource(R.string.world_phototools_indoor_shelter_summary),
            checked = weatherSettings.shelterCullingEnabled,
            onCheckedChange = {
                host.updateWeatherSettings(weatherSettings.copy(shelterCullingEnabled = it))
            },
            modifier = Modifier.testTag("phototools_weather_shelter"),
        )
    }
}

@Composable
private fun PhototoolsLookTabContent(
    host: ViewerHost,
    controlCap: GraphicsControlCapabilities,
    backendCapability: PhototoolsBackendCapability,
    offscreenPostEnabled: Boolean,
    lookPresetName: String,
    onLookPresetNameChange: (String) -> Unit,
    studioLightThermalCapActive: Boolean,
    liveDofFocusDistanceMeters: Float?,
    liveDofFocusDistanceMetersFlow: StateFlow<Float>?,
    cameraPassthroughState: CameraPassthroughState,
    cameraPassthroughNotice: String?,
    onSelectStudioBackdrop: ((StudioBackdropMode) -> Unit)?,
    onToggleCameraPassthroughLens: () -> Unit,
    onRecenterCameraPassthrough: () -> Unit,
) {
    val cinematicLook by host.cinematicLook.collectAsState()
    val savedLookPresets by host.savedLookPresets.collectAsState()
    val dynamicSkyIbl by host.dynamicSkyIbl.collectAsState()
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    val ssaoQuality by host.ssaoQuality.collectAsState()
    val ssrEnabled by host.ssrEnabled.collectAsState()
    val backendCap = controlCap.backend
    val cs = MaterialTheme.colorScheme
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
            ThemedSectionTitle(
                title = stringResource(R.string.world_phototools_cinematic_look_studio),
                modifier = Modifier.weight(1f, fill = false),
            )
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
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (filter in PhotoLookFilter.entries) {
                ThemedChip(
                    selected = cinematicLook.lookFilter == filter,
                    enabled = offscreenPostEnabled,
                    onClick = { host.updateCinematicLook(cinematicLook.copy(lookFilter = filter)) },
                    label = { Text(stringResource(filter.labelRes())) },
                    modifier = Modifier.testTag("phototools_look_${filter.name.lowercase()}"),
                )
            }
        }
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (tm in ToneMapperCurve.entries) {
                ThemedChip(
                    selected = cinematicLook.toneMapper == tm,
                    enabled = offscreenPostEnabled,
                    onClick = { host.updateCinematicLook(cinematicLook.copy(toneMapper = tm)) },
                    label = { Text(stringResource(R.string.world_phototools_tone, stringResource(tm.labelRes()))) },
                    modifier = Modifier.testTag("phototools_tone_${tm.name.lowercase()}"),
                )
            }
        }
        val evUnitTemplate = stringResource(R.string.world_phototools_unit_ev)
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_exposure_label),
            value = cinematicLook.exposureEv,
            onValueChange = { host.updateCinematicLook(cinematicLook.copy(exposureEv = it)) },
            valueRange = -2.0f..2.0f,
            enabled = offscreenPostEnabled,
            valueFormatter = { v -> LocaleFormatters.formatSignedDecimal(v, decimals = 2, template = evUnitTemplate) },
            sliderModifier = Modifier.testTag("phototools_exposure"),
        )
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_contrast_label),
            value = cinematicLook.contrast,
            onValueChange = { host.updateCinematicLook(cinematicLook.copy(contrast = it)) },
            valueRange = 0.5f..1.6f,
            enabled = offscreenPostEnabled,
            unit = SliderValueUnit.MULTIPLIER,
            sliderModifier = Modifier.testTag("phototools_contrast"),
        )
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_saturation_label),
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
            title = stringResource(R.string.world_phototools_dof_bokeh_title),
            summary = stringResource(R.string.phototools_dof_summary),
            checked = cinematicLook.dofEnabled,
            enabled = offscreenPostEnabled,
            onCheckedChange = { host.updateCinematicLook(cinematicLook.copy(dofEnabled = it)) },
            modifier = Modifier.testTag("phototools_dof_switch"),
        )
        if (cinematicLook.dofEnabled) {
            PhototoolsDofControls(
                cinematicLook = cinematicLook,
                liveDofFocusDistanceMeters = liveDofFocusDistanceMeters,
                liveDofFocusDistanceMetersFlow = liveDofFocusDistanceMetersFlow,
                enabled = offscreenPostEnabled,
                onUpdateLook = { host.updateCinematicLook(it) },
            )
        }
        PhototoolsLensVignetteControls(cinematicLook, offscreenPostEnabled, host::updateCinematicLook)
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
            onValueChange = { onLookPresetNameChange(it.take(SavedLookPreset.MAX_NAME_LENGTH)) },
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
                onLookPresetNameChange("")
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
            title = stringResource(R.string.world_phototools_isolate_self_title),
            summary = stringResource(R.string.world_phototools_isolate_self_summary),
            checked = cinematicLook.isolateSelfOnly,
            onCheckedChange = { host.updateCinematicLook(cinematicLook.copy(isolateSelfOnly = it)) },
            modifier = Modifier.testTag("phototools_isolate_self"),
        )
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (backdrop in StudioBackdropMode.entries) {
                ThemedChip(
                    selected = cinematicLook.studioBackdrop == backdrop,
                    onClick = {
                        if (onSelectStudioBackdrop != null) {
                            onSelectStudioBackdrop(backdrop)
                        } else {
                            host.updateCinematicLook(
                                CameraPassthroughPolicy.resolveBackdropSelection(
                                    current = cinematicLook,
                                    backdrop = backdrop,
                                    hasExplicitObjectIsolation = host.renderDebugFilter.value.isolatedLocalId != null,
                                ),
                            )
                        }
                    },
                    label = { Text(stringResource(backdrop.labelRes())) },
                    modifier = Modifier.testTag("phototools_backdrop_${backdrop.name.lowercase()}"),
                )
            }
        }
        if (cameraPassthroughState.active) {
            ThemedFlowActionRow(horizontalSpacing = 6.dp) {
                val lensLabelRes = if (cameraPassthroughState.lens == CameraPassthroughLens.FRONT) {
                    R.string.world_phototools_passthrough_switch_camera_front
                } else {
                    R.string.world_phototools_passthrough_switch_camera_rear
                }
                ThemedHudChip(
                    label = stringResource(lensLabelRes),
                    onClick = onToggleCameraPassthroughLens,
                    modifier = Modifier.testTag("phototools_passthrough_switch_camera"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.world_phototools_passthrough_recenter),
                    onClick = onRecenterCameraPassthrough,
                    modifier = Modifier.testTag("phototools_passthrough_recenter"),
                )
            }
            Text(
                text = stringResource(R.string.world_phototools_passthrough_hint),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("phototools_passthrough_hint"),
            )
        }
        if (!cameraPassthroughNotice.isNullOrBlank()) {
            Text(
                text = cameraPassthroughNotice,
                style = MaterialTheme.typography.labelSmall,
                color = cs.error,
                modifier = Modifier.testTag("phototools_passthrough_notice"),
            )
        }
        ThemedSwitchRow(
            title = stringResource(R.string.world_phototools_studio_light_title),
            summary = stringResource(R.string.world_phototools_studio_light_summary),
            checked = cinematicLook.studioLight.enabled,
            onCheckedChange = {
                host.updateCinematicLook(
                    cinematicLook.copy(
                        studioLight = cinematicLook.studioLight.copy(enabled = it),
                    ),
                )
            },
            modifier = Modifier.testTag("phototools_studio_light"),
        )
        if (cinematicLook.studioLight.enabled) {
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (placement in StudioLightPlacement.entries) {
                    ThemedChip(
                        selected = cinematicLook.studioLight.placement == placement,
                        onClick = {
                            host.updateCinematicLook(
                                cinematicLook.copy(
                                    studioLight = cinematicLook.studioLight.copy(
                                        placement = placement,
                                    ),
                                ),
                            )
                        },
                        label = { Text(stringResource(studioLightPlacementLabelRes(placement))) },
                        modifier = Modifier.testTag(
                            "phototools_studio_light_${placement.name.lowercase()}",
                        ),
                    )
                }
            }
            val candelaUnitTemplate = stringResource(R.string.world_phototools_unit_candela)
            ThemedLabeledSlider(
                label = stringResource(R.string.world_phototools_studio_light_intensity),
                value = cinematicLook.studioLight.intensityCandela,
                onValueChange = {
                    host.updateCinematicLook(
                        cinematicLook.copy(
                            studioLight = cinematicLook.studioLight.copy(
                                intensityCandela = it,
                            ),
                        ),
                    )
                },
                valueRange = 0f..240f,
                valueFormatter = { v -> LocaleFormatters.formatDecimal(v, decimals = 0, template = candelaUnitTemplate) },
                sliderModifier = Modifier.testTag("phototools_studio_light_intensity"),
            )
            if (
                shouldShowStudioLightThermalCapNotice(
                    studioLightEnabled = cinematicLook.studioLight.enabled,
                    thermalCapActive = studioLightThermalCapActive,
                )
            ) {
                Text(
                    text = stringResource(
                        R.string.world_phototools_studio_light_thermal_cap,
                        StudioLightState.THERMAL_CAP_CANDELA.toInt(),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag(
                        "phototools_studio_light_thermal_cap",
                    ),
                )
            }
            val kelvinUnitTemplate = stringResource(R.string.world_phototools_unit_kelvin)
            ThemedLabeledSlider(
                label = stringResource(
                    R.string.world_phototools_studio_light_color_temperature,
                ),
                value = cinematicLook.studioLight.colorTemperatureKelvin,
                onValueChange = {
                    host.updateCinematicLook(
                        cinematicLook.copy(
                            studioLight = cinematicLook.studioLight.copy(
                                colorTemperatureKelvin = it,
                            ),
                        ),
                    )
                },
                valueRange = 2200f..7500f,
                valueFormatter = { v -> LocaleFormatters.formatDecimal(v, decimals = 0, template = kelvinUnitTemplate) },
                sliderModifier = Modifier.testTag("phototools_studio_light_temperature"),
            )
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
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            val effectiveAaMode = controlCap.effectiveAntiAliasingMode(antiAliasingMode)
            for (mode in AntiAliasingMode.entries) {
                ThemedChip(
                    selected = effectiveAaMode == mode,
                    enabled = controlCap.isAntiAliasingModeEnabled(mode),
                    onClick = { host.setAntiAliasingMode(mode) },
                    label = { Text(stringResource(mode.shortLabelRes)) },
                    modifier = Modifier.testTag("phototools_aa_${mode.key}"),
                )
            }
        }
        Text(
            text = stringResource(R.string.world_phototools_quality_ssao_label),
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
        )
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            val effectiveSsao = controlCap.effectiveSsaoQuality(ssaoQuality)
            for (quality in SsaoQuality.entries) {
                ThemedChip(
                    selected = effectiveSsao == quality,
                    enabled = controlCap.ssaoEnabled,
                    onClick = { host.setSsaoQuality(quality) },
                    label = { Text(stringResource(quality.shortLabelRes)) },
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

@Composable
private fun PhototoolsCameraTabContent(
    host: ViewerHost,
    cameraRig: CameraRig?,
    camMode: CameraMode,
    fovDeg: Float,
    onFovDegChange: (Float) -> Unit,
    rollDeg: Float,
    onRollDegChange: (Float) -> Unit,
    cameraPresetName: String,
    onCameraPresetNameChange: (String) -> Unit,
    gyroViewfinderState: GyroViewfinderState,
    onToggleGyroViewfinder: (Boolean) -> Unit,
    onRecenterGyroViewfinder: () -> Unit,
    onToggleGyroLock: () -> Unit,
    onGyroSensitivityChange: (Float) -> Unit,
    onGyroDutchRollChange: (Boolean) -> Unit,
    videoRecordingSupported: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    onCameraChanged: () -> Unit,
    onPreviewCameraRail: (CameraRail) -> Unit,
    onRecordCameraRail: (CameraRail) -> Unit,
    onStopCameraRail: () -> Unit,
) {
    val bookmarks by host.cameraBookmarks.collectAsState()
    val savedRails by host.cameraRails.collectAsState()
    val railPlaybackState by remember(cameraRig) {
        cameraRig?.railPlaybackFlow
    }?.collectAsState() ?: remember { mutableStateOf(CameraRailPlaybackState()) }
    val cs = MaterialTheme.colorScheme
    if (cameraRig != null) {
        ThemedSectionTitle(stringResource(R.string.world_phototools_section_camera_lens))

        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (m in CameraMode.entries) {
                ThemedChip(
                    selected = camMode == m,
                    onClick = {
                        cameraRig.selectMode(m, host.session.bodyYawRadians)
                        onCameraChanged()
                    },
                    label = { Text(stringResource(m.labelRes())) },
                    modifier = Modifier.testTag("phototools_cam_${m.name.lowercase()}"),
                )
            }
        }

        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_fov),
            value = fovDeg,
            onValueChange = {
                onFovDegChange(it)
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
                onRollDegChange(clamped)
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
            onValueChange = { onCameraPresetNameChange(it.take(CameraBookmarkCodec.MAX_NAME_LENGTH)) },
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
                    onCameraPresetNameChange("")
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
                    onFovDegChange(60f)
                    onRollDegChange(0f)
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
                            onFovDegChange(cameraRig.fovDegrees)
                            onRollDegChange(cameraRig.rollDegrees)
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
                        actionLabel = stringResource(R.string.world_phototools_delete_preset),
                        entityName = b.name,
                        icon = Icons.Filled.Delete,
                        iconSize = 18.dp,
                        onClick = { host.removeCameraBookmark(b.name) },
                        modifier = Modifier.testTag("phototools_delete_bookmark_${b.id}"),
                    )
                }
            }
        }

        val videoRecordingBusy = rememberVideoRecordingBusyState(
            videoRecordingState = videoRecordingState,
            videoRecordingStateFlow = videoRecordingStateFlow,
            includeReplayArmed = true,
        )
        PhototoolsCameraRailSection(
            bookmarks = bookmarks,
            savedRails = savedRails,
            railPlaybackState = railPlaybackState,
            videoRecordingSupported = videoRecordingSupported,
            videoRecordingBusy = videoRecordingBusy,
            onSaveRail = { rail -> host.addCameraRail(rail) },
            onDeleteRail = { id -> host.removeCameraRail(id) },
            onPreviewRail = { rail ->
                val _ = cameraRig.startCameraRail(rail, recordingActive = false)
                onPreviewCameraRail(rail)
            },
            onRecordRail = onRecordCameraRail,
            onStopRail = {
                cameraRig.cancelCameraRail()
                onStopCameraRail()
            },
        )
    }
}

@Composable
private fun rememberVideoRecordingBusyState(
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    includeReplayArmed: Boolean,
): Boolean {
    if (videoRecordingStateFlow == null) {
        return videoRecordingState.isBusy ||
            videoRecordingState.isRecording ||
            (includeReplayArmed && videoRecordingState.isReplayArmed)
    }
    val initial = remember(videoRecordingStateFlow, includeReplayArmed) {
        val current = videoRecordingStateFlow.value
        current.isBusy || current.isRecording || (includeReplayArmed && current.isReplayArmed)
    }
    val busyFlow = remember(videoRecordingStateFlow, includeReplayArmed) {
        videoRecordingStateFlow
            .map { it.isBusy || it.isRecording || (includeReplayArmed && it.isReplayArmed) }
            .distinctUntilChanged()
    }
    val busy by busyFlow.collectAsState(initial = initial)
    return busy
}

@Composable
private fun PhototoolsFreezeFrameAndHideHudRow(
    freezeFrameEnabled: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    onToggleFreezeFrame: (Boolean) -> Unit,
    onHideHud: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val recordingOrBusy = rememberVideoRecordingBusyState(
        videoRecordingState = videoRecordingState,
        videoRecordingStateFlow = videoRecordingStateFlow,
        includeReplayArmed = false,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedHudChip(
            label = stringResource(
                if (freezeFrameEnabled) {
                    R.string.phototools_action_freeze_frame_on
                } else {
                    R.string.phototools_action_freeze_frame
                },
            ),
            icon = Icons.Filled.AcUnit,
            checked = freezeFrameEnabled,
            accent = cs.secondary,
            enabled = !recordingOrBusy,
            onClick = { onToggleFreezeFrame(!freezeFrameEnabled) },
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("phototools_freeze_frame"),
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
}

@Composable
private fun PhototoolsVideoCaptureBarRow(
    videoRecordingSupported: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    onStartVideoRecording: () -> Unit,
    onStopVideoRecording: () -> Unit,
    onArmReplayBuffer: () -> Unit,
    onDisarmReplayBuffer: () -> Unit,
    onSaveReplayClip: () -> Unit,
    onHideHud: () -> Unit,
) {
    val activeVideoState = videoRecordingStateFlow?.collectAsState()?.value ?: videoRecordingState
    val cs = MaterialTheme.colorScheme
    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        if (activeVideoState.isReplayArmed) {
            ThemedHudChip(
                label = stringResource(R.string.phototools_video_replay_armed),
                icon = Icons.Filled.History,
                checked = true,
                enabled = videoRecordingSupported && !activeVideoState.isBusy,
                accent = cs.tertiary,
                onClick = onDisarmReplayBuffer,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_video_replay_toggle"),
            )
            ThemedHudChip(
                label = stringResource(
                    if (activeVideoState.isSavingReplay) {
                        R.string.phototools_video_replay_saving
                    } else {
                        R.string.phototools_video_replay_save
                    },
                ),
                icon = Icons.Filled.Save,
                enabled = videoRecordingSupported && !activeVideoState.isSavingReplay,
                accent = cs.primary,
                onClick = onSaveReplayClip,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_video_replay_save"),
            )
        } else {
            val recordLabel = when {
                activeVideoState.isBusy -> stringResource(R.string.phototools_video_stopping)
                activeVideoState.isRecording -> stringResource(R.string.phototools_video_stop)
                else -> stringResource(R.string.phototools_video_record)
            }
            ThemedHudChip(
                label = recordLabel,
                icon = if (activeVideoState.isRecording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                checked = activeVideoState.isRecording,
                enabled = videoRecordingSupported && !activeVideoState.isBusy,
                accent = if (activeVideoState.isRecording) cs.error else cs.primary,
                onClick = {
                    if (activeVideoState.isRecording) {
                        onStopVideoRecording()
                    } else if (!activeVideoState.isBusy) {
                        onStartVideoRecording()
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_video_record_toggle"),
            )
            ThemedSurface(
                role = ThemedSurfaceRole.BADGE,
                shape = LocalLinkpointLook.current.badgeShape,
                containerColor = if (activeVideoState.isRecording) {
                    cs.subtleContainerTint(ContainerTone.ERROR)
                } else {
                    cs.surfaceVariant.copy(alpha = 0.65f)
                },
                border = BorderStroke(
                    width = LocalLinkpointLook.current.controlBorderWidth,
                    color = if (activeVideoState.isRecording) cs.error else cs.outlineVariant,
                ),
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                Text(
                    text = ViewportVideoMediaStore.formatDurationLabel(activeVideoState.elapsedMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (activeVideoState.isRecording) cs.error else cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .linkpointPoliteStatus()
                        .testTag("phototools_video_timer"),
                )
            }
            ThemedHudChip(
                label = stringResource(R.string.phototools_video_replay_arm),
                icon = Icons.Filled.History,
                checked = false,
                enabled = videoRecordingSupported && !activeVideoState.isBusy && !activeVideoState.isRecording,
                accent = cs.tertiary,
                onClick = onArmReplayBuffer,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_video_replay_toggle"),
            )
        }
        ThemedIconButton(
            onClick = onHideHud,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("phototools_hide_hud"),
        ) {
            Icon(
                imageVector = Icons.Filled.VisibilityOff,
                contentDescription = stringResource(R.string.phototools_action_hide_hud),
            )
        }
    }
}

@Composable
private fun PhototoolsVideoSettingsSection(
    videoRecordingSupported: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    allowedVideoResolutions: List<VideoResolution>,
    effectiveVideoResolution: VideoResolution,
    onSelectVideoResolution: (VideoResolution) -> Unit,
    selectedVideoAudioMode: VideoAudioMode,
    onSelectVideoAudioMode: (VideoAudioMode) -> Unit,
    selectedReplayWindowSeconds: Int,
    onSelectReplayWindowSeconds: (Int) -> Unit,
    onShareVideoClip: (SavedVideoClip) -> Unit,
) {
    val activeVideoState = videoRecordingStateFlow?.collectAsState()?.value ?: videoRecordingState
    val cs = MaterialTheme.colorScheme
    val videoControlsEditable = videoRecordingSupported &&
        !activeVideoState.isRecording &&
        !activeVideoState.isReplayArmed &&
        !activeVideoState.isBusy
    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
    ) {
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            allowedVideoResolutions.forEach { res ->
                ThemedChip(
                    selected = effectiveVideoResolution == res,
                    enabled = videoControlsEditable,
                    onClick = { onSelectVideoResolution(res) },
                    label = { Text(stringResource(res.labelRes)) },
                    modifier = Modifier.testTag("phototools_video_res_${res.key}"),
                )
            }
        }
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedChip(
                selected = selectedVideoAudioMode == VideoAudioMode.WORLD_AUDIO,
                enabled = videoControlsEditable,
                onClick = { onSelectVideoAudioMode(VideoAudioMode.WORLD_AUDIO) },
                label = { Text(stringResource(R.string.phototools_video_audio_world)) },
                modifier = Modifier.testTag("phototools_video_audio_world"),
            )
            ThemedChip(
                selected = selectedVideoAudioMode == VideoAudioMode.MUTE,
                enabled = videoControlsEditable,
                onClick = { onSelectVideoAudioMode(VideoAudioMode.MUTE) },
                label = { Text(stringResource(R.string.phototools_video_audio_mute)) },
                modifier = Modifier.testTag("phototools_video_audio_mute"),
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
            text = stringResource(
                if (selectedVideoAudioMode == VideoAudioMode.WORLD_AUDIO) {
                    R.string.phototools_video_fps_note
                } else {
                    R.string.phototools_video_fps_note_muted
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("phototools_video_caption"),
        )
    }
    Row(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(10, 15, 30).forEach { secs ->
            ThemedChip(
                selected = selectedReplayWindowSeconds == secs,
                enabled = videoControlsEditable,
                onClick = { onSelectReplayWindowSeconds(secs) },
                label = { Text("${secs}s") },
                modifier = Modifier.testTag("phototools_video_replay_window_${secs}s"),
            )
        }
    }
    if (activeVideoState.isReplayArmed) {
        Text(
            text = stringResource(
                R.string.phototools_video_replay_status,
                (activeVideoState.replayBufferedMs / 1_000L).toInt(),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = cs.primary,
            modifier = Modifier
                .linkpointPoliteStatus()
                .testTag("phototools_video_replay_status"),
        )
    } else if (activeVideoState.lastBlockReason != null) {
        Text(
            text = activeVideoState.lastBlockReason.statusMessage,
            style = MaterialTheme.typography.labelSmall,
            color = cs.error,
            modifier = Modifier
                .linkpointPoliteStatus()
                .testTag("phototools_video_block_reason"),
        )
    }
    val savedClip = activeVideoState.lastSavedClip
    if (savedClip != null && !activeVideoState.isRecording && !activeVideoState.isBusy) {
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

@Composable
private fun PhototoolsCameraRailSection(
    bookmarks: List<CameraBookmark>,
    savedRails: List<CameraRail>,
    railPlaybackState: CameraRailPlaybackState,
    videoRecordingSupported: Boolean,
    videoRecordingBusy: Boolean,
    onSaveRail: (CameraRail) -> Unit,
    onDeleteRail: (String) -> Unit,
    onPreviewRail: (CameraRail) -> Unit,
    onRecordRail: (CameraRail) -> Unit,
    onStopRail: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var selectedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var durationSeconds by remember { mutableFloatStateOf(CameraRail.DEFAULT_DURATION_SECONDS) }
    var selectedEasing by remember { mutableStateOf(CameraRailEasing.EASE_IN_OUT) }

    val bookmarkById = remember(bookmarks) { bookmarks.associateBy { it.id } }
    val selectedKeyframes = remember(selectedIds, bookmarkById) {
        selectedIds.mapNotNull { bookmarkById[it] }.take(CameraRail.MAX_KEYFRAMES)
    }
    val canRunDraft = selectedKeyframes.size >= CameraRail.MIN_KEYFRAMES

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phototools_camera_rail_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        ThemedSectionTitle(stringResource(R.string.phototools_camera_rail_section))
        Text(
            text = if (selectedKeyframes.isEmpty()) {
                stringResource(R.string.phototools_camera_rail_hint)
            } else {
                stringResource(R.string.phototools_camera_rail_selected_count, selectedKeyframes.size)
            },
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("phototools_rail_status"),
        )
        if (bookmarks.isNotEmpty()) {
            ThemedFlowActionRow(horizontalSpacing = 6.dp) {
                for (bookmark in bookmarks) {
                    val orderIdx = selectedIds.indexOf(bookmark.id)
                    val isSelected = orderIdx >= 0
                    ThemedChip(
                        selected = isSelected,
                        enabled = isSelected || selectedKeyframes.size < CameraRail.MAX_KEYFRAMES,
                        onClick = {
                            selectedIds = if (isSelected) {
                                selectedIds.filterNot { it == bookmark.id }
                            } else {
                                (selectedIds + bookmark.id).take(CameraRail.MAX_KEYFRAMES)
                            }
                        },
                        label = {
                            Text(if (isSelected) "${orderIdx + 1}. ${bookmark.name}" else bookmark.name)
                        },
                        modifier = Modifier.testTag("phototools_rail_keyframe_${bookmark.id}"),
                    )
                }
            }
        }
        ThemedLabeledSlider(
            label = stringResource(R.string.phototools_camera_rail_duration),
            value = durationSeconds,
            onValueChange = { durationSeconds = it },
            valueRange = CameraRail.MIN_DURATION_SECONDS..60f,
            unit = SliderValueUnit.INTEGER,
            sliderModifier = Modifier.testTag("phototools_rail_duration_slider"),
        )
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (easing in CameraRailEasing.entries) {
                ThemedChip(
                    selected = selectedEasing == easing,
                    onClick = { selectedEasing = easing },
                    label = { Text(stringResource(easing.labelRes())) },
                    modifier = Modifier.testTag("phototools_rail_easing_${easing.name.lowercase()}"),
                )
            }
        }
        val draftRailName = stringResource(
            R.string.phototools_camera_rail_default_name,
            savedRails.size + 1,
            durationSeconds.roundToInt(),
        )
        fun buildDraftRail(recordOnPlay: Boolean): CameraRail = CameraRail(
            id = UUID.randomUUID().toString(),
            name = draftRailName,
            keyframes = selectedKeyframes,
            durationSeconds = durationSeconds,
            easing = selectedEasing,
            recordOnPlay = recordOnPlay,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (railPlaybackState.isPlaying) {
                ThemedHudChip(
                    label = stringResource(R.string.phototools_camera_rail_stop),
                    icon = Icons.Filled.Stop,
                    checked = true,
                    accent = cs.error,
                    onClick = onStopRail,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("phototools_rail_stop"),
                )
            } else {
                ThemedHudChip(
                    label = stringResource(R.string.phototools_camera_rail_preview),
                    icon = Icons.Filled.PlayArrow,
                    enabled = canRunDraft,
                    onClick = { if (canRunDraft) onPreviewRail(buildDraftRail(recordOnPlay = false)) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("phototools_rail_preview"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.phototools_camera_rail_record),
                    icon = Icons.Filled.Videocam,
                    enabled = canRunDraft && videoRecordingSupported && !videoRecordingBusy,
                    accent = cs.primary,
                    onClick = { if (canRunDraft) onRecordRail(buildDraftRail(recordOnPlay = true)) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("phototools_rail_record"),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.phototools_camera_rail_save),
                icon = Icons.Filled.Save,
                enabled = canRunDraft,
                onClick = {
                    if (canRunDraft) {
                        onSaveRail(buildDraftRail(recordOnPlay = false))
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_rail_save"),
            )
            ThemedHudChip(
                label = stringResource(R.string.phototools_camera_rail_clear),
                icon = Icons.Filled.RestartAlt,
                enabled = selectedIds.isNotEmpty(),
                onClick = { selectedIds = emptyList() },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("phototools_rail_clear"),
            )
        }
        if (savedRails.isNotEmpty()) {
            for (rail in savedRails) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedHudChip(
                        label = rail.name,
                        icon = Icons.Filled.PlayArrow,
                        onClick = { onPreviewRail(rail) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("phototools_saved_rail_${rail.id}"),
                    )
                    ThemedEntityIconButton(
                        actionLabel = stringResource(R.string.phototools_camera_rail_delete),
                        entityName = rail.name,
                        icon = Icons.Filled.Delete,
                        iconSize = 18.dp,
                        onClick = { onDeleteRail(rail.id) },
                        modifier = Modifier.testTag("phototools_delete_rail_${rail.id}"),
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

@Composable
private fun PhototoolsCaptureModeSection(
    host: ViewerHost,
    deviceTier: DeviceTier,
    captureMode: PhototoolsCaptureMode,
    capturing: Boolean,
    onSelectCaptureMode: (PhototoolsCaptureMode) -> Unit,
    allowedSnapshotFormats: List<SnapshotFormat>,
    effectiveSnapshotFormat: SnapshotFormat,
    onSelectFormat: (SnapshotFormat) -> Unit,
    allowedSnapshotResolutions: List<SnapshotResolution>,
    effectiveSnapshotResolution: SnapshotResolution,
    onSelectResolution: (SnapshotResolution) -> Unit,
    compositionGuideMode: CompositionGuideMode,
    onSelectCompositionGuideMode: (CompositionGuideMode) -> Unit,
    showAspectFrameMask: Boolean,
    onToggleAspectFrameMask: (Boolean) -> Unit,
    customSnapshotSize: CustomSnapshotSize,
    onCustomSnapshotSizeChange: (CustomSnapshotSize) -> Unit,
    videoRecordingSupported: Boolean,
    videoRecordingState: VideoRecordingSnapshot,
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>?,
    allowedVideoResolutions: List<VideoResolution>,
    effectiveVideoResolution: VideoResolution,
    onSelectVideoResolution: (VideoResolution) -> Unit,
    selectedVideoAudioMode: VideoAudioMode,
    onSelectVideoAudioMode: (VideoAudioMode) -> Unit,
    selectedReplayWindowSeconds: Int,
    onSelectReplayWindowSeconds: (Int) -> Unit,
    onShareVideoClip: (SavedVideoClip) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val recordingOrBusy = rememberVideoRecordingBusyState(
        videoRecordingState = videoRecordingState,
        videoRecordingStateFlow = videoRecordingStateFlow,
        includeReplayArmed = false,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedChip(
            selected = captureMode == PhototoolsCaptureMode.PHOTO,
            enabled = !recordingOrBusy,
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
        ThemedChip(
            selected = captureMode == PhototoolsCaptureMode.LENS,
            enabled = !capturing && !recordingOrBusy,
            onClick = { onSelectCaptureMode(PhototoolsCaptureMode.LENS) },
            label = { Text(stringResource(R.string.phototools_mode_lens)) },
            modifier = Modifier.testTag("phototools_mode_lens"),
        )
    }
    when (captureMode) {
        PhototoolsCaptureMode.PHOTO -> {
            PhototoolsSnapshotFormatAndResolutionRow(
                allowedSnapshotFormats = allowedSnapshotFormats,
                effectiveSnapshotFormat = effectiveSnapshotFormat,
                onSelectFormat = onSelectFormat,
                allowedSnapshotResolutions = allowedSnapshotResolutions,
                effectiveSnapshotResolution = effectiveSnapshotResolution,
                onSelectResolution = onSelectResolution,
            )
            if (effectiveSnapshotResolution == SnapshotResolution.CUSTOM) {
                CustomSnapshotDimensionsRow(
                    customSize = customSnapshotSize,
                    deviceTier = deviceTier,
                    enabled = !capturing,
                    onCustomSizeChange = onCustomSnapshotSizeChange,
                    testTagPrefix = "phototools",
                    host = host,
                )
            }
            PhototoolsCompositionGuidesRow(
                guideMode = compositionGuideMode,
                onSelectGuideMode = onSelectCompositionGuideMode,
                showAspectFrameMask = showAspectFrameMask,
                onToggleAspectFrameMask = onToggleAspectFrameMask,
            )
        }

        PhototoolsCaptureMode.LENS -> {
            Text(
                text = stringResource(R.string.phototools_lens_caption),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("phototools_lens_caption"),
            )
        }

        PhototoolsCaptureMode.VIDEO -> {
            PhototoolsVideoSettingsSection(
                videoRecordingSupported = videoRecordingSupported,
                videoRecordingState = videoRecordingState,
                videoRecordingStateFlow = videoRecordingStateFlow,
                allowedVideoResolutions = allowedVideoResolutions,
                effectiveVideoResolution = effectiveVideoResolution,
                onSelectVideoResolution = onSelectVideoResolution,
                selectedVideoAudioMode = selectedVideoAudioMode,
                onSelectVideoAudioMode = onSelectVideoAudioMode,
                selectedReplayWindowSeconds = selectedReplayWindowSeconds,
                onSelectReplayWindowSeconds = onSelectReplayWindowSeconds,
                onShareVideoClip = onShareVideoClip,
            )
        }
    }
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

/** Localized chip label for a studio light placement preset. */
private fun studioLightPlacementLabelRes(placement: StudioLightPlacement): Int = when (placement) {
    StudioLightPlacement.KEY -> R.string.world_phototools_studio_light_placement_key
    StudioLightPlacement.FILL -> R.string.world_phototools_studio_light_placement_fill
    StudioLightPlacement.FRONT -> R.string.world_phototools_studio_light_placement_front
    StudioLightPlacement.OVERHEAD -> R.string.world_phototools_studio_light_placement_overhead
}

private fun dofFocusModeLabelRes(mode: DofFocusMode): Int = when (mode) {
    DofFocusMode.AUTO -> R.string.world_phototools_dof_mode_auto
    DofFocusMode.LOCKED -> R.string.world_phototools_dof_mode_locked
    DofFocusMode.MANUAL -> R.string.world_phototools_dof_mode_manual
}

@Composable
private fun PhototoolsDofControls(
    cinematicLook: CinematicLookSettings,
    liveDofFocusDistanceMeters: Float?,
    liveDofFocusDistanceMetersFlow: StateFlow<Float>?,
    enabled: Boolean,
    onUpdateLook: (CinematicLookSettings) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val effectiveLiveDofFocusDistanceMeters = if (
        cinematicLook.dofFocusMode == DofFocusMode.AUTO &&
        liveDofFocusDistanceMetersFlow != null
    ) {
        liveDofFocusDistanceMetersFlow.collectAsState().value
    } else {
        liveDofFocusDistanceMeters
    }
    val resolvedDisplayDistance = when (cinematicLook.dofFocusMode) {
        DofFocusMode.AUTO -> (effectiveLiveDofFocusDistanceMeters ?: cinematicLook.dofFocusDistanceMeters)
            .coerceIn(CinematicLook.MIN_DOF_FOCUS_DISTANCE_METERS, CinematicLook.MAX_DOF_FOCUS_DISTANCE_METERS)

        DofFocusMode.LOCKED, DofFocusMode.MANUAL ->
            cinematicLook.dofFocusDistanceMeters
                .coerceIn(CinematicLook.MIN_DOF_FOCUS_DISTANCE_METERS, CinematicLook.MAX_DOF_FOCUS_DISTANCE_METERS)
    }

    ThemedSurface(
        role = ThemedSurfaceRole.TILE,
        shape = look.segShape,
        containerColor = look.segInactiveContainer,
        border = look.cardBorder ?: BorderStroke(look.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phototools_dof_mode_selector"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (mode in DofFocusMode.entries) {
                val selected = cinematicLook.dofFocusMode == mode
                ThemedSurface(
                    role = ThemedSurfaceRole.TILE,
                    shape = look.segShape,
                    containerColor = if (selected) look.segActiveContainer else look.segInactiveContainer,
                    useDefaultBorder = false,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(look.segShape)
                        .audioSelectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = {
                                val next = when (mode) {
                                    DofFocusMode.AUTO -> cinematicLook.copy(dofFocusMode = DofFocusMode.AUTO)

                                    DofFocusMode.LOCKED -> cinematicLook.copy(
                                        dofFocusMode = DofFocusMode.LOCKED,
                                        dofFocusDistanceMeters = resolvedDisplayDistance,
                                    )

                                    DofFocusMode.MANUAL -> cinematicLook.copy(
                                        dofFocusMode = DofFocusMode.MANUAL,
                                        dofFocusDistanceMeters = resolvedDisplayDistance,
                                    )
                                }
                                onUpdateLook(next)
                            },
                        )
                        .testTag("phototools_dof_mode_${mode.name.lowercase()}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(
                            text = stringResource(dofFocusModeLabelRes(mode)),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) look.segActiveContent else look.segInactiveContent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    val isLocked = cinematicLook.dofFocusMode == DofFocusMode.LOCKED
    val statusLabelRes = when (cinematicLook.dofFocusMode) {
        DofFocusMode.AUTO -> R.string.world_phototools_dof_target_distance
        DofFocusMode.LOCKED -> R.string.world_phototools_dof_locked_focus
        DofFocusMode.MANUAL -> R.string.world_phototools_focus_distance_label
    }
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        shape = look.cardShape,
        containerColor = cs.surfaceContainer,
        border = look.cardBorder ?: BorderStroke(look.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("phototools_dof_status_row"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(statusLabelRes),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("phototools_dof_status_label"),
            )
            Text(
                text = stringResource(R.string.world_phototools_dof_distance_meters, resolvedDisplayDistance),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                modifier = Modifier.testTag("phototools_dof_distance_readout"),
            )
            val lockStateDescription = stringResource(
                if (isLocked) {
                    R.string.world_phototools_dof_mode_locked
                } else {
                    R.string.world_phototools_dof_mode_auto
                },
            )
            ThemedButton(
                onClick = {
                    val next = if (isLocked) {
                        cinematicLook.copy(dofFocusMode = DofFocusMode.AUTO)
                    } else {
                        cinematicLook.copy(
                            dofFocusMode = DofFocusMode.LOCKED,
                            dofFocusDistanceMeters = resolvedDisplayDistance,
                        )
                    }
                    onUpdateLook(next)
                },
                enabled = enabled,
                variant = if (isLocked) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { stateDescription = lockStateDescription }
                    .testTag("phototools_dof_lock_toggle"),
            ) {
                Icon(
                    imageVector = if (isLocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (isLocked) {
                            R.string.world_phototools_dof_unlock_focus
                        } else {
                            R.string.world_phototools_dof_lock_focus
                        },
                    ),
                    maxLines = 1,
                )
            }
        }
    }

    if (cinematicLook.dofFocusMode == DofFocusMode.MANUAL) {
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_focus_distance_label),
            value = cinematicLook.dofFocusDistanceMeters.coerceIn(0.8f, 40f),
            onValueChange = { onUpdateLook(cinematicLook.copy(dofFocusDistanceMeters = it)) },
            valueRange = 0.8f..40f,
            enabled = enabled,
            unit = SliderValueUnit.METERS,
            sliderModifier = Modifier.testTag("phototools_dof_focus"),
        )
    }

    val fStopUnitTemplate = stringResource(R.string.world_phototools_unit_fstop)
    ThemedLabeledSlider(
        label = stringResource(R.string.world_phototools_aperture_label),
        value = cinematicLook.dofApertureFStop,
        onValueChange = { onUpdateLook(cinematicLook.copy(dofApertureFStop = it)) },
        valueRange = 1.4f..11f,
        enabled = enabled,
        valueFormatter = { v -> LocaleFormatters.formatDecimal(v, decimals = 1, template = fStopUnitTemplate) },
        sliderModifier = Modifier.testTag("phototools_dof_aperture"),
    )
}

/**
 * The thermal-cap notice shows only while the studio light is on and the
 * renderer reports it is actually reducing the requested intensity; a
 * stale cap signal after the light is switched off must not surface.
 */
internal fun shouldShowStudioLightThermalCapNotice(
    studioLightEnabled: Boolean,
    thermalCapActive: Boolean,
): Boolean = studioLightEnabled && thermalCapActive

@Composable
private fun PhototoolsSnapshotFormatAndResolutionRow(
    allowedSnapshotFormats: List<SnapshotFormat>,
    effectiveSnapshotFormat: SnapshotFormat,
    onSelectFormat: (SnapshotFormat) -> Unit,
    allowedSnapshotResolutions: List<SnapshotResolution>,
    effectiveSnapshotResolution: SnapshotResolution,
    onSelectResolution: (SnapshotResolution) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            allowedSnapshotFormats.forEach { fmt ->
                ThemedChip(
                    selected = effectiveSnapshotFormat == fmt,
                    onClick = { onSelectFormat(fmt) },
                    label = { Text(stringResource(fmt.labelRes)) },
                    modifier = Modifier.testTag("phototools_fmt_${fmt.name.lowercase()}"),
                )
            }
        }
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            allowedSnapshotResolutions.forEach { res ->
                ThemedChip(
                    selected = effectiveSnapshotResolution == res,
                    onClick = { onSelectResolution(res) },
                    label = { Text(stringResource(res.labelRes)) },
                    modifier = Modifier.testTag("phototools_res_${res.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun PhototoolsCompositionGuidesRow(
    guideMode: CompositionGuideMode,
    onSelectGuideMode: (CompositionGuideMode) -> Unit,
    showAspectFrameMask: Boolean,
    onToggleAspectFrameMask: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.phototools_guides_label),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        ThemedFlowActionRow(
            horizontalSpacing = 6.dp,
        ) {
            CompositionGuideMode.entries.forEach { mode ->
                ThemedChip(
                    selected = guideMode == mode,
                    onClick = { onSelectGuideMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.testTag("phototools_guide_${mode.name.lowercase()}"),
                )
            }
            ThemedChip(
                selected = showAspectFrameMask,
                onClick = { onToggleAspectFrameMask(!showAspectFrameMask) },
                label = { Text(stringResource(R.string.phototools_frame_mask_label)) },
                leadingIcon = if (showAspectFrameMask) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.testTag("phototools_frame_mask_chip"),
            )
        }
    }
}

@Composable
internal fun CustomSnapshotDimensionsRow(
    customSize: CustomSnapshotSize,
    deviceTier: DeviceTier,
    enabled: Boolean,
    onCustomSizeChange: (CustomSnapshotSize) -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
    host: ViewerHost? = null,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val clamped = remember(customSize, deviceTier) {
        SnapshotCapture.clampCustomSizeForTier(customSize, deviceTier)
    }
    var widthText by remember(clamped.width) { mutableStateOf(clamped.width.toString()) }
    var heightText by remember(clamped.height) { mutableStateOf(clamped.height.toString()) }

    fun commitWidthText() {
        val parsed = widthText.toIntOrNull()
        if (parsed == null) {
            widthText = clamped.width.toString()
            return
        }
        val next = SnapshotCapture.constrainCustomDimension(
            current = clamped,
            editedWidth = parsed,
            deviceTier = deviceTier,
        )
        widthText = next.width.toString()
        heightText = next.height.toString()
        if (next != clamped) {
            onCustomSizeChange(next)
        }
    }

    fun commitHeightText() {
        val parsed = heightText.toIntOrNull()
        if (parsed == null) {
            heightText = clamped.height.toString()
            return
        }
        val next = SnapshotCapture.constrainCustomDimension(
            current = clamped,
            editedHeight = parsed,
            deviceTier = deviceTier,
        )
        widthText = next.width.toString()
        heightText = next.height.toString()
        if (next != clamped) {
            onCustomSizeChange(next)
        }
    }

    val fieldModifierBase = if (host != null) {
        Modifier.worldTextInputFocus(host.worldInput)
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_custom_dimensions_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedTextField(
            value = widthText,
            onValueChange = { raw ->
                val digits = raw.filter(Char::isDigit).take(4)
                widthText = digits
                val parsed = digits.toIntOrNull()
                if (parsed != null && (parsed >= SnapshotCapture.MIN_CUSTOM_DIMENSION_PX || parsed == 0)) {
                    val next = SnapshotCapture.constrainCustomDimension(
                        current = clamped,
                        editedWidth = parsed,
                        deviceTier = deviceTier,
                    )
                    if (next != clamped) {
                        onCustomSizeChange(next)
                    }
                    if (parsed > SnapshotCapture.maxCustomDimensionForTier(deviceTier) || parsed == 0) {
                        widthText = next.width.toString()
                    }
                }
            },
            modifier = Modifier
                .weight(1f)
                .then(fieldModifierBase)
                .onFocusChanged { if (!it.isFocused) commitWidthText() }
                .testTag("${testTagPrefix}_custom_width"),
            enabled = enabled,
            label = { Text(stringResource(R.string.snapshot_custom_width_label)) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { commitWidthText() }),
            singleLine = true,
        )

        val lockCd = stringResource(
            if (clamped.lockAspectRatio) {
                R.string.snapshot_custom_unlock_aspect_cd
            } else {
                R.string.snapshot_custom_lock_aspect_cd
            },
        )
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            shape = look.chipShape,
            containerColor = if (clamped.lockAspectRatio) {
                cs.primaryContainer.copy(alpha = 0.20f)
            } else {
                cs.surfaceContainerLow
            },
            border = BorderStroke(
                width = look.controlBorderWidth,
                color = if (clamped.lockAspectRatio) cs.primaryContainer else cs.outlineVariant.copy(alpha = 0.65f),
            ),
            modifier = Modifier.size(48.dp),
        ) {
            ThemedIconButton(
                onClick = {
                    onCustomSizeChange(clamped.copy(lockAspectRatio = !clamped.lockAspectRatio))
                },
                enabled = enabled,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { stateDescription = lockCd }
                    .testTag("${testTagPrefix}_custom_lock_aspect"),
            ) {
                Icon(
                    imageVector = if (clamped.lockAspectRatio) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = lockCd,
                    tint = if (clamped.lockAspectRatio) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        ThemedTextField(
            value = heightText,
            onValueChange = { raw ->
                val digits = raw.filter(Char::isDigit).take(4)
                heightText = digits
                val parsed = digits.toIntOrNull()
                if (parsed != null && (parsed >= SnapshotCapture.MIN_CUSTOM_DIMENSION_PX || parsed == 0)) {
                    val next = SnapshotCapture.constrainCustomDimension(
                        current = clamped,
                        editedHeight = parsed,
                        deviceTier = deviceTier,
                    )
                    if (next != clamped) {
                        onCustomSizeChange(next)
                    }
                    if (parsed > SnapshotCapture.maxCustomDimensionForTier(deviceTier) || parsed == 0) {
                        heightText = next.height.toString()
                    }
                }
            },
            modifier = Modifier
                .weight(1f)
                .then(fieldModifierBase)
                .onFocusChanged { if (!it.isFocused) commitHeightText() }
                .testTag("${testTagPrefix}_custom_height"),
            enabled = enabled,
            label = { Text(stringResource(R.string.snapshot_custom_height_label)) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { commitHeightText() }),
            singleLine = true,
        )

        val swapCd = stringResource(R.string.snapshot_custom_swap_orientation_cd)
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            shape = look.chipShape,
            containerColor = cs.surfaceContainerLow,
            border = BorderStroke(look.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.size(48.dp),
        ) {
            ThemedIconButton(
                onClick = {
                    val swapped = SnapshotCapture.swapCustomOrientation(clamped, deviceTier)
                    widthText = swapped.width.toString()
                    heightText = swapped.height.toString()
                    onCustomSizeChange(swapped)
                },
                enabled = enabled,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("${testTagPrefix}_custom_swap_orientation"),
            ) {
                Icon(
                    imageVector = Icons.Filled.SwapHoriz,
                    contentDescription = swapCd,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun PhototoolsLensVignetteControls(
    cinematicLook: CinematicLookSettings,
    offscreenPostEnabled: Boolean,
    onUpdateCinematicLook: (CinematicLookSettings) -> Unit,
) {
    ThemedSwitchRow(
        title = stringResource(R.string.world_phototools_vignette_title),
        summary = stringResource(R.string.world_phototools_vignette_summary),
        checked = cinematicLook.vignetteEnabled,
        enabled = offscreenPostEnabled,
        onCheckedChange = { onUpdateCinematicLook(cinematicLook.copy(vignetteEnabled = it)) },
        modifier = Modifier.testTag("phototools_vignette_switch"),
    )
    if (cinematicLook.vignetteEnabled) {
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_vignette_midpoint),
            value = cinematicLook.vignetteMidPoint,
            onValueChange = { onUpdateCinematicLook(cinematicLook.copy(vignetteMidPoint = it)) },
            valueRange = 0.0f..1.0f,
            enabled = offscreenPostEnabled,
            unit = SliderValueUnit.PERCENT,
            sliderModifier = Modifier.testTag("phototools_vignette_midpoint"),
        )
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_vignette_roundness),
            value = cinematicLook.vignetteRoundness,
            onValueChange = { onUpdateCinematicLook(cinematicLook.copy(vignetteRoundness = it)) },
            valueRange = 0.0f..1.0f,
            enabled = offscreenPostEnabled,
            unit = SliderValueUnit.PERCENT,
            sliderModifier = Modifier.testTag("phototools_vignette_roundness"),
        )
        ThemedLabeledSlider(
            label = stringResource(R.string.world_phototools_vignette_feather),
            value = cinematicLook.vignetteFeather,
            onValueChange = { onUpdateCinematicLook(cinematicLook.copy(vignetteFeather = it)) },
            valueRange = 0.05f..1.0f,
            enabled = offscreenPostEnabled,
            unit = SliderValueUnit.PERCENT,
            sliderModifier = Modifier.testTag("phototools_vignette_feather"),
        )
    }
}
