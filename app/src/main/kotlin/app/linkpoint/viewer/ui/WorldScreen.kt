package app.linkpoint.viewer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ControlCamera
import androidx.compose.material.icons.filled.EventSeat
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyOff
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.filled.KeyboardDoubleArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PanoramaPhotosphere
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.diagnostics.NetworkTelemetry
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.TextureStreamerTelemetry
import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraLookPreferences
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRail
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GriefGuardState
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.core.scene.VideoRecordingPolicy
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.viewer.GriefPanicShieldState
import app.linkpoint.viewer.McpRuntimeStatus
import app.linkpoint.viewer.PictureInPicturePolicy
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.input.InputAxesState
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.lens.VisualLensSessionTarget
import app.linkpoint.viewer.resolveActiveDisplayRotation
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleAutoDismissEffect
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AudioMuteHudChip
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.MasterAudioMuteButton
import app.linkpoint.viewer.ui.components.PredictiveBackPreviewState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDockedSheetSurface
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSheetDragHandle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.predictiveBackSheetPreview
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberPredictiveBackPreviewState
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.resolveHudFloatingButtonBorderColor
import app.linkpoint.viewer.ui.lens.VisualLensHost
import app.linkpoint.viewer.ui.poser.LiveFaceHudChip
import app.linkpoint.viewer.ui.poser.LiveFacePuppeteerState
import app.linkpoint.viewer.ui.poser.rememberWorldLiveFacePuppeteerBinding
import app.linkpoint.viewer.world.CameraPassthroughLens
import app.linkpoint.viewer.world.CameraPassthroughPolicy
import app.linkpoint.viewer.world.CameraPassthroughState
import app.linkpoint.viewer.world.CameraPassthroughUnavailableReason
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.CustomSnapshotSize
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.GyroCameraController
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.Materials
import app.linkpoint.viewer.world.MobileMaterialCompiler
import app.linkpoint.viewer.world.NativeGraphicsLoader
import app.linkpoint.viewer.world.PointerCapturePolicy
import app.linkpoint.viewer.world.PreparedMaterialPayload
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.RenderFallbackReason
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotMetadata
import app.linkpoint.viewer.world.SnapshotResolution
import app.linkpoint.viewer.world.StagedMaterialPreloader
import app.linkpoint.viewer.world.VideoAudioMode
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import app.linkpoint.viewer.world.VideoResolution
import app.linkpoint.viewer.world.VideoStopReason
import app.linkpoint.viewer.world.ViewportVideoMediaStore
import app.linkpoint.viewer.world.VulkanAutoSelectionReason
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderer
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.shared.CubemapCaptureCoordinator
import app.linkpoint.viewer.world.shared.GizmoCoordFrame
import app.linkpoint.viewer.world.shared.GizmoHandleId
import app.linkpoint.viewer.world.shared.GizmoMode
import app.linkpoint.viewer.world.shared.ViewportGizmoCallbacks
import app.linkpoint.viewer.world.shared.ViewportGizmoConfig
import app.linkpoint.viewer.world.shared.ViewportGizmoKind
import app.linkpoint.viewer.world.shared.captureCubemapFaces
import app.linkpoint.viewer.xr.GyroViewfinderState
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import app.linkpoint.viewer.xr.OpenXrSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val SHARED_RENDER_PROBE_TIMEOUT_MS: Long = 350L

/**
 * Awaits [ViewerHost.renderBackendProbeJob] on [Dispatchers.Default] up to [timeoutMs] so
 * [WorldScreen] reuses the shared GLES/Vulkan/EGL probe result (and any runtime `DeviceTier`
 * reclassification) without running duplicate GPU probes or blocking the main thread.
 */
internal suspend fun awaitSharedRenderBackendProbe(
    probeJob: Job?,
    statusProvider: () -> RenderBackendStatus,
    timeoutMs: Long = SHARED_RENDER_PROBE_TIMEOUT_MS,
): Triple<Int, Int, VulkanCapabilityInfo> = withContext(Dispatchers.Default) {
    if (probeJob != null && !probeJob.isCompleted) {
        val _ = withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) {
            probeJob.join()
        }
    }
    val sharedStatus = statusProvider()
    Triple(
        sharedStatus.detectedGlesMajor,
        sharedStatus.detectedGlesMinor,
        sharedStatus.vulkanCapability,
    )
}

internal enum class WorldToolPresentationMode {
    NONE,
    DOCKED_VIEWPORT,
    MODAL_SHEET,
}

internal enum class ActiveWorldTool(val presentationMode: WorldToolPresentationMode) {
    NONE(WorldToolPresentationMode.NONE),
    TOOLS_MENU(WorldToolPresentationMode.MODAL_SHEET),
    QUICK_PREFS(WorldToolPresentationMode.DOCKED_VIEWPORT),
    AO(WorldToolPresentationMode.DOCKED_VIEWPORT),
    PHOTOTOOLS(WorldToolPresentationMode.DOCKED_VIEWPORT),
    EEP_EDITOR(WorldToolPresentationMode.DOCKED_VIEWPORT),
    POSER(WorldToolPresentationMode.DOCKED_VIEWPORT),
    PLACES(WorldToolPresentationMode.DOCKED_VIEWPORT),
    BODY_SHAPE(WorldToolPresentationMode.DOCKED_VIEWPORT),
    OUTFITS(WorldToolPresentationMode.DOCKED_VIEWPORT),
    VOICE_MIXER(WorldToolPresentationMode.MODAL_SHEET),
    RLVA_AUDIT(WorldToolPresentationMode.MODAL_SHEET),
    LOVENSE_CONTROL(WorldToolPresentationMode.MODAL_SHEET),
    AVATAR_HEALTH(WorldToolPresentationMode.MODAL_SHEET),
    GRIEF_GUARD_TRAY(WorldToolPresentationMode.MODAL_SHEET),
    ANIMATION_EXPLORER(WorldToolPresentationMode.DOCKED_VIEWPORT),
    BUILD_STUDIO(WorldToolPresentationMode.DOCKED_VIEWPORT),
    SCRIPT_DEBUG(WorldToolPresentationMode.DOCKED_VIEWPORT),
}

internal fun isDockedViewportPanelOpen(
    activeTool: ActiveWorldTool,
    camControlsExpanded: Boolean,
): Boolean = activeTool.presentationMode == WorldToolPresentationMode.DOCKED_VIEWPORT ||
    camControlsExpanded

@Composable
internal fun WorldZenToggleButton(
    zenMode: Boolean,
    onToggleZen: () -> Unit,
    modifier: Modifier = Modifier,
    hapticsEnabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val hostWindowView = LocalView.current
    val performUiAudio = rememberUiAudioPerformer()
    val borderColor = resolveHudFloatingButtonBorderColor(
        active = zenMode,
        accent = cs.primary,
        navChrome = look.navChrome,
        colorScheme = cs,
    )
    ThemedFilledTonalIconButton(
        onClick = {
            val nextZen = !zenMode
            LinkpointHaptics.performToggle(hostWindowView, nextZen, hapticsEnabled)
            LinkpointUiAudio.performToggle(performUiAudio, nextZen)
            onToggleZen()
        },
        shape = look.buttonShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = cs.surface.copy(alpha = 0.94f),
            contentColor = cs.onSurface,
        ),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .border(1.5.dp, borderColor, look.buttonShape),
        playInteractionSound = false,
    ) {
        Icon(
            imageVector = if (zenMode) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
            contentDescription = if (zenMode) {
                stringResource(R.string.world_zen_mode_exit_cd)
            } else {
                stringResource(R.string.world_zen_mode_enter_cd)
            },
        )
    }
}

@Composable
internal fun RenderFallbackReason.formatLocalized(): String = when (this) {
    is RenderFallbackReason.GlesVersionTooLow ->
        stringResource(R.string.render_fallback_gles_too_low, major, minor)

    is RenderFallbackReason.FilamentInitFailed ->
        stringResource(R.string.render_fallback_filament_init_failed, detail)

    is RenderFallbackReason.VulkanUnsupported ->
        if (major > 0) {
            stringResource(R.string.render_fallback_vulkan_unsupported, major, minor)
        } else {
            stringResource(R.string.render_fallback_vulkan_unavailable)
        }

    is RenderFallbackReason.VulkanInitFailed ->
        stringResource(R.string.render_fallback_vulkan_init_failed, detail)
}

@Composable
internal fun VulkanAutoSelectionReason.formatLocalized(): String = when (this) {
    is VulkanAutoSelectionReason.VulkanUnsupported ->
        if (major > 0) {
            stringResource(R.string.render_auto_reason_vulkan_unsupported, major, minor)
        } else {
            stringResource(R.string.render_auto_reason_vulkan_unavailable)
        }

    is VulkanAutoSelectionReason.SdkTooOld ->
        stringResource(R.string.render_auto_reason_sdk_too_old, minSdkInt, sdkInt)

    is VulkanAutoSelectionReason.DriverDenylisted ->
        if (driverLabel.isNotBlank()) {
            stringResource(R.string.render_auto_reason_driver_denylisted, driverLabel)
        } else {
            stringResource(R.string.render_auto_reason_driver_denylisted_unknown)
        }

    VulkanAutoSelectionReason.GpuRendererUnverified ->
        stringResource(R.string.render_auto_reason_gpu_unverified)

    VulkanAutoSelectionReason.RuntimeCrashLatched ->
        stringResource(R.string.render_auto_reason_runtime_crash_latched)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorldScreen(
    host: ViewerHost,
    isActive: Boolean = true,
    zenMode: Boolean = false,
    onToggleZen: () -> Unit = {},
    onFocusChat: () -> Unit = {},
    onOpenGraphicsSettings: () -> Unit = {},
    onOpenMoreDestination: (String) -> Unit = {},
    onOpenWorldMap: () -> Unit = {},
    isSplitCockpitDocked: Boolean = false,
    onOpenDockedPane: ((SplitCockpitPane) -> Unit)? = null,
    onFirstViewportFrameReady: () -> Unit = {},
) {
    val ctx = LocalContext.current.applicationContext
    val focusManager = LocalFocusManager.current
    val hostWindowView = LocalView.current
    val scope = rememberCoroutineScope()
    val audioSettings by host.audioSettings.collectAsState()
    val renderEngineBackend by host.renderEngineBackend.collectAsState()
    val filamentGraphicsApi by host.filamentGraphicsApi.collectAsState()
    val renderEngineRetryNonce by host.renderEngineRetryNonce.collectAsState()
    val renderBackendStatus by host.renderBackendStatus.collectAsState()
    val engineHolder = remember { arrayOfNulls<WorldRenderEngine>(1) }
    val composedRendererHolder = remember { arrayOfNulls<WorldRenderEngine>(1) }
    var engineSelection by remember { mutableStateOf<Pair<WorldRenderEngine, RenderBackendStatus>?>(null) }
    val isActiveFlow = remember { MutableStateFlow(isActive) }
    SideEffect {
        isActiveFlow.value = isActive
    }

    LaunchedEffect(renderEngineBackend, filamentGraphicsApi, renderEngineRetryNonce) {
        var glesMajor = 3
        var glesMinor = 0
        var vulkanCapability = VulkanCapabilityInfo()
        var needsCorePreload = false
        var preFlightTargetApi = FilamentBackendApi.OPENGL_ES.toMaterialTargetApi()

        fun createSelection(
            requestedBackend: RenderEngineBackend,
            corePayloads: Map<String, PreparedMaterialPayload>?,
        ): Pair<WorldRenderEngine, RenderBackendStatus> {
            val previous = engineHolder[0]
            return RenderBackendProbe.createEngineWithFallback(
                requested = requestedBackend,
                context = ctx,
                session = host.session,
                meshes = host.meshes,
                textureFetcher = host.textures,
                sculpts = host.sculpts,
                materialFetcher = host.materials,
                legacyMaterialFetcher = host.legacyMaterials,
                animFetcher = host.animations,
                predictivePreloader = host.predictivePreloader,
                sharedResourcePool = host.sharedRenderPool,
                preloadedCorePayloads = corePayloads,
                deferOptionalMaterials = corePayloads != null,
                filamentApiPreference = filamentGraphicsApi,
                memoryBudgetProfile = host.memoryBudgetProfile,
                deviceTier = host.deviceTier,
                detectedGlesMajor = glesMajor,
                detectedGlesMinor = glesMinor,
                detectedVulkanCapability = vulkanCapability,
                audioPcmTapProvider = host.worldAudioPcmTapProvider,
                multiHudState = host.multiHudState,
                onHudStateMutated = host::onMultiHudStateMutated,
            ).also { (engine, _) ->
                engine.onSpatialPoseUpdated = { eye, center, avatarPos ->
                    host.soundController.updateCameraPose(eye, center, avatarPos)
                    host.session.updateCameraPose(eye, center)
                }
                val initialHudLayout = host.hudOverlayLayoutSettings.value
                engine.setGlobalHudLayout(
                    globalScale = initialHudLayout.globalScale,
                    paddingH = initialHudLayout.horizontalPadding,
                    paddingTop = initialHudLayout.topPadding,
                    paddingBottom = initialHudLayout.bottomPadding,
                )
                syncCameraRigForCreatedEngine(
                    cameraRig = engine.cameraRig,
                    previousCameraRig = previous?.cameraRig,
                    sessionBodyYawRadians = host.session.bodyYawRadians,
                )
                if (previous != null && previous !== engine) {
                    engine.hudEditLayoutMode = previous.hudEditLayoutMode
                    engine.renderDebugFilter = previous.renderDebugFilter
                }
                engineHolder[0] = engine
            }
        }

        val _ = StagedMaterialPreloader.coordinateRenderAttempt<Pair<WorldRenderEngine, RenderBackendStatus>>(
            shouldTrack = renderEngineBackend == RenderEngineBackend.FILAMENT,
            isActive = isActiveFlow,
            beginAttempt = {
                // Synchronous crash-recovery marker: if native engine creation,
                // optional material staging, SwapChain creation, or the first
                // Filament frame kills the process, next launch auto-reverts to
                // Lumiya GLES instead of crash-looping on the persisted Filament
                // preference.
                host.beginRenderAttempt()
            },
            completeAttempt = { host.completeRenderAttempt() },
            shouldPreloadCore = { needsCorePreload },
            resolveOptionalNames = {
                RenderTierPolicy.forTier(host.deviceTier)
                    .filterOptionalMaterialNames(Materials.OPTIONAL_MATERIAL_NAMES)
            },
            prepareAttempt = {
                if (renderEngineBackend == RenderEngineBackend.FILAMENT) {
                    NativeGraphicsLoader.ensureInitialized(host.bugReporter)
                }
                val (major, minor, capability) = awaitSharedRenderBackendProbe(
                    probeJob = host.renderBackendProbeJob,
                    statusProvider = { host.renderBackendStatus.value },
                )
                glesMajor = major
                glesMinor = minor
                vulkanCapability = capability
                val preFlight = RenderBackendProbe.evaluatePreFlight(
                    requested = renderEngineBackend,
                    glesMajor = glesMajor,
                    glesMinor = glesMinor,
                    filamentApiPreference = filamentGraphicsApi,
                    vulkanCapability = vulkanCapability,
                    vulkanRuntimeFallbackActive = RenderBackendProbe.isVulkanAutoFallbackActive(
                        host.prefs.vulkanAutoFallbackFingerprint,
                    ),
                )
                needsCorePreload = preFlight.activeBackend == RenderEngineBackend.FILAMENT
                preFlightTargetApi = preFlight.activeFilamentApi.toMaterialTargetApi()
            },
            preloadCore = {
                MobileMaterialCompiler.prepareCoreMaterialPayloads(
                    ctx,
                    names = Materials.selectCoreStartupMaterialNames(host.deviceTier),
                    targetApi = preFlightTargetApi,
                )
            },
            createEngine = { corePayloads -> createSelection(renderEngineBackend, corePayloads) },
            requiresFirstFrame = { (engine, _) -> engine is WorldRenderer },
            attachFirstFrameListener = { (engine, _), onRendered ->
                (engine as? WorldRenderer)?.onFirstFrameRendered = {
                    onRendered()
                    onFirstViewportFrameReady()
                }
            },
            onEngineReady = { selection ->
                engineSelection = selection
            },
            prepareOptional = { name ->
                val activeTargetApi = (engineHolder[0] as? WorldRenderer)?.activeFilamentApi?.toMaterialTargetApi()
                    ?: preFlightTargetApi
                MobileMaterialCompiler.prepareOptionalMaterialPayload(ctx, name, targetApi = activeTargetApi)
            },
            attachOptional = { (engine, _), name, payload ->
                (engine as? WorldRenderer)?.attachOptionalMaterial(name, payload) == true
            },
            warmOptionalVariant = { (engine, _), name ->
                val _ = (engine as? WorldRenderer)?.warmOptionalMaterialVariant(name)
            },
            cancelPendingWarmups = { (engine, _) ->
                (engine as? WorldRenderer)?.cancelPendingMaterialWarmups()
            },
            onOptionalFailure = { name, error ->
                Log.w("WorldScreen", "Optional material '$name' failed to stage; continuing without it", error)
            },
            onInitFailureFallback = if (renderEngineBackend == RenderEngineBackend.FILAMENT) {
                { t ->
                    // Core material preload or engine wiring failed outside the guarded
                    // WorldRenderer constructor. Never crash from a settings tap: fall
                    // back to the Lumiya GLES engine with the standard fallback notice.
                    Log.e("WorldScreen", "Staged renderer init failed; falling back to OpenGL ES", t)
                    val (engine, _) = createSelection(RenderEngineBackend.OPENGL_ES, null)
                    val fallbackSelection = engine to RenderBackendProbe.buildInitFailureFallback(
                        requested = renderEngineBackend,
                        glesMajor = glesMajor,
                        glesMinor = glesMinor,
                        error = t,
                        filamentApiPreference = filamentGraphicsApi,
                        vulkanCapability = vulkanCapability,
                    )
                    engineSelection = fallbackSelection
                    fallbackSelection
                }
            } else {
                null
            },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            val latest = engineHolder[0]
            if (latest != null && latest !== composedRendererHolder[0]) {
                latest.destroy()
            }
            engineHolder[0] = null
            composedRendererHolder[0] = null
        }
    }

    val selection = engineSelection
    if (selection == null) {
        Box(Modifier.fillMaxSize())
        return
    }
    val renderer: WorldRenderEngine = selection.first
    val initialBackendStatus = selection.second
    composedRendererHolder[0] = renderer
    LaunchedEffect(renderer, initialBackendStatus) {
        host.updateRenderBackendStatus(initialBackendStatus)
    }
    WorldScreenActiveContent(
        host = host,
        selection = selection,
        engineHolder = engineHolder,
        composedRendererHolder = composedRendererHolder,
        ctx = ctx,
        focusManager = focusManager,
        hostWindowView = hostWindowView,
        scope = scope,
        isActiveFlow = isActiveFlow,
        audioSettings = audioSettings,
        renderEngineBackend = renderEngineBackend,
        filamentGraphicsApi = filamentGraphicsApi,
        renderBackendStatus = renderBackendStatus,
        isActive = isActive,
        zenMode = zenMode,
        onToggleZen = onToggleZen,
        onFocusChat = onFocusChat,
        onOpenGraphicsSettings = onOpenGraphicsSettings,
        onOpenMoreDestination = onOpenMoreDestination,
        onOpenWorldMap = onOpenWorldMap,
        isSplitCockpitDocked = isSplitCockpitDocked,
        onOpenDockedPane = onOpenDockedPane,
        onFirstViewportFrameReady = onFirstViewportFrameReady,
    )
}

private data class WorldHudLayoutMetrics(
    val maxWidth: Dp,
    val maxHeight: Dp,
    val isCompactPhone: Boolean,
    val isNarrowActionStack: Boolean,
    val isCompactMinimap: Boolean,
    val isCompactChatBar: Boolean,
    val viewportMaxHeight: Dp,
    val joystickDiameter: Dp,
    val bottomSlots: WorldHudBottomSlots,
    val pick: PickHit?,
    val banner: Pair<PickHit, String>?,
    val extraHudPadH: Dp,
    val extraHudPadTop: Dp,
    val extraHudPadBottom: Dp,
    val dockedViewportHostActive: Boolean,
    val dockedHostLayout: DockedToolHostLayout,
    val dockedTrailingDrawerActive: Boolean,
    val trailingDrawerClearance: Dp,
    val topStartAvailableWidth: Dp,
    val chatBarVisible: Boolean,
    val hudBottomClearance: Dp,
    val anyBottomSheetExpanded: Boolean,
)

private class WorldScreenState(
    val host: ViewerHost,
    val renderer: WorldRenderEngine,
    val selection: Pair<WorldRenderEngine, RenderBackendStatus>,
    val engineHolder: Array<WorldRenderEngine?>,
    val composedRendererHolder: Array<WorldRenderEngine?>,
    val ctx: Context,
    val focusManager: FocusManager,
    val hostWindowView: View,
    val scope: CoroutineScope,
    val isActiveFlow: MutableStateFlow<Boolean>,
    val xrManager: OpenXrSessionManager,
    val gyroViewfinder: HandheldGyroViewfinderController,
    val gyroController: GyroCameraController,
    val decoupledYawState: DecoupledYawAccumulator,
    val dragAndStylusState: WorldDragAndStylusState,
    val worldBackPreviewState: PredictiveBackPreviewState,
    selectedSnapshotFormatState: MutableState<SnapshotFormat>,
    selectedSnapshotResolutionState: MutableState<SnapshotResolution>,
    compositionGuideModeState: MutableState<CompositionGuideMode>,
    showAspectFrameMaskState: MutableState<Boolean>,
    customSnapshotSizeState: MutableState<CustomSnapshotSize>,
    phototoolsCaptureModeState: MutableState<PhototoolsCaptureMode>,
    selectedVideoResolutionState: MutableState<VideoResolution>,
    selectedVideoAudioModeState: MutableState<VideoAudioMode>,
    selectedReplayWindowSecondsState: MutableIntState,
    dockedDetentState: MutableState<DockedViewportDetent>,
    lastNonPeekDetentState: MutableState<DockedViewportDetent>,
    initialIsActive: Boolean,
    initialLifecycleResumed: Boolean,
) {
    var isActive by mutableStateOf(initialIsActive)
    var zenMode by mutableStateOf(false)
    var onToggleZen: () -> Unit = {}
    var onFocusChat: () -> Unit = {}
    var onOpenGraphicsSettings: () -> Unit = {}
    var onOpenMoreDestination: (String) -> Unit = {}
    var onOpenWorldMap: () -> Unit = {}
    var isSplitCockpitDocked by mutableStateOf(false)
    var onOpenDockedPane: ((SplitCockpitPane) -> Unit)? = null
    var onFirstViewportFrameReady: () -> Unit = {}
    var audioSettings by mutableStateOf(host.audioSettings.value)
    var renderEngineBackend by mutableStateOf(host.renderEngineBackend.value)
    var filamentGraphicsApi by mutableStateOf(host.filamentGraphicsApi.value)
    var renderBackendStatus by mutableStateOf(host.renderBackendStatus.value)
    var density: Density = Density(1f)
    lateinit var inputModeManager: InputModeManager
    lateinit var owner: LifecycleOwner
    lateinit var windowInfo: WindowInfo
    var worldSnackbarHost: SnackbarHostState? = null
    var performHaptic: (HapticEffect) -> Unit = {}
    var performUiAudio: (UiInteractionSound) -> Unit = {}
    var worldReducedMotion by mutableStateOf(false)
    var imeVisible by mutableStateOf(false)
    var currentSplitCockpitDocked by mutableStateOf(false)
    var currentOnOpenDockedPane: ((SplitCockpitPane) -> Unit)? = null
    var currentAnyOverlayOpen by mutableStateOf(false)
    var latestIsActive by mutableStateOf(initialIsActive)
    var latestIsInPip by mutableStateOf(false)
    var syncWorldRenderState: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> }

    val worldChatFocusRequester = FocusRequester()
    val activeDrawerFocusRequester = FocusRequester()
    val quickPrefsTriggerFocusRequester = FocusRequester()
    val toolsMenuTriggerFocusRequester = FocusRequester()
    val mcpKillChipFocusRequester = FocusRequester()
    val liveCaptionHeightPxState = mutableIntStateOf(0)
    val chatInputBarHeightPxState = mutableIntStateOf(0)
    val fwdInteraction = MutableInteractionSource()
    val backInteraction = MutableInteractionSource()
    val leftInteraction = MutableInteractionSource()
    val rightInteraction = MutableInteractionSource()
    val upInteraction = MutableInteractionSource()
    val downInteraction = MutableInteractionSource()
    val zoomInInteraction = MutableInteractionSource()
    val zoomOutInteraction = MutableInteractionSource()
    val pitchUpInteraction = MutableInteractionSource()
    val pitchDownInteraction = MutableInteractionSource()

    var fwdPressed by mutableStateOf(false)
    var backPressed by mutableStateOf(false)
    var leftPressed by mutableStateOf(false)
    var rightPressed by mutableStateOf(false)
    var upPressed by mutableStateOf(false)
    var downPressed by mutableStateOf(false)
    var zoomInPressed by mutableStateOf(false)
    var zoomOutPressed by mutableStateOf(false)
    var pitchUpPressed by mutableStateOf(false)
    var pitchDownPressed by mutableStateOf(false)

    var selectedSnapshotFormat by selectedSnapshotFormatState
    var selectedSnapshotResolution by selectedSnapshotResolutionState
    var compositionGuideMode by compositionGuideModeState
    var showAspectFrameMask by showAspectFrameMaskState
    var customSnapshotSize by customSnapshotSizeState
    var phototoolsCaptureMode by phototoolsCaptureModeState
    var selectedVideoResolution by selectedVideoResolutionState
    var selectedVideoAudioMode by selectedVideoAudioModeState
    var selectedReplayWindowSeconds by selectedReplayWindowSecondsState
    var dockedDetent by dockedDetentState
    var lastNonPeekDetent by lastNonPeekDetentState

    var surfaceViewRef by mutableStateOf<WorldSurfaceView?>(null)
    var composeHudFocused by mutableStateOf(false)
    var surfaceHasViewFocus by mutableStateOf(true)
    var theaterCockpitTab by mutableStateOf(TouchCockpitTab.TRACKPAD)
    var stereoHeadTrackingPaused by mutableStateOf(false)
    var touchFirePressed by mutableStateOf(false)
    var selectedPick by mutableStateOf<PickHit?>(null)
    var selectedPickPresentation by mutableStateOf(WorldPickPresentation.ACTION_SHEET)
    var radialProfileTarget by mutableStateOf<Pair<UUID, String>?>(null)
    var sharedMediaTarget by mutableStateOf<SharedMediaTarget?>(null)
    var visualLensTarget by mutableStateOf<VisualLensSessionTarget?>(null)
    var quickBuyTarget by mutableStateOf<PickHit?>(null)
    var buildStudioTarget by mutableStateOf<Pair<PickHit?, BuildStudioTab>?>(null)
    var selectedScriptDebugObjectId by mutableStateOf<UUID?>(null)
    var buildMultiSelectMode by mutableStateOf(false)
    var buildMultiSelectedIds by mutableStateOf<List<Long>>(emptyList())
    var buildEditLinkedMode by mutableStateOf(false)
    var gizmoMode by mutableStateOf(GizmoMode.TRANSLATE)
    var gizmoCoordFrame by mutableStateOf(GizmoCoordFrame.WORLD)
    var gizmoSnapEnabled by mutableStateOf(false)
    var poserSelectedGroup by mutableStateOf(PoseBoneGroup.HEAD_SPINE)
    var poserSelectedBone by mutableStateOf(PoseBoneGroup.HEAD_SPINE.joints.first().boneName)
    val buildBatchPositionHistory = BuildBatchPositionHistory()
    var buildExternalTransformSyncRevision by mutableIntStateOf(0)
    var quickTouchBanner by mutableStateOf<Pair<PickHit, String>?>(null)
    var activeTool by mutableStateOf(ActiveWorldTool.NONE)
    var previousActiveTool by mutableStateOf(ActiveWorldTool.NONE)
    var placesDestinationsExpanded by mutableStateOf(false)
    var wasActiveForPlaces by mutableStateOf(initialIsActive)
    var savedCustomSnap by mutableStateOf(host.savedCustomCameraSnap())
    var capturingPhoto by mutableStateOf(false)
    var capturing360 by mutableStateOf(false)
    var captureStatus by mutableStateOf<String?>(null)
    var showSnapshotPreview by mutableStateOf(false)
    var snapshotPreviewBitmap by mutableStateOf<Bitmap?>(null)
    var snapshotPreviewMotionClip by mutableStateOf<app.linkpoint.viewer.world.ReplayMicroVideoClip?>(null)
    var snapshotPreviewIs360 by mutableStateOf(false)
    var snapshotPreviewStudioBackdrop by mutableStateOf(StudioBackdropMode.WORLD)
    var hideHudBeforeSnapshotCapture by mutableStateOf(false)
    var retakingSnapshotPreview by mutableStateOf(false)
    var freezeFrameEnabled by mutableStateOf(false)
    var lastRegionIdentity by mutableStateOf<Pair<UUID?, Long>?>(host.session.region.value?.let { it.regionId to it.handle })
    var hudMenuOpen by mutableStateOf(false)
    var hudEditLayoutMode by mutableStateOf(false)
    var hudPanExpanded by mutableStateOf(false)
    var hudScalePercent by mutableIntStateOf((renderer.hudScaleFactor * 100f).roundToInt())
    var detachedSessionHuds by mutableStateOf<List<HudOption>>(emptyList())
    var touchJoystickState by mutableStateOf(TouchJoystickState.NEUTRAL)
    var lastToolTriggerFocus by mutableStateOf<FocusRequester?>(null)
    var prevActiveTool by mutableStateOf(ActiveWorldTool.NONE)
    var camControlsExpanded by mutableStateOf(false)
    var prevCamControlsExpanded by mutableStateOf(false)
    var dockedDragDeltaPx by mutableFloatStateOf(0f)
    var isDockedDragging by mutableStateOf(false)
    var movementPadRevealed by mutableStateOf(false)
    var diagnosticPickMode by mutableStateOf(false)
    var chatMiniFeedExpanded by mutableStateOf(false)
    var topHudHeightPx by mutableIntStateOf(0)
    var topEndHudWidthPx by mutableIntStateOf(0)
    var topBannerHeightPx by mutableIntStateOf(0)
    var movementPadWidthPx by mutableIntStateOf(0)
    var movementPadHeightPx by mutableIntStateOf(0)
    var actionClusterWidthPx by mutableIntStateOf(0)
    var actionClusterHeightPx by mutableIntStateOf(0)
    var hudTouchRestoreNonce by mutableIntStateOf(0)
    var wasImeVisible by mutableStateOf(false)
    var stepFwd by mutableIntStateOf(0)
    var stepStrafe by mutableIntStateOf(0)
    var stepTurn by mutableIntStateOf(0)
    var stepUp by mutableIntStateOf(0)
    var fwdStepJob by mutableStateOf<Job?>(null)
    var strafeStepJob by mutableStateOf<Job?>(null)
    var turnStepJob by mutableStateOf<Job?>(null)
    var upStepJob by mutableStateOf<Job?>(null)
    var isLifecycleResumed by mutableStateOf(initialLifecycleResumed)
    var wornHuds by mutableStateOf(renderer.wornHuds)
    var displayedHud by mutableStateOf(renderer.displayedHudId)
    var visibleHudIds by mutableStateOf(renderer.visibleHudIds)

    var deviceTier by mutableStateOf(host.deviceTierState.value)
    var privacyShield by mutableStateOf(host.privacyShieldState.value)
    var griefPanicShield by mutableStateOf(host.griefPanicShieldState.value)
    var griefGuardState by mutableStateOf(host.griefGuardState.value)
    var effectiveShowHoverText by mutableStateOf(true)
    var avatarPoseState by mutableStateOf(host.avatarPoseState.value)
    var cinematicLook by mutableStateOf(host.cinematicLook.value)
    var severeThermalActive by mutableStateOf(host.displayPowerMonitor.telemetry.value.powerState.isSevereThermal)
    var passthroughLens by mutableStateOf(CameraPassthroughLens.REAR)
    var passthroughPermissionGranted by mutableStateOf(
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
    var passthroughPermissionDenied by mutableStateOf(false)
    var passthroughCameraError by mutableStateOf<String?>(null)
    var passthroughNoticeOverride by mutableStateOf<String?>(null)
    var passthroughPreviewViewRef by mutableStateOf<PreviewView?>(null)
    var requestCameraPassthroughPermission: () -> Unit = {}
    var liveFaceState by mutableStateOf(LiveFacePuppeteerState())
    var onToggleLiveFace: () -> Unit = {}
    var miniMapState by mutableStateOf(host.miniMapState.value)
    var autoPilotState by mutableStateOf(host.session.autoPilot.value)
    var mcpStatus by mutableStateOf(host.mcpStatus.value)
    var mcpPendingApprovals by mutableStateOf(host.mcpPendingApprovals.value)
    var mcpKillSwitchEngaged by mutableStateOf(host.mcpKillSwitchEngaged.value)
    var vramBudgetMb by mutableIntStateOf(host.vramBudgetMb.value)
    var stereoEnabled by mutableStateOf(host.stereoPreviewEnabled.value)
    var batterySaver by mutableStateOf(host.batterySaverEnabled.value)
    var isInPip by mutableStateOf(host.isInPictureInPictureMode.value)
    var externalPresentationState by mutableStateOf(host.externalPresentationState.value)
    var keepWorldInBackground by mutableStateOf(host.keepWorldSceneInBackground.value)
    var developerMode by mutableStateOf(host.developerModeEnabled.value)
    var perfMonitorEnabled by mutableStateOf(host.performanceMonitorEnabled.value)
    var showRenderStats by mutableStateOf(host.showRenderStats.value)
    var showLagMeter by mutableStateOf(host.showLagMeter.value)
    var simTelemetry by mutableStateOf(host.session.simTelemetry.value)
    var mouselookSelfVisibility by mutableStateOf(host.mouselookSelfVisibility.value)
    var hapticsEnabled by mutableStateOf(host.hapticFeedbackEnabled.value)
    var doubleTapLandAction by mutableStateOf(host.doubleTapLandAction.value)
    var activeBeacon by mutableStateOf(host.activeBeacon.value)
    var renderDebugFilter by mutableStateOf(host.renderDebugFilter.value)
    var isSeated by mutableStateOf(host.session.isSeated.value)
    var isGroundSitting by mutableStateOf(host.session.isGroundSitting.value)
    var scriptControls by mutableStateOf(host.session.scriptControls.value)
    var isFlying by mutableStateOf(host.session.isFlying.value)
    var alwaysRun by mutableStateOf(host.session.alwaysRun.value)
    var parcelAllowsFly by mutableStateOf(host.session.parcelAllowsFly.value)
    var quickTouch by mutableStateOf(host.quickTouchEnabled.value)
    var rlvaEnabled by mutableStateOf(host.rlvaEnabled.value)
    var rlvaRestrictions by mutableStateOf(host.session.rlvaRestrictions.value)
    var allowAvatarNames by mutableStateOf(true)
    var effectiveShowAvatarNameplates by mutableStateOf(true)
    var rlvaCanAlwaysRun by mutableStateOf(true)
    var rlvaCanFly by mutableStateOf(true)
    var rlvaCanSitGround by mutableStateOf(true)
    var rlvaCanUnsit by mutableStateOf(true)
    var rlvaCanShowHud by mutableStateOf(true)
    var rlvaVisionSphere by mutableStateOf(host.session.rlvaVisionSphere.value)
    var lovenseConfig by mutableStateOf(host.lovenseConfig.value)
    var lovenseStatus by mutableStateOf(host.lovenseStatus.value)
    var pendingTeleportPrompt by mutableStateOf(host.pendingTeleportPrompt.value)
    var pendingChatCommandPrompt by mutableStateOf(host.pendingChatCommandPrompt.value)
    var pendingRoutineTrigger by mutableStateOf(host.pendingRoutineTrigger.value)
    var groupInspectorState by mutableStateOf(host.groupInspectorState.value)
    var parcelInspectorState by mutableStateOf(host.parcelInspectorState.value)
    var activeTeleport by mutableStateOf(host.session.teleportSession.value)
    var activeError by mutableStateOf(host.errorRecoveryManager.activeError.value)
    var inputConfig by mutableStateOf(host.worldInput.config.value)
    var placesDrawerOpen by mutableStateOf(host.placesDrawerOpen.value)
    var worldSubView by mutableStateOf("cam")
    var mcpWorldToolReq by mutableStateOf(host.pendingWorldToolNavigation.value)
    var pendingBuildStudioEdit by mutableStateOf(host.pendingBuildStudioEdit.value)
    var camMode by mutableStateOf(renderer.cameraRig.modeFlow.value)
    var camFocusTarget by mutableStateOf(renderer.cameraRig.focusTargetFlow.value)
    var sitCamera by mutableStateOf(host.session.sitCamera.value)
    var followCam by mutableStateOf(host.session.followCam.value)
    var cameraConstraintPlane by mutableStateOf(host.session.cameraConstraintPlane.value)
    var disableCameraConstraints by mutableStateOf(host.disableCameraConstraints.value)
    var studioLightThermalCapActive by mutableStateOf(renderer.studioLightThermalCapActive.value)
    var connectionState by mutableStateOf(host.session.state.value)
    var currentRegion by mutableStateOf(host.session.region.value)
    var recentTeleports by mutableStateOf(host.recentTeleportLocations.value)
    var hudOverlayLayout by mutableStateOf(host.hudOverlayLayoutSettings.value)
    var localHoverHeight by mutableFloatStateOf(host.localHoverHeight.value)
    var movementControlStyle by mutableStateOf(host.movementControlStyle.value)
    var joystickHorizontalMode by mutableStateOf(host.joystickHorizontalMode.value)
    var thumbstickPlacement by mutableStateOf(host.thumbstickPlacement.value)
    var savedCameraBookmarks by mutableStateOf(host.cameraBookmarks.value)
    var doNotDisturb by mutableStateOf(host.session.doNotDisturb.value)
    var aoRuntime by mutableStateOf(host.aoRuntime.value)
    var pendingOpenEepEditor by mutableStateOf(host.pendingOpenEepEditor.value)
    var windowHasFocus by mutableStateOf(host.worldInput.windowHasFocus.value)
    var pointerCaptured by mutableStateOf(host.worldInput.pointerCaptured.value)
    var textInputFocused by mutableStateOf(host.worldInput.textInputFocusedState.value)
    var gyroViewfinderState by mutableStateOf(gyroViewfinder.state.value)
    var handheldGyroEnabled by mutableStateOf(host.handheldGyroEnabled.value)
    var layout by mutableStateOf(host.activeLayoutPack.value)

    val isCameraDecoupled: Boolean get() = camMode.isDecoupled
    val isConnected: Boolean get() = connectionState == ConnectionState.CONNECTED
    val regionIdentity: Pair<UUID?, Long>? get() = currentRegion?.let { it.regionId to it.handle }
    val hudTopClearance: Dp get() = computeHudTopClearance(
        measuredTopHudHeight = with(density) { topHudHeightPx.toDp() },
    )
    val topStartEndPadding: Dp get() = computeHudTopStartEndPadding(
        measuredTopEndWidth = with(density) { topEndHudWidthPx.toDp() },
    )
    val anyOverlayOpen: Boolean get() = selectedPick != null ||
        radialProfileTarget != null ||
        sharedMediaTarget != null ||
        visualLensTarget != null ||
        quickBuyTarget != null ||
        activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET ||
        hudMenuOpen ||
        hudEditLayoutMode ||
        chatMiniFeedExpanded ||
        showSnapshotPreview ||
        capturing360 ||
        pendingTeleportPrompt != null ||
        pendingChatCommandPrompt != null ||
        pendingRoutineTrigger != null ||
        groupInspectorState != null ||
        parcelInspectorState != null ||
        activeTeleport != null ||
        activeError != null
    val worldInputOverlaySuppressed: Boolean get() = resolveWorldInputOverlaySuppressed(
        anyOverlayOpen = anyOverlayOpen,
        theaterCockpitActive = theaterCockpitActive,
        theaterCockpitTab = theaterCockpitTab,
    )
    val viewportHoldsFocus: Boolean get() = resolveViewportHoldsFocus(
        theaterCockpitActive = theaterCockpitActive,
        theaterCockpitTab = theaterCockpitTab,
        composeHudFocused = composeHudFocused,
        surfaceHasViewFocus = surfaceHasViewFocus,
        anyOverlayOpen = anyOverlayOpen,
        textInputFocused = textInputFocused,
        imeVisible = imeVisible,
    )
    val dockedPanelOpen: Boolean get() = isDockedViewportPanelOpen(activeTool, camControlsExpanded)
    val isWorldResumed: Boolean get() = isActive && isLifecycleResumed
    val isWorldInputActive: Boolean get() = shouldDispatchWorldInput(
        isWorldResumed = isWorldResumed,
        isWindowFocused = windowInfo.isWindowFocused,
    )
    val hasCameraHardware: Boolean
        get() = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    val cameraPassthroughState: CameraPassthroughState
        get() = CameraPassthroughPolicy.resolveState(
            backdrop = cinematicLook.studioBackdrop,
            rendererSupportsPassthrough = renderer.supportsCameraPassthrough,
            hasCameraHardware = hasCameraHardware,
            hasCameraPermission = passthroughPermissionGranted,
            permissionDenied = passthroughPermissionDenied,
            isWorldResumed = isWorldResumed,
            isSevereThermal = severeThermalActive,
            isInPip = isInPip,
            externalDisplayOnlyMode = hidePrimarySurfaceForExternal,
            lens = passthroughLens,
        )
    val cameraPassthroughNotice: String?
        get() = passthroughCameraError
            ?: passthroughNoticeOverride
            ?: when (cameraPassthroughState.unavailableReason) {
                CameraPassthroughUnavailableReason.UNSUPPORTED_BACKEND ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_backend)

                CameraPassthroughUnavailableReason.NO_CAMERA_HARDWARE ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_no_camera)

                CameraPassthroughUnavailableReason.PERMISSION_DENIED ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_permission)

                CameraPassthroughUnavailableReason.THERMAL_THROTTLED ->
                    ctx.getString(R.string.world_phototools_passthrough_paused_thermal)

                CameraPassthroughUnavailableReason.NONE -> null
            }

    fun selectStudioBackdrop(backdrop: StudioBackdropMode) {
        passthroughCameraError = null
        passthroughNoticeOverride = null
        if (!backdrop.isTransparentPassthrough) {
            passthroughPermissionDenied = false
            host.updateCinematicLook(cinematicLook.copy(studioBackdrop = backdrop))
            return
        }
        if (!renderer.supportsCameraPassthrough) {
            passthroughNoticeOverride = ctx.getString(R.string.world_phototools_passthrough_unavailable_backend)
            performHaptic(HapticEffect.REJECT)
            return
        }
        if (!hasCameraHardware) {
            passthroughNoticeOverride = ctx.getString(R.string.world_phototools_passthrough_unavailable_no_camera)
            performHaptic(HapticEffect.REJECT)
            return
        }
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        passthroughPermissionGranted = granted
        if (!granted) {
            passthroughPermissionDenied = false
            requestCameraPassthroughPermission()
            return
        }
        host.updateCinematicLook(
            CameraPassthroughPolicy.resolveBackdropSelection(
                current = cinematicLook,
                backdrop = backdrop,
                hasExplicitObjectIsolation = renderDebugFilter.isolatedLocalId != null,
            ),
        )
    }

    fun toggleCameraPassthroughLens() {
        performHaptic(HapticEffect.CHIP_TAP)
        passthroughCameraError = null
        passthroughLens = passthroughLens.toggled()
    }

    fun recenterCameraPassthrough() {
        performHaptic(HapticEffect.CHIP_TAP)
        renderer.cameraRig.recenterPassthroughFraming()
        gyroViewfinder.recenter()
    }

    val phototoolsGyroViewfinderActive: Boolean get() = activeTool == ActiveWorldTool.PHOTOTOOLS &&
        gyroViewfinderState.enabled
    val shouldTrackHandheldGyro: Boolean get() = isActive && handheldGyroEnabled && !stereoEnabled &&
        !phototoolsGyroViewfinderActive &&
        !cameraPassthroughState.active &&
        !isInPip &&
        !capturing360
    val theaterCockpitActive: Boolean get() = isActive && !isInPip && externalPresentationState.isPresentingExternally
    val hidePrimarySurfaceForExternal: Boolean get() = theaterCockpitActive && externalPresentationState.externalSurfaceReady
    val showPrimarySurface: Boolean get() = isActive && !hidePrimarySurfaceForExternal

    fun selectBuildStudioObject(
        nextObj: SimObject,
        faceIndex: Int = -1,
        tab: BuildStudioTab? = null,
    ) {
        val prevLocalId = buildStudioTarget?.first?.obj?.localId
        if (prevLocalId != null && prevLocalId != nextObj.localId) {
            host.session.deselectObject(prevLocalId)
        }
        val liveObj = host.session.scene.get(nextObj.localId) ?: nextObj
        val worldPos = host.session.scene.worldTransform(liveObj)?.first ?: liveObj.position
        val nextHit = PickHit(
            obj = liveObj,
            distance = buildStudioTarget?.first?.distance ?: 0f,
            worldPoint = worldPos,
            localPoint = Vec3.ZERO,
            faceIndex = faceIndex,
            uv = Vec3.ZERO,
            isAvatar = false,
            fullId = liveObj.fullId,
        )
        buildStudioTarget = nextHit to (tab ?: buildStudioTarget?.second ?: BuildStudioTab.OBJECT)
        if (!buildMultiSelectMode) {
            buildMultiSelectedIds = listOf(liveObj.localId)
        }
        val _ = runConnectedSessionAction(host.session) {
            host.session.inspectObject(liveObj.localId)
        }
    }

    @JvmName("applyFreezeFrameEnabled")
    fun setFreezeFrameEnabled(enabled: Boolean) {
        freezeFrameEnabled = enabled
        renderer.freezeFrameEnabled = enabled
    }

    fun currentOverlayState(): WorldHudOverlayState = WorldHudOverlayState(
        activeTool = activeTool,
        hasSelectedPick = selectedPick != null,
        camControlsExpanded = camControlsExpanded,
        showHoverPopover = false,
        hudMenuOpen = hudMenuOpen,
        hudEditLayoutMode = hudEditLayoutMode,
        diagnosticPickMode = diagnosticPickMode,
        chatMiniFeedExpanded = chatMiniFeedExpanded,
    )

    fun applyOverlayState(next: WorldHudOverlayState, nextPick: PickHit? = selectedPick) {
        activeTool = next.activeTool
        selectedPick = if (next.hasSelectedPick) nextPick else null
        camControlsExpanded = next.camControlsExpanded
        hudMenuOpen = next.hudMenuOpen
        hudEditLayoutMode = next.hudEditLayoutMode
        diagnosticPickMode = next.diagnosticPickMode
        chatMiniFeedExpanded = next.chatMiniFeedExpanded
    }

    fun openTool(tool: ActiveWorldTool) {
        applyOverlayState(currentOverlayState().openTool(tool), nextPick = null)
    }

    fun toggleTool(tool: ActiveWorldTool) {
        applyOverlayState(currentOverlayState().toggleTool(tool), nextPick = null)
    }

    fun openPick(hit: PickHit, preferRadial: Boolean = host.radialPieMenuEnabled.value) {
        radialProfileTarget = null
        selectedPickPresentation = resolveWorldPickPresentation(preferRadial)
        applyOverlayState(currentOverlayState().openPick(), nextPick = hit)
    }

    fun setCameraControlsExpanded(expanded: Boolean) {
        applyOverlayState(currentOverlayState().setCameraControlsExpanded(expanded))
    }

    fun requestViewportFocus(clearComposeFocus: Boolean = false) {
        if (clearComposeFocus) {
            focusManager.clearFocus()
        }
        composeHudFocused = false
        surfaceHasViewFocus = true
        val sv = surfaceViewRef ?: return
        if (sv.isAttachedToWindow && sv.isVisible) {
            sv.requestFocus()
        }
        sv.post {
            if (sv.isAttachedToWindow && sv.isVisible && !composeHudFocused && !host.worldInput.textInputFocused) {
                sv.requestFocus()
            }
        }
    }

    fun haltWorldInputs() {
        fwdStepJob?.cancel()
        fwdStepJob = null
        strafeStepJob?.cancel()
        strafeStepJob = null
        turnStepJob?.cancel()
        turnStepJob = null
        upStepJob?.cancel()
        upStepJob = null
        stepFwd = 0
        stepStrafe = 0
        stepTurn = 0
        stepUp = 0
        touchFirePressed = false
        touchJoystickState = TouchJoystickState.NEUTRAL
        host.worldInput.clearHeld()
        host.session.haltMovement()
    }

    fun pulseForwardStep(dir: Int, durationMs: Long = STEP_NUDGE_MS) {
        fwdStepJob?.cancel()
        stepFwd = dir
        fwdStepJob = scope.launch {
            delay(durationMs)
            stepFwd = 0
        }
    }

    fun pulseStrafeStep(dir: Int, durationMs: Long = STEP_NUDGE_MS) {
        strafeStepJob?.cancel()
        stepStrafe = dir
        strafeStepJob = scope.launch {
            delay(durationMs)
            stepStrafe = 0
        }
    }

    fun pulseTurnStep(dir: Int, durationMs: Long = STEP_NUDGE_MS, orbitStepRad: Float = STEP_TURN_RAD) {
        if (orbitStepRad != 0f && !isLocalTurnBlocked(dir, host.session.scriptControls.value)) {
            if (renderer.cameraRig.mode.couplesAvatarHeading) {
                renderer.cameraRig.applyLocomotionTurn(deltaYaw = dir * orbitStepRad)
            } else {
                decoupledYawState.applyPulse(
                    deltaYaw = dir * orbitStepRad,
                    sessionBodyYaw = host.session.bodyYawRadians,
                )
            }
        }
        turnStepJob?.cancel()
        stepTurn = dir
        turnStepJob = scope.launch {
            delay(durationMs)
            stepTurn = 0
        }
    }

    fun pulseVerticalStep(dir: Int, durationMs: Long = STEP_NUDGE_MS) {
        upStepJob?.cancel()
        stepUp = dir
        upStepJob = scope.launch {
            delay(durationMs)
            stepUp = 0
        }
    }

    fun currentSnapshotMetadata(): SnapshotMetadata {
        val region = host.session.region.value
        val pos = host.session.agentPosition.value
        return SnapshotMetadata(
            regionName = region?.name,
            parcelName = host.session.parcel.value?.name,
            x = pos?.x?.roundToInt(),
            y = pos?.y?.roundToInt(),
            z = pos?.z?.roundToInt(),
            gridX = region?.gridX,
            gridY = region?.gridY,
            photographerName = host.session.selfName,
            includeLocation = true,
            includePhotographer = false,
        )
    }

    val armReplayBufferAction: () -> Unit = {
        performHaptic(HapticEffect.CHIP_TAP)
        val armed = renderer.armReplayBuffer(
            resolution = selectedVideoResolution,
            audioMode = selectedVideoAudioMode,
            windowSeconds = selectedReplayWindowSeconds,
        )
        if (!armed) {
            performHaptic(HapticEffect.REJECT)
        }
    }
    val disarmReplayBufferAction: () -> Unit = {
        performHaptic(HapticEffect.CHIP_TAP)
        renderer.disarmReplayBuffer(VideoStopReason.USER_STOPPED)
    }
    val saveReplayClipAction: () -> Unit = {
        performHaptic(HapticEffect.CHIP_TAP)
        val saved = renderer.saveReplayClip(metadata = currentSnapshotMetadata())
        if (!saved) {
            performHaptic(HapticEffect.REJECT)
        }
    }
    val previewCameraRailAction: (CameraRail) -> Unit = { rail ->
        performHaptic(HapticEffect.CHIP_TAP)
        val started = renderer.cameraRig.startCameraRail(rail = rail, recordingActive = false)
        if (!started) {
            performHaptic(HapticEffect.REJECT)
        }
    }
    val recordCameraRailAction: (CameraRail) -> Unit = { rail ->
        performHaptic(HapticEffect.CHIP_TAP)
        val startedRecording = renderer.startVideoRecording(
            resolution = selectedVideoResolution,
            metadata = currentSnapshotMetadata(),
            audioMode = selectedVideoAudioMode,
        )
        if (!startedRecording) {
            performHaptic(HapticEffect.REJECT)
        } else {
            val startedRail = renderer.cameraRig.startCameraRail(
                rail = rail,
                recordingActive = true,
                onCompleted = {
                    renderer.stopVideoRecording(VideoStopReason.USER_STOPPED)
                },
            )
            if (!startedRail) {
                renderer.stopVideoRecording(VideoStopReason.USER_STOPPED)
                performHaptic(HapticEffect.REJECT)
            }
        }
    }
    val stopCameraRailAction: () -> Unit = {
        performHaptic(HapticEffect.CHIP_TAP)
        renderer.cameraRig.cancelCameraRail()
        if (renderer.videoRecordingState.value.isRecording) {
            renderer.stopVideoRecording(VideoStopReason.USER_STOPPED)
        }
    }

    fun trigger2dSnapshot() {
        if (capturingPhoto) return
        val sv = surfaceViewRef ?: return
        val format = SnapshotCapture.clampFormatForDevice(selectedSnapshotFormat, deviceTier, batterySaver)
        val resolution = SnapshotCapture.clampResolutionForTier(selectedSnapshotResolution, deviceTier)
        val metadata = currentSnapshotMetadata()
        val preferredColorSpace = if (renderer.isDisplayP3OutputActive) {
            ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        } else {
            null
        }
        scope.launch {
            runPhototools2dSnapshot(
                format = format,
                resolution = resolution,
                saveSnapshot = { fmt, res ->
                    SnapshotCapture.save2dSnapshot(
                        context = ctx,
                        surfaceView = sv,
                        format = fmt,
                        resolution = res,
                        metadata = metadata,
                        deviceTier = deviceTier,
                        batterySaverEnabled = batterySaver,
                        preferredColorSpace = preferredColorSpace,
                        hdrLinearFrameProvider = if (
                            fmt == SnapshotFormat.ULTRA_HDR && renderer.isHdrSnapshotEligible(batterySaver)
                        ) {
                            { renderer.captureHdrLinearFrame() }
                        } else {
                            null
                        },
                        customSize = customSnapshotSize,
                        journalStore = host.snapshotJournalStore,
                        accountScope = host.activeAccountKey(),
                    )
                },
                onCapturingChanged = { capturingPhoto = it },
                onHaptic = performHaptic,
                onStatus = { captureStatus = it },
                statusCapturing = ctx.getString(R.string.phototools_status_capturing_2d),
                statusSaved = { saved -> ctx.getString(R.string.phototools_status_saved_2d, saved) },
                statusFailed = ctx.getString(R.string.phototools_status_snapshot_failed),
                onShutterSound = { host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false) },
            )
        }
    }

    fun triggerUploadSnapshotToSl() {
        if (capturingPhoto || retakingSnapshotPreview) return
        val sv = surfaceViewRef ?: return
        scope.launch {
            capturingPhoto = true
            val hudSnapshot = if (hideHudBeforeSnapshotCapture) {
                renderer.suppressAllHudsTemporarily().also {
                    displayedHud = null
                }
            } else {
                null
            }
            try {
                if (hideHudBeforeSnapshotCapture) {
                    delay(80)
                }
                val bmp = captureViewportSnapshotBitmap(
                    sv = sv,
                    renderer = renderer,
                    requestHdr = renderer.isHdrSnapshotEligible(batterySaver),
                    batterySaver = batterySaver,
                    passthroughCameraBackgroundProvider = if (cameraPassthroughState.active) {
                        { passthroughPreviewViewRef?.bitmap }
                    } else {
                        null
                    },
                )
                if (bmp != null) {
                    val currentVideoState = renderer.videoRecordingState.value
                    val motionClip = if (
                        currentVideoState.isReplayArmed &&
                        currentVideoState.replayBufferedBytes > 0L &&
                        SnapshotCapture.isMotionExportSupported(
                            is360Panorama = false,
                            deviceTier = host.deviceTierState.value,
                            batterySaverEnabled = batterySaver,
                            severeThermalActive = host.displayPowerMonitor.telemetry.value.powerState.isSevereThermal,
                        )
                    ) {
                        renderer.extractTrailingReplayMp4()
                    } else {
                        null
                    }
                    host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                    snapshotPreviewIs360 = false
                    snapshotPreviewStudioBackdrop = host.cinematicLook.value.studioBackdrop
                    snapshotPreviewMotionClip = motionClip
                    snapshotPreviewBitmap = bmp
                    showSnapshotPreview = true
                    activeTool = ActiveWorldTool.NONE
                } else {
                    performHaptic(HapticEffect.REJECT)
                    captureStatus = ctx.getString(R.string.phototools_status_snapshot_failed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                performHaptic(HapticEffect.REJECT)
                captureStatus = ctx.getString(R.string.phototools_status_snapshot_failed)
            } finally {
                if (hudSnapshot != null) {
                    renderer.restoreTemporaryHudSuppression(hudSnapshot)
                    displayedHud = renderer.displayedHudId
                }
                capturingPhoto = false
            }
        }
    }

    fun retakeSnapshotPreview() {
        if (capturingPhoto || retakingSnapshotPreview) return
        val sv = surfaceViewRef ?: return
        scope.launch {
            retakingSnapshotPreview = true
            val hudSnapshot = if (hideHudBeforeSnapshotCapture) {
                renderer.suppressAllHudsTemporarily().also {
                    displayedHud = null
                }
            } else {
                null
            }
            try {
                if (hideHudBeforeSnapshotCapture) {
                    delay(80)
                }
                val bmp = captureViewportSnapshotBitmap(
                    sv = sv,
                    renderer = renderer,
                    requestHdr = renderer.isHdrSnapshotEligible(batterySaver),
                    batterySaver = batterySaver,
                    passthroughCameraBackgroundProvider = if (cameraPassthroughState.active) {
                        { passthroughPreviewViewRef?.bitmap }
                    } else {
                        null
                    },
                )
                if (bmp != null) {
                    val currentVideoState = renderer.videoRecordingState.value
                    val motionClip = if (
                        currentVideoState.isReplayArmed &&
                        currentVideoState.replayBufferedBytes > 0L &&
                        SnapshotCapture.isMotionExportSupported(
                            is360Panorama = false,
                            deviceTier = host.deviceTierState.value,
                            batterySaverEnabled = batterySaver,
                            severeThermalActive = host.displayPowerMonitor.telemetry.value.powerState.isSevereThermal,
                        )
                    ) {
                        renderer.extractTrailingReplayMp4()
                    } else {
                        null
                    }
                    host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                    snapshotPreviewIs360 = false
                    snapshotPreviewStudioBackdrop = host.cinematicLook.value.studioBackdrop
                    snapshotPreviewMotionClip = motionClip
                    snapshotPreviewBitmap = bmp
                } else {
                    performHaptic(HapticEffect.REJECT)
                    captureStatus = ctx.getString(R.string.phototools_status_snapshot_failed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                performHaptic(HapticEffect.REJECT)
                captureStatus = ctx.getString(R.string.phototools_status_snapshot_failed)
            } finally {
                if (hudSnapshot != null) {
                    renderer.restoreTemporaryHudSuppression(hudSnapshot)
                    displayedHud = renderer.displayedHudId
                }
                retakingSnapshotPreview = false
            }
        }
    }

    fun trigger360Panorama() {
        if (capturingPhoto) return
        val sv = surfaceViewRef ?: return
        capturingPhoto = true
        capturing360 = true
        captureStatus = ctx.getString(R.string.world_snapshot_360_capturing)
        val metadata = currentSnapshotMetadata()
        scope.launch {
            try {
                val tierDefaults = DeviceTierDefaults.forTier(deviceTier)
                val faceSize = tierDefaults.panoramaFaceSizePx
                val outWidth = tierDefaults.panoramaOutputWidth
                val outHeight = tierDefaults.panoramaOutputHeight
                val origin = renderer.currentEyePosition()
                val captured = captureCubemapFaces(
                    renderer = renderer,
                    origin = origin,
                    perFaceTimeoutMs = CubemapCaptureCoordinator.DEFAULT_FACE_READY_TIMEOUT_MS,
                    scrimDelayMs = CubemapCaptureCoordinator.SCRIM_COMPOSE_DELAY_MS,
                    captureFace = {
                        SnapshotCapture.captureSurfaceBitmap(sv, targetWidth = faceSize, targetHeight = faceSize)
                    },
                    recycleFace = { bmp ->
                        if (!bmp.isRecycled) bmp.recycle()
                    },
                )
                if (captured != null && captured.size == 6) {
                    captureStatus = ctx.getString(R.string.world_snapshot_360_stitching)
                    val stitched = SnapshotCapture.stitch360PanoramaBitmap(
                        faces = captured.toTypedArray(),
                        outWidth = outWidth,
                        outHeight = outHeight,
                    )
                    if (stitched != null) {
                        val saved = SnapshotCapture.saveBitmapToDevice(
                            context = ctx,
                            bitmap = stitched,
                            format = SnapshotFormat.JPEG,
                            resolution = SnapshotResolution.NATIVE,
                            metadata = metadata,
                            includePostcardBadge = false,
                            is360Panorama = true,
                            journalStore = host.snapshotJournalStore,
                            accountScope = host.activeAccountKey(),
                        )
                        host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                        performHaptic(if (saved != null) HapticEffect.CONFIRM else HapticEffect.REJECT)
                        captureStatus = if (saved != null) {
                            ctx.getString(R.string.world_snapshot_360_saved, saved)
                        } else {
                            ctx.getString(R.string.world_snapshot_360_stitch_failed)
                        }
                        snapshotPreviewIs360 = true
                        snapshotPreviewStudioBackdrop = StudioBackdropMode.WORLD
                        snapshotPreviewMotionClip = null
                        snapshotPreviewBitmap = stitched
                        showSnapshotPreview = true
                        activeTool = ActiveWorldTool.NONE
                    } else {
                        performHaptic(HapticEffect.REJECT)
                        captureStatus = ctx.getString(R.string.world_snapshot_360_stitch_failed)
                    }
                } else {
                    performHaptic(HapticEffect.REJECT)
                    captureStatus = ctx.getString(R.string.world_snapshot_360_interrupted)
                }
            } finally {
                renderer.cubemapPoseOverride = null
                capturing360 = false
                capturingPhoto = false
            }
        }
    }
}

@Composable
private fun WorldScreenActiveContent(
    host: ViewerHost,
    selection: Pair<WorldRenderEngine, RenderBackendStatus>,
    engineHolder: Array<WorldRenderEngine?>,
    composedRendererHolder: Array<WorldRenderEngine?>,
    ctx: Context,
    focusManager: FocusManager,
    hostWindowView: View,
    scope: CoroutineScope,
    isActiveFlow: MutableStateFlow<Boolean>,
    audioSettings: AudioSettings,
    renderEngineBackend: RenderEngineBackend,
    filamentGraphicsApi: FilamentGraphicsApi,
    renderBackendStatus: RenderBackendStatus,
    isActive: Boolean,
    zenMode: Boolean,
    onToggleZen: () -> Unit,
    onFocusChat: () -> Unit,
    onOpenGraphicsSettings: () -> Unit,
    onOpenMoreDestination: (String) -> Unit,
    onOpenWorldMap: () -> Unit,
    isSplitCockpitDocked: Boolean,
    onOpenDockedPane: ((SplitCockpitPane) -> Unit)?,
    onFirstViewportFrameReady: () -> Unit,
) {
    val renderer = selection.first
    val initialDeviceTier by host.deviceTierState.collectAsState()
    val owner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val inputModeManager = LocalInputModeManager.current
    val worldSnackbarHost = LocalSnackbarHostState.current
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()
    val worldBackPreviewState = rememberPredictiveBackPreviewState()
    val worldReducedMotion = rememberReducedMotionEnabled()
    val dragAndStylusState = remember { WorldDragAndStylusState() }
    val decoupledYawState = remember(host.session) { DecoupledYawAccumulator(host.session.bodyYawRadians) }
    val xrManager = remember(ctx, hostWindowView) {
        OpenXrSessionManager(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
    val gyroViewfinder = remember(ctx, hostWindowView) {
        HandheldGyroViewfinderController(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
    val gyroController = remember(ctx, hostWindowView) {
        GyroCameraController(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
    val selectedSnapshotFormatState = rememberSaveable { mutableStateOf(SnapshotFormat.JPEG) }
    val selectedSnapshotResolutionState = rememberSaveable { mutableStateOf(SnapshotResolution.NATIVE) }
    val compositionGuideModeState = rememberSaveable { mutableStateOf(CompositionGuideMode.OFF) }
    val showAspectFrameMaskState = rememberSaveable { mutableStateOf(false) }
    val customSnapshotSizeState = rememberSaveable(stateSaver = customSnapshotSizeSaver) {
        mutableStateOf(CustomSnapshotSize())
    }
    val phototoolsCaptureModeState = rememberSaveable { mutableStateOf(PhototoolsCaptureMode.PHOTO) }
    val selectedVideoResolutionState = rememberSaveable {
        mutableStateOf(VideoResolution.defaultForTier(initialDeviceTier))
    }
    val selectedVideoAudioModeState = rememberSaveable { mutableStateOf(VideoAudioMode.WORLD_AUDIO) }
    val selectedReplayWindowSecondsState = rememberSaveable {
        mutableIntStateOf(VideoRecordingPolicy.DEFAULT_REPLAY_WINDOW_SECONDS)
    }
    val dockedDetentState = rememberSaveable { mutableStateOf(DockedViewportDetent.EXPANDED) }
    val lastNonPeekDetentState = rememberSaveable { mutableStateOf(DockedViewportDetent.EXPANDED) }

    val state = remember(renderer, host) {
        WorldScreenState(
            host = host,
            renderer = renderer,
            selection = selection,
            engineHolder = engineHolder,
            composedRendererHolder = composedRendererHolder,
            ctx = ctx,
            focusManager = focusManager,
            hostWindowView = hostWindowView,
            scope = scope,
            isActiveFlow = isActiveFlow,
            xrManager = xrManager,
            gyroViewfinder = gyroViewfinder,
            gyroController = gyroController,
            decoupledYawState = decoupledYawState,
            dragAndStylusState = dragAndStylusState,
            worldBackPreviewState = worldBackPreviewState,
            selectedSnapshotFormatState = selectedSnapshotFormatState,
            selectedSnapshotResolutionState = selectedSnapshotResolutionState,
            compositionGuideModeState = compositionGuideModeState,
            showAspectFrameMaskState = showAspectFrameMaskState,
            customSnapshotSizeState = customSnapshotSizeState,
            phototoolsCaptureModeState = phototoolsCaptureModeState,
            selectedVideoResolutionState = selectedVideoResolutionState,
            selectedVideoAudioModeState = selectedVideoAudioModeState,
            selectedReplayWindowSecondsState = selectedReplayWindowSecondsState,
            dockedDetentState = dockedDetentState,
            lastNonPeekDetentState = lastNonPeekDetentState,
            initialIsActive = isActive,
            initialLifecycleResumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
    }

    state.isActive = isActive
    state.zenMode = zenMode
    state.onToggleZen = onToggleZen
    state.onFocusChat = onFocusChat
    state.onOpenGraphicsSettings = onOpenGraphicsSettings
    state.onOpenMoreDestination = onOpenMoreDestination
    state.onOpenWorldMap = onOpenWorldMap
    state.isSplitCockpitDocked = isSplitCockpitDocked
    state.onOpenDockedPane = onOpenDockedPane
    state.onFirstViewportFrameReady = onFirstViewportFrameReady
    state.audioSettings = audioSettings
    state.renderEngineBackend = renderEngineBackend
    state.filamentGraphicsApi = filamentGraphicsApi
    state.renderBackendStatus = renderBackendStatus
    state.density = density
    state.inputModeManager = inputModeManager
    state.owner = owner
    state.windowInfo = windowInfo
    state.worldSnackbarHost = worldSnackbarHost
    state.performHaptic = performHaptic
    state.performUiAudio = performUiAudio
    state.worldReducedMotion = worldReducedMotion
    state.imeVisible = WindowInsets.ime.getBottom(density) > 0

    with(state) {
        SyncRendererSettingsAndFlows()
        SyncSessionAndControlFlows()
        WorldToolAndSessionEffects()
        WorldRendererPickEffects()
        WorldEngineLifecycleEffects()
        WorldInputHandlerEffects()
        WorldViewportAndOverlayHost()
    }
}

@Composable
private fun WorldScreenState.SyncRendererSettingsAndFlows() {
    // Synchronize graphics & power-user settings into the active WorldRenderEngine (including across swaps).
    val deviceTier by host.deviceTierState.collectAsState()
    LaunchedEffect(renderer, deviceTier) {
        renderer.updateDeviceTier(deviceTier)
        if (renderer is WorldRenderer) {
            val missing = renderer.missingMaterialsForTier(deviceTier)
            if (missing.isNotEmpty()) {
                val activeTargetApi = renderer.activeFilamentApi.toMaterialTargetApi()
                val _ = StagedMaterialPreloader.stageMissingMaterials(
                    engine = renderer,
                    missingNames = missing,
                    prepareMaterial = { name ->
                        MobileMaterialCompiler.prepareOptionalMaterialPayload(ctx, name, targetApi = activeTargetApi)
                    },
                    attachMaterial = { activeRenderer, name, payload ->
                        activeRenderer.attachOptionalMaterial(name, payload)
                    },
                    warmMaterialVariant = { activeRenderer, name ->
                        val _ = activeRenderer.warmOptionalMaterialVariant(name)
                    },
                    cancelPendingWarmups = { activeRenderer ->
                        activeRenderer.cancelPendingMaterialWarmups()
                    },
                    onMaterialFailure = { name, error ->
                        Log.w("WorldScreen", "Deferred material '$name' failed to stage on tier upgrade; continuing without it", error)
                    },
                )
            }
        }
    }
    val skyIbl by host.dynamicSkyIbl.collectAsState()
    LaunchedEffect(renderer, skyIbl) { renderer.dynamicSkyIbl = skyIbl }
    val shadowDetail by host.shadowDetail.collectAsState()
    LaunchedEffect(renderer, shadowDetail) { renderer.shadowDetail = shadowDetail }
    val glowOn by host.glowOn.collectAsState()
    LaunchedEffect(renderer, glowOn) { renderer.glowOn = glowOn }
    val showHoverText by host.showHoverText.collectAsState()
    val showAvatarNameplates by host.showAvatarNameplates.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()
    val effectiveShowHoverText = privacyShield.effectiveShowHoverText(showHoverText)
    LaunchedEffect(renderer, effectiveShowHoverText) { renderer.showHoverTextLabels = effectiveShowHoverText }
    val showPropertyLines by host.showPropertyLines.collectAsState()
    LaunchedEffect(renderer, showPropertyLines) { renderer.showPropertyLines = showPropertyLines }
    val showLandOwners by host.showLandOwners.collectAsState()
    LaunchedEffect(renderer, showLandOwners) { renderer.showLandOwners = showLandOwners }
    val banLineMode by host.banLineMode.collectAsState()
    LaunchedEffect(renderer, banLineMode) { renderer.banLineMode = banLineMode }
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    LaunchedEffect(renderer, antiAliasingMode) { renderer.antiAliasingMode = antiAliasingMode }
    val ssaoQuality by host.ssaoQuality.collectAsState()
    LaunchedEffect(renderer, ssaoQuality) { renderer.ssaoQuality = ssaoQuality }
    val ssrEnabled by host.ssrEnabled.collectAsState()
    LaunchedEffect(renderer, ssrEnabled) { renderer.ssrEnabled = ssrEnabled }
    val pbrMaterialsEnabled by host.pbrMaterialsEnabled.collectAsState()
    val effectivePbrMaterialsEnabled = renderBackendStatus.effectivePbrEnabled(pbrMaterialsEnabled)
    LaunchedEffect(renderer, effectivePbrMaterialsEnabled) {
        renderer.pbrMaterialsEnabled = effectivePbrMaterialsEnabled
    }
    val bounceLightLevel by host.bounceLightLevel.collectAsState()
    LaunchedEffect(renderer, bounceLightLevel) { renderer.bounceLightLevel = bounceLightLevel }
    val adaptiveExposure by host.adaptiveExposure.collectAsState()
    LaunchedEffect(renderer, adaptiveExposure) { renderer.adaptiveExposureEnabled = adaptiveExposure }
    val auroraSettings by host.auroraSettings.collectAsState()
    LaunchedEffect(renderer, auroraSettings) { renderer.auroraSettings = auroraSettings }
    val weatherSettings by host.weatherSettings.collectAsState()
    LaunchedEffect(renderer, weatherSettings) { renderer.weatherSettings = weatherSettings }
    val cinematicLook by host.cinematicLook.collectAsState()
    LaunchedEffect(renderer, cinematicLook) { renderer.cinematicLook = cinematicLook }
    val displayPowerTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
    val cameraPassthroughPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        passthroughPermissionGranted = granted
        if (granted) {
            passthroughPermissionDenied = false
            passthroughNoticeOverride = null
            passthroughCameraError = null
            host.updateCinematicLook(
                CameraPassthroughPolicy.resolveBackdropSelection(
                    current = this.cinematicLook,
                    backdrop = StudioBackdropMode.CAMERA_PASSTHROUGH,
                    hasExplicitObjectIsolation = this.renderDebugFilter.isolatedLocalId != null,
                ),
            )
        } else {
            passthroughPermissionDenied = true
            passthroughNoticeOverride = ctx.getString(R.string.world_phototools_passthrough_unavailable_permission)
            performHaptic(HapticEffect.REJECT)
            if (this.cinematicLook.studioBackdrop.isTransparentPassthrough) {
                host.updateCinematicLook(this.cinematicLook.copy(studioBackdrop = StudioBackdropMode.WORLD))
            }
        }
    }
    requestCameraPassthroughPermission = {
        cameraPassthroughPermissionLauncher.launch(Manifest.permission.CAMERA)
    }
    val avatarPoseState by host.avatarPoseState.collectAsState()
    LaunchedEffect(renderer, avatarPoseState) { renderer.avatarPoseState = avatarPoseState }
    val miniMapState by host.miniMapState.collectAsState()
    val autoPilotState by host.session.autoPilot.collectAsState()
    val mcpStatus by host.mcpStatus.collectAsState()
    val mcpPendingApprovals by host.mcpPendingApprovals.collectAsState()
    val mcpKillSwitchEngaged by host.mcpKillSwitchEngaged.collectAsState()
    val pendingCamPreset by host.pendingCameraPreset.collectAsState()
    LaunchedEffect(pendingCamPreset, renderer) {
        val req = pendingCamPreset ?: return@LaunchedEffect
        val bodyYaw = host.session.bodyYawRadians
        when (req.second.lowercase(Locale.ROOT)) {
            "behind" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.BEHIND, bodyYaw)
            "shoulder" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.SHOULDER, bodyYaw)
            "front" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.FRONT, bodyYaw)
            "left" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.LEFT, bodyYaw)
            "right" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.RIGHT, bodyYaw)
            "overhead" -> renderer.cameraRig.snapToPreset(CameraSnapPreset.OVERHEAD, bodyYaw)
            "reset" -> renderer.cameraRig.resetToDefault(bodyYaw)
        }
        host.consumeCameraPreset(req.first)
    }
    val pendingSkeletonReset by host.pendingSkeletonReset.collectAsState()
    LaunchedEffect(pendingSkeletonReset, renderer) {
        val reqId = pendingSkeletonReset ?: return@LaunchedEffect
        renderer.resetAvatarSkeleton(host.session.selfId)
        host.consumeAvatarSkeletonReset(reqId)
    }
    val vramBudgetMb by host.vramBudgetMb.collectAsState()
    LaunchedEffect(renderer, vramBudgetMb) { renderer.setVramBudgetMb(vramBudgetMb) }
    val maxArc by host.maxAvatarComplexity.collectAsState()
    val avatarOverrides by host.avatarOverrides.collectAsState()
    LaunchedEffect(renderer, maxArc, avatarOverrides) { renderer.setAvatarComplexitySettings(maxArc, avatarOverrides) }
    val assetBlacklist by host.assetBlacklist.collectAsState()
    LaunchedEffect(renderer, assetBlacklist) { renderer.setAssetBlacklist(assetBlacklist) }
    val griefPanicShield by host.griefPanicShieldState.collectAsState()
    val griefGuardState by host.griefGuardState.collectAsState()
    LaunchedEffect(renderer) { renderer.setGriefGuard(host.griefGuard) }
    LaunchedEffect(renderer, griefPanicShield.active) { renderer.setGriefPanicShieldActive(griefPanicShield.active) }
    val stereoEnabled by host.stereoPreviewEnabled.collectAsState()
    LaunchedEffect(renderer, stereoEnabled) { renderer.stereoPreviewEnabled = stereoEnabled }
    val gpuSkinning by host.gpuSkinningEnabled.collectAsState()
    LaunchedEffect(renderer, gpuSkinning) { renderer.gpuSkinningEnabled = gpuSkinning }
    val shadowScale by host.shadowResolutionScale.collectAsState()
    LaunchedEffect(renderer, shadowScale) { renderer.shadowResolutionScale = shadowScale }
    val drawDistanceMeters by host.drawDistanceMeters.collectAsState()
    LaunchedEffect(renderer, drawDistanceMeters) {
        renderer.drawDistanceMeters = drawDistanceMeters
        host.session.updateDrawDistance(drawDistanceMeters)
    }
    val maxDrawnObjects by host.maxDrawnObjects.collectAsState()
    LaunchedEffect(renderer, maxDrawnObjects) { renderer.maxDrawnObjects = maxDrawnObjects }
    val lodFactor by host.lodFactor.collectAsState()
    LaunchedEffect(renderer, lodFactor) { renderer.lodFactor = lodFactor }
    val dynamicResolution by host.dynamicResolutionEnabled.collectAsState()
    LaunchedEffect(renderer, dynamicResolution) { renderer.dynamicResolutionEnabled = dynamicResolution }
    val batterySaver by host.batterySaverEnabled.collectAsState()
    LaunchedEffect(renderer, batterySaver) { renderer.batterySaverEnabled = batterySaver }
    val isInPip by host.isInPictureInPictureMode.collectAsState()
    LaunchedEffect(renderer, isInPip) { renderer.pictureInPictureMode = isInPip }
    val externalPresentationState by host.externalPresentationState.collectAsState()
    DisposableEffect(renderer) {
        host.registerActiveWorldRenderEngine(renderer)
        onDispose {
            host.unregisterActiveWorldRenderEngine(renderer)
        }
    }
    LaunchedEffect(
        renderer,
        externalPresentationState.isPresentingExternally,
        externalPresentationState.externalSurfaceReady,
    ) {
        renderer.externalDisplayOnlyMode = externalPresentationState.isPresentingExternally &&
            externalPresentationState.externalSurfaceReady
    }
    LaunchedEffect(renderer, externalPresentationState.showWornHudsOnExternalDisplay) {
        renderer.showWornHudsOnExternalDisplay = externalPresentationState.showWornHudsOnExternalDisplay
    }
    val vsyncMode by host.vsyncMode.collectAsState()
    LaunchedEffect(renderer, vsyncMode) { renderer.vsyncMode = vsyncMode }
    val frameRateCap by host.frameRateCap.collectAsState()
    LaunchedEffect(renderer, frameRateCap) { renderer.frameRateCap = frameRateCap }
    val predictivePreloading by host.predictiveTexturePreloading.collectAsState()
    LaunchedEffect(renderer, predictivePreloading) { renderer.predictiveTexturePreloadingEnabled = predictivePreloading }
    val keepWorldInBackground by host.keepWorldSceneInBackground.collectAsState()
    LaunchedEffect(renderer, keepWorldInBackground) { renderer.backgroundWarmupEnabled = keepWorldInBackground }
    val developerMode by host.developerModeEnabled.collectAsState()
    val perfMonitorEnabled by host.performanceMonitorEnabled.collectAsState()
    val showRenderStats by host.showRenderStats.collectAsState()
    val showLagMeter by host.showLagMeter.collectAsState()
    val simTelemetry by host.session.simTelemetry.collectAsState()
    val mouselookSelfVisibility by host.mouselookSelfVisibility.collectAsState()
    val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
    LaunchedEffect(renderer, hapticsEnabled) { renderer.hapticsEnabled = hapticsEnabled }
    LaunchedEffect(renderer, audioSettings.mediaOn) {
        renderer.sharedMediaEnabled = audioSettings.mediaOn
    }
    LaunchedEffect(audioSettings.mediaOn) {
        if (!audioSettings.mediaOn) {
            host.session.clearObjectMediaFocus()
        }
    }
    val doubleTapLandAction by host.doubleTapLandAction.collectAsState()
    LaunchedEffect(renderer, doubleTapLandAction) {
        renderer.doubleTapLandEnabled = doubleTapLandAction.isEnabled
    }
    val xrIpdMm by host.xrIpdMm.collectAsState()
    LaunchedEffect(renderer, xrIpdMm, stereoEnabled) {
        renderer.cameraRig.stereo = renderer.cameraRig.stereo.copy(
            enabled = stereoEnabled,
            ipdMeters = xrIpdMm / 1000f,
        )
    }
    val xrHeadTracking by host.xrHeadTrackingEnabled.collectAsState()
    DisposableEffect(xrManager, renderer, isActive, stereoEnabled, xrHeadTracking, stereoHeadTrackingPaused) {
        xrManager.onHeadPose = { q ->
            renderer.cameraRig.stereo = renderer.cameraRig.stereo.copy(headRotation = q)
        }
        if (isActive && stereoEnabled && xrHeadTracking && !stereoHeadTrackingPaused) {
            xrManager.startTracking()
        } else {
            xrManager.stopTracking()
        }
        onDispose {
            xrManager.stopTracking()
            xrManager.onHeadPose = null
        }
    }
    LaunchedEffect(stereoEnabled) {
        if (!stereoEnabled) stereoHeadTrackingPaused = false
    }
    LaunchedEffect(renderer, stereoHeadTrackingPaused) {
        renderer.stereoHeadTrackingPaused = stereoHeadTrackingPaused
    }
    val activeBeacon by host.activeBeacon.collectAsState()
    val renderDebugFilter by host.renderDebugFilter.collectAsState()
    LaunchedEffect(renderer, activeBeacon) { renderer.activeBeacon = activeBeacon }

    val focusTarget by host.focusCameraTarget.collectAsState()
    LaunchedEffect(renderer, focusTarget) {
        val target = focusTarget ?: return@LaunchedEffect
        renderer.cameraRig.focusOn(target)
        host.focusCameraTarget.value = null
    }

    val isSeated by host.session.isSeated.collectAsState()
    val isGroundSitting by host.session.isGroundSitting.collectAsState()
    val scriptControls by host.session.scriptControls.collectAsState()
    val isFlying by host.session.isFlying.collectAsState()
    val alwaysRun by host.session.alwaysRun.collectAsState()
    val parcelAllowsFly by host.session.parcelAllowsFly.collectAsState()
    val quickTouch by host.quickTouchEnabled.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val allowAvatarNames = remember(rlvaEnabled, rlvaRestrictions) {
        !(rlvaEnabled && !host.session.rlva.canShowNames())
    }
    val effectiveShowAvatarNameplates = privacyShield.effectiveShowAvatarNameplates(
        savedShowAvatarNameplates = showAvatarNameplates,
        rlvaAllowsNames = allowAvatarNames,
    )
    LaunchedEffect(renderer, effectiveShowAvatarNameplates) {
        renderer.showAvatarNameplateLabels = effectiveShowAvatarNameplates
    }
    val rlvaCanAlwaysRun = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canAlwaysRun()
    }
    val rlvaCanFly = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canFly()
    }
    val rlvaCanSitGround = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || (host.session.rlva.canSit() && host.session.rlva.canSitGround())
    }
    val rlvaCanUnsit = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canUnsit()
    }
    val rlvaCanShowHud = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canShowHud()
    }
    LaunchedEffect(renderer, allowAvatarNames, privacyShield.isActive) {
        renderer.allowAvatarNameplateLabels = allowAvatarNames && !privacyShield.isActive
    }
    val rlvaVisionSphere by host.session.rlvaVisionSphere.collectAsState()
    val lovenseConfig by host.lovenseConfig.collectAsState()
    val lovenseStatus by host.lovenseStatus.collectAsState()
    val pendingTeleportPrompt by host.pendingTeleportPrompt.collectAsState()
    val pendingChatCommandPrompt by host.pendingChatCommandPrompt.collectAsState()
    val pendingRoutineTrigger by host.pendingRoutineTrigger.collectAsState()
    val groupInspectorState by host.groupInspectorState.collectAsState()
    val parcelInspectorState by host.parcelInspectorState.collectAsState()
    val activeTeleport by host.session.teleportSession.collectAsState()
    val activeError by host.errorRecoveryManager.activeError.collectAsState()
    val inputConfig by host.worldInput.config.collectAsState()
    LaunchedEffect(renderer, inputConfig.lookSensitivity, inputConfig.invertLookX, inputConfig.invertLookY) {
        renderer.cameraRig.lookPreferences = CameraLookPreferences(
            sensitivity = inputConfig.lookSensitivity,
            invertX = inputConfig.invertLookX,
            invertY = inputConfig.invertLookY,
        )
    }
    this.deviceTier = deviceTier
    this.privacyShield = privacyShield
    this.griefPanicShield = griefPanicShield
    this.griefGuardState = griefGuardState
    this.effectiveShowHoverText = effectiveShowHoverText
    this.avatarPoseState = avatarPoseState
    this.cinematicLook = cinematicLook
    this.severeThermalActive = displayPowerTelemetry.powerState.isSevereThermal
    LaunchedEffect(isWorldResumed) {
        if (isWorldResumed) {
            passthroughPermissionGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        }
    }
    LaunchedEffect(cameraPassthroughState.shouldRevertBackdrop, cinematicLook.studioBackdrop) {
        if (cameraPassthroughState.shouldRevertBackdrop && cinematicLook.studioBackdrop.isTransparentPassthrough) {
            passthroughNoticeOverride = when (cameraPassthroughState.unavailableReason) {
                CameraPassthroughUnavailableReason.UNSUPPORTED_BACKEND ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_backend)

                CameraPassthroughUnavailableReason.NO_CAMERA_HARDWARE ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_no_camera)

                CameraPassthroughUnavailableReason.PERMISSION_DENIED ->
                    ctx.getString(R.string.world_phototools_passthrough_unavailable_permission)

                else -> passthroughNoticeOverride
            }
            host.updateCinematicLook(cinematicLook.copy(studioBackdrop = StudioBackdropMode.WORLD))
        }
    }
    DisposableEffect(renderer, cameraPassthroughState.active) {
        if (cameraPassthroughState.active) {
            renderer.onCameraPassthroughRecenter = {
                gyroViewfinder.recenter()
            }
        } else {
            renderer.onCameraPassthroughRecenter = null
            renderer.cameraRig.resetPassthroughFraming()
        }
        onDispose {
            renderer.onCameraPassthroughRecenter = null
            if (!cameraPassthroughState.active) {
                renderer.cameraRig.resetPassthroughFraming()
            }
        }
    }
    this.miniMapState = miniMapState
    this.autoPilotState = autoPilotState
    this.mcpStatus = mcpStatus
    this.mcpPendingApprovals = mcpPendingApprovals
    this.mcpKillSwitchEngaged = mcpKillSwitchEngaged
    this.vramBudgetMb = vramBudgetMb
    this.stereoEnabled = stereoEnabled
    this.batterySaver = batterySaver
    this.isInPip = isInPip
    this.externalPresentationState = externalPresentationState
    this.keepWorldInBackground = keepWorldInBackground
    this.developerMode = developerMode
    this.perfMonitorEnabled = perfMonitorEnabled
    this.showRenderStats = showRenderStats
    this.showLagMeter = showLagMeter
    this.simTelemetry = simTelemetry
    this.mouselookSelfVisibility = mouselookSelfVisibility
    this.hapticsEnabled = hapticsEnabled
    this.doubleTapLandAction = doubleTapLandAction
    this.activeBeacon = activeBeacon
    this.renderDebugFilter = renderDebugFilter
    this.isSeated = isSeated
    this.isGroundSitting = isGroundSitting
    this.scriptControls = scriptControls
    this.isFlying = isFlying
    this.alwaysRun = alwaysRun
    this.parcelAllowsFly = parcelAllowsFly
    this.quickTouch = quickTouch
    this.rlvaEnabled = rlvaEnabled
    this.rlvaRestrictions = rlvaRestrictions
    this.allowAvatarNames = allowAvatarNames
    this.effectiveShowAvatarNameplates = effectiveShowAvatarNameplates
    this.rlvaCanAlwaysRun = rlvaCanAlwaysRun
    this.rlvaCanFly = rlvaCanFly
    this.rlvaCanSitGround = rlvaCanSitGround
    this.rlvaCanUnsit = rlvaCanUnsit
    this.rlvaCanShowHud = rlvaCanShowHud
    this.rlvaVisionSphere = rlvaVisionSphere
    this.lovenseConfig = lovenseConfig
    this.lovenseStatus = lovenseStatus
    this.pendingTeleportPrompt = pendingTeleportPrompt
    this.pendingChatCommandPrompt = pendingChatCommandPrompt
    this.pendingRoutineTrigger = pendingRoutineTrigger
    this.groupInspectorState = groupInspectorState
    this.parcelInspectorState = parcelInspectorState
    this.activeTeleport = activeTeleport
    this.activeError = activeError
    this.inputConfig = inputConfig
}

@Composable
private fun WorldScreenState.SyncSessionAndControlFlows() {
    val currentSplitCockpitDockedState by rememberUpdatedState(isSplitCockpitDocked)
    val currentOnOpenDockedPaneState by rememberUpdatedState(onOpenDockedPane)
    val currentAnyOverlayOpenState by rememberUpdatedState(anyOverlayOpen)
    val latestIsActiveState by rememberUpdatedState(isActive)
    val latestIsInPipState by rememberUpdatedState(isInPip)
    val placesDrawerOpenState by host.placesDrawerOpen.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val mcpWorldToolReqState by host.pendingWorldToolNavigation.collectAsState()
    val pendingBuildStudioEditState by host.pendingBuildStudioEdit.collectAsState()
    val camModeState by renderer.cameraRig.modeFlow.collectAsState()
    val camFocusTargetState by renderer.cameraRig.focusTargetFlow.collectAsState()
    val sitCameraState by host.session.sitCamera.collectAsState()
    val followCamState by host.session.followCam.collectAsState()
    val cameraConstraintPlaneState by host.session.cameraConstraintPlane.collectAsState()
    val disableCameraConstraintsState by host.disableCameraConstraints.collectAsState()
    val studioLightThermalCapState by renderer.studioLightThermalCapActive.collectAsState()
    val connectionStateVal by host.session.state.collectAsState()
    val (liveFaceStateVal, toggleLiveFace) = rememberWorldLiveFacePuppeteerBinding(
        host = host,
        renderer = renderer,
        freezeFrameEnabled = freezeFrameEnabled,
        isLifecycleResumed = isLifecycleResumed,
        connectionState = connectionStateVal,
        snackbarHost = worldSnackbarHost,
    )
    this.liveFaceState = liveFaceStateVal
    this.onToggleLiveFace = toggleLiveFace
    val currentRegionVal by host.session.region.collectAsState()
    val recentTeleportsVal by host.recentTeleportLocations.collectAsState()
    val hudOverlayLayoutVal by host.hudOverlayLayoutSettings.collectAsState()
    val localHoverHeightVal by host.localHoverHeight.collectAsState()
    val movementControlStyleVal by host.movementControlStyle.collectAsState()
    val joystickHorizontalModeVal by host.joystickHorizontalMode.collectAsState()
    val thumbstickPlacementVal by host.thumbstickPlacement.collectAsState()
    val savedCameraBookmarksVal by host.cameraBookmarks.collectAsState()
    val doNotDisturbVal by host.session.doNotDisturb.collectAsState()
    val aoRuntimeVal by host.aoRuntime.collectAsState()
    val pendingOpenEepEditorVal by host.pendingOpenEepEditor.collectAsState()
    val windowHasFocusVal by host.worldInput.windowHasFocus.collectAsState()
    val pointerCapturedVal by host.worldInput.pointerCaptured.collectAsState()
    val textInputFocusedVal by host.worldInput.textInputFocusedState.collectAsState()
    val gyroViewfinderStateVal by gyroViewfinder.state.collectAsState()
    val handheldGyroEnabledVal by host.handheldGyroEnabled.collectAsState()
    val layoutVal by host.activeLayoutPack.collectAsState()

    val fwdPressedVal by fwdInteraction.collectIsPressedAsState()
    val backPressedVal by backInteraction.collectIsPressedAsState()
    val leftPressedVal by leftInteraction.collectIsPressedAsState()
    val rightPressedVal by rightInteraction.collectIsPressedAsState()
    val upPressedVal by upInteraction.collectIsPressedAsState()
    val downPressedVal by downInteraction.collectIsPressedAsState()
    val zoomInPressedVal by zoomInInteraction.collectIsPressedAsState()
    val zoomOutPressedVal by zoomOutInteraction.collectIsPressedAsState()
    val pitchUpPressedVal by pitchUpInteraction.collectIsPressedAsState()
    val pitchDownPressedVal by pitchDownInteraction.collectIsPressedAsState()

    currentSplitCockpitDocked = currentSplitCockpitDockedState
    currentOnOpenDockedPane = currentOnOpenDockedPaneState
    currentAnyOverlayOpen = currentAnyOverlayOpenState
    latestIsActive = latestIsActiveState
    latestIsInPip = latestIsInPipState
    placesDrawerOpen = placesDrawerOpenState
    worldSubView = subViewSelections[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_WORLD] ?: "cam"
    mcpWorldToolReq = mcpWorldToolReqState
    pendingBuildStudioEdit = pendingBuildStudioEditState
    camMode = camModeState
    camFocusTarget = camFocusTargetState
    sitCamera = sitCameraState
    followCam = followCamState
    cameraConstraintPlane = cameraConstraintPlaneState
    disableCameraConstraints = disableCameraConstraintsState
    studioLightThermalCapActive = studioLightThermalCapState
    connectionState = connectionStateVal
    currentRegion = currentRegionVal
    recentTeleports = recentTeleportsVal
    hudOverlayLayout = hudOverlayLayoutVal
    localHoverHeight = localHoverHeightVal
    movementControlStyle = movementControlStyleVal
    joystickHorizontalMode = joystickHorizontalModeVal
    thumbstickPlacement = thumbstickPlacementVal
    savedCameraBookmarks = savedCameraBookmarksVal
    doNotDisturb = doNotDisturbVal
    aoRuntime = aoRuntimeVal
    pendingOpenEepEditor = pendingOpenEepEditorVal
    windowHasFocus = windowHasFocusVal
    pointerCaptured = pointerCapturedVal
    textInputFocused = textInputFocusedVal
    gyroViewfinderState = gyroViewfinderStateVal
    handheldGyroEnabled = handheldGyroEnabledVal
    layout = layoutVal

    fwdPressed = fwdPressedVal
    backPressed = backPressedVal
    leftPressed = leftPressedVal
    rightPressed = rightPressedVal
    upPressed = upPressedVal
    downPressed = downPressedVal
    zoomInPressed = zoomInPressedVal
    zoomOutPressed = zoomOutPressedVal
    pitchUpPressed = pitchUpPressedVal
    pitchDownPressed = pitchDownPressedVal

    val syncWorldRenderState = remember(owner, isActive, renderer, keepWorldInBackground, batterySaver) {
        { resumed: Boolean, started: Boolean, inPip: Boolean ->
            isLifecycleResumed = resumed
            val shouldRenderVisible = PictureInPicturePolicy.shouldRenderWorldViewport(
                isActive = isActive,
                isResumed = resumed,
                isStarted = started,
                isInPictureInPictureMode = inPip,
            )
            host.worldInput.worldActive = shouldRenderVisible && !inPip
            if (shouldRenderVisible) {
                if (inPip) {
                    host.worldInput.clearHeld()
                    host.session.haltMovement()
                } else {
                    host.worldInput.viewportFocused = viewportHoldsFocus
                }
                renderer.start()
            } else {
                haltWorldInputs()
                diagnosticPickMode = false
                renderer.diagnosticPickMode = false
                // Pause Choreographer immediately whenever the World viewport is not visible
                // while keeping the mounted WorldRenderEngine parked in memory if keepWorldReady.
                renderer.stop()
            }
        }
    }
    this.syncWorldRenderState = syncWorldRenderState
}

@Composable
private fun WorldScreenState.WorldToolAndSessionEffects() {
    LaunchedEffect(renderer, selectedPick, buildStudioTarget, buildMultiSelectedIds, quickBuyTarget, sharedMediaTarget) {
        val ids = LinkedHashSet<Long>()
        selectedPick?.obj?.localId?.let { ids += it }
        buildStudioTarget?.first?.obj?.localId?.let { ids += it }
        ids += buildMultiSelectedIds
        quickBuyTarget?.obj?.localId?.let { ids += it }
        sharedMediaTarget?.hit?.obj?.localId?.let { ids += it }
        renderer.selectedLocalIds = ids
    }
    val gizmoPropsMap by host.session.objectProperties.collectAsState()
    LaunchedEffect(
        renderer,
        activeTool,
        gizmoMode,
        gizmoCoordFrame,
        gizmoSnapEnabled,
        buildStudioTarget,
        buildMultiSelectMode,
        buildMultiSelectedIds,
        buildEditLinkedMode,
        poserSelectedGroup,
        poserSelectedBone,
        avatarPoseState,
        gizmoPropsMap,
        density.density,
    ) {
        val selectedBuildIds = when {
            buildMultiSelectMode && buildMultiSelectedIds.isNotEmpty() -> buildMultiSelectedIds
            buildStudioTarget?.first?.obj != null -> listOf(buildStudioTarget!!.first!!.obj.localId)
            else -> emptyList()
        }
        val primaryBuildObj = buildStudioTarget?.first?.obj
        val primaryFullId = primaryBuildObj?.fullId
        val isBuildLocked = if (primaryFullId != null) {
            ObjectPermissionsLogic.isObjectLocked(gizmoPropsMap[primaryFullId]?.ownerMask ?: 0L)
        } else {
            false
        }
        val kind = when (activeTool) {
            ActiveWorldTool.BUILD_STUDIO -> ViewportGizmoKind.BUILD_STUDIO
            ActiveWorldTool.POSER -> ViewportGizmoKind.AVATAR_POSER
            else -> ViewportGizmoKind.NONE
        }
        renderer.configureGizmo(
            ViewportGizmoConfig(
                kind = kind,
                mode = gizmoMode,
                coordFrame = gizmoCoordFrame,
                snapEnabled = gizmoSnapEnabled,
                isObjectLocked = isBuildLocked,
                buildEditLinkedMode = buildEditLinkedMode,
                buildMultiSelectMode = buildMultiSelectMode,
                selectedLocalIds = selectedBuildIds,
                poserGroup = poserSelectedGroup,
                selectedBoneName = poserSelectedBone,
                avatarPoseState = avatarPoseState,
                density = density.density,
            ),
        )
    }
    DisposableEffect(renderer, host) {
        renderer.setGizmoCallbacks(
            ViewportGizmoCallbacks(
                onBuildTransformApply = { updates, isFinal, beforePositions ->
                    if (host.session.state.value == ConnectionState.CONNECTED && updates.isNotEmpty()) {
                        if (updates.size == 1) {
                            val u = updates.first()
                            host.session.editObjectTransform(
                                localId = u.localId,
                                position = u.position,
                                rotationXyz = u.rotation?.toPackedXyz(),
                                scale = u.scale,
                            )
                        } else {
                            host.session.editObjectTransformsBatch(
                                updates.map { u ->
                                    app.linkpoint.core.net.Messages.ObjectTransformUpdate(
                                        localId = u.localId,
                                        position = u.position,
                                        rotationXyz = u.rotation?.toPackedXyz(),
                                        scale = u.scale,
                                    )
                                },
                            )
                        }
                    }
                    if (isFinal && beforePositions.isNotEmpty()) {
                        val afterPositions = updates.mapNotNull { u ->
                            u.position?.let { u.localId to it }
                        }.toMap()
                        if (afterPositions.isNotEmpty()) {
                            buildBatchPositionHistory.record(
                                BuildBatchPositionTransition(
                                    label = "Gizmo",
                                    beforePositions = beforePositions,
                                    afterPositions = afterPositions,
                                ),
                            )
                        }
                    }
                    buildExternalTransformSyncRevision += 1
                },
                onPoserSelectBone = { boneName ->
                    poserSelectedBone = boneName
                },
                onPoserBoneDrag = { boneName, rotation, isFinal ->
                    host.setAvatarPoseBone(boneName, rotation.clamped())
                    if (isFinal) {
                        host.commitAvatarPoseEdit()
                    }
                },
                onHapticEvent = { event ->
                    val _ = host.worldHaptics.dispatch(event)
                },
            ),
        )
        onDispose {
            renderer.setGizmoCallbacks(null)
        }
    }
    LaunchedEffect(worldSubView) {
        when (worldSubView) {
            "gfx" -> activeTool = ActiveWorldTool.QUICK_PREFS

            "cam" -> if (activeTool == ActiveWorldTool.QUICK_PREFS) {
                activeTool = ActiveWorldTool.NONE
            }
        }
    }
    LaunchedEffect(activeTool) {
        if (previousActiveTool == ActiveWorldTool.PLACES && activeTool != ActiveWorldTool.PLACES) {
            host.closePlacesDrawer()
        }
        if (activeTool != ActiveWorldTool.PLACES) {
            placesDestinationsExpanded = false
        }
        previousActiveTool = activeTool
        host.reportWorldTool(activeTool.name)
        if (activeTool == ActiveWorldTool.NONE &&
            host.subViews.activeSubView(app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_WORLD) == "gfx"
        ) {
            host.subViews.select(app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_WORLD, "cam")
        }
    }
    LaunchedEffect(isSplitCockpitDocked) {
        if (isSplitCockpitDocked && activeTool == ActiveWorldTool.VOICE_MIXER) {
            activeTool = ActiveWorldTool.NONE
        }
    }
    LaunchedEffect(renderer, sitCamera) {
        val cfg = sitCamera
        if (cfg != null) {
            renderer.cameraRig.applySitCamera(
                eyeOffset = cfg.cameraEyeOffset,
                atOffset = cfg.cameraAtOffset,
                forceMouselook = cfg.forceMouselook,
                targetId = cfg.targetId,
            )
        } else {
            renderer.cameraRig.clearSitCamera()
        }
    }
    LaunchedEffect(renderer, followCam) {
        renderer.cameraRig.applyFollowCam(followCam)
    }
    LaunchedEffect(renderer, cameraConstraintPlane) {
        renderer.cameraRig.applyCameraConstraint(cameraConstraintPlane)
    }
    LaunchedEffect(renderer, disableCameraConstraints) {
        renderer.cameraRig.setDisableCameraConstraints(disableCameraConstraints)
    }
    LaunchedEffect(deviceTier, batterySaver) {
        val clampedFormat = SnapshotCapture.clampFormatForDevice(selectedSnapshotFormat, deviceTier, batterySaver)
        if (clampedFormat != selectedSnapshotFormat) {
            selectedSnapshotFormat = clampedFormat
        }
        val clampedSnapshot = SnapshotCapture.clampResolutionForTier(selectedSnapshotResolution, deviceTier)
        if (clampedSnapshot != selectedSnapshotResolution) {
            selectedSnapshotResolution = clampedSnapshot
        }
        val clampedCustomSize = SnapshotCapture.clampCustomSizeForTier(customSnapshotSize, deviceTier)
        if (clampedCustomSize != customSnapshotSize) {
            customSnapshotSize = clampedCustomSize
        }
        val clampedVideo = VideoResolution.clampForTier(selectedVideoResolution, deviceTier)
        if (clampedVideo != selectedVideoResolution) {
            selectedVideoResolution = clampedVideo
        }
    }
    WorldVideoRecordingSideEffects(
        videoRecordingStateFlow = renderer.videoRecordingState,
        context = ctx,
        isFreezeFrameEnabled = { freezeFrameEnabled },
        onDisableFreezeFrame = { setFreezeFrameEnabled(false) },
        getCaptureStatus = { captureStatus },
        onCaptureStatusChange = { captureStatus = it },
        onHaptic = performHaptic,
    )
    LaunchedEffect(renderer) {
        renderer.freezeFrameEnabled = freezeFrameEnabled
    }
    LaunchedEffect(activeTeleport) {
        if (activeTeleport != null && freezeFrameEnabled) {
            setFreezeFrameEnabled(false)
        }
    }
    DisposableEffect(snapshotPreviewBitmap) {
        val current = snapshotPreviewBitmap
        onDispose {
            if (current != null && !current.isRecycled) {
                current.recycle()
            }
        }
    }
    LaunchedEffect(connectionState) {
        if (connectionState == ConnectionState.DISCONNECTED) {
            detachedSessionHuds = emptyList()
        }
    }
    LaunchedEffect(renderer, hudOverlayLayout) {
        renderer.setGlobalHudLayout(
            globalScale = hudOverlayLayout.globalScale,
            paddingH = hudOverlayLayout.horizontalPadding,
            paddingTop = hudOverlayLayout.topPadding,
            paddingBottom = hudOverlayLayout.bottomPadding,
        )
        hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
    }
    LaunchedEffect(activeTool) {
        if (activeTool != prevActiveTool) {
            if (activeTool != ActiveWorldTool.NONE) {
                performUiAudio(UiInteractionSound.DRAWER_OPEN)
            } else if (prevActiveTool != ActiveWorldTool.NONE) {
                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            }
        }
        if (activeTool != ActiveWorldTool.NONE) {
            val _ = runCatching { activeDrawerFocusRequester.requestFocus() }
        } else if (prevActiveTool != ActiveWorldTool.NONE && !showSnapshotPreview) {
            val restoreTarget = lastToolTriggerFocus ?: toolsMenuTriggerFocusRequester
            val _ = runCatching { restoreTarget.requestFocus() }
        }
        prevActiveTool = activeTool
    }
    LaunchedEffect(camControlsExpanded) {
        if (camControlsExpanded != prevCamControlsExpanded) {
            if (camControlsExpanded) {
                performUiAudio(UiInteractionSound.DRAWER_OPEN)
            } else {
                performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            }
        }
        if (camControlsExpanded) {
            val _ = runCatching { activeDrawerFocusRequester.requestFocus() }
        } else if (prevCamControlsExpanded && activeTool == ActiveWorldTool.NONE && !showSnapshotPreview) {
            val restoreTarget = lastToolTriggerFocus ?: toolsMenuTriggerFocusRequester
            val _ = runCatching { restoreTarget.requestFocus() }
        }
        prevCamControlsExpanded = camControlsExpanded
    }
    LaunchedEffect(activeTool, camControlsExpanded) {
        if (activeTool.presentationMode == WorldToolPresentationMode.DOCKED_VIEWPORT || camControlsExpanded) {
            dockedDetent = DockedViewportDetent.EXPANDED
            lastNonPeekDetent = DockedViewportDetent.EXPANDED
            dockedDragDeltaPx = 0f
            isDockedDragging = false
        }
    }
    LaunchedEffect(isActive) {
        if (wasActiveForPlaces && !isActive && activeTool == ActiveWorldTool.PLACES) {
            activeTool = ActiveWorldTool.NONE
            host.closePlacesDrawer()
        }
        wasActiveForPlaces = isActive
    }

    LaunchedEffect(isActive, placesDrawerOpen) {
        if (isActive) {
            if (placesDrawerOpen && activeTool != ActiveWorldTool.PLACES) {
                openTool(ActiveWorldTool.PLACES)
            } else if (!placesDrawerOpen && activeTool == ActiveWorldTool.PLACES) {
                activeTool = ActiveWorldTool.NONE
            }
        }
    }

    LaunchedEffect(mcpWorldToolReq) {
        val req = mcpWorldToolReq ?: return@LaunchedEffect
        when (req.second.uppercase()) {
            "GESTURES" -> onOpenMoreDestination("GESTURES")

            "AREA_SEARCH" -> onOpenMoreDestination("AREA_SEARCH")

            "MCP_CENTER", "MCP_AGENT" -> onOpenMoreDestination("MCP_AGENT")

            "DIAGNOSTICS" -> onOpenMoreDestination("DIAGNOSTICS")

            else -> ActiveWorldTool.entries.firstOrNull { it.name.equals(req.second, ignoreCase = true) }?.let { target ->
                openTool(target)
            }
        }
        host.consumeWorldToolNavigation(req.first)
    }

    LaunchedEffect(pendingBuildStudioEdit) {
        val req = pendingBuildStudioEdit ?: return@LaunchedEffect
        val liveObj = host.session.scene.get(req.localId)
        if (liveObj != null) {
            sharedMediaTarget = null
            quickBuyTarget = null
            buildEditLinkedMode = false
            selectBuildStudioObject(liveObj, tab = req.initialTab)
            openTool(ActiveWorldTool.BUILD_STUDIO)
        }
        host.consumeBuildStudioEdit(req.requestId)
    }

    LaunchedEffect(zenMode) {
        if (zenMode) {
            camControlsExpanded = false
            activeTool = ActiveWorldTool.NONE
            hudMenuOpen = false
            selectedPick = null
            radialProfileTarget = null
            sharedMediaTarget = null
            quickBuyTarget = null
            hudEditLayoutMode = false
            hudPanExpanded = false
            diagnosticPickMode = false
            chatMiniFeedExpanded = false
            quickTouchBanner = null
            showSnapshotPreview = false
            snapshotPreviewBitmap = null
            snapshotPreviewIs360 = false
            snapshotPreviewStudioBackdrop = StudioBackdropMode.WORLD
            movementPadRevealed = false
            touchFirePressed = false
        }
    }
    LaunchedEffect(currentRegion?.regionId, currentRegion?.handle) {
        val previous = lastRegionIdentity
        val currentIdentity = regionIdentity
        if (currentIdentity != null) {
            val regionChanged = previous != null && (
                previous.second != currentIdentity.second ||
                    (previous.first != null && currentIdentity.first != null && previous.first != currentIdentity.first)
                )
            if (regionChanged) {
                if (freezeFrameEnabled) {
                    setFreezeFrameEnabled(false)
                }
                selectedPick = null
                radialProfileTarget = null
                sharedMediaTarget = null
                host.session.clearObjectMediaFocus()
                quickBuyTarget = null
                buildStudioTarget = null
                buildMultiSelectMode = false
                buildMultiSelectedIds = emptyList()
                buildEditLinkedMode = false
                quickTouchBanner = null
                if (activeTool == ActiveWorldTool.BUILD_STUDIO) {
                    activeTool = ActiveWorldTool.NONE
                }
            }
            lastRegionIdentity = currentIdentity
        }
    }
    LaunchedEffect(connectionState) {
        if (connectionState == ConnectionState.DISCONNECTED || connectionState == ConnectionState.LOGGING_OUT) {
            applyOverlayState(WorldHudOverlayState(), nextPick = null)
            radialProfileTarget = null
            buildStudioTarget = null
            selectedScriptDebugObjectId = null
            buildMultiSelectMode = false
            buildMultiSelectedIds = emptyList()
            buildEditLinkedMode = false
            sharedMediaTarget = null
            host.session.clearObjectMediaFocus()
            quickBuyTarget = null
            quickTouchBanner = null
            hudPanExpanded = false
            showSnapshotPreview = false
            snapshotPreviewBitmap = null
            snapshotPreviewIs360 = false
            snapshotPreviewStudioBackdrop = StudioBackdropMode.WORLD
            captureStatus = null
            if (freezeFrameEnabled) {
                setFreezeFrameEnabled(false)
            }
            movementPadRevealed = false
            lastRegionIdentity = null
        }
    }
    AccessibleAutoDismissEffect(
        key = captureStatus,
        active = !captureStatus.isNullOrBlank() && !capturingPhoto && !capturing360,
        baseTimeoutMs = 4_000L,
        containsText = true,
        containsControls = true,
        onDismiss = { captureStatus = null },
    )
    LaunchedEffect(rlvaEnabled, rlvaRestrictions) {
        if (!canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
            if (activeTool == ActiveWorldTool.EEP_EDITOR) {
                activeTool = ActiveWorldTool.NONE
            }
        }
        if (rlvaEnabled && !host.session.rlva.canShowHud()) {
            hudEditLayoutMode = false
            hudPanExpanded = false
        }
        renderer.onRlvaRestrictionsChanged()
    }
    LaunchedEffect(pendingOpenEepEditor, rlvaEnabled, rlvaRestrictions) {
        if (pendingOpenEepEditor && host.consumePendingOpenEepEditor()) {
            if (canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
                activeTool = ActiveWorldTool.EEP_EDITOR
            }
        }
    }

    LaunchedEffect(renderer, mouselookSelfVisibility, renderDebugFilter) {
        renderer.updateRenderDebugFilter { current ->
            current.copy(
                mouselookSelfVisibility = mouselookSelfVisibility,
                showScriptedBeacons = renderDebugFilter.showScriptedBeacons,
                showTouchScriptedBeacons = renderDebugFilter.showTouchScriptedBeacons,
                showPhysicalBeacons = renderDebugFilter.showPhysicalBeacons,
                showSoundBeacons = renderDebugFilter.showSoundBeacons,
                showParticleBeacons = renderDebugFilter.showParticleBeacons,
                showMediaBeacons = renderDebugFilter.showMediaBeacons,
                highlightTransparent = renderDebugFilter.highlightTransparent,
                beaconWidthMeters = renderDebugFilter.beaconWidthMeters,
                beaconRangeMeters = renderDebugFilter.beaconRangeMeters,
            )
        }
    }
    LaunchedEffect(renderer, diagnosticPickMode) {
        renderer.diagnosticPickMode = diagnosticPickMode
    }
    LaunchedEffect(renderer, hudEditLayoutMode) {
        renderer.hudEditLayoutMode = hudEditLayoutMode
    }
    LaunchedEffect(developerMode) {
        if (!developerMode) {
            diagnosticPickMode = false
        }
    }
}

@Composable
private fun WorldScreenState.WorldRendererPickEffects() {
    LaunchedEffect(renderer) {
        renderer.onWorldSecondaryPick = { hit ->
            val targetId = hit.fullId ?: hit.obj.fullId
            if (!hit.isAvatar) {
                host.session.requestObjectProperties(hit.obj.localId, targetId)
            } else if (targetId != null) {
                host.session.requestAgentName(targetId)
            }
            LinkpointHaptics.perform(
                view = surfaceViewRef ?: hostWindowView,
                effect = HapticEffect.VIEWPORT_PICK,
                enabled = host.hapticFeedbackEnabled.value,
            )
            openPick(hit, preferRadial = true)
        }
        renderer.onWorldPick = { hit ->
            val targetId = hit.fullId ?: hit.obj.fullId
            if (!hit.isAvatar) {
                host.session.requestObjectProperties(hit.obj.localId, targetId)
            } else if (targetId != null) {
                host.session.requestAgentName(targetId)
            }
            if (!hit.isAvatar && host.quickTouchEnabled.value) {
                val liveObj = targetId?.let { host.session.scene.findByFullId(it) } ?: hit.obj
                val mediaEnabled = host.audioSettings.value.mediaOn
                val mediaImpl = targetId?.let { host.session.mediaImplFor(it, hit.faceIndex) }
                val firstClickMedia = SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(
                    obj = liveObj,
                    pickedFaceIndex = hit.faceIndex,
                    mediaImpl = mediaImpl,
                    settingAllows = mediaEnabled,
                )
                if (firstClickMedia != null) {
                    LinkpointHaptics.perform(
                        view = surfaceViewRef ?: hostWindowView,
                        effect = HapticEffect.VIEWPORT_PICK,
                        enabled = host.hapticFeedbackEnabled.value,
                    )
                    quickTouchBanner = null
                    selectedPick = null
                    quickBuyTarget = null
                    activeTool = ActiveWorldTool.NONE
                    sharedMediaTarget = SharedMediaTarget(hit = hit, faceIndex = firstClickMedia.faceIndex)
                } else if (mediaEnabled && targetId != null && liveObj.mediaEntries.getOrNull(hit.faceIndex) != null) {
                    host.session.focusObjectMedia(targetId, hit.faceIndex)
                    LinkpointHaptics.perform(
                        view = surfaceViewRef ?: hostWindowView,
                        effect = HapticEffect.VIEWPORT_PICK,
                        enabled = host.hapticFeedbackEnabled.value,
                    )
                    quickTouchBanner = hit to "Media focused — tap again to open"
                } else {
                    host.session.clearObjectMediaFocus()
                    val props = host.session.objectPropertiesFor(hit.obj.localId, targetId)
                    val label = props?.name?.takeIf { it.isNotBlank() }
                        ?: targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                        ?: ctx.getString(R.string.world_unnamed_object)
                    val disconnectedMsg = ctx.getString(R.string.shell_reconnecting_action_unavailable)
                    var disconnectedBanner: String? = null
                    val outcome = dispatchQuickTouch(
                        hit = hit,
                        liveObj = liveObj,
                        scene = host.session.scene,
                        label = label,
                        rlvaEnabled = host.rlvaEnabled.value,
                        evaluateTouchReach = {
                            host.session.queryRlvaTouchReach(
                                localId = hit.obj.localId,
                                position = hit.worldPoint,
                                rlvaEnabled = host.rlvaEnabled.value,
                            )
                        },
                        evaluateSitReach = { sitTargetId ->
                            host.session.queryRlvaSitReach(
                                targetId = sitTargetId,
                                rlvaEnabled = host.rlvaEnabled.value,
                            )
                        },
                        canSit = host.session.rlva.canSit(),
                        isSeated = host.session.isSeated.value,
                        canUnsit = host.session.rlva.canUnsit(),
                        onSit = { sitTargetId, sitOffset ->
                            var sat = false
                            val _ = runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { disconnectedBanner = it },
                            ) {
                                sat = host.session.sitOn(sitTargetId, sitOffset)
                            }
                            sat
                        },
                        onTouch = {
                            var touched = false
                            val _ = runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { disconnectedBanner = it },
                            ) {
                                touched = host.session.touchObject(
                                    hit.obj.localId,
                                    hit.faceIndex,
                                    hit.worldPoint,
                                    hit.uv,
                                    hit.st,
                                    hit.normal,
                                    hit.binormal,
                                )
                            }
                            touched
                        },
                        disconnectedBannerProvider = { disconnectedBanner },
                        onPay = { payTargetId ->
                            selectedPick = null
                            sharedMediaTarget = null
                            quickBuyTarget = null
                            val ownerId = props?.ownerId?.takeIf { it != UUID(0L, 0L) } ?: liveObj.ownerId
                            host.openPaymentModal(
                                PaymentTarget.InWorldObject(
                                    id = payTargetId,
                                    name = label,
                                    localId = liveObj.localId,
                                    ownerId = ownerId,
                                ),
                            )
                        },
                        onBuy = { _ ->
                            selectedPick = null
                            sharedMediaTarget = null
                            activeTool = ActiveWorldTool.NONE
                            val resolvedHit = resolveLinksetRootHit(host.session.scene, hit, liveObj)
                            if (resolvedHit.obj.localId != hit.obj.localId) {
                                val _ = runConnectedSessionAction(host.session) {
                                    host.session.requestObjectProperties(
                                        resolvedHit.obj.localId,
                                        resolvedHit.fullId ?: resolvedHit.obj.fullId,
                                    )
                                }
                            }
                            quickBuyTarget = resolvedHit
                        },
                        onOpenContents = {
                            sharedMediaTarget = null
                            quickBuyTarget = null
                            buildEditLinkedMode = false
                            val resolvedObj = host.session.scene.linksetRoot(hit.obj) ?: hit.obj
                            val resolvedHit = if (resolvedObj.localId == hit.obj.localId) {
                                hit
                            } else {
                                hit.copy(obj = resolvedObj, fullId = resolvedObj.fullId, faceIndex = -1)
                            }
                            buildStudioTarget = resolvedHit to BuildStudioTab.CONTENTS
                            buildMultiSelectedIds = listOf(resolvedObj.localId)
                            if (resolvedObj.localId != hit.obj.localId) {
                                val _ = runConnectedSessionAction(host.session) {
                                    host.session.inspectObject(resolvedObj.localId)
                                }
                            }
                            openTool(ActiveWorldTool.BUILD_STUDIO)
                        },
                        onPlayMedia = {
                            val parcelMediaUrl = host.session.parcelMedia.value?.url?.takeIf { it.isNotBlank() }
                            if (parcelMediaUrl != null) {
                                val wasPlaying = host.parcelAudio.state.value.isMediaPlaying
                                host.parcelAudio.toggleMediaPlayback()
                                if (wasPlaying) "Stopped parcel media" else "Playing parcel media"
                            } else {
                                "No parcel media available"
                            }
                        },
                        onOpenMedia = {
                            val resolvedMedia = SharedMediaLogic.resolveMediaFace(liveObj, hit.faceIndex)
                            if (resolvedMedia != null) {
                                selectedPick = null
                                quickBuyTarget = null
                                activeTool = ActiveWorldTool.NONE
                                sharedMediaTarget = SharedMediaTarget(hit = hit, faceIndex = resolvedMedia.faceIndex)
                                null
                            } else {
                                val safeUrl = validatedExternalParcelMediaUrl(
                                    host.session.parcelMedia.value?.url.orEmpty(),
                                )
                                if (safeUrl != null) {
                                    val opened = runCatching {
                                        ctx.startActivity(
                                            Intent(Intent.ACTION_VIEW, safeUrl.toUri())
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }.isSuccess
                                    if (opened) "Opening parcel media" else "Unable to open parcel media"
                                } else {
                                    "No media available on $label"
                                }
                            }
                        },
                        onZoom = {
                            renderer.cameraRig.focusOn(
                                CameraFocusTarget(
                                    fallbackPosition = hit.worldPoint,
                                    localId = liveObj.localId,
                                    fullId = liveObj.fullId,
                                    displayName = label.takeIf { it.isNotBlank() },
                                ),
                            )
                        },
                    )
                    if (outcome.performHaptic) {
                        LinkpointHaptics.perform(
                            view = surfaceViewRef ?: hostWindowView,
                            effect = HapticEffect.VIEWPORT_QUICK_TOUCH,
                            enabled = host.hapticFeedbackEnabled.value,
                        )
                    }
                    quickTouchBanner = outcome.bannerMessage?.let { hit to it.asString(ctx) }
                }
            } else if (activeTool == ActiveWorldTool.BUILD_STUDIO && !hit.isAvatar) {
                host.session.clearObjectMediaFocus()
                LinkpointHaptics.perform(
                    view = surfaceViewRef ?: hostWindowView,
                    effect = HapticEffect.VIEWPORT_PICK,
                    enabled = host.hapticFeedbackEnabled.value,
                )
                if (buildMultiSelectMode) {
                    val tappedId = hit.obj.localId
                    buildMultiSelectedIds = if (tappedId in buildMultiSelectedIds) {
                        val remaining = buildMultiSelectedIds.filterNot { it == tappedId }
                        if (remaining.isEmpty()) listOf(tappedId) else remaining
                    } else {
                        buildMultiSelectedIds + tappedId
                    }
                    buildStudioTarget = hit to (buildStudioTarget?.second ?: BuildStudioTab.CREATE)
                } else {
                    val liveObj = host.session.scene.get(hit.obj.localId) ?: hit.obj
                    val resolvedObj = if (buildEditLinkedMode) {
                        liveObj
                    } else {
                        host.session.scene.linksetRoot(liveObj) ?: liveObj
                    }
                    val resolvedFace = if (resolvedObj.localId == liveObj.localId) hit.faceIndex else -1
                    selectBuildStudioObject(
                        nextObj = resolvedObj,
                        faceIndex = resolvedFace,
                        tab = buildStudioTarget?.second ?: BuildStudioTab.OBJECT,
                    )
                }
                quickTouchBanner = null
            } else {
                host.session.clearObjectMediaFocus()
                LinkpointHaptics.perform(
                    view = surfaceViewRef ?: hostWindowView,
                    effect = HapticEffect.VIEWPORT_PICK,
                    enabled = host.hapticFeedbackEnabled.value,
                )
                quickTouchBanner = null
                openPick(hit)
            }
        }
        renderer.onStylusContextMenu = { hit ->
            val targetId = hit.fullId ?: hit.obj.fullId
            if (!hit.isAvatar) {
                host.session.requestObjectProperties(hit.obj.localId, targetId)
            } else if (targetId != null) {
                host.session.requestAgentName(targetId)
            }
            LinkpointHaptics.perform(
                view = surfaceViewRef ?: hostWindowView,
                effect = HapticEffect.VIEWPORT_PICK,
                enabled = host.hapticFeedbackEnabled.value,
            )
            quickTouchBanner = null
            openPick(hit)
        }
        renderer.onWorldDoubleTap = { targetPos ->
            val action = host.doubleTapLandAction.value
            if (action != DoubleTapLandAction.NONE && host.session.state.value == ConnectionState.CONNECTED) {
                when (action) {
                    DoubleTapLandAction.LOCAL_TELEPORT -> {
                        val teleported = host.session.teleportLocal(targetPos.x, targetPos.y, targetPos.z)
                        if (teleported) {
                            LinkpointHaptics.perform(
                                view = surfaceViewRef ?: hostWindowView,
                                effect = HapticEffect.VIEWPORT_PICK,
                                enabled = host.hapticFeedbackEnabled.value,
                            )
                        }
                    }

                    DoubleTapLandAction.AUTO_PILOT_WALK -> {
                        val started = host.startWalkToWaypoint(
                            x = targetPos.x,
                            y = targetPos.y,
                            z = targetPos.z,
                        )
                        if (started) {
                            LinkpointHaptics.perform(
                                view = surfaceViewRef ?: hostWindowView,
                                effect = HapticEffect.VIEWPORT_PICK,
                                enabled = host.hapticFeedbackEnabled.value,
                            )
                        }
                    }

                    DoubleTapLandAction.NONE -> Unit
                }
            }
        }
        renderer.onHudMediaPick = { hit ->
            val targetId = hit.fullId ?: hit.obj.fullId
            host.session.requestObjectProperties(hit.obj.localId, targetId)
            quickTouchBanner = null
            selectedPick = null
            quickBuyTarget = null
            hudMenuOpen = false
            hudEditLayoutMode = false
            activeTool = ActiveWorldTool.NONE
            sharedMediaTarget = SharedMediaTarget(
                hit = hit,
                faceIndex = hit.faceIndex,
                isHud = true,
            )
        }
        renderer.onHudClickAction = { hit, clickAction ->
            val targetId = hit.fullId ?: hit.obj.fullId
            val liveObj = host.session.scene.get(hit.obj.localId)
                ?: targetId?.let { host.session.scene.findByFullId(it) }
                ?: hit.obj
            host.session.requestObjectProperties(liveObj.localId, targetId)
            val props = host.session.objectPropertiesFor(liveObj.localId, targetId)
            val label = props?.name?.takeIf { it.isNotBlank() }
                ?: targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                ?: ctx.getString(R.string.world_unnamed_object)
            when (clickAction) {
                ClickAction.PAY -> {
                    if (targetId == null) {
                        quickTouchBanner = hit to "Unable to pay $label"
                    } else {
                        quickTouchBanner = null
                        selectedPick = null
                        sharedMediaTarget = null
                        quickBuyTarget = null
                        hudMenuOpen = false
                        hudEditLayoutMode = false
                        val ownerId = props?.ownerId?.takeIf { it != UUID(0L, 0L) } ?: liveObj.ownerId
                        host.openPaymentModal(
                            PaymentTarget.InWorldObject(
                                id = targetId,
                                name = label,
                                localId = liveObj.localId,
                                ownerId = ownerId,
                            ),
                        )
                    }
                }

                ClickAction.BUY -> {
                    val resolvedHit = resolveLinksetRootHit(host.session.scene, hit, liveObj)
                    val resolvedTargetId = resolvedHit.fullId ?: resolvedHit.obj.fullId
                    if (resolvedTargetId == null) {
                        quickTouchBanner = resolvedHit to "Unable to buy $label"
                    } else {
                        if (resolvedHit.obj.localId != liveObj.localId) {
                            host.session.requestObjectProperties(resolvedHit.obj.localId, resolvedTargetId)
                        }
                        quickTouchBanner = null
                        selectedPick = null
                        sharedMediaTarget = null
                        hudMenuOpen = false
                        hudEditLayoutMode = false
                        activeTool = ActiveWorldTool.NONE
                        quickBuyTarget = resolvedHit
                    }
                }

                ClickAction.OPEN -> {
                    quickTouchBanner = null
                    sharedMediaTarget = null
                    quickBuyTarget = null
                    hudMenuOpen = false
                    hudEditLayoutMode = false
                    buildEditLinkedMode = false
                    val resolvedObj = host.session.scene.linksetRoot(liveObj) ?: liveObj
                    val resolvedHit = if (resolvedObj.localId == liveObj.localId) {
                        hit
                    } else {
                        hit.copy(obj = resolvedObj, fullId = resolvedObj.fullId, faceIndex = -1)
                    }
                    buildStudioTarget = resolvedHit to BuildStudioTab.CONTENTS
                    buildMultiSelectedIds = listOf(resolvedObj.localId)
                    if (resolvedObj.localId != liveObj.localId) {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.inspectObject(resolvedObj.localId)
                        }
                    }
                    openTool(ActiveWorldTool.BUILD_STUDIO)
                }

                ClickAction.PLAY -> {
                    val parcelMediaUrl = host.session.parcelMedia.value?.url?.takeIf { it.isNotBlank() }
                    val message = if (parcelMediaUrl != null) {
                        val wasPlaying = host.parcelAudio.state.value.isMediaPlaying
                        host.parcelAudio.toggleMediaPlayback()
                        if (wasPlaying) "Stopped parcel media" else "Playing parcel media"
                    } else {
                        "No parcel media available"
                    }
                    quickTouchBanner = hit to message
                }

                ClickAction.OPEN_MEDIA -> {
                    val resolvedMedia = SharedMediaLogic.resolveMediaFace(liveObj, hit.faceIndex)
                    if (resolvedMedia != null) {
                        quickTouchBanner = null
                        selectedPick = null
                        quickBuyTarget = null
                        hudMenuOpen = false
                        hudEditLayoutMode = false
                        activeTool = ActiveWorldTool.NONE
                        sharedMediaTarget = SharedMediaTarget(
                            hit = hit,
                            faceIndex = resolvedMedia.faceIndex,
                            isHud = true,
                        )
                    } else {
                        val safeUrl = validatedExternalParcelMediaUrl(
                            host.session.parcelMedia.value?.url.orEmpty(),
                        )
                        val message = if (safeUrl != null) {
                            val opened = runCatching {
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW, safeUrl.toUri())
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.isSuccess
                            if (opened) "Opening parcel media" else "Unable to open parcel media"
                        } else {
                            "No media available on $label"
                        }
                        quickTouchBanner = hit to message
                    }
                }

                else -> Unit
            }
        }
        renderer.onDiagnosticPick = { hits ->
            LinkpointHaptics.perform(
                view = surfaceViewRef ?: hostWindowView,
                effect = HapticEffect.VIEWPORT_PICK,
                enabled = host.hapticFeedbackEnabled.value,
            )
            diagnosticPickMode = false
            quickTouchBanner = null
            scope.launch {
                surfaceViewRef?.let { SnapshotCapture.captureBugReportSnapshot(it)?.let(host::updateCachedViewportSnapshot) }
            }
            for (hit in hits.take(6)) {
                val uuid = hit.obj.fullId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                if (uuid != null && (
                        hit.obj.category == app.linkpoint.core.diagnostics.SceneObjectCategory.SELF_AVATAR ||
                            hit.obj.category == app.linkpoint.core.diagnostics.SceneObjectCategory.OTHER_AVATAR
                        )
                ) {
                    host.session.requestAgentName(uuid)
                } else {
                    host.session.requestObjectProperties(hit.obj.localId, uuid)
                }
            }
            onOpenMoreDestination("DIAGNOSTICS")
        }
    }
}

@Composable
private fun WorldScreenState.WorldEngineLifecycleEffects() {
    LaunchedEffect(isActive, worldInputOverlaySuppressed) {
        host.worldInput.overlayOpen = if (isActive) worldInputOverlaySuppressed else false
    }
    LaunchedEffect(
        surfaceViewRef,
        camMode,
        isActive,
        windowHasFocus,
        anyOverlayOpen,
        dockedPanelOpen,
        textInputFocused,
        imeVisible,
        isInPip,
        theaterCockpitActive,
    ) {
        val shouldCapture = PointerCapturePolicy.shouldCapture(
            isMouselook = camMode == CameraMode.MOUSELOOK,
            worldActive = isActive,
            windowHasFocus = windowHasFocus,
            overlayOpen = anyOverlayOpen,
            textInputFocused = textInputFocused || imeVisible,
            isInPip = isInPip,
            dockedPanelOpen = dockedPanelOpen,
            theaterCockpitActive = theaterCockpitActive,
        )
        surfaceViewRef?.syncPointerCapture(shouldCapture)
    }
    LaunchedEffect(theaterCockpitActive, theaterCockpitTab) {
        if (!theaterCockpitActive) {
            theaterCockpitTab = TouchCockpitTab.TRACKPAD
        } else if (theaterCockpitTab != TouchCockpitTab.TRACKPAD) {
            fwdStepJob?.cancel()
            fwdStepJob = null
            strafeStepJob?.cancel()
            strafeStepJob = null
            turnStepJob?.cancel()
            turnStepJob = null
            upStepJob?.cancel()
            upStepJob = null
            stepFwd = 0
            stepStrafe = 0
            stepTurn = 0
            stepUp = 0
            touchJoystickState = TouchJoystickState.NEUTRAL
            host.worldInput.clearHeld()
        }
    }
    LaunchedEffect(isActive, anyOverlayOpen, surfaceViewRef, hudTouchRestoreNonce) {
        if (shouldRestoreViewportFocusAfterOverlayClose(
                isActive = isActive,
                isTouchMode = inputModeManager.inputMode == InputMode.Touch,
                anyOverlayOpen = anyOverlayOpen,
                textInputFocused = host.worldInput.textInputFocused,
            )
        ) {
            requestViewportFocus(clearComposeFocus = true)
        }
    }
    LaunchedEffect(isActive, imeVisible) {
        if (wasImeVisible && !imeVisible && isActive && !anyOverlayOpen) {
            requestViewportFocus(clearComposeFocus = true)
        }
        wasImeVisible = imeVisible
    }
    LaunchedEffect(isActive, viewportHoldsFocus) {
        host.worldInput.viewportFocused = isActive && viewportHoldsFocus
    }
    LaunchedEffect(isActive) {
        if (!isActive) {
            composeHudFocused = false
        }
    }

    AccessibleAutoDismissEffect(
        key = quickTouchBanner,
        baseTimeoutMs = 3_200L,
        containsText = true,
        containsControls = true,
        onDismiss = { quickTouchBanner = null },
    )
    DisposableEffect(renderer, host) {
        host.registerActiveRenderEngine(renderer)
        host.activeWorldCaptureHook = { includeScene, includeSnapshot, resolveMissingNames ->
            var sceneMd = ""
            var objCount = 0
            var drawnCount = 0
            if (includeScene) {
                val initial = renderer.captureSceneDiagnostics(
                    includeMeshIntegrityCheck = true,
                    includeAllRegionObjects = true,
                )
                val finalSnap = if (resolveMissingNames && initial.missingNameRequests.isNotEmpty()) {
                    host.resolveNamesForObjects(initial.missingNameRequests, maxRequests = 500, timeoutMs = 1500L)
                    renderer.captureSceneDiagnostics(
                        includeMeshIntegrityCheck = true,
                        includeAllRegionObjects = true,
                    )
                } else {
                    initial
                }
                sceneMd = SceneDiagnosticsFormatter.toFullSceneMarkdown(finalSnap)
                objCount = finalSnap.regionObjectCount
                drawnCount = finalSnap.drawnCount
            }
            val capturedSnap: CapturedSnapshot? = if (includeSnapshot && latestIsActive) {
                surfaceViewRef?.takeIf { it.isShown }?.let { SnapshotCapture.captureBugReportSnapshot(it) }
            } else {
                null
            }
            ViewerHost.CapturedWorldSceneBundle(
                sceneReportMarkdown = sceneMd,
                sceneObjectCount = objCount,
                sceneDrawnCount = drawnCount,
                snapshot = capturedSnap,
            )
        }
        onDispose {
            host.unregisterActiveRenderEngine(renderer)
            host.activeWorldCaptureHook = null
        }
    }

    // Back button closes diagnostic pick mode, HUD Adjust mode, snapshot preview, HUD menu, Cam sheet, shared media sheet, profile dialog, buy sheet, pick sheet, active bottom sheet, or expanded chat mini-feed first, then resets a decoupled camera.
    PredictiveBackHandler(enabled = isActive && (diagnosticPickMode || hudEditLayoutMode || showSnapshotPreview || hudMenuOpen || camControlsExpanded || visualLensTarget != null || radialProfileTarget != null || sharedMediaTarget != null || quickBuyTarget != null || selectedPick != null || activeTool != ActiveWorldTool.NONE || chatMiniFeedExpanded || isCameraDecoupled)) { progressFlow ->
        try {
            progressFlow.collect { event ->
                worldBackPreviewState.onEvent(
                    event = event,
                    reducedMotion = worldReducedMotion,
                )
            }
            when {
                diagnosticPickMode -> diagnosticPickMode = false

                hudEditLayoutMode -> hudEditLayoutMode = false

                showSnapshotPreview -> {
                    showSnapshotPreview = false
                    snapshotPreviewBitmap = null
                    snapshotPreviewIs360 = false
                    snapshotPreviewStudioBackdrop = StudioBackdropMode.WORLD
                }

                hudMenuOpen -> hudMenuOpen = false

                camControlsExpanded -> camControlsExpanded = false

                visualLensTarget != null -> visualLensTarget = null

                sharedMediaTarget != null -> {
                    sharedMediaTarget = null
                    host.session.clearObjectMediaFocus()
                }

                radialProfileTarget != null -> radialProfileTarget = null

                quickBuyTarget != null -> quickBuyTarget = null

                selectedPick != null -> selectedPick = null

                activeTool != ActiveWorldTool.NONE -> activeTool = ActiveWorldTool.NONE

                chatMiniFeedExpanded -> chatMiniFeedExpanded = false

                else -> {
                    renderer.cameraRig.resetToDefault(host.session.bodyYawRadians)
                }
            }
            worldBackPreviewState.onCompleted()
        } catch (e: CancellationException) {
            worldBackPreviewState.onCancelled(reducedMotion = worldReducedMotion)
            throw e
        }
    }
    GyroViewfinderLifecycleEffect(
        gyroViewfinder = gyroViewfinder,
        cameraRig = renderer.cameraRig,
        isWorldResumed = isWorldResumed,
        activeTool = activeTool,
        gyroViewfinderState = gyroViewfinderState,
        cameraPassthroughActive = cameraPassthroughState.active,
    )
    DisposableEffect(gyroController, renderer, owner, shouldTrackHandheldGyro) {
        gyroController.onGyroDelta = { deltaYaw, deltaPitch ->
            renderer.cameraRig.applyGyroDelta(deltaYaw, deltaPitch)
        }
        gyroController.onRecenter = {
            renderer.cameraRig.recenterGyro(host.session.bodyYawRadians)
        }
        fun syncGyroTracking(resumed: Boolean) {
            if (shouldTrackHandheldGyro && resumed) {
                gyroController.startTracking()
            } else {
                gyroController.stopTracking()
            }
        }
        syncGyroTracking(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> syncGyroTracking(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> gyroController.stopTracking()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            gyroController.stopTracking()
            gyroController.onGyroDelta = null
            gyroController.onRecenter = null
        }
    }
    LaunchedEffect(isInPip, syncWorldRenderState) {
        val currentState = owner.lifecycle.currentState
        syncWorldRenderState(
            currentState.isAtLeast(Lifecycle.State.RESUMED),
            currentState.isAtLeast(Lifecycle.State.STARTED),
            isInPip,
        )
    }
    DisposableEffect(owner, isActive, renderer, keepWorldInBackground, batterySaver) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> syncWorldRenderState(false, true, latestIsInPip)

                Lifecycle.Event.ON_RESUME -> syncWorldRenderState(true, true, latestIsInPip)

                Lifecycle.Event.ON_PAUSE -> syncWorldRenderState(
                    false,
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                    latestIsInPip,
                )

                Lifecycle.Event.ON_STOP -> syncWorldRenderState(false, false, latestIsInPip)

                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        val currentState = owner.lifecycle.currentState
        syncWorldRenderState(
            currentState.isAtLeast(Lifecycle.State.RESUMED),
            currentState.isAtLeast(Lifecycle.State.STARTED),
            latestIsInPip,
        )
        onDispose {
            owner.lifecycle.removeObserver(obs)
            host.worldInput.worldActive = false
            haltWorldInputs()
            renderer.stop()
        }
    }

    // Destroy Filament engine & GPU caches only when WorldScreen truly leaves composition (logout / option off).
    DisposableEffect(renderer) {
        onDispose {
            host.worldInput.worldActive = false
            host.worldInput.overlayOpen = false
            host.worldInput.viewportFocused = true
            haltWorldInputs()
            renderer.diagnosticPickMode = false
            renderer.onDiagnosticPick = null
            renderer.onWorldPick = null
            renderer.onStylusContextMenu = null
            renderer.onWorldDoubleTap = null
            renderer.doubleTapLandEnabled = false
            renderer.onWorldSecondaryPick = null
            renderer.onHudMediaPick = null
            renderer.onHudClickAction = null
            dragAndStylusState.clearAllJobs()
            renderer.destroy()
            if (engineHolder[0] === renderer) {
                engineHolder[0] = null
            }
            if (composedRendererHolder[0] === renderer) {
                composedRendererHolder[0] = null
            }
        }
    }
    LaunchedEffect(wornHuds) {
        detachedSessionHuds = reconcileDetachedSessionHuds(detachedSessionHuds, wornHuds)
    }
    LaunchedEffect(displayedHud) {
        if (displayedHud == null) {
            hudEditLayoutMode = false
            hudPanExpanded = false
        }
    }
}

@Composable
private fun WorldScreenState.WorldInputHandlerEffects() {
    LaunchedEffect(zoomInPressed) { if (zoomInPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(zoomOutPressed) { if (zoomOutPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(pitchUpPressed) { if (pitchUpPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(pitchDownPressed) { if (pitchDownPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }

    LaunchedEffect(isSeated, isFlying, scriptControls.hasVerticalCapture) {
        if (!shouldShowVerticalButtons(isSeated, scriptControls) || (!isFlying && !scriptControls.hasVerticalCapture)) {
            upStepJob?.cancel()
            stepUp = 0
        }
    }
    // Ensure rapid hardware nav-key taps (ACTION_DOWN + ACTION_UP between ticks) always produce a crisp step/turn.
    LaunchedEffect(host.worldInput, isWorldResumed, renderer) {
        if (!isWorldResumed) return@LaunchedEffect
        host.worldInput.movementPulses.collect { action ->
            when (remapHardwareMovementPulseForCameraMode(renderer.cameraRig.mode, action)) {
                WorldAction.MOVE_FORWARD -> pulseForwardStep(1, durationMs = KEY_TAP_PULSE_MS)
                WorldAction.MOVE_BACKWARD -> pulseForwardStep(-1, durationMs = KEY_TAP_PULSE_MS)
                WorldAction.STRAFE_LEFT -> pulseStrafeStep(1, durationMs = KEY_TAP_PULSE_MS)
                WorldAction.STRAFE_RIGHT -> pulseStrafeStep(-1, durationMs = KEY_TAP_PULSE_MS)
                WorldAction.TURN_LEFT -> pulseTurnStep(1, durationMs = KEY_TAP_PULSE_MS, orbitStepRad = KEY_TAP_TURN_RAD)
                WorldAction.TURN_RIGHT -> pulseTurnStep(-1, durationMs = KEY_TAP_PULSE_MS, orbitStepRad = KEY_TAP_TURN_RAD)
                WorldAction.JUMP_FLY_UP -> pulseVerticalStep(1, durationMs = KEY_TAP_PULSE_MS)
                WorldAction.CROUCH_FLY_DOWN -> pulseVerticalStep(-1, durationMs = KEY_TAP_PULSE_MS)
                else -> Unit
            }
        }
    }

    // Mouse scroll-wheel camera zoom gated on lifecycle resume.
    LaunchedEffect(host.worldInput, isWorldResumed, renderer) {
        if (!isWorldResumed) return@LaunchedEffect
        host.worldInput.mouseScrollZoom.collect { deltaMeters ->
            renderer.cameraRig.zoom(deltaMeters)
        }
    }

    // Discrete one-shot hardware keyboard & gamepad actions (Standard SL defaults, editable in Settings).
    LaunchedEffect(host.worldInput, isWorldResumed, renderer) {
        if (!isWorldResumed) return@LaunchedEffect
        host.worldInput.actions.collect { action ->
            when (action) {
                WorldAction.TOGGLE_FLY -> {
                    val nextFly = !host.session.isFlying.value
                    host.session.setFlying(nextFly)
                    if (!nextFly) {
                        upStepJob?.cancel()
                        stepUp = 0
                    }
                }

                WorldAction.TOGGLE_RUN -> {
                    val nextRun = !host.session.alwaysRun.value
                    if (!nextRun || !host.rlvaEnabled.value || host.session.rlva.canAlwaysRun()) {
                        host.session.setAlwaysRun(nextRun)
                    }
                }

                WorldAction.TOGGLE_MOUSELOOK -> {
                    renderer.cameraRig.toggleMouselook(host.session.bodyYawRadians)
                }

                WorldAction.RESET_CAMERA -> {
                    renderer.cameraRig.resetToDefault(host.session.bodyYawRadians)
                }

                WorldAction.INTERACT_RETICLE -> {
                    if (diagnosticPickMode) {
                        renderer.pickDiagnosticCenter()
                    } else if (!renderer.activateFocusedHudPrim()) {
                        renderer.pickCenter()?.let { hit ->
                            val targetId = hit.fullId ?: hit.obj.fullId
                            if (!hit.isAvatar) host.session.requestObjectProperties(hit.obj.localId, targetId)
                            openPick(hit)
                        }
                    }
                }

                WorldAction.RELEASE_CONTROLS -> {
                    host.session.releaseScriptControls()
                }

                WorldAction.SIT_OR_STAND -> {
                    if (host.session.state.value == ConnectionState.CONNECTED) {
                        if (host.session.isSeated.value) {
                            host.session.standUp()
                        } else {
                            val hit = renderer.pickCenter()
                            val targetId = resolveSitTargetId(hit)
                            if (hit != null && targetId != null) {
                                val sitOffset = WorldPicker.localSitOffset(hit, host.session.scene)
                                host.session.sitOn(targetId, sitOffset)
                            } else if (host.session.sitOnGround()) {
                                upStepJob?.cancel()
                                stepUp = 0
                            }
                        }
                    }
                }

                WorldAction.SIT_ON_GROUND -> {
                    if (host.session.state.value == ConnectionState.CONNECTED && !host.session.isGroundSitting.value && host.session.sitOnGround()) {
                        upStepJob?.cancel()
                        stepUp = 0
                    }
                }

                WorldAction.TOGGLE_VOICE_MUTE -> {
                    val voice = host.session.voice
                    if (voice.listenOnly.value) {
                        val hasMic = ctx.checkSelfPermission(
                            android.Manifest.permission.RECORD_AUDIO,
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            val fallbackMsg = ctx.getString(R.string.social_voice_status_failed)
                            val busyLabel = ctx.getString(R.string.voice_action_busy_switching)
                            val _ = host.voiceActionCoordinator.tryLaunch(
                                scope = this,
                                group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                                runningLabel = busyLabel,
                                formatFailure = { formatVoiceFailure(ctx, it, fallbackMsg) },
                            ) {
                                voice.rejoinActiveWithMicrophoneResult()
                            }
                        } else {
                            activeTool = ActiveWorldTool.VOICE_MIXER
                        }
                    } else {
                        voice.setMicrophoneMuted(!voice.microphoneMuted.value)
                    }
                }

                WorldAction.TOGGLE_MASTER_MUTE -> {
                    host.toggleMasterMute()
                }

                WorldAction.FOCUS_CHAT -> {
                    if (diagnosticPickMode) {
                        renderer.pickDiagnosticCenter()
                    } else if (!zenMode && selectedPick == null) {
                        runCatching { worldChatFocusRequester.requestFocus() }
                            .onFailure { onFocusChat() }
                    } else {
                        onFocusChat()
                    }
                }

                WorldAction.TOGGLE_ZEN_HUD -> onToggleZen()

                WorldAction.OPEN_QUICK_MENU -> {
                    val openDocked = currentOnOpenDockedPane
                    if (currentSplitCockpitDocked && openDocked != null) {
                        openDocked(SplitCockpitPane.SEARCH)
                    } else {
                        toggleTool(ActiveWorldTool.TOOLS_MENU)
                    }
                }

                else -> Unit
            }
        }
    }

    // Smooth ~60 Hz (or 30 Hz when power/adaptive capped) look/turn/zoom + immediate-edge & 10 Hz simulator AgentUpdate movement dispatch.
    LaunchedEffect(isWorldInputActive, renderer) {
        if (!isWorldInputActive) {
            haltWorldInputs()
            return@LaunchedEffect
        }
        var statsAccumMs = 0L
        var moveRefreshAccumMs = 0L
        var lastFwd = 0
        var lastStrafe = 0
        var lastUp = 0
        var lastTurn = 0
        var lastFly = host.session.isFlying.value
        var lastFast = false
        var lastMouselook = renderer.cameraRig.mode == CameraMode.MOUSELOOK
        var lastPrimaryFire = false
        var lastAvatarYaw = host.session.bodyYawRadians
        var cameraTurnPulseActive = false
        decoupledYawState.reset(lastAvatarYaw)
        launch {
            host.session.forcedYawEvents.collect { forcedYaw ->
                val wrappedYaw = CameraRig.wrapAngle(forcedYaw)
                renderer.cameraRig.applyForcedAvatarYaw(wrappedYaw)
                decoupledYawState.reset(wrappedYaw)
                lastAvatarYaw = wrappedYaw
                cameraTurnPulseActive = false
            }
        }
        while (true) {
            val stepMs = if (host.batterySaverEnabled.value || renderer.stats.targetFps <= 35) 33L else 16L
            val dt = stepMs / 1000f
            val curAxes = host.worldInput.axes.value
            val cfg = host.worldInput.config.value

            val uiTurn = when {
                leftPressed && !rightPressed -> 1
                rightPressed && !leftPressed -> -1
                else -> 0
            }
            val uiZoom = when {
                zoomInPressed && !zoomOutPressed -> 1f
                zoomOutPressed && !zoomInPressed -> -1f
                else -> 0f
            }
            val uiPitch = when {
                pitchUpPressed && !pitchDownPressed -> 1f
                pitchDownPressed && !pitchUpPressed -> -1f
                else -> 0f
            }

            // Continuous camera orbit / mouselook / zoom from keyboard chords, analog sticks, or held UI buttons.
            if (abs(curAxes.lookYaw) > 0.01f || abs(curAxes.lookPitch) > 0.01f) {
                renderer.cameraRig.orbit(
                    deltaYaw = -curAxes.lookYaw * 2.2f * dt,
                    deltaPitch = curAxes.lookPitch * 1.8f * dt,
                )
            }
            if (abs(uiPitch) > 0.01f) {
                renderer.nudgeCameraPitch(uiPitch * 1.4f * dt)
            }
            val stick = touchJoystickState
            val activeCamMode = renderer.cameraRig.mode
            val activeHwTurnAxis = remapHardwareTurnRateForCameraMode(activeCamMode, curAxes.turnYaw)
            val dpadStrafeActive = resolveDpadStrafeActive(
                theaterCockpitActive = theaterCockpitActive,
                mode = activeCamMode,
                preferredHorizontalMode = joystickHorizontalMode,
            )
            val touchHorizontal = resolveTouchHorizontalMovementForCameraMode(
                mode = activeCamMode,
                stick = stick,
                uiTurn = uiTurn,
                stepStrafe = stepStrafe,
                stepTurn = stepTurn,
                dpadStrafeActive = dpadStrafeActive,
            )
            val activeTurnRate = when {
                abs(activeHwTurnAxis) > ANALOG_TURN_THRESHOLD -> activeHwTurnAxis
                abs(touchHorizontal.activeTurnRate) > ANALOG_TURN_THRESHOLD -> touchHorizontal.activeTurnRate
                else -> 0f
            }
            val currentScriptControls = host.session.scriptControls.value
            val localTurnRate = resolveLocalTurnRate(activeTurnRate, currentScriptControls)
            if (abs(localTurnRate) > ANALOG_TURN_THRESHOLD && activeCamMode.couplesAvatarHeading) {
                renderer.cameraRig.applyLocomotionTurn(deltaYaw = localTurnRate * cfg.turnSpeedRadPerSec * dt)
            }
            val decoupledAvatarYaw = decoupledYawState.step(
                sessionBodyYaw = host.session.bodyYawRadians,
                coupled = activeCamMode.couplesAvatarHeading,
                activeTurnRate = localTurnRate,
                turnSpeedRadPerSec = cfg.turnSpeedRadPerSec,
                dt = dt,
                decoupledTurnActive = abs(localTurnRate) > ANALOG_TURN_THRESHOLD ||
                    (touchHorizontal.stepTurn != 0 && !isLocalTurnBlocked(touchHorizontal.stepTurn, currentScriptControls)),
            )
            val activeZoomRate = resolveActiveZoomRate(
                axes = curAxes,
                uiZoom = uiZoom,
                isMouselook = activeCamMode == CameraMode.MOUSELOOK,
                scriptControls = currentScriptControls,
            )
            if (abs(activeZoomRate) > 0.01f) {
                renderer.cameraRig.zoom(-activeZoomRate * 12f * dt)
            }

            val touchFwd = when {
                stick.active && stick.forwardDir != 0 -> stick.forwardDir
                fwdPressed && !backPressed -> 1
                backPressed && !fwdPressed -> -1
                else -> stepFwd
            }
            val touchStrafe = touchHorizontal.strafe
            val touchTurn = touchHorizontal.turn
            val currentFly = host.session.isFlying.value
            val touchUp = when {
                upPressed && !downPressed -> 1
                downPressed && !upPressed -> -1
                else -> stepUp
            }

            val currentMode = activeCamMode
            val isMouselook = currentMode == CameraMode.MOUSELOOK
            val remappedHw = remapHardwareMoveAxesForCameraMode(
                mode = currentMode,
                moveStrafe = curAxes.moveStrafe,
                turnYaw = curAxes.turnYaw,
            )

            val hwFwd = if (curAxes.moveForward > 0.01f) {
                1
            } else if (curAxes.moveForward < -0.01f) {
                -1
            } else {
                0
            }
            val hwStrafe = if (remappedHw.strafeAxis > 0.01f) {
                1
            } else if (remappedHw.strafeAxis < -0.01f) {
                -1
            } else {
                0
            }
            val hwUp = if (curAxes.moveUp > 0.01f) {
                1
            } else if (curAxes.moveUp < -0.01f) {
                -1
            } else {
                0
            }
            val hwTurn = analogTurnDirection(remappedHw.turnAxis)

            val fwd = if (hwFwd != 0) hwFwd else touchFwd
            val strafe = if (hwStrafe != 0) hwStrafe else touchStrafe
            val vertical = if (hwUp != 0) hwUp else touchUp
            val explicitTurn = if (hwTurn != 0) hwTurn else touchTurn
            val rlvaCanTempRunNow = !host.rlvaEnabled.value || host.session.rlva.canTempRun()
            val rlvaCanAlwaysRunNow = !host.rlvaEnabled.value || host.session.rlva.canAlwaysRun()
            val transientFast = stick.active && stick.runDetent && rlvaCanTempRunNow
            val fastMove = transientFast || (host.session.alwaysRun.value && rlvaCanAlwaysRunNow)
            val primaryFireActive = resolvePrimaryFireActive(
                touchFirePressed = touchFirePressed,
                hardwarePrimaryFire = curAxes.primaryFire,
                rightTriggerPressed = curAxes.rightTriggerPressed,
                isMouselook = isMouselook,
                scriptControls = currentScriptControls,
            )
            val hasInput = fwd != 0 || strafe != 0 || vertical != 0 || explicitTurn != 0 || primaryFireActive
            val stateChanged = fwd != lastFwd ||
                strafe != lastStrafe ||
                vertical != lastUp ||
                explicitTurn != lastTurn ||
                currentFly != lastFly ||
                fastMove != lastFast ||
                isMouselook != lastMouselook ||
                primaryFireActive != lastPrimaryFire

            moveRefreshAccumMs += stepMs
            val step = CameraRig.resolveMovementStep(
                mode = currentMode,
                cameraYaw = renderer.cameraRig.yaw,
                lockedYawOffset = renderer.cameraRig.lockedYawOffset,
                currentAvatarYaw = decoupledAvatarYaw,
                lastDispatchedAvatarYaw = lastAvatarYaw,
                hasMovementInput = hasInput,
                explicitTurn = explicitTurn,
                stateChanged = stateChanged,
                moveRefreshDue = moveRefreshAccumMs >= 96L,
                autoPilotIdle = host.session.autoPilot.value is AutoPilotState.Idle,
                cameraTurnPulseActive = cameraTurnPulseActive,
            )

            if (step.shouldDispatch) {
                moveRefreshAccumMs = 0L
                lastFwd = fwd
                lastStrafe = strafe
                lastUp = vertical
                lastTurn = explicitTurn
                lastFly = currentFly
                lastFast = fastMove
                lastMouselook = isMouselook
                lastPrimaryFire = primaryFireActive
                lastAvatarYaw = step.avatarYaw
                cameraTurnPulseActive = explicitTurn == 0 && step.headingChangedFromCamera
                val cameraHeadingOnly = !hasInput && !stateChanged
                host.setMouselookActive(isMouselook)
                host.session.setMovement(
                    forward = fwd,
                    strafe = strafe,
                    up = vertical,
                    yaw = step.avatarYaw,
                    fly = currentFly,
                    fast = transientFast,
                    turn = step.effectiveTurn,
                    mouselook = isMouselook,
                    primaryFire = primaryFireActive,
                    cameraHeadingOnly = cameraHeadingOnly,
                )
                decoupledYawState.onDispatched(step.avatarYaw)
            }

            statsAccumMs += stepMs
            if (statsAccumMs >= 96L) {
                statsAccumMs = 0L
                val hasActiveStatsConsumer =
                    host.performanceMonitorEnabled.value ||
                        host.showRenderStats.value ||
                        host.showLagMeter.value ||
                        host.mcpStatus.value is McpRuntimeStatus.Running ||
                        host.latestWorldStats.subscriptionCount.value > 0
                if (hasActiveStatsConsumer) {
                    host.updateLatestWorldStats(renderer.stats)
                }
                wornHuds = renderer.wornHuds
                displayedHud = renderer.displayedHudId
                visibleHudIds = renderer.visibleHudIds
                hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                if (displayedHud == null && hudEditLayoutMode) {
                    hudEditLayoutMode = false
                }
            }
            delay(stepMs)
        }
    }
}

@Composable
private fun WorldScreenState.WorldViewportAndOverlayHost() {
    val hudInsetModifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)

    LaunchedEffect(isActive, isInPip, anyOverlayOpen) {
        if (!isActive || isInPip || anyOverlayOpen) {
            dragAndStylusState.clearStylusHover()
        }
    }

    val worldDropTarget = remember(renderer, host, worldSnackbarHost, ctx) {
        dragAndStylusState.createDropTarget(
            context = ctx,
            renderer = renderer,
            host = host,
            scope = scope,
            onFeedback = { message, isError ->
                performHaptic(if (isError) HapticEffect.REJECT else HapticEffect.CONFIRM)
                val snackbarHost = worldSnackbarHost
                if (snackbarHost != null) {
                    scope.launch {
                        val _ = snackbarHost.showSnackbar(message)
                    }
                }
            },
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { dragAndStylusState.viewportOriginInRoot = it.positionInRoot() }
            .dragAndDropTarget(
                shouldStartDragAndDrop = InventoryDragPayload::hasInventoryMimeType,
                target = worldDropTarget,
            ),
    ) {
        WorldViewportSurface(boxScope = this)
        val showStandardWorldHud = isActive && !isInPip && !theaterCockpitActive
        if (showStandardWorldHud) {
            WorldViewportLabelsAndReticle(boxScope = this)
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(hudInsetModifier)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                            waitForUpOrCancellation(pass = PointerEventPass.Final)
                            if (shouldRestoreViewportFocusAfterHudTouch(
                                    isTouchMode = inputModeManager.inputMode == InputMode.Touch,
                                    anyOverlayOpen = currentAnyOverlayOpen,
                                    textInputFocused = host.worldInput.textInputFocused,
                                )
                            ) {
                                hudTouchRestoreNonce++
                            }
                        }
                    }
                    .onFocusChanged { focusState ->
                        composeHudFocused = focusState.hasFocus
                        if (!focusState.hasFocus) {
                            val wf = hostWindowView.findFocus()
                            surfaceHasViewFocus = wf == null || wf === surfaceViewRef
                        }
                    },
            ) {
                val isCompactPhone = maxWidth < HUD_COMPACT_PHONE_MAX_WIDTH
                val isNarrowActionStack = maxWidth < HUD_NARROW_ACTION_STACK_MAX_WIDTH
                val isCompactMinimap = maxWidth < HUD_COMPACT_MINIMAP_MAX_WIDTH
                val isCompactChatBar = maxWidth < HUD_COMPACT_CHAT_BAR_MAX_WIDTH
                val viewportMaxHeight = maxHeight
                val joystickDiameter = computeJoystickDiameter(
                    viewportWidthDp = maxWidth,
                    viewportHeightDp = maxHeight,
                )
                val bottomSlots = WorldHudSlotLayout.resolve(thumbstickPlacement)
                val pick = selectedPick
                val banner = quickTouchBanner
                val extraHudPadH = hudOverlayLayout.overlayExtraHorizontalInsetDp.dp
                val extraHudPadTop = hudOverlayLayout.overlayExtraTopInsetDp.dp
                val extraHudPadBottom = hudOverlayLayout.overlayExtraBottomInsetDp.dp
                val dockedViewportHostActive = !zenMode &&
                    pick == null &&
                    !showSnapshotPreview &&
                    (activeTool.presentationMode == WorldToolPresentationMode.DOCKED_VIEWPORT || camControlsExpanded)
                val dockedHostLayout = computeDockedToolHostLayout(
                    viewportWidthDp = maxWidth,
                    viewportHeightDp = maxHeight,
                    hudTopClearance = hudTopClearance,
                    extraTopPadding = extraHudPadTop,
                    extraHorizontalPadding = extraHudPadH,
                    extraBottomPadding = extraHudPadBottom,
                    expandedFullWidth = activeTool == ActiveWorldTool.PLACES && placesDestinationsExpanded,
                )
                val dockedTrailingDrawerActive = dockedViewportHostActive &&
                    dockedHostLayout.placement == DockedToolHostPlacement.TRAILING_SIDE_DRAWER
                val trailingDrawerClearance = if (dockedTrailingDrawerActive) {
                    dockedHostLayout.trailingReservedWidthDp
                } else {
                    0.dp
                }
                val topStartAvailableWidth = computeTopStartAvailableWidth(
                    viewportWidthDp = maxWidth,
                    topStartEndPadding = maxOf(topStartEndPadding, trailingDrawerClearance),
                )
                val chatBarVisible = !zenMode && pick == null
                val liveCaptionHeightPx = liveCaptionHeightPxState.intValue
                val chatInputBarHeightPx = chatInputBarHeightPxState.intValue
                val persistentBottomChromeVisible = liveCaptionHeightPx > 0 || chatInputBarHeightPx > 0
                val measuredBottomHudHeight = if (persistentBottomChromeVisible) {
                    val interItemSpacing = if (liveCaptionHeightPx > 0 && chatInputBarHeightPx > 0) 4.dp else 0.dp
                    with(density) { (liveCaptionHeightPx + chatInputBarHeightPx).toDp() } +
                        interItemSpacing + 12.dp + extraHudPadBottom
                } else {
                    0.dp
                }
                val hudBottomClearance = computeHudBottomClearance(
                    measuredBottomHudHeight = measuredBottomHudHeight,
                    bottomColumnVisible = chatBarVisible || persistentBottomChromeVisible,
                    extraBottomPadding = extraHudPadBottom,
                )
                val anyBottomSheetExpanded = camControlsExpanded ||
                    activeTool != ActiveWorldTool.NONE ||
                    pick != null ||
                    sharedMediaTarget != null ||
                    visualLensTarget != null ||
                    quickBuyTarget != null ||
                    chatMiniFeedExpanded

                val metrics = WorldHudLayoutMetrics(
                    maxWidth = maxWidth,
                    maxHeight = maxHeight,
                    isCompactPhone = isCompactPhone,
                    isNarrowActionStack = isNarrowActionStack,
                    isCompactMinimap = isCompactMinimap,
                    isCompactChatBar = isCompactChatBar,
                    viewportMaxHeight = viewportMaxHeight,
                    joystickDiameter = joystickDiameter,
                    bottomSlots = bottomSlots,
                    pick = pick,
                    banner = banner,
                    extraHudPadH = extraHudPadH,
                    extraHudPadTop = extraHudPadTop,
                    extraHudPadBottom = extraHudPadBottom,
                    dockedViewportHostActive = dockedViewportHostActive,
                    dockedHostLayout = dockedHostLayout,
                    dockedTrailingDrawerActive = dockedTrailingDrawerActive,
                    trailingDrawerClearance = trailingDrawerClearance,
                    topStartAvailableWidth = topStartAvailableWidth,
                    chatBarVisible = chatBarVisible,
                    hudBottomClearance = hudBottomClearance,
                    anyBottomSheetExpanded = anyBottomSheetExpanded,
                )
                val radarSuppressed = zenMode || capturing360 || dockedViewportHostActive
                LaunchedEffect(host.soundController, radarSuppressed) {
                    host.soundController.setRadarOverlaySuppressed(radarSuppressed)
                }
                SoundRadarOverlay(
                    blipsFlow = host.soundController.radarBlips,
                    visible = !radarSuppressed && audioSettings.isSoundRadarActive,
                    hudTopClearance = hudTopClearance,
                    hudBottomClearance = hudBottomClearance,
                    extraHudPadH = extraHudPadH,
                    extraHudPadTop = extraHudPadTop,
                    extraHudPadBottom = extraHudPadBottom,
                    trailingDrawerClearance = trailingDrawerClearance,
                )
                WorldHudTopOverlay(boxScope = this, metrics = metrics)
                WorldHudBottomControlsOverlay(boxScope = this, metrics = metrics)
                WorldDockedOverlayBand(boxScope = this, metrics = metrics)
                WorldModalToolSheetHost(boxScope = this, metrics = metrics)
            }
            WorldRadialAndCaptureOverlays(boxScope = this)
        }
        WorldTheaterAndSnapshotOverlays()
    }
}

@Composable
private fun WorldScreenState.WorldViewportSurface(
    boxScope: BoxScope,
) {
    with(boxScope) {
        val transparentSurfaceActive = cameraPassthroughState.active
        if (transparentSurfaceActive && showPrimarySurface) {
            CameraPassthroughPreviewLayer(
                lens = passthroughLens,
                lifecycleOwner = owner,
                onPreviewViewChanged = { passthroughPreviewViewRef = it },
                onCameraError = { err -> passthroughCameraError = err },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("world_camera_passthrough_preview"),
            )
        }
        key(renderEngineBackend, filamentGraphicsApi, transparentSurfaceActive) {
            key(selection.first) {
                if (selection.second.requestedBackend == renderEngineBackend &&
                    selection.second.requestedFilamentApi == filamentGraphicsApi
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics(mergeDescendants = false) {}
                            .testTag("world_surface_view"),
                    ) {
                        AndroidView(
                            factory = { c ->
                                WorldSurfaceView(c).also { sv ->
                                    if (transparentSurfaceActive) {
                                        sv.setZOrderMediaOverlay(true)
                                        sv.holder.setFormat(PixelFormat.TRANSLUCENT)
                                    } else {
                                        sv.setZOrderMediaOverlay(false)
                                        sv.holder.setFormat(PixelFormat.OPAQUE)
                                    }
                                    val baseVisibility = if (isActive) View.VISIBLE else View.GONE
                                    sv.visibility = if (hidePrimarySurfaceForExternal) View.GONE else baseVisibility
                                    surfaceViewRef = sv
                                    sv.onViewportFocusChanged = { gained ->
                                        surfaceHasViewFocus = gained
                                    }
                                    sv.onWindowFocusStateChanged = { newFocus ->
                                        surfaceHasViewFocus = newFocus == null || newFocus === sv
                                    }
                                    sv.onViewportTouchDown = {
                                        requestViewportFocus(clearComposeFocus = true)
                                    }
                                    sv.onStylusHover = { action, x, y ->
                                        dragAndStylusState.onStylusHover(
                                            action = action,
                                            x = x,
                                            y = y,
                                            enabled = latestIsActive && !latestIsInPip && !currentAnyOverlayOpen,
                                            renderer = renderer,
                                            host = host,
                                            scope = scope,
                                        )
                                    }
                                    sv.onStylusHoverPrimaryButton = { x, y ->
                                        if (latestIsActive && !latestIsInPip && !currentAnyOverlayOpen) {
                                            val _ = renderer.requestStylusContextPick(x, y)
                                        }
                                    }
                                    sv.onCapturedPointerDelta = { dx, dy ->
                                        renderer.cameraRig.handleTouchDrag(dx, dy)
                                    }
                                    sv.onCapturedPointerPrimaryAction = { pressed ->
                                        if (pressed) {
                                            val scriptControls = host.session.scriptControls.value
                                            if (scriptControls.hasButtonCapture) {
                                                touchFirePressed = true
                                            } else if (diagnosticPickMode) {
                                                val _ = renderer.pickDiagnosticCenter()
                                            } else if (!renderer.activateFocusedHudPrim()) {
                                                val hit = renderer.pickCenter()
                                                if (hit != null) {
                                                    val targetId = hit.fullId ?: hit.obj.fullId
                                                    if (!hit.isAvatar) {
                                                        host.session.requestObjectProperties(hit.obj.localId, targetId)
                                                    }
                                                    openPick(hit)
                                                } else {
                                                    touchFirePressed = true
                                                }
                                            }
                                        } else {
                                            touchFirePressed = false
                                        }
                                    }
                                    sv.onCapturedPointerScroll = { vscroll ->
                                        val _ = host.worldInput.dispatchMouseScrollDirect(vscroll)
                                    }
                                    sv.onMouseScroll = { vscroll ->
                                        host.worldInput.dispatchMouseScrollDirect(vscroll)
                                    }
                                    sv.onPointerCaptureStateChanged = { hasCapture ->
                                        host.worldInput.setPointerCaptured(hasCapture)
                                    }
                                    renderer.attach(sv)
                                    if (isActive && !anyOverlayOpen) {
                                        sv.post {
                                            if (sv.isAttachedToWindow && sv.isVisible && !composeHudFocused && !host.worldInput.textInputFocused) {
                                                sv.requestFocus()
                                            }
                                        }
                                    }
                                }
                            },
                            update = { sv ->
                                val desiredVisibility = if (showPrimarySurface) View.VISIBLE else View.GONE
                                if (sv.visibility != desiredVisibility) {
                                    sv.visibility = desiredVisibility
                                    if (desiredVisibility == View.VISIBLE && !anyOverlayOpen && !composeHudFocused && !host.worldInput.textInputFocused) {
                                        sv.post {
                                            if (sv.isAttachedToWindow && sv.isVisible && !composeHudFocused && !host.worldInput.textInputFocused) {
                                                sv.requestFocus()
                                            }
                                        }
                                    }
                                }
                                if (showPrimarySurface) {
                                    val currentFocus = hostWindowView.findFocus()
                                    if (currentFocus == null || currentFocus === sv) {
                                        surfaceHasViewFocus = true
                                    }
                                }
                            },
                            onRelease = { sv ->
                                sv.onStylusHover = null
                                sv.onStylusHoverPrimaryButton = null
                                sv.onMouseScroll = null
                                sv.syncPointerCapture(false)
                                if (surfaceViewRef === sv) {
                                    surfaceViewRef = null
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldViewportLabelsAndReticle(
    boxScope: BoxScope,
) {
    with(boxScope) {
        // Projected 2D hover text & avatar nameplate overlay: strictly above WorldSurfaceView
        // and beneath the RLVa vision-sphere scrim, center reticle, and HUD controls.
        ProjectedWorldLabelOverlay(
            labelsFlow = renderer.projectedWorldLabels,
            visible = !zenMode && !capturing360 && (effectiveShowHoverText || effectiveShowAvatarNameplates),
            allowAvatarNames = allowAvatarNames && !privacyShield.isActive,
        )

        ProjectedScriptErrorOverlay(
            badgesFlow = renderer.projectedScriptErrorBadges,
            visible = !zenMode && !capturing360,
            onSelectObject = { objectId ->
                selectedScriptDebugObjectId = objectId
                host.session.markScriptDebugRead(objectId)
                openTool(ActiveWorldTool.SCRIPT_DEBUG)
            },
        )

        ViewportHoverTooltipOverlay(
            hoveredTargetFlow = renderer.hoveredWorldTarget,
            visible = !zenMode && !capturing360 && !anyOverlayOpen && !pointerCaptured,
        )

        StylusHoverReticleOverlay(
            hoverState = dragAndStylusState.stylusHoverState,
            visible = !zenMode && !capturing360 && !anyOverlayOpen,
        )

        ViewportGizmoOverlay(
            stateFlow = renderer.projectedGizmoState,
            visible = !zenMode && !capturing360 && !anyOverlayOpen &&
                (activeTool == ActiveWorldTool.BUILD_STUDIO || activeTool == ActiveWorldTool.POSER),
            onModeChange = { gizmoMode = it },
            onCoordFrameToggle = {
                gizmoCoordFrame = if (gizmoCoordFrame == GizmoCoordFrame.WORLD) {
                    GizmoCoordFrame.LOCAL
                } else {
                    GizmoCoordFrame.WORLD
                }
            },
            onSnapToggle = { gizmoSnapEnabled = !gizmoSnapEnabled },
            topHudClearance = hudTopClearance,
        )

        dragAndStylusState.activeWorldDropPreview?.let { preview ->
            CockpitDropZoneOverlay(
                accepted = preview !is WorldDropAction.Rejected,
                label = preview.label.asString(),
                icon = preview.overlayIcon(),
                testTag = "world_drag_drop_overlay",
            )
        }

        // RLVa @setsphere vision-sphere vignette drawn over the 3D viewport and strictly beneath HUD / emergency controls.
        if (rlvaEnabled && rlvaVisionSphere.active) {
            val sphereAlpha = rlvaVisionSphere.computeOverlayAlpha(renderer.cameraRig.distance)
            val tintColor = Color(
                red = rlvaVisionSphere.tintRed.coerceIn(0f, 1f),
                green = rlvaVisionSphere.tintGreen.coerceIn(0f, 1f),
                blue = rlvaVisionSphere.tintBlue.coerceIn(0f, 1f),
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("rlva_vision_sphere_overlay"),
            ) {
                val maxRadius = maxOf(size.width, size.height) * 0.75f
                val centerAlpha = (sphereAlpha * 0.45f).coerceIn(0f, 0.85f)
                val edgeAlpha = maxOf(sphereAlpha, 0.25f).coerceIn(0f, 0.94f)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            tintColor.copy(alpha = centerAlpha),
                            tintColor.copy(alpha = edgeAlpha),
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                        radius = maxRadius.coerceAtLeast(1f),
                    ),
                )
            }
        }

        // Non-destructive Phototools viewfinder composition guides and live aspect-frame mask
        // drawn above WorldSurfaceView so PixelCopy captures never burn guides into saved images.
        PhototoolsCompositionOverlay(
            visible = activeTool == ActiveWorldTool.PHOTOTOOLS && !capturing360,
            guideMode = compositionGuideMode,
            showAspectFrameMask = showAspectFrameMask,
            resolution = selectedSnapshotResolution,
            customSnapshotSize = customSnapshotSize,
            deviceTier = deviceTier,
        )

        // Dual-ring center reticle crosshair in Mouselook or when using a game controller
        // (outer reticleHalo + inner primary ring holds >= 3.0:1 over both sunlit and dark 3D scenes).
        WorldCenterReticle(
            capturing360 = capturing360,
            isMouselook = renderer.cameraRig.mode == CameraMode.MOUSELOOK,
            hardwareActiveFlow = host.worldInput.hardwareActive,
        )
    }
}

@Composable
private fun WorldScreenState.WorldHudTopOverlay(
    boxScope: BoxScope,
    metrics: WorldHudLayoutMetrics,
) {
    val cs = MaterialTheme.colorScheme
    with(boxScope) {
        with(metrics) {
            // Slot 1 (Top-Start): Compact 3-pill essentials bar (Voice, Quick, Tools) + optional stats strip
            if (!zenMode) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .onSizeChanged { topHudHeightPx = it.height }
                        .padding(start = 8.dp + extraHudPadH, top = 8.dp + extraHudPadTop, end = topStartEndPadding),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val secondaryToolActive = activeTool in setOf(
                        ActiveWorldTool.TOOLS_MENU,
                        ActiveWorldTool.PHOTOTOOLS,
                        ActiveWorldTool.EEP_EDITOR,
                        ActiveWorldTool.POSER,
                        ActiveWorldTool.PLACES,
                        ActiveWorldTool.BODY_SHAPE,
                        ActiveWorldTool.OUTFITS,
                        ActiveWorldTool.AO,
                        ActiveWorldTool.RLVA_AUDIT,
                        ActiveWorldTool.LOVENSE_CONTROL,
                        ActiveWorldTool.AVATAR_HEALTH,
                        ActiveWorldTool.ANIMATION_EXPLORER,
                        ActiveWorldTool.SCRIPT_DEBUG,
                    ) || quickTouch || showRenderStats || showLagMeter || perfMonitorEnabled || miniMapState.visible || avatarPoseState.enabled || aoRuntime.enabled || (mcpStatus is McpRuntimeStatus.Running) || (rlvaEnabled && rlvaRestrictions.isNotEmpty()) || lovenseStatus.isActiveOutput
                    ThemedFlowActionRow(
                        horizontalSpacing = 6.dp,
                    ) {
                        AudioMuteHudChip(
                            muted = audioSettings.masterMuted,
                            onToggle = host::toggleMasterMute,
                            modifier = Modifier.testTag("world_audio_mute_chip"),
                        )
                        VoiceCockpitPill(
                            host = host,
                            onOpenControls = {
                                selectedPick = null
                                camControlsExpanded = false
                                val onOpenDockedPane = this@WorldHudTopOverlay.onOpenDockedPane
                                if (isSplitCockpitDocked && onOpenDockedPane != null) {
                                    if (activeTool == ActiveWorldTool.VOICE_MIXER) activeTool = ActiveWorldTool.NONE
                                    onOpenDockedPane(SplitCockpitPane.VOICE)
                                } else {
                                    activeTool = if (activeTool == ActiveWorldTool.VOICE_MIXER) ActiveWorldTool.NONE else ActiveWorldTool.VOICE_MIXER
                                }
                            },
                        )
                        LiveFaceHudChip(
                            state = liveFaceState,
                            onToggle = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onToggleLiveFace()
                            },
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.world_hud_quick_chip),
                            icon = Icons.Filled.Tune,
                            checked = activeTool == ActiveWorldTool.QUICK_PREFS,
                            accent = cs.primary,
                            playInteractionSound = false,
                            onClick = {
                                selectedPick = null
                                camControlsExpanded = false
                                lastToolTriggerFocus = quickPrefsTriggerFocusRequester
                                activeTool = if (activeTool == ActiveWorldTool.QUICK_PREFS) ActiveWorldTool.NONE else ActiveWorldTool.QUICK_PREFS
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .focusRequester(quickPrefsTriggerFocusRequester)
                                .testTag("world_quick_prefs_chip"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.shell_root_split_cockpit_tools),
                            icon = Icons.Filled.Apps,
                            checked = secondaryToolActive,
                            accent = cs.tertiary,
                            playInteractionSound = false,
                            onClick = {
                                selectedPick = null
                                camControlsExpanded = false
                                lastToolTriggerFocus = toolsMenuTriggerFocusRequester
                                activeTool = if (activeTool == ActiveWorldTool.TOOLS_MENU) ActiveWorldTool.NONE else ActiveWorldTool.TOOLS_MENU
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .focusRequester(toolsMenuTriggerFocusRequester)
                                .testTag("world_tools_menu_chip"),
                        )
                        WorldScriptDebugHudChip(
                            host = host,
                            active = activeTool == ActiveWorldTool.SCRIPT_DEBUG,
                            onClick = {
                                selectedPick = null
                                camControlsExpanded = false
                                if (activeTool == ActiveWorldTool.SCRIPT_DEBUG) {
                                    if (host.prefs.scriptDebugClearOnClose) {
                                        host.session.clearAllScriptDebug()
                                    }
                                    activeTool = ActiveWorldTool.NONE
                                } else {
                                    host.session.markScriptDebugRead(selectedScriptDebugObjectId)
                                    openTool(ActiveWorldTool.SCRIPT_DEBUG)
                                }
                            },
                        )
                        if (externalPresentationState.hasExternalDisplay && renderer.supportsExternalPresentationDisplay) {
                            val theaterModeCd = stringResource(R.string.world_theater_mode_cd)
                            ThemedHudChip(
                                label = stringResource(R.string.world_theater_mode_chip),
                                icon = Icons.Filled.Cast,
                                checked = externalPresentationState.isPresentingExternally,
                                accent = cs.primary,
                                playInteractionSound = false,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    host.toggleTheaterMode()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { contentDescription = theaterModeCd }
                                    .testTag("world_theater_mode_chip"),
                            )
                        }
                        if (stereoEnabled) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_hud_recenter_xr_chip),
                                active = true,
                                accent = cs.tertiary,
                                onClick = { xrManager.recenter() },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_xr_recenter_chip"),
                            )
                            ThemedHudChip(
                                label = stringResource(
                                    if (stereoHeadTrackingPaused) {
                                        R.string.world_xr_head_track_off
                                    } else {
                                        R.string.world_xr_head_track_on
                                    },
                                ),
                                checked = stereoHeadTrackingPaused,
                                accent = cs.primary,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    stereoHeadTrackingPaused = !stereoHeadTrackingPaused
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_xr_head_tracking_toggle"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_hud_exit_stereo_chip),
                                active = false,
                                onClick = { host.setStereoPreviewEnabled(false) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_xr_exit_chip"),
                            )
                        }
                        val phototoolsGyroActive = activeTool == ActiveWorldTool.PHOTOTOOLS &&
                            gyroViewfinderState.hasSensor &&
                            gyroViewfinderState.enabled
                        if (handheldGyroEnabled && !stereoEnabled && gyroController.hasRotationSensor && !phototoolsGyroActive) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_gyro_recenter_chip),
                                icon = Icons.Filled.MyLocation,
                                active = true,
                                accent = cs.primary,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    gyroController.recenter()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_gyro_recenter_chip"),
                            )
                        }
                        if (activeTool == ActiveWorldTool.PHOTOTOOLS && gyroViewfinderState.hasSensor) {
                            ThemedHudChip(
                                label = stringResource(R.string.phototools_gyro_viewfinder),
                                icon = Icons.Filled.ScreenRotation,
                                checked = gyroViewfinderState.enabled,
                                accent = cs.secondary,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    val next = !gyroViewfinderState.enabled
                                    gyroViewfinder.setEnabled(next)
                                    if (next) {
                                        renderer.cameraRig.beginGyroViewfinder()
                                    } else {
                                        renderer.cameraRig.endGyroViewfinder()
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_gyro_viewfinder_toggle"),
                            )
                            if (gyroViewfinderState.enabled) {
                                ThemedHudChip(
                                    label = stringResource(R.string.phototools_gyro_recenter),
                                    icon = Icons.Filled.CenterFocusStrong,
                                    enabled = !gyroViewfinderState.locked,
                                    onClick = {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        gyroViewfinder.recenter()
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("world_gyro_recenter_chip"),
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
                                    onClick = {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        val nextLocked = !gyroViewfinderState.locked
                                        if (!nextLocked) {
                                            renderer.cameraRig.beginGyroViewfinder()
                                        }
                                        gyroViewfinder.setLocked(nextLocked)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("world_gyro_lock_chip"),
                                )
                                ThemedHudChip(
                                    label = stringResource(
                                        if (capturingPhoto) {
                                            R.string.phototools_action_saving
                                        } else {
                                            R.string.phototools_gyro_shutter
                                        },
                                    ),
                                    icon = Icons.Filled.CameraAlt,
                                    active = true,
                                    accent = cs.primary,
                                    onClick = { if (!capturingPhoto) trigger2dSnapshot() },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("world_gyro_shutter_chip"),
                                )
                            }
                        }
                        if (shouldShowReleaseKeysChip(scriptControls)) {
                            val releaseKeysCd = stringResource(R.string.world_release_keys_cd)
                            ThemedHudChip(
                                label = stringResource(R.string.world_release_keys_chip),
                                icon = Icons.Filled.KeyOff,
                                active = true,
                                accent = cs.primary,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    host.session.releaseScriptControls()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { contentDescription = releaseKeysCd }
                                    .testTag("world_release_keys_chip"),
                            )
                        }
                        if (activeBeacon != null) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_world_action_beacon),
                                icon = Icons.Filled.Clear,
                                active = true,
                                accent = cs.tertiary,
                                onClick = { host.setActiveBeacon(null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("world_clear_beacon_chip"),
                            )
                        }
                        if (renderDebugFilter.hasActiveDiagnosticOverlays) {
                            val clearOverlaysCd = stringResource(R.string.world_clear_overlays_cd)
                            ThemedHudChip(
                                label = stringResource(R.string.world_clear_overlays_chip),
                                icon = Icons.Filled.Clear,
                                active = true,
                                accent = cs.error,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    host.clearDiagnosticOverlays()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { contentDescription = clearOverlaysCd }
                                    .testTag("world_clear_overlays_chip"),
                            )
                        }
                    }

                    WorldStatsAndPerformanceOverlay(
                        perfMonitorEnabled = perfMonitorEnabled,
                        showRenderStats = showRenderStats,
                        latestWorldStatsFlow = host.latestWorldStats,
                        preloadTelemetryFlow = host.predictivePreloadTelemetry,
                        vramBudgetMb = vramBudgetMb,
                        developerMode = developerMode,
                        onDisablePerfMonitor = { host.setPerformanceMonitorEnabled(false) },
                        maxOverlayWidth = topStartAvailableWidth,
                        showLagMeter = showLagMeter,
                        simTelemetry = simTelemetry,
                        regionName = currentRegion?.name,
                        onDisableLagMeter = { host.setShowLagMeter(false) },
                        assetTelemetryProvider = host::assetPipelineTelemetrySnapshot,
                        streamerStatsProvider = host::textureStreamerTelemetrySnapshot,
                        networkTelemetryProvider = host::networkTelemetrySnapshot,
                    )
                }
            }

            // Slot 2 (Top-End): 1-tap Zen 3D toggle (plus always-reachable MCP Kill Switch chip & Zen Notification Center badge)
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .onSizeChanged { topEndHudWidthPx = it.width }
                    .padding(top = 8.dp + extraHudPadTop, end = 8.dp + extraHudPadH, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (mcpStatus is McpRuntimeStatus.Running || mcpKillSwitchEngaged) {
                    McpHudKillSwitchChip(
                        killSwitchEngaged = mcpKillSwitchEngaged,
                        pendingCount = mcpPendingApprovals.size,
                        onKillSwitch = { host.triggerMcpKillSwitch("World HUD") },
                        onOpenCenter = {
                            selectedPick = null
                            lastToolTriggerFocus = mcpKillChipFocusRequester
                            if (zenMode) {
                                onToggleZen()
                            }
                            onOpenMoreDestination("MCP_AGENT")
                        },
                        modifier = Modifier.focusRequester(mcpKillChipFocusRequester),
                    )
                }
                if (zenMode) {
                    MasterAudioMuteButton(
                        muted = audioSettings.masterMuted,
                        onToggle = host::toggleMasterMute,
                        tonalFloating = true,
                        modifier = Modifier.testTag("world_zen_master_mute_button"),
                    )
                    NotificationBellButton(
                        host = host,
                        onClick = host::openNotificationDrawer,
                        tonalFloating = true,
                        testTagName = "world_zen_notifications_button",
                    )
                }
                WorldZenToggleButton(
                    zenMode = zenMode,
                    hapticsEnabled = hapticsEnabled,
                    onToggleZen = onToggleZen,
                    modifier = Modifier.testTag("world_zen_toggle"),
                )
            }

            // Non-interactive safe-margin guide when adjusting a 3D HUD attachment
            if (!zenMode && rlvaCanShowHud && hudEditLayoutMode && displayedHud != null) {
                val guideColor = cs.primary.copy(alpha = 0.42f)
                val cornerColor = cs.primary.copy(alpha = 0.78f)
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("world_hud_safe_rect_guide"),
                ) {
                    val minInsetPx = 16.dp.toPx()
                    val leftInset = maxOf(minInsetPx, size.width * hudOverlayLayout.horizontalPadding)
                    val rightInset = maxOf(minInsetPx, size.width * hudOverlayLayout.horizontalPadding)
                    val topInset = maxOf(minInsetPx, size.height * hudOverlayLayout.topPadding)
                    val bottomInset = maxOf(minInsetPx, size.height * hudOverlayLayout.bottomPadding)
                    val rectW = (size.width - leftInset - rightInset).coerceAtLeast(32.dp.toPx())
                    val rectH = (size.height - topInset - bottomInset).coerceAtLeast(32.dp.toPx())
                    val left = leftInset.coerceAtMost(size.width - rectW)
                    val top = topInset.coerceAtMost(size.height - rectH)
                    val right = left + rectW
                    val bottom = top + rectH
                    val cornerRad = 12.dp.toPx()
                    val strokePx = 1.25.dp.toPx()
                    drawRoundRect(
                        color = guideColor,
                        topLeft = Offset(left, top),
                        size = Size(rectW, rectH),
                        cornerRadius = CornerRadius(cornerRad, cornerRad),
                        style = Stroke(
                            width = strokePx,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f),
                        ),
                    )
                    val tickLen = 14.dp.toPx()
                    val tickStroke = 2.dp.toPx()
                    drawLine(cornerColor, Offset(left, top + cornerRad), Offset(left, top + tickLen), tickStroke)
                    drawLine(cornerColor, Offset(left + cornerRad, top), Offset(left + tickLen, top), tickStroke)
                    drawLine(cornerColor, Offset(right - tickLen, top), Offset(right - cornerRad, top), tickStroke)
                    drawLine(cornerColor, Offset(right, top + cornerRad), Offset(right, top + tickLen), tickStroke)
                    drawLine(cornerColor, Offset(left, bottom - tickLen), Offset(left, bottom - cornerRad), tickStroke)
                    drawLine(cornerColor, Offset(left + cornerRad, bottom), Offset(left + tickLen, bottom), tickStroke)
                    drawLine(cornerColor, Offset(right - tickLen, bottom), Offset(right - cornerRad, bottom), tickStroke)
                    drawLine(cornerColor, Offset(right, bottom - tickLen), Offset(right, bottom - cornerRad), tickStroke)
                }
            }

            // Slot 3 (Top-Center): Single-item priority banner queue (only highest-priority banner renders at a time; MCP approval stays visible in Zen mode)
            val activeTopBanner = WorldHudBannerQueue.selectHighestPriority(
                hudAdjustActive = !zenMode && rlvaCanShowHud && hudEditLayoutMode && displayedHud != null,
                diagnosticPickActive = !zenMode && diagnosticPickMode,
                mcpApprovalPending = mcpPendingApprovals.isNotEmpty(),
                lovenseConsentPending = !zenMode && !doNotDisturb && lovenseStatus.enabled && lovenseStatus.pendingPrompts.isNotEmpty(),
                griefGuardBannerVisible = !zenMode && (griefPanicShield.active || griefGuardState.latestBannerIncident != null),
                renderFallbackVisible = !zenMode && renderBackendStatus.showFallbackBanner,
                autopilotActive = !zenMode && (miniMapState.activeWaypoint != null || autoPilotState !is AutoPilotState.Idle),
                captureStatusVisible = !zenMode && !captureStatus.isNullOrBlank(),
                worldFrozen = freezeFrameEnabled && !capturingPhoto && !capturing360 && !retakingSnapshotPreview,
                cameraDecoupled = !zenMode && isCameraDecoupled,
            )
            LaunchedEffect(activeTopBanner) {
                if (activeTopBanner == null) {
                    topBannerHeightPx = 0
                }
            }
            val minimapTopClearance = computeMinimapTopClearance(
                hudTopClearance = hudTopClearance,
                measuredBannerHeight = if (activeTopBanner != null) with(density) { topBannerHeightPx.toDp() } else 0.dp,
                isCompactPhone = isCompactPhone,
                bannerActive = activeTopBanner != null,
            )
            val measuredRightBottomClusterHeight = if (bottomSlots.camFlyHorizontalAlignment == Alignment.End) {
                with(density) { actionClusterHeightPx.toDp() }
            } else {
                with(density) { movementPadHeightPx.toDp() }
            }
            val (_, fallbackMovementPadHeight) = computeMovementPadFallbackSizeDp(
                isNarrowToolbar = isNarrowActionStack,
                useDpad = movementControlStyle == MovementControlStyle.DPAD,
                autoHideWhenIdle = bottomSlots.autoHideWhenIdle,
                movementPadRevealed = movementPadRevealed,
                joystickDiameterDp = joystickDiameter,
            )
            val fallbackRightBottomHeight = if (bottomSlots.camFlyHorizontalAlignment == Alignment.End) {
                if (isNarrowActionStack) 156.dp else 102.dp
            } else {
                fallbackMovementPadHeight
            }
            val bottomReservedForMinimap = if (!zenMode && !imeVisible) {
                hudBottomClearance + maxOf(measuredRightBottomClusterHeight, fallbackRightBottomHeight) + HUD_SLOT_VERTICAL_GUTTER
            } else {
                hudBottomClearance + HUD_SLOT_VERTICAL_GUTTER
            }
            val minimapBudget = computeMinimapBudget(
                viewportWidthDp = maxWidth,
                availableHeightDp = (viewportMaxHeight - minimapTopClearance - bottomReservedForMinimap).coerceAtLeast(0.dp),
                isPanned = miniMapState.isPanned,
            )
            val topBannerMaxWidth = computeTopBannerMaxWidth(
                viewportWidthDp = maxWidth,
                minimapVisible = !zenMode && miniMapState.visible && !anyBottomSheetExpanded,
                minimapWidthDp = minimapBudget.widthDp,
                trailingOcclusionWidthDp = trailingDrawerClearance,
            )
            if (activeTopBanner != null) {
                WorldTopCenterBannerSlot(
                    activeTopBanner = activeTopBanner,
                    zenMode = zenMode,
                    hudTopClearance = hudTopClearance,
                    topBannerMaxWidth = topBannerMaxWidth,
                    onHeightChanged = { topBannerHeightPx = it },
                    host = host,
                    renderer = renderer,
                    wornHuds = wornHuds,
                    displayedHud = displayedHud,
                    hudScalePercent = hudScalePercent,
                    onHudScalePercentChange = { hudScalePercent = it },
                    onExitHudEditLayoutMode = { hudEditLayoutMode = false },
                    onCancelDiagnosticPick = { diagnosticPickMode = false },
                    mcpStatus = mcpStatus,
                    mcpKillSwitchEngaged = mcpKillSwitchEngaged,
                    mcpPendingApprovals = mcpPendingApprovals,
                    mcpKillChipFocusRequester = mcpKillChipFocusRequester,
                    renderBackendStatus = renderBackendStatus,
                    onOpenGraphicsSettings = onOpenGraphicsSettings,
                    miniMapState = miniMapState,
                    autoPilotState = autoPilotState,
                    captureStatus = captureStatus,
                    captureInProgress = capturingPhoto || capturing360,
                    onDismissCaptureStatus = { captureStatus = null },
                    onResumeFreezeFrame = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        setFreezeFrameEnabled(false)
                    },
                    camMode = camMode,
                    camFocusTarget = camFocusTarget,
                    griefPanicShield = griefPanicShield,
                    griefGuardState = griefGuardState,
                    onOpenGriefGuardTray = {
                        selectedPick = null
                        activeTool = ActiveWorldTool.GRIEF_GUARD_TRAY
                    },
                )
            }

            // Floating 3D Mini-Map HUD (automatically hidden while any bottom sheet or chat mini-feed is expanded)
            if (!zenMode) {
                WorldMinimapHud(
                    host = host,
                    miniMapState = miniMapState,
                    cameraYawFlow = renderer.cameraRig.yawFlow,
                    rlvaEnabled = rlvaEnabled,
                    showMinimap = !anyBottomSheetExpanded && !dockedTrailingDrawerActive,
                    topClearance = minimapTopClearance,
                    endPadding = 10.dp + extraHudPadH,
                    compact = isCompactMinimap,
                    canvasSizeOverride = minimapBudget.canvasSizeDp,
                    collapsedToPill = minimapBudget.collapsedToPill,
                    minimapRestoreFocusRequester = toolsMenuTriggerFocusRequester,
                    onOpenAboutLand = { onOpenMoreDestination("PARCEL") },
                    onOpenWorldMap = onOpenWorldMap,
                )
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldDockedOverlayBand(
    boxScope: BoxScope,
    metrics: WorldHudLayoutMetrics,
) {
    val cs = MaterialTheme.colorScheme
    with(boxScope) {
        with(metrics) {
            if (!zenMode && (isSeated || banner != null || pick != null || dockedViewportHostActive)) {
                val (fallbackMovementPadWidth, fallbackMovementPadHeight) = computeMovementPadFallbackSizeDp(
                    isNarrowToolbar = isNarrowActionStack,
                    useDpad = movementControlStyle == MovementControlStyle.DPAD,
                    autoHideWhenIdle = bottomSlots.autoHideWhenIdle,
                    movementPadRevealed = movementPadRevealed,
                    joystickDiameterDp = joystickDiameter,
                )
                val fallbackActionClusterWidth = computeActionClusterFallbackWidthDp(
                    compactActionRows = isNarrowActionStack,
                    isSeated = isSeated,
                    isGroundSitting = isGroundSitting,
                    isFlying = isFlying,
                    hasWornHud = displayedHud != null && rlvaCanShowHud,
                    hudAdjustActive = hudEditLayoutMode,
                )
                val estimatedMinClusterHeight = if (bottomSlots.autoHideWhenIdle && !movementPadRevealed) {
                    102.dp
                } else {
                    fallbackMovementPadHeight
                }
                val bottomCenterBandBottomPadding = computeBottomCenterBandBottomPadding(
                    hudBottomClearance = hudBottomClearance,
                    measuredMovementPadHeight = with(density) { movementPadHeightPx.toDp() },
                    measuredActionClusterHeight = with(density) { actionClusterHeightPx.toDp() },
                    isCompactPhone = isCompactPhone,
                    bottomClustersVisible = !imeVisible,
                    minClusterHeight = estimatedMinClusterHeight,
                    viewportWidthDp = maxWidth,
                    measuredMovementPadWidth = if (movementPadWidthPx > 0) with(density) { movementPadWidthPx.toDp() } else fallbackMovementPadWidth,
                    measuredActionClusterWidth = if (actionClusterWidthPx > 0) with(density) { actionClusterWidthPx.toDp() } else fallbackActionClusterWidth,
                    clusterEdgePadding = HUD_BOTTOM_CLUSTER_EDGE_PADDING + extraHudPadH,
                    trailingOcclusionWidthDp = trailingDrawerClearance,
                )
                val dockedBottomSheetActive = dockedViewportHostActive && !dockedTrailingDrawerActive
                val showBottomCenterBand = isSeated || banner != null || pick != null || dockedBottomSheetActive
                if (showBottomCenterBand) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(
                                start = 12.dp,
                                end = if (dockedTrailingDrawerActive) maxOf(12.dp, trailingDrawerClearance) else 12.dp,
                                top = 12.dp,
                                bottom = if (pick != null || dockedBottomSheetActive) 12.dp else bottomCenterBandBottomPadding,
                            )
                            .widthIn(max = if (dockedBottomSheetActive) dockedHostLayout.widthDp else 480.dp)
                            .fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isSeated) {
                            val standLockedState = stringResource(R.string.world_rlva_locked_state)
                            ThemedButton(
                                enabled = isStandUpButtonEnabled(
                                    isConnected = isConnected,
                                    rlvaCanUnsit = rlvaCanUnsit,
                                ),
                                onClick = {
                                    if (host.session.state.value == ConnectionState.CONNECTED && host.session.standUp()) {
                                        performHaptic(HapticEffect.CONFIRM)
                                    }
                                },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = cs.tertiaryContainer.copy(alpha = 0.94f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
                                    contentColor = cs.onTertiaryContainer,
                                ),
                                border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.7f)),
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 128.dp, minHeight = 48.dp)
                                    .semantics {
                                        if (!rlvaCanUnsit) {
                                            stateDescription = standLockedState
                                        }
                                    }
                                    .testTag("world_stand_up_button"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.EventSeat,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Text(stringResource(R.string.world_world_action_stand), style = MaterialTheme.typography.titleSmall)
                            }
                        }

                        if (banner != null && pick == null) {
                            WorldQuickTouchBanner(
                                message = banner.second,
                                onOpenMenu = {
                                    quickTouchBanner = null
                                    openPick(banner.first)
                                },
                            )
                        }

                        if (pick != null && selectedPickPresentation == WorldPickPresentation.ACTION_SHEET) {
                            val complexityReport = pick.fullId?.let { renderer.avatarComplexityOf(it) }
                            WorldActionSheet(
                                host = host,
                                hit = pick,
                                avatarComplexity = complexityReport,
                                onFocusCamera = { target ->
                                    renderer.cameraRig.focusOn(target)
                                    selectedPick = null
                                },
                                onOpenBuildStudio = { targetHit, tab ->
                                    buildEditLinkedMode = false
                                    val resolvedObj = host.session.scene.linksetRoot(targetHit.obj) ?: targetHit.obj
                                    val resolvedHit = if (resolvedObj.localId == targetHit.obj.localId) {
                                        targetHit
                                    } else {
                                        targetHit.copy(obj = resolvedObj, fullId = resolvedObj.fullId, faceIndex = -1)
                                    }
                                    buildStudioTarget = resolvedHit to tab
                                    buildMultiSelectedIds = listOf(resolvedObj.localId)
                                    if (resolvedObj.localId != targetHit.obj.localId) {
                                        val _ = runConnectedSessionAction(host.session) {
                                            host.session.inspectObject(resolvedObj.localId)
                                        }
                                    }
                                    openTool(ActiveWorldTool.BUILD_STUDIO)
                                },
                                onOpenSharedMedia = { targetHit, faceIndex ->
                                    selectedPick = null
                                    sharedMediaTarget = SharedMediaTarget(hit = targetHit, faceIndex = faceIndex)
                                },
                                onScanSign = { targetHit ->
                                    selectedPick = null
                                    val targetId = targetHit.fullId ?: targetHit.obj.fullId
                                    val props = targetId?.let { host.session.objectProperties.value[it] }
                                        ?: host.session.objectPropertiesFor(targetHit.obj.localId, targetId)
                                    val label = props?.name?.takeIf { it.isNotBlank() }
                                        ?: targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                                        ?: ctx.getString(R.string.world_unnamed_object)
                                    visualLensTarget = VisualLensSessionTarget.PrimSign(
                                        hit = targetHit,
                                        displayName = label,
                                        faceIndex = targetHit.faceIndex.coerceAtLeast(0),
                                    )
                                },
                                onDismiss = { selectedPick = null },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (dockedBottomSheetActive) {
                            WorldDockedToolContent(metrics)
                        }
                    }
                }

                if (dockedTrailingDrawerActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = dockedHostLayout.topClearanceDp,
                                end = HUD_DOCKED_SIDE_DRAWER_MARGIN + extraHudPadH,
                                bottom = HUD_DOCKED_SIDE_DRAWER_MARGIN + extraHudPadBottom,
                                start = if (activeTool == ActiveWorldTool.PLACES && placesDestinationsExpanded) {
                                    HUD_DOCKED_SIDE_DRAWER_MARGIN + extraHudPadH
                                } else {
                                    0.dp
                                },
                            )
                            .width(dockedHostLayout.widthDp)
                            .heightIn(max = dockedHostLayout.maxHeightDp)
                            .testTag("world_docked_trailing_drawer_slot"),
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        WorldDockedToolContent(metrics)
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldHudBottomControlsOverlay(
    boxScope: BoxScope,
    metrics: WorldHudLayoutMetrics,
) {
    val cs = MaterialTheme.colorScheme
    with(boxScope) {
        with(metrics) {
            // Slot 4 (Bottom Thumb-Zone): Configurable Movement Pad + opposing compact Cam/Fly cluster
            if (zenMode || imeVisible) {
                LaunchedEffect(zenMode, imeVisible) {
                    if (zenMode || imeVisible) {
                        movementPadWidthPx = 0
                        movementPadHeightPx = 0
                        actionClusterWidthPx = 0
                        actionClusterHeightPx = 0
                    }
                }
            }
            if (!zenMode && !imeVisible) {
                WorldMovementPadOverlay(
                    host = host,
                    bottomSlots = bottomSlots,
                    extraHudPadH = extraHudPadH,
                    trailingDrawerClearance = trailingDrawerClearance,
                    hudBottomClearance = hudBottomClearance,
                    hudEditLayoutMode = hudEditLayoutMode,
                    hardwareInputEnabled = inputConfig.keyboardEnabled || inputConfig.gamepadEnabled,
                    chatMiniFeedExpanded = chatMiniFeedExpanded,
                    movementPadRevealed = movementPadRevealed,
                    onMovementPadRevealedChange = { movementPadRevealed = it },
                    movementControlStyle = movementControlStyle,
                    camMode = camMode,
                    alwaysRun = alwaysRun,
                    rlvaCanAlwaysRun = rlvaCanAlwaysRun,
                    hapticsEnabled = hapticsEnabled,
                    joystickHorizontalMode = joystickHorizontalMode,
                    isNarrowActionStack = isNarrowActionStack,
                    joystickDiameter = joystickDiameter,
                    onTouchJoystickStateChange = { touchJoystickState = it },
                    onPulseForwardStep = ::pulseForwardStep,
                    onPulseTurnStep = ::pulseTurnStep,
                    onPulseStrafeStep = ::pulseStrafeStep,
                    fwdInteraction = fwdInteraction,
                    leftInteraction = leftInteraction,
                    rightInteraction = rightInteraction,
                    backInteraction = backInteraction,
                    onSizeChanged = { w, h ->
                        movementPadWidthPx = w
                        movementPadHeightPx = h
                    },
                )

                // Opposing bottom-corner clean cluster: Fly + Cam bottom-sheet trigger (+ Up/Down only while flying, HUD only when worn)
                WorldCamFlyActionCluster(
                    host = host,
                    renderer = renderer,
                    bottomSlots = bottomSlots,
                    extraHudPadH = extraHudPadH,
                    trailingDrawerClearance = trailingDrawerClearance,
                    hudBottomClearance = hudBottomClearance,
                    chatMiniFeedExpanded = chatMiniFeedExpanded,
                    displayedHud = displayedHud,
                    rlvaCanShowHud = rlvaCanShowHud,
                    hudPanExpanded = hudPanExpanded,
                    onHudPanExpandedChange = { hudPanExpanded = it },
                    hudEditLayoutMode = hudEditLayoutMode,
                    onHudEditLayoutModeChange = { hudEditLayoutMode = it },
                    onHudScalePercentChange = { hudScalePercent = it },
                    isNarrowActionStack = isNarrowActionStack,
                    isSeated = isSeated,
                    isFlying = isFlying,
                    isConnected = isConnected,
                    isGroundSitting = isGroundSitting,
                    parcelAllowsFly = parcelAllowsFly,
                    rlvaCanFly = rlvaCanFly,
                    rlvaCanSitGround = rlvaCanSitGround,
                    rlvaCanUnsit = rlvaCanUnsit,
                    hapticsEnabled = hapticsEnabled,
                    scriptControls = scriptControls,
                    upInteraction = upInteraction,
                    downInteraction = downInteraction,
                    onPulseVerticalStep = ::pulseVerticalStep,
                    onCancelVerticalStep = {
                        upStepJob?.cancel()
                        stepUp = 0
                    },
                    camMode = camMode,
                    touchFirePressed = touchFirePressed,
                    onTouchFirePressedChange = { touchFirePressed = it },
                    camControlsExpanded = camControlsExpanded,
                    onToggleCameraControls = { setCameraControlsExpanded(!camControlsExpanded) },
                    isCameraDecoupled = isCameraDecoupled,
                    localHoverHeight = localHoverHeight,
                    visibleHudIds = visibleHudIds,
                    wornHuds = wornHuds,
                    detachedSessionHuds = detachedSessionHuds,
                    onOpenHudMenu = { hudMenuOpen = true },
                    onSizeChanged = { w, h ->
                        actionClusterWidthPx = w
                        actionClusterHeightPx = h
                    },
                )
            }

            if (!zenMode) {
                sharedMediaTarget?.let { target ->
                    SharedMediaSheet(
                        host = host,
                        hit = target.hit,
                        initialFaceIndex = target.faceIndex,
                        onFocusCamera = { pos ->
                            renderer.cameraRig.focusOn(pos)
                        },
                        onDismiss = {
                            sharedMediaTarget = null
                            host.session.clearObjectMediaFocus()
                        },
                        isHud = target.isHud,
                    )
                }
                visualLensTarget?.let { lensTarget ->
                    VisualLensHost(
                        host = host,
                        target = lensTarget,
                        surfaceViewProvider = { surfaceViewRef },
                        onDismiss = { visualLensTarget = null },
                    )
                }
                quickBuyTarget?.let { rawBuyHit ->
                    val objectProperties by host.session.objectProperties.collectAsState()
                    val rawBuyTargetId = rawBuyHit.fullId ?: rawBuyHit.obj.fullId
                    val liveBuyObj = if (!rawBuyHit.isAvatar && rawBuyTargetId != null) {
                        host.session.scene.findByFullId(rawBuyTargetId) ?: rawBuyHit.obj
                    } else {
                        rawBuyHit.obj
                    }
                    val buyHit = resolveLinksetRootHit(host.session.scene, rawBuyHit, liveBuyObj)
                    val buyTargetId = buyHit.fullId ?: buyHit.obj.fullId
                    val buyProps = buyTargetId?.let { objectProperties[it] }
                        ?: host.session.objectPropertiesFor(buyHit.obj.localId, buyTargetId)
                    val buyDisplayName = buyProps?.name?.takeIf { it.isNotBlank() }
                        ?: buyTargetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.world_unnamed_object)
                    LaunchedEffect(buyHit, buyProps) {
                        if (buyProps == null) {
                            delay(5_000L)
                            quickBuyTarget = null
                            quickTouchBanner = buyHit to "Unable to load sale details for $buyDisplayName"
                        } else if (!buyProps.isForSale) {
                            quickBuyTarget = null
                            quickTouchBanner = buyHit to "$buyDisplayName is not for sale"
                        }
                    }
                    if (buyProps != null && buyProps.isForSale) {
                        ObjectBuySheet(
                            host = host,
                            hit = buyHit,
                            props = buyProps,
                            displayName = buyDisplayName,
                            onDismiss = { quickBuyTarget = null },
                            onPurchased = { msg ->
                                quickBuyTarget = null
                                quickTouchBanner = buyHit to msg
                            },
                        )
                    }
                }
            }

            // Persistent 3D local chat bar anchored at the bottom (lifts flush above soft keyboard via shell IME insets),
            // with the opt-in draggable 2-line live captions overlay stacked directly above it.
            val liveCaptionState by host.voiceLiveCaptions.state.collectAsState()
            val liveVoiceState by host.session.voice.state.collectAsState()
            val showLiveCaptionsOverlay = liveCaptionState.supported &&
                liveCaptionState.enabled &&
                (liveVoiceState == app.linkpoint.core.voice.VoiceSessionState.CONNECTED || liveCaptionState.hasTranscript)
            val showBottomChatColumn = (chatBarVisible && activeTool.presentationMode != WorldToolPresentationMode.DOCKED_VIEWPORT && !camControlsExpanded) ||
                showLiveCaptionsOverlay
            if (showBottomChatColumn) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 8.dp + extraHudPadH,
                            end = 8.dp + extraHudPadH,
                            top = 6.dp,
                            bottom = 6.dp + extraHudPadBottom,
                        )
                        .widthIn(max = 680.dp),
                ) {
                    if (showLiveCaptionsOverlay) {
                        DisposableEffect(Unit) {
                            onDispose { liveCaptionHeightPxState.intValue = 0 }
                        }
                        VoiceLiveCaptionOverlay(
                            host = host,
                            modifier = Modifier
                                .onSizeChanged { liveCaptionHeightPxState.intValue = it.height }
                                .alpha(if (hudEditLayoutMode) 0.45f else 1f),
                        )
                    }
                    if (chatBarVisible && activeTool.presentationMode != WorldToolPresentationMode.DOCKED_VIEWPORT && !camControlsExpanded) {
                        DisposableEffect(Unit) {
                            onDispose { chatInputBarHeightPxState.intValue = 0 }
                        }
                        WorldChatBar(
                            host = host,
                            focusRequester = worldChatFocusRequester,
                            onOpenFullChat = onFocusChat,
                            onMessageSent = { requestViewportFocus(clearComposeFocus = false) },
                            onDismissed = {
                                if (shouldRestoreViewportFocusAfterChatDismissal(
                                        isActive = isActive,
                                        anyOverlayOpen = anyOverlayOpen,
                                        textInputFocused = host.worldInput.textInputFocused,
                                        isTouchMode = inputModeManager.inputMode == InputMode.Touch,
                                        composeHudFocused = composeHudFocused,
                                    )
                                ) {
                                    requestViewportFocus(clearComposeFocus = true)
                                }
                            },
                            compactLayout = isCompactChatBar,
                            feedExpanded = chatMiniFeedExpanded,
                            onFeedExpandedChange = { expanded ->
                                applyOverlayState(currentOverlayState().setChatMiniFeedExpanded(expanded))
                            },
                            onInputBarHeightChanged = { chatInputBarHeightPxState.intValue = it },
                            modifier = Modifier
                                .then(
                                    if (chatMiniFeedExpanded) {
                                        Modifier.predictiveBackSheetPreview(
                                            progress = worldBackPreviewState.progress,
                                            reducedMotion = worldReducedMotion,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .alpha(if (hudEditLayoutMode) 0.45f else 1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldDockedToolContent(
    metrics: WorldHudLayoutMetrics,
) {
    val cs = MaterialTheme.colorScheme
    with(metrics) {
        if (dockedViewportHostActive) {
            val look = LocalLinkpointLook.current
            val peekHeightDp = DockedViewportDetentMath.heightForDetent(
                detent = DockedViewportDetent.PEEK,
                viewportHeight = viewportMaxHeight,
            )
            val expandedHeightDp = DockedViewportDetentMath.heightForDetent(
                detent = DockedViewportDetent.EXPANDED,
                viewportHeight = viewportMaxHeight,
            )
            val targetDetentHeight = DockedViewportDetentMath.heightForDetent(
                detent = dockedDetent,
                viewportHeight = viewportMaxHeight,
            )
            val liveHeightDp = (targetDetentHeight - with(density) { dockedDragDeltaPx.toDp() })
                .coerceIn(peekHeightDp, expandedHeightDp)
            val animatedDockMaxHeight by animateDpAsState(
                targetValue = targetDetentHeight,
                label = "world_docked_host_height",
            )
            val effectiveDockMaxHeight = when {
                dockedTrailingDrawerActive -> dockedHostLayout.maxHeightDp
                activeTool == ActiveWorldTool.PLACES && placesDestinationsExpanded -> dockedHostLayout.maxHeightDp
                isDockedDragging -> liveHeightDp
                else -> animatedDockMaxHeight
            }
            val dockedPeekCollapsed = if (!dockedTrailingDrawerActive && isDockedDragging) {
                liveHeightDp <= peekHeightDp + 16.dp
            } else {
                dockedDetent == DockedViewportDetent.PEEK
            }

            fun applyDockedDetent(next: DockedViewportDetent) {
                if (next != dockedDetent) {
                    performHaptic(HapticEffect.SLIDER_STEP)
                }
                dockedDetent = next
                if (next != DockedViewportDetent.PEEK) {
                    lastNonPeekDetent = next
                }
            }

            fun toggleDockedPeek() {
                applyDockedDetent(
                    DockedViewportDetentMath.togglePeek(
                        current = dockedDetent,
                        lastNonPeekDetent = lastNonPeekDetent,
                    ),
                )
            }

            val dragHandleCd = stringResource(R.string.world_tool_dock_drag_handle_cd)
            val detentStateLabel = when (dockedDetent) {
                DockedViewportDetent.PEEK -> stringResource(R.string.world_tool_dock_detent_peek)
                DockedViewportDetent.COMPACT -> stringResource(R.string.world_tool_dock_detent_compact)
                DockedViewportDetent.EXPANDED -> stringResource(R.string.world_tool_dock_detent_expanded)
            }
            val dragState = rememberDraggableState { delta ->
                dockedDragDeltaPx += delta
            }

            ThemedDockedSheetSurface(
                accentColor = cs.primary,
                paneTitleText = dragHandleCd,
                showDragHandle = false,
                applyNavigationBarsPadding = true,
                applyImePadding = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = effectiveDockMaxHeight)
                    .imePadding()
                    .consumeUnconsumedScrollEvents()
                    .predictiveBackSheetPreview(
                        progress = worldBackPreviewState.progress,
                        reducedMotion = worldReducedMotion,
                    )
                    .testTag("world_docked_tool_host"),
                dragHandle = if (dockedTrailingDrawerActive) {
                    null
                } else {
                    { handleStyle, defaultHandleColor ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(
                                    role = Role.Button,
                                    onClickLabel = dragHandleCd,
                                ) {
                                    applyDockedDetent(DockedViewportDetentMath.nextCycleDetent(dockedDetent))
                                }
                                .draggable(
                                    orientation = Orientation.Vertical,
                                    state = dragState,
                                    onDragStarted = {
                                        isDockedDragging = true
                                        dockedDragDeltaPx = 0f
                                    },
                                    onDragStopped = { velocity ->
                                        val finalHeight = (targetDetentHeight - with(density) { dockedDragDeltaPx.toDp() })
                                            .coerceIn(peekHeightDp, expandedHeightDp)
                                        isDockedDragging = false
                                        dockedDragDeltaPx = 0f
                                        applyDockedDetent(
                                            DockedViewportDetentMath.resolveSnapDetent(
                                                currentHeight = finalHeight,
                                                velocityPxPerSec = velocity,
                                                viewportHeight = viewportMaxHeight,
                                            ),
                                        )
                                    },
                                )
                                .semantics {
                                    contentDescription = dragHandleCd
                                    stateDescription = detentStateLabel
                                }
                                .testTag("world_docked_drag_handle"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                ThemedSheetDragHandle(
                                    style = handleStyle,
                                    color = if (isDockedDragging) cs.primary else defaultHandleColor,
                                    secondaryColor = cs.secondary,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                ) {
                                    for (detent in DockedViewportDetent.entries) {
                                        Box(
                                            modifier = Modifier
                                                .size(4.dp)
                                                .background(
                                                    if (detent == dockedDetent) {
                                                        cs.primary
                                                    } else {
                                                        cs.outline.copy(alpha = 0.4f)
                                                    },
                                                    look.badgeShape,
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("world_active_tool_sheet"),
                ) {
                    CompositionLocalProvider(LocalPanelHeaderFocusRequester provides activeDrawerFocusRequester) {
                        when {
                            camControlsExpanded -> {
                                val camSheetTitle = stringResource(R.string.world_cam_sheet_title)
                                ThemedToolPanel(
                                    title = camSheetTitle,
                                    subtitle = stringResource(camMode.labelRes()),
                                    accentColor = cs.primary,
                                    onClose = { camControlsExpanded = false },
                                    playCloseSound = false,
                                    closeTestTag = "world_cam_sheet_close",
                                    closeContentDescription = stringResource(
                                        R.string.world_cam_sheet_close_cd,
                                    ),
                                    showBody = !dockedPeekCollapsed,
                                    headerActions = {
                                        ThemedButton(
                                            onClick = {
                                                performHaptic(HapticEffect.CHIP_TAP)
                                                renderer.cameraRig.resetToDefault(
                                                    host.session.bodyYawRadians,
                                                )
                                            },
                                            variant = ThemedButtonVariant.TEXT,
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("world_cam_reset_default"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.RestartAlt,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.camera_snap_reset_default))
                                        }
                                        ThemedToolPanelCollapseButton(
                                            collapsed = dockedPeekCollapsed,
                                            onToggle = ::toggleDockedPeek,
                                            testTag = "world_cam_collapse_toggle",
                                        )
                                    },
                                    scrollableBody = true,
                                    embeddedInSheet = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics { paneTitle = camSheetTitle }
                                        .testTag("world_cam_bottom_sheet"),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("world_camera_controls_panel"),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        WorldCameraControlsSheetContent(
                                            host = host,
                                            renderer = renderer,
                                            camMode = camMode,
                                            savedCameraBookmarks = savedCameraBookmarks,
                                            savedCustomSnap = savedCustomSnap,
                                            onSavedCustomSnapChange = { savedCustomSnap = it },
                                            pitchUpInteraction = pitchUpInteraction,
                                            pitchDownInteraction = pitchDownInteraction,
                                            zoomOutInteraction = zoomOutInteraction,
                                            zoomInInteraction = zoomInInteraction,
                                            localHoverHeight = localHoverHeight,
                                        )
                                    }
                                }
                            }

                            activeTool == ActiveWorldTool.QUICK_PREFS -> QuickPrefsDrawer(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                hasGyroSensor = gyroController.hasRotationSensor,
                                stereoEnabled = stereoEnabled,
                                onRecenterGyro = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    gyroController.recenter()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.AO -> WorldAoDrawer(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.ANIMATION_EXPLORER -> AnimationExplorerPanel(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.PHOTOTOOLS -> WorldPhototoolsDrawer(
                                onOpenVisualLens = {
                                    activeTool = ActiveWorldTool.NONE
                                    visualLensTarget = VisualLensSessionTarget.ViewportLens
                                },
                                onHideHud = {
                                    activeTool = ActiveWorldTool.NONE
                                    onToggleZen()
                                },
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.EEP_EDITOR -> EepEditorDialog(
                                host = host,
                                onDismiss = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.POSER -> PoserDrawer(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                selectedGroupOverride = poserSelectedGroup,
                                onSelectGroupOverride = { poserSelectedGroup = it },
                                selectedBoneOverride = poserSelectedBone,
                                onSelectBoneOverride = { poserSelectedBone = it },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.PLACES -> PlacesDrawer(
                                host = host,
                                onDismiss = {
                                    activeTool = ActiveWorldTool.NONE
                                    host.closePlacesDrawer()
                                },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                onDestinationsExpandedChanged = { placesDestinationsExpanded = it },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.BODY_SHAPE -> BodyShapeStudioSheet(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.OUTFITS -> OutfitLookbookSheet(
                                host = host,
                                onClose = { activeTool = ActiveWorldTool.NONE },
                                embeddedInSheet = true,
                                collapsedOverride = dockedPeekCollapsed,
                                onToggleCollapsedOverride = ::toggleDockedPeek,
                                onCaptureViewportBitmap = {
                                    surfaceViewRef?.let { SnapshotCapture.captureSurfaceBitmap(it) }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            activeTool == ActiveWorldTool.BUILD_STUDIO -> {
                                val targetHit = buildStudioTarget?.first
                                val initialTab = buildStudioTarget?.second ?: BuildStudioTab.CREATE
                                BuildStudioSheet(
                                    host = host,
                                    selectedObject = targetHit?.obj,
                                    initialFaceIndex = targetHit?.faceIndex ?: -1,
                                    initialTab = initialTab,
                                    multiSelectEnabled = buildMultiSelectMode,
                                    selectedLocalIds = buildMultiSelectedIds,
                                    editLinkedEnabled = buildEditLinkedMode,
                                    onToggleMultiSelect = { enabled ->
                                        buildMultiSelectMode = enabled
                                        if (enabled) {
                                            buildEditLinkedMode = false
                                            val currentObj = buildStudioTarget?.first?.obj
                                            if (currentObj != null) {
                                                val rootObj = host.session.scene.linksetRoot(currentObj)
                                                if (rootObj != null && rootObj.localId != currentObj.localId) {
                                                    selectBuildStudioObject(rootObj)
                                                }
                                            }
                                            if (buildMultiSelectedIds.isEmpty()) {
                                                buildStudioTarget?.first?.obj?.localId?.let {
                                                    buildMultiSelectedIds = listOf(it)
                                                }
                                            }
                                        }
                                    },
                                    onToggleEditLinked = { enabled ->
                                        buildEditLinkedMode = enabled
                                        if (enabled) {
                                            buildMultiSelectMode = false
                                        } else {
                                            val currentObj = buildStudioTarget?.first?.obj
                                            if (currentObj != null) {
                                                val rootObj = host.session.scene.linksetRoot(currentObj)
                                                if (rootObj != null && rootObj.localId != currentObj.localId) {
                                                    selectBuildStudioObject(rootObj)
                                                }
                                            }
                                        }
                                    },
                                    onSelectObject = { nextObj ->
                                        selectBuildStudioObject(nextObj)
                                    },
                                    onSelectTab = { nextTab ->
                                        buildStudioTarget =
                                            buildStudioTarget?.let { it.first to nextTab }
                                                ?: (null to nextTab)
                                    },
                                    onLinkSelected = {
                                        if (buildMultiSelectedIds.size >= 2) {
                                            // Last selected prim is root; ObjectLink expects root prim first.
                                            val rootId = buildMultiSelectedIds.last()
                                            val ordered = listOf(rootId) + buildMultiSelectedIds.dropLast(1)
                                            if (runConnectedSessionAction(host.session) {
                                                    host.session.linkObjects(ordered)
                                                }
                                            ) {
                                                buildMultiSelectedIds = listOf(rootId)
                                            }
                                        }
                                    },
                                    onClearMultiSelect = {
                                        buildMultiSelectedIds = targetHit?.obj?.localId?.let { listOf(it) } ?: emptyList()
                                    },
                                    onClose = {
                                        activeTool = ActiveWorldTool.NONE
                                        buildStudioTarget = null
                                        buildMultiSelectMode = false
                                        buildMultiSelectedIds = emptyList()
                                        buildEditLinkedMode = false
                                    },
                                    externalBatchPositionHistory = buildBatchPositionHistory,
                                    externalTransformSyncRevision = buildExternalTransformSyncRevision,
                                    embeddedInSheet = true,
                                    collapsedOverride = dockedPeekCollapsed,
                                    onToggleCollapsedOverride = ::toggleDockedPeek,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            activeTool == ActiveWorldTool.SCRIPT_DEBUG -> {
                                WorldScriptDebugSheetHost(
                                    host = host,
                                    selectedObjectId = selectedScriptDebugObjectId,
                                    onSelectObjectTab = { nextId ->
                                        selectedScriptDebugObjectId = nextId
                                        host.session.markScriptDebugRead(nextId)
                                    },
                                    onInspectSceneObject = { obj ->
                                        selectBuildStudioObject(obj, tab = BuildStudioTab.CONTENTS)
                                        openTool(ActiveWorldTool.BUILD_STUDIO)
                                    },
                                    onClose = {
                                        activeTool = ActiveWorldTool.NONE
                                    },
                                    collapsedOverride = dockedPeekCollapsed,
                                    onToggleCollapsedOverride = ::toggleDockedPeek,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldPhototoolsDrawer(
    onOpenVisualLens: () -> Unit,
    onHideHud: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    PhototoolsDrawer(
        host = host,
        cameraRig = renderer.cameraRig,
        capturing = capturingPhoto,
        captureStatus = captureStatus,
        selectedFormat = selectedSnapshotFormat,
        selectedResolution = selectedSnapshotResolution,
        onSelectFormat = { selectedSnapshotFormat = it },
        onSelectResolution = { selectedSnapshotResolution = it },
        compositionGuideMode = compositionGuideMode,
        onSelectCompositionGuideMode = { compositionGuideMode = it },
        showAspectFrameMask = showAspectFrameMask,
        onToggleAspectFrameMask = { showAspectFrameMask = it },
        customSnapshotSize = customSnapshotSize,
        onCustomSnapshotSizeChange = { customSnapshotSize = it },
        onCapture2d = { trigger2dSnapshot() },
        onUploadSnapshotToSl = { triggerUploadSnapshotToSl() },
        onCapture360 = { trigger360Panorama() },
        onOpenEepEditor = {
            if (canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
                activeTool = ActiveWorldTool.EEP_EDITOR
            }
        },
        onOpenVisualLens = onOpenVisualLens,
        onHideHud = onHideHud,
        onCameraChanged = {},
        onClose = onClose,
        embeddedInSheet = true,
        collapsedOverride = collapsedOverride,
        onToggleCollapsedOverride = onToggleCollapsedOverride,
        gyroViewfinderState = gyroViewfinderState,
        onToggleGyroViewfinder = { enabled ->
            performHaptic(HapticEffect.CHIP_TAP)
            gyroViewfinder.setEnabled(enabled)
            if (enabled) {
                renderer.cameraRig.beginGyroViewfinder()
            } else {
                renderer.cameraRig.endGyroViewfinder()
            }
        },
        onRecenterGyroViewfinder = {
            performHaptic(HapticEffect.CHIP_TAP)
            gyroViewfinder.recenter()
        },
        onToggleGyroLock = {
            performHaptic(HapticEffect.CHIP_TAP)
            val nextLocked = !gyroViewfinderState.locked
            if (!nextLocked) {
                renderer.cameraRig.beginGyroViewfinder()
            }
            gyroViewfinder.setLocked(nextLocked)
        },
        onGyroSensitivityChange = { gyroViewfinder.setSensitivity(it) },
        onGyroDutchRollChange = { gyroViewfinder.setDutchRollEnabled(it) },
        captureMode = phototoolsCaptureMode,
        onSelectCaptureMode = { phototoolsCaptureMode = it },
        videoRecordingSupported = renderer.supportsViewportVideoRecording,
        videoRecordingStateFlow = renderer.videoRecordingState,
        studioLightThermalCapActive = studioLightThermalCapActive,
        liveDofFocusDistanceMetersFlow = renderer.liveDofFocusDistanceMeters,
        freezeFrameEnabled = freezeFrameEnabled,
        onToggleFreezeFrame = { enabled ->
            performHaptic(HapticEffect.CHIP_TAP)
            setFreezeFrameEnabled(enabled)
        },
        cameraPassthroughState = cameraPassthroughState,
        cameraPassthroughNotice = cameraPassthroughNotice,
        onSelectStudioBackdrop = ::selectStudioBackdrop,
        onToggleCameraPassthroughLens = ::toggleCameraPassthroughLens,
        onRecenterCameraPassthrough = ::recenterCameraPassthrough,
        selectedVideoResolution = selectedVideoResolution,
        onSelectVideoResolution = { selectedVideoResolution = it },
        selectedVideoAudioMode = selectedVideoAudioMode,
        onSelectVideoAudioMode = { selectedVideoAudioMode = it },
        onStartVideoRecording = {
            performHaptic(HapticEffect.CHIP_TAP)
            val started = renderer.startVideoRecording(
                resolution = selectedVideoResolution,
                metadata = currentSnapshotMetadata(),
                audioMode = selectedVideoAudioMode,
            )
            if (started) {
                setFreezeFrameEnabled(false)
            } else {
                performHaptic(HapticEffect.REJECT)
            }
        },
        onStopVideoRecording = {
            performHaptic(HapticEffect.CHIP_TAP)
            renderer.stopVideoRecording(VideoStopReason.USER_STOPPED)
        },
        onShareVideoClip = { clip ->
            performHaptic(HapticEffect.CHIP_TAP)
            val launched = ViewportVideoMediaStore.launchVideoShareIntent(
                context = ctx,
                clip = clip,
                chooserTitle = ctx.getString(R.string.phototools_video_share_chooser),
            )
            if (!launched) {
                performHaptic(HapticEffect.REJECT)
                captureStatus = ctx.getString(R.string.phototools_video_share_failed)
            }
        },
        selectedReplayWindowSeconds = selectedReplayWindowSeconds,
        onSelectReplayWindowSeconds = { selectedReplayWindowSeconds = it },
        onArmReplayBuffer = armReplayBufferAction,
        onDisarmReplayBuffer = disarmReplayBufferAction,
        onSaveReplayClip = saveReplayClipAction,
        onPreviewCameraRail = previewCameraRailAction,
        onRecordCameraRail = recordCameraRailAction,
        onStopCameraRail = stopCameraRailAction,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorldScreenState.WorldModalToolSheetHost(
    boxScope: BoxScope,
    metrics: WorldHudLayoutMetrics,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val pictureInPictureEnabled by host.pictureInPictureEnabled.collectAsState()
    with(boxScope) {
        with(metrics) {
            // Bottom Sheet: Camera Modes & Categorized World Tools Modal Sheets (never top-anchored)
            if (!zenMode && pick == null) {
                if (!showSnapshotPreview && activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET) {
                    val toolSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    val isToolsMenu = activeTool == ActiveWorldTool.TOOLS_MENU
                    val modalToolPaneTitle = when (activeTool) {
                        ActiveWorldTool.TOOLS_MENU -> stringResource(R.string.world_tools_sheet_title)
                        ActiveWorldTool.VOICE_MIXER -> stringResource(R.string.social_voice_title)
                        ActiveWorldTool.RLVA_AUDIT -> "RLVa Status & Audit"
                        ActiveWorldTool.LOVENSE_CONTROL -> stringResource(R.string.settings_lovense_sheet_title)
                        ActiveWorldTool.AVATAR_HEALTH -> stringResource(R.string.world_avatar_health_title)
                        ActiveWorldTool.GRIEF_GUARD_TRAY -> stringResource(R.string.world_grief_guard_tray_title)
                        else -> stringResource(R.string.world_tools_sheet_title)
                    }
                    WorldModalToolSheet(
                        onDismissRequest = { activeTool = ActiveWorldTool.NONE },
                        isToolsMenu = isToolsMenu,
                        paneTitleText = modalToolPaneTitle,
                        sheetState = toolSheetState,
                        accentColor = cs.primary,
                        closeTestTag = "world_tools_close_button",
                        playTransitionSound = false,
                        headerFocusRequester = activeDrawerFocusRequester,
                        modifier = Modifier
                            .testTag(if (isToolsMenu) "world_tools_drawer" else "world_active_tool_sheet")
                            .predictiveBackSheetPreview(
                                progress = worldBackPreviewState.progress,
                                reducedMotion = worldReducedMotion,
                            ),
                    ) {
                        when (activeTool) {
                            ActiveWorldTool.TOOLS_MENU -> {
                                WorldToolsMenuSheetContent(
                                    avatarPoseEnabled = avatarPoseState.enabled,
                                    aoEnabled = aoRuntime.enabled,
                                    aoSlotShortLabel = stringResource(aoRuntime.detectedSlot.shortLabelRes()),
                                    activeTool = activeTool,
                                    miniMapVisible = miniMapState.visible,
                                    quickTouch = quickTouch,
                                    statsVisible = showRenderStats || perfMonitorEnabled,
                                    lagMeterVisible = showLagMeter,
                                    pictureInPictureEnabled = pictureInPictureEnabled,
                                    developerMode = developerMode,
                                    diagnosticPickMode = diagnosticPickMode,
                                    rlvaEnabled = rlvaEnabled,
                                    rlvaRestrictionsCount = rlvaRestrictions.size,
                                    lovenseEnabled = lovenseConfig.enabled,
                                    lovensePanicStopped = lovenseStatus.panicStopped,
                                    mcpActiveOrKilled = mcpStatus is McpRuntimeStatus.Running || mcpKillSwitchEngaged,
                                    griefPanicShieldActive = griefPanicShield.active,
                                    griefGuardIncidentCount = griefGuardState.activeIncidentCount,
                                    recentTeleports = recentTeleports,
                                    canTeleportNow = PlacesUiLogic.canExecuteLocationTeleport(
                                        connectionState = connectionState,
                                        rlvaEnabled = rlvaEnabled,
                                        canTeleportLocation = host.session.rlva.canTeleportLocation(),
                                    ),
                                    rlvaTeleportBlocked = rlvaEnabled && !host.session.rlva.canTeleportLocation(),
                                    isOffline = connectionState != ConnectionState.CONNECTED,
                                    onSelectTool = { tool ->
                                        selectedPick = null
                                        activeTool = tool
                                    },
                                    onCaptureSnapshot = {
                                        activeTool = ActiveWorldTool.NONE
                                        trigger2dSnapshot()
                                    },
                                    onOpenCameraPresets = {
                                        setCameraControlsExpanded(true)
                                    },
                                    onOpenWorldMap = {
                                        activeTool = ActiveWorldTool.NONE
                                        onOpenWorldMap()
                                    },
                                    onToggleMiniMap = {
                                        val enable = !miniMapState.visible
                                        host.setMiniMapVisible(enable)
                                        if (enable) {
                                            selectedPick = null
                                            activeTool = ActiveWorldTool.NONE
                                        }
                                    },
                                    onToggleQuickTouch = { host.setQuickTouchEnabled(!quickTouch) },
                                    onTogglePictureInPicture = { host.setPictureInPictureEnabled(!pictureInPictureEnabled) },
                                    onToggleStats = {
                                        val statsVisible = showRenderStats || perfMonitorEnabled
                                        if (statsVisible) {
                                            host.setShowRenderStats(false)
                                            if (perfMonitorEnabled) host.setPerformanceMonitorEnabled(false)
                                        } else {
                                            host.setShowRenderStats(true)
                                        }
                                    },
                                    onToggleLagMeter = {
                                        host.setShowLagMeter(!showLagMeter)
                                    },
                                    onToggleDiagnosticPick = {
                                        diagnosticPickMode = !diagnosticPickMode
                                        activeTool = ActiveWorldTool.NONE
                                    },
                                    onPanicStopLovense = { host.panicStopLovense() },
                                    onTriggerMcpKillSwitch = {
                                        host.triggerMcpKillSwitch("World Tools")
                                        activeTool = ActiveWorldTool.NONE
                                    },
                                    onToggleGriefPanicShield = {
                                        val _ = host.toggleGriefPanicShield()
                                    },
                                    onOpenMoreDestination = { dest ->
                                        activeTool = ActiveWorldTool.NONE
                                        onOpenMoreDestination(dest)
                                    },
                                    onOpenAreaSearch = {
                                        activeTool = ActiveWorldTool.NONE
                                        val onOpenDockedPane = this@WorldModalToolSheetHost.onOpenDockedPane
                                        if (isSplitCockpitDocked && onOpenDockedPane != null) {
                                            onOpenDockedPane(SplitCockpitPane.OBJECTS)
                                        } else {
                                            onOpenMoreDestination("AREA_SEARCH")
                                        }
                                    },
                                    onOpenDiagnosticsMore = {
                                        activeTool = ActiveWorldTool.NONE
                                        scope.launch {
                                            surfaceViewRef?.let {
                                                SnapshotCapture.captureBugReportSnapshot(it)
                                                    ?.let(host::updateCachedViewportSnapshot)
                                            }
                                        }
                                        onOpenMoreDestination("DIAGNOSTICS")
                                    },
                                    onTeleportHistoryEntry = { entry ->
                                        performHaptic(HapticEffect.CONFIRM)
                                        activeTool = ActiveWorldTool.NONE
                                        host.teleportToHistoryLocation(entry)
                                    },
                                    onOpenFullTeleportHistory = {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        host.openPlacesDrawer(PlacesTab.HISTORY)
                                        openTool(ActiveWorldTool.PLACES)
                                    },
                                    onClose = { activeTool = ActiveWorldTool.NONE },
                                    onHapticChipTap = { performHaptic(HapticEffect.CHIP_TAP) },
                                )
                            }

                            else -> Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            ) {
                                when (activeTool) {
                                    ActiveWorldTool.VOICE_MIXER -> if (!isSplitCockpitDocked) {
                                        VoiceControlsSheet(
                                            host = host,
                                            onClose = { activeTool = ActiveWorldTool.NONE },
                                            embeddedInSheet = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    ActiveWorldTool.RLVA_AUDIT -> RlvaAuditSheet(
                                        host = host,
                                        onClose = { activeTool = ActiveWorldTool.NONE },
                                        embeddedInSheet = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    ActiveWorldTool.LOVENSE_CONTROL -> LovenseControlSheet(
                                        host = host,
                                        onClose = { activeTool = ActiveWorldTool.NONE },
                                        embeddedInSheet = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    ActiveWorldTool.AVATAR_HEALTH -> AvatarHealthSheet(
                                        host = host,
                                        onResetSkeleton = {
                                            host.resetAvatarPose()
                                            renderer.resetAvatarSkeleton(host.session.selfId)
                                        },
                                        onClose = { activeTool = ActiveWorldTool.NONE },
                                        embeddedInSheet = true,
                                        onOpenAnimationExplorer = { activeTool = ActiveWorldTool.ANIMATION_EXPLORER },
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    ActiveWorldTool.GRIEF_GUARD_TRAY -> GriefGuardQuarantineTraySheet(
                                        panicShield = griefPanicShield,
                                        griefGuardState = griefGuardState,
                                        onSetPanicShieldActive = host::setGriefPanicShieldActive,
                                        onRestoreIncident = { targetId ->
                                            val _ = host.restoreGriefGuardIncident(targetId)
                                        },
                                        onPromotePermanent = { incident ->
                                            val _ = host.promoteGriefGuardIncidentPermanent(incident)
                                        },
                                        onReportAbuse = { incident ->
                                            activeTool = ActiveWorldTool.NONE
                                            host.openAbuseReportForIncident(incident)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    else -> Unit
                                }
                            }
                        }
                    }
                }

                if (!showSnapshotPreview && hudMenuOpen) {
                    WorldWornHudSheet(
                        host = host,
                        renderer = renderer,
                        ctx = ctx,
                        connectionState = connectionState,
                        surfaceViewHeightPx = surfaceViewRef?.height?.takeIf { it > 0 },
                        wornHuds = wornHuds,
                        visibleHudIds = visibleHudIds,
                        detachedSessionHuds = detachedSessionHuds,
                        hudGlobalScale = hudOverlayLayout.globalScale,
                        performHaptic = performHaptic,
                        onDetachedSessionHudsChanged = { detachedSessionHuds = it },
                        onSyncHudState = {
                            visibleHudIds = renderer.visibleHudIds
                            displayedHud = renderer.displayedHudId
                            hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                            if (displayedHud == null) hudEditLayoutMode = false
                        },
                        onHideAllHuds = {
                            visibleHudIds = renderer.visibleHudIds
                            displayedHud = renderer.displayedHudId
                            hudEditLayoutMode = false
                            hudMenuOpen = false
                        },
                        onOpenScaleAndPadding = {
                            hudMenuOpen = false
                            selectedPick = null
                            camControlsExpanded = false
                            activeTool = ActiveWorldTool.QUICK_PREFS
                        },
                        onOpenHudMediaTarget = { mediaTarget ->
                            quickTouchBanner = null
                            selectedPick = null
                            quickBuyTarget = null
                            hudEditLayoutMode = false
                            activeTool = ActiveWorldTool.NONE
                            hudMenuOpen = false
                            sharedMediaTarget = mediaTarget
                        },
                        onStartEditingHud = {
                            visibleHudIds = renderer.visibleHudIds
                            displayedHud = renderer.displayedHudId
                            hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                            hudEditLayoutMode = true
                            hudMenuOpen = false
                        },
                        onDismiss = { hudMenuOpen = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldRadialAndCaptureOverlays(
    boxScope: BoxScope,
) {
    val cs = MaterialTheme.colorScheme
    with(boxScope) {
        val radialPick = selectedPick
        if (radialPick != null && !isInPip && selectedPickPresentation == WorldPickPresentation.RADIAL_PIE) {
            WorldRadialPieMenu(
                host = host,
                hit = radialPick,
                onOpenMoreActions = { selectedPickPresentation = WorldPickPresentation.ACTION_SHEET },
                onOpenProfile = { profileId, profileName ->
                    radialProfileTarget = profileId to profileName
                },
                onDismiss = { selectedPick = null },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Static opaque scrim during 6-face 360° panorama capture so 6 rapid camera flips never flash (WCAG 2.3.1).
        if (capturing360) {
            Surface(
                color = cs.background,
                contentColor = cs.onBackground,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("world_panorama_capture_scrim"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PanoramaPhotosphere,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_world_capturing_360_panorama),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_world_holding_steady_display_while_6),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldScreenState.WorldTheaterAndSnapshotOverlays() {
    val hudInsetModifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    if (isActive && !isInPip) {
        if (theaterCockpitActive) {
            DisposableEffect(Unit) {
                onDispose {
                    composeHudFocused = false
                }
            }
            val cockpitInteractions = remember(
                fwdInteraction,
                backInteraction,
                leftInteraction,
                rightInteraction,
                upInteraction,
                downInteraction,
            ) {
                TouchCockpitDriveInteractions(
                    forward = fwdInteraction,
                    back = backInteraction,
                    left = leftInteraction,
                    right = rightInteraction,
                    up = upInteraction,
                    down = downInteraction,
                )
            }
            WorldTouchCockpit(
                host = host,
                presentationState = externalPresentationState,
                cameraRig = renderer.cameraRig,
                selectedTab = theaterCockpitTab,
                onSelectTab = { theaterCockpitTab = it },
                worldKeyboardFocusActive = isActive && viewportHoldsFocus && inputConfig.keyboardEnabled,
                driveState = TouchCockpitDriveState(
                    isConnected = isConnected,
                    isSeated = isSeated,
                    isGroundSitting = isGroundSitting,
                    isFlying = isFlying,
                    alwaysRun = alwaysRun,
                    camMode = camMode,
                    movementControlStyle = movementControlStyle,
                    joystickHorizontalMode = joystickHorizontalMode,
                    parcelAllowsFly = parcelAllowsFly,
                    rlvaCanFly = rlvaCanFly,
                    rlvaCanAlwaysRun = rlvaCanAlwaysRun,
                    rlvaCanSitGround = rlvaCanSitGround,
                    rlvaCanUnsit = rlvaCanUnsit,
                    scriptControls = scriptControls,
                ),
                driveCallbacks = TouchCockpitDriveCallbacks(
                    onTouchJoystickStateChange = { touchJoystickState = it },
                    onPulseForwardStep = ::pulseForwardStep,
                    onPulseTurnStep = ::pulseTurnStep,
                    onPulseStrafeStep = ::pulseStrafeStep,
                    onPulseVerticalStep = ::pulseVerticalStep,
                    onCancelVerticalStep = {
                        upStepJob?.cancel()
                        stepUp = 0
                    },
                    onToggleFly = {
                        if (host.session.state.value == ConnectionState.CONNECTED) {
                            val nextFly = !host.session.isFlying.value
                            if (!nextFly || (rlvaCanFly && parcelAllowsFly)) {
                                host.session.setFlying(nextFly)
                                if (host.session.isFlying.value == nextFly) {
                                    LinkpointHaptics.performToggle(hostWindowView, nextFly, hapticsEnabled)
                                    if (!nextFly) {
                                        upStepJob?.cancel()
                                        stepUp = 0
                                    }
                                }
                            }
                        }
                    },
                    onToggleAlwaysRun = {
                        if (host.session.state.value == ConnectionState.CONNECTED && rlvaCanAlwaysRun) {
                            val nextRun = !alwaysRun
                            LinkpointHaptics.performToggle(hostWindowView, nextRun, hapticsEnabled)
                            host.session.setAlwaysRun(nextRun)
                        }
                    },
                    onSitOnGround = {
                        if (host.session.state.value == ConnectionState.CONNECTED && rlvaCanSitGround && host.session.sitOnGround()) {
                            performHaptic(HapticEffect.CHIP_TAP)
                            upStepJob?.cancel()
                            stepUp = 0
                        }
                    },
                    onStandUp = {
                        if (host.session.state.value == ConnectionState.CONNECTED && rlvaCanUnsit && host.session.standUp()) {
                            performHaptic(HapticEffect.CONFIRM)
                        }
                    },
                    onToggleMovementStyle = {
                        touchJoystickState = TouchJoystickState.NEUTRAL
                        val next = if (movementControlStyle == MovementControlStyle.JOYSTICK) {
                            MovementControlStyle.DPAD
                        } else {
                            MovementControlStyle.JOYSTICK
                        }
                        host.setMovementControlStyle(next)
                    },
                    onToggleHorizontalMode = {
                        if (camMode != CameraMode.MOUSELOOK) {
                            val effectiveMode = effectiveJoystickHorizontalMode(camMode, joystickHorizontalMode)
                            val nextMode = if (effectiveMode == JoystickHorizontalMode.STRAFE) {
                                JoystickHorizontalMode.TURN
                            } else {
                                JoystickHorizontalMode.STRAFE
                            }
                            LinkpointHaptics.performToggle(
                                hostWindowView,
                                nextMode == JoystickHorizontalMode.STRAFE,
                                hapticsEnabled,
                            )
                            host.setJoystickHorizontalMode(nextMode)
                        }
                    },
                ),
                driveInteractions = cockpitInteractions,
                phototoolsContent = {
                    WorldPhototoolsDrawer(
                        onOpenVisualLens = {
                            visualLensTarget = VisualLensSessionTarget.ViewportLens
                        },
                        onHideHud = { host.setExternalDisplayShowWornHuds(false) },
                        onClose = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                },
                modifier = Modifier
                    .fillMaxSize()
                    .then(hudInsetModifier)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                            waitForUpOrCancellation(pass = PointerEventPass.Final)
                            if (shouldRestoreViewportFocusAfterTheaterCockpitTouch(
                                    isTouchMode = inputModeManager.inputMode == InputMode.Touch,
                                    theaterCockpitTab = theaterCockpitTab,
                                    anyOverlayOpen = currentAnyOverlayOpen,
                                    textInputFocused = host.worldInput.textInputFocused,
                                )
                            ) {
                                hudTouchRestoreNonce++
                            }
                        }
                    }
                    .theaterCockpitFocusAndEscape(
                        onFocusChanged = { hasFocus ->
                            composeHudFocused = hasFocus
                            if (!hasFocus) {
                                val wf = hostWindowView.findFocus()
                                surfaceHasViewFocus = wf == null || wf === surfaceViewRef
                            }
                        },
                        canClearFocusOnEscape = {
                            shouldClearTheaterCockpitFocusOnEscape(
                                theaterCockpitActive = theaterCockpitActive,
                                theaterCockpitTab = theaterCockpitTab,
                                composeHudFocused = composeHudFocused,
                                anyOverlayOpen = anyOverlayOpen,
                                textInputFocused = textInputFocused,
                                imeVisible = imeVisible,
                            )
                        },
                        onClearFocusOnEscape = {
                            requestViewportFocus(clearComposeFocus = true)
                        },
                    ),
            )
        }
    }
    if (showSnapshotPreview && !isInPip) {
        SnapshotPreviewSheet(
            host = host,
            rawBitmap = snapshotPreviewBitmap,
            selectedFormat = selectedSnapshotFormat,
            selectedResolution = selectedSnapshotResolution,
            hideHudBeforeCapture = hideHudBeforeSnapshotCapture,
            retaking = retakingSnapshotPreview,
            onSelectFormat = { selectedSnapshotFormat = it },
            onSelectResolution = { selectedSnapshotResolution = it },
            customSnapshotSize = customSnapshotSize,
            onCustomSnapshotSizeChange = { customSnapshotSize = it },
            onHideHudBeforeCaptureChange = { hideHudBeforeSnapshotCapture = it },
            freezeFrameEnabled = freezeFrameEnabled,
            onFreezeFrameEnabledChange = { enabled ->
                performHaptic(HapticEffect.CHIP_TAP)
                setFreezeFrameEnabled(enabled)
            },
            onRetake = { retakeSnapshotPreview() },
            onDismiss = {
                showSnapshotPreview = false
                snapshotPreviewBitmap = null
                snapshotPreviewMotionClip = null
                snapshotPreviewIs360 = false
                snapshotPreviewStudioBackdrop = StudioBackdropMode.WORLD
            },
            is360Panorama = snapshotPreviewIs360,
            studioBackdropMode = snapshotPreviewStudioBackdrop,
            motionReplayClip = snapshotPreviewMotionClip,
            onStatusMessage = { captureStatus = it },
        )
    }
    radialProfileTarget?.let { (profileId, profileName) ->
        ProfileDialog(
            host = host,
            id = profileId,
            name = profileName,
            onDismiss = { radialProfileTarget = null },
        )
    }
}

@Composable
private fun BoxScope.WorldTopCenterBannerSlot(
    activeTopBanner: TopCenterBannerKind,
    zenMode: Boolean,
    hudTopClearance: Dp,
    topBannerMaxWidth: Dp,
    onHeightChanged: (Int) -> Unit,
    host: ViewerHost,
    renderer: WorldRenderEngine,
    wornHuds: List<HudOption>,
    displayedHud: Long?,
    hudScalePercent: Int,
    onHudScalePercentChange: (Int) -> Unit,
    onExitHudEditLayoutMode: () -> Unit,
    onCancelDiagnosticPick: () -> Unit,
    mcpStatus: McpRuntimeStatus,
    mcpKillSwitchEngaged: Boolean,
    mcpPendingApprovals: List<McpPendingApproval>,
    mcpKillChipFocusRequester: FocusRequester,
    renderBackendStatus: RenderBackendStatus,
    onOpenGraphicsSettings: () -> Unit,
    miniMapState: MiniMapState,
    autoPilotState: AutoPilotState,
    captureStatus: String?,
    captureInProgress: Boolean,
    onDismissCaptureStatus: () -> Unit,
    onResumeFreezeFrame: () -> Unit,
    camMode: CameraMode,
    camFocusTarget: CameraFocusTarget?,
    griefPanicShield: GriefPanicShieldState,
    griefGuardState: GriefGuardState,
    onOpenGriefGuardTray: () -> Unit,
) {
    val performHaptic = rememberHapticPerformer()
    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(
                top = if (zenMode) computeHudTopClearance(0.dp) else hudTopClearance,
                start = 12.dp,
                end = 12.dp,
            )
            .widthIn(max = topBannerMaxWidth)
            .onSizeChanged { onHeightChanged(it.height) }
            .testTag("world_top_center_banner_slot"),
        contentAlignment = Alignment.TopCenter,
    ) {
        when (activeTopBanner) {
            TopCenterBannerKind.HUD_ADJUST -> {
                val activeHudLabel = wornHuds.firstOrNull { it.localId == displayedHud }?.label ?: "HUD"
                HudAdjustModeBanner(
                    activeHudLabel = activeHudLabel,
                    hudScalePercent = hudScalePercent,
                    onReset = {
                        renderer.resetHudLayout()
                        onHudScalePercentChange((renderer.hudScaleFactor * 100f).roundToInt())
                    },
                    onDone = {
                        performHaptic(HapticEffect.CONFIRM)
                        onExitHudEditLayoutMode()
                    },
                )
            }

            TopCenterBannerKind.DIAGNOSTIC_PICK -> {
                DiagnosticPickModeBanner(
                    onInspectReticle = { renderer.pickDiagnosticCenter() },
                    onCancel = onCancelDiagnosticPick,
                )
            }

            TopCenterBannerKind.MCP_APPROVAL -> {
                val mcpChipVisible = mcpStatus is McpRuntimeStatus.Running || mcpKillSwitchEngaged
                mcpPendingApprovals.firstOrNull()?.let { pendingApproval ->
                    McpApprovalOverlayCard(
                        pending = pendingApproval,
                        queueCount = mcpPendingApprovals.size,
                        onDecision = host::resolveMcpApproval,
                        onKillSwitch = { host.triggerMcpKillSwitch("Approval Card") },
                        onExtend = host::extendMcpApproval,
                        restoreFocusRequester = if (mcpChipVisible) mcpKillChipFocusRequester else null,
                    )
                }
            }

            TopCenterBannerKind.LOVENSE_CONSENT -> {
                LovenseConsentBanner(host = host)
            }

            TopCenterBannerKind.GRIEF_GUARD -> {
                GriefGuardHudBanner(
                    panicShield = griefPanicShield,
                    griefGuardState = griefGuardState,
                    onOpenQuarantineTray = onOpenGriefGuardTray,
                    onTurnOffPanicShield = { host.setGriefPanicShieldActive(false) },
                    onUndoIncident = { targetId ->
                        val _ = host.restoreGriefGuardIncident(targetId)
                    },
                    onDismissBanner = host::dismissGriefGuardBanner,
                )
            }

            TopCenterBannerKind.RENDER_FALLBACK -> {
                RenderFallbackModeBanner(
                    fallbackMessage = renderBackendStatus.fallbackReason?.formatLocalized()
                        ?: stringResource(
                            R.string.render_fallback_running_gles,
                            renderBackendStatus.detectedGlesLabel,
                        ),
                    onOpenSettings = {
                        host.dismissRenderFallbackNotice()
                        onOpenGraphicsSettings()
                    },
                    onDismiss = { host.dismissRenderFallbackNotice() },
                )
            }

            TopCenterBannerKind.AUTOPILOT -> {
                WorldAutopilotTopBanner(
                    host = host,
                    waypoint = miniMapState.activeWaypoint,
                    autoPilotState = autoPilotState,
                )
            }

            TopCenterBannerKind.CAPTURE_STATUS -> {
                if (!captureStatus.isNullOrBlank()) {
                    WorldCaptureStatusBanner(
                        status = captureStatus,
                        captureInProgress = captureInProgress,
                        onDismiss = onDismissCaptureStatus,
                    )
                }
            }

            TopCenterBannerKind.WORLD_FROZEN -> {
                WorldFrozenBanner(
                    onResume = onResumeFreezeFrame,
                )
            }

            TopCenterBannerKind.CAMERA_RESET -> {
                DecoupledCameraResetPill(
                    camMode = camMode,
                    focusTarget = camFocusTarget,
                    onReset = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        renderer.cameraRig.resetToDefault(host.session.bodyYawRadians)
                    },
                )
            }
        }
    }
}

// Accessible >= 48dp Movement Pad (mirrored cleanly between BottomStart and BottomEnd via ThumbstickPlacement)
@Composable
private fun BoxScope.WorldMovementPadOverlay(
    host: ViewerHost,
    bottomSlots: WorldHudBottomSlots,
    extraHudPadH: Dp,
    trailingDrawerClearance: Dp,
    hudBottomClearance: Dp,
    hudEditLayoutMode: Boolean,
    hardwareInputEnabled: Boolean,
    chatMiniFeedExpanded: Boolean,
    movementPadRevealed: Boolean,
    onMovementPadRevealedChange: (Boolean) -> Unit,
    movementControlStyle: MovementControlStyle,
    camMode: CameraMode,
    alwaysRun: Boolean,
    rlvaCanAlwaysRun: Boolean,
    hapticsEnabled: Boolean,
    joystickHorizontalMode: JoystickHorizontalMode,
    isNarrowActionStack: Boolean,
    joystickDiameter: Dp,
    onTouchJoystickStateChange: (TouchJoystickState) -> Unit,
    onPulseForwardStep: (Int) -> Unit,
    onPulseTurnStep: (Int) -> Unit,
    onPulseStrafeStep: (Int) -> Unit,
    fwdInteraction: MutableInteractionSource,
    leftInteraction: MutableInteractionSource,
    rightInteraction: MutableInteractionSource,
    backInteraction: MutableInteractionSource,
    onSizeChanged: (Int, Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val layout = LocalLinkpointLayout.current
    val hostWindowView = LocalView.current
    val performHaptic = rememberHapticPerformer()
    WorldMovementPadContainer(
        hardwareActiveFlow = host.worldInput.hardwareActive,
        hudEditLayoutMode = hudEditLayoutMode,
        hardwareInputEnabled = hardwareInputEnabled,
        chatMiniFeedExpanded = chatMiniFeedExpanded,
    ) { padAlpha ->
        Column(
            horizontalAlignment = bottomSlots.movementPadHorizontalAlignment,
            verticalArrangement = Arrangement.spacedBy(layout.spacingUnit),
            modifier = Modifier
                .align(bottomSlots.movementPadAlignment)
                .padding(
                    start = 12.dp + extraHudPadH,
                    end = if (bottomSlots.movementPadHorizontalAlignment == Alignment.End) {
                        maxOf(12.dp + extraHudPadH, trailingDrawerClearance)
                    } else {
                        12.dp + extraHudPadH
                    },
                    top = 12.dp,
                    bottom = hudBottomClearance,
                )
                .onSizeChanged { onSizeChanged(it.width, it.height) }
                .alpha(padAlpha),
        ) {
            if (bottomSlots.autoHideWhenIdle && !movementPadRevealed) {
                ThemedFilledTonalIconButton(
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        onMovementPadRevealedChange(true)
                    },
                    shape = look.buttonShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surfaceContainerLow.copy(alpha = 0.78f),
                        contentColor = cs.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .border(
                            width = layout.borderWidth.coerceAtLeast(1.dp),
                            color = cs.outlineVariant.copy(alpha = 0.7f),
                            shape = look.buttonShape,
                        )
                        .testTag("world_movement_reveal_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Gamepad,
                        contentDescription = stringResource(R.string.world_movement_reveal_cd),
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                val styleToggleButton: @Composable () -> Unit = {
                    // Non-overlapping 48dp tonal toggle above the movement pad
                    ThemedFilledTonalIconButton(
                        onClick = {
                            onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
                            val next = if (movementControlStyle == MovementControlStyle.JOYSTICK) {
                                MovementControlStyle.DPAD
                            } else {
                                MovementControlStyle.JOYSTICK
                            }
                            host.setMovementControlStyle(next)
                        },
                        shape = look.buttonShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = cs.surfaceContainerLow.copy(alpha = 0.78f),
                            contentColor = cs.onSurface,
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .border(
                                width = layout.borderWidth.coerceAtLeast(1.dp),
                                color = cs.outlineVariant.copy(alpha = 0.7f),
                                shape = look.buttonShape,
                            )
                            .testTag("world_movement_style_toggle"),
                    ) {
                        Icon(
                            imageVector = if (movementControlStyle == MovementControlStyle.JOYSTICK) Icons.Filled.ControlCamera else Icons.Filled.Gamepad,
                            contentDescription = if (movementControlStyle == MovementControlStyle.JOYSTICK) {
                                stringResource(R.string.world_touch_joystick_action_switch_dpad)
                            } else {
                                stringResource(R.string.world_touch_joystick_action_switch_joystick)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                val alwaysRunButton: @Composable () -> Unit = {
                    AlwaysRunToggleButton(
                        alwaysRun = alwaysRun,
                        enabled = rlvaCanAlwaysRun,
                        onToggle = {
                            val nextRun = !alwaysRun
                            LinkpointHaptics.performToggle(hostWindowView, nextRun, hapticsEnabled)
                            host.session.setAlwaysRun(nextRun)
                        },
                    )
                }
                val effectiveHorizontalMode = effectiveJoystickHorizontalMode(
                    mode = camMode,
                    preferred = joystickHorizontalMode,
                )
                val horizontalModeButton: @Composable () -> Unit = {
                    val isMouselookStrafeLocked = camMode == CameraMode.MOUSELOOK
                    val isStrafe = effectiveHorizontalMode == JoystickHorizontalMode.STRAFE
                    val modeStateText = stringResource(
                        if (isStrafe) {
                            R.string.world_joystick_mode_strafe
                        } else {
                            R.string.world_joystick_mode_turn
                        },
                    )
                    ThemedFilledTonalIconButton(
                        onClick = {
                            if (!isMouselookStrafeLocked) {
                                val nextMode = if (isStrafe) {
                                    JoystickHorizontalMode.TURN
                                } else {
                                    JoystickHorizontalMode.STRAFE
                                }
                                LinkpointHaptics.performToggle(
                                    hostWindowView,
                                    nextMode == JoystickHorizontalMode.STRAFE,
                                    hapticsEnabled,
                                )
                                host.setJoystickHorizontalMode(nextMode)
                            }
                        },
                        enabled = !isMouselookStrafeLocked,
                        shape = look.buttonShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (isStrafe) {
                                cs.primaryContainer
                            } else {
                                cs.surfaceContainerLow.copy(alpha = 0.78f)
                            },
                            contentColor = if (isStrafe) cs.onPrimaryContainer else cs.onSurface,
                            disabledContainerColor = cs.primaryContainer.copy(alpha = 0.78f), // guardrail-allow-container-alpha: disabled button container alpha over 3D viewport HUD
                            disabledContentColor = cs.onPrimaryContainer.copy(alpha = 0.85f),
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .border(
                                width = layout.borderWidth.coerceAtLeast(1.dp),
                                color = if (isStrafe) {
                                    cs.primary.copy(alpha = 0.7f)
                                } else {
                                    cs.outlineVariant.copy(alpha = 0.7f)
                                },
                                shape = look.buttonShape,
                            )
                            .semantics {
                                stateDescription = modeStateText
                            }
                            .testTag("world_joystick_horizontal_mode_toggle"),
                    ) {
                        Icon(
                            imageVector = if (isStrafe) Icons.Filled.SwapHoriz else Icons.AutoMirrored.Filled.RotateRight,
                            contentDescription = stringResource(
                                when {
                                    isMouselookStrafeLocked -> R.string.world_joystick_mode_strafe
                                    isStrafe -> R.string.world_joystick_mode_strafe_cd
                                    else -> R.string.world_joystick_mode_turn_cd
                                },
                            ),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                val hideMovementPadButton: @Composable () -> Unit = {
                    ThemedFilledTonalIconButton(
                        onClick = {
                            onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
                            onMovementPadRevealedChange(false)
                        },
                        shape = look.buttonShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = cs.surfaceContainerLow.copy(alpha = 0.78f),
                            contentColor = cs.onSurface,
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_movement_hide_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.world_movement_hide_cd),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (isNarrowActionStack && movementControlStyle == MovementControlStyle.JOYSTICK) {
                    // Narrow widths (< 430dp): 2-column compact toggle grid keeps toolbar <= 102dp wide inside pad column
                    Column(
                        horizontalAlignment = bottomSlots.movementPadHorizontalAlignment,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.testTag("world_joystick_toolbar_grid"),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            styleToggleButton()
                            alwaysRunButton()
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            horizontalModeButton()
                            if (bottomSlots.autoHideWhenIdle) {
                                hideMovementPadButton()
                            }
                        }
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        styleToggleButton()
                        if (movementControlStyle == MovementControlStyle.JOYSTICK) {
                            alwaysRunButton()
                            horizontalModeButton()
                        }
                        if (bottomSlots.autoHideWhenIdle) {
                            hideMovementPadButton()
                        }
                    }
                }
                if (movementControlStyle == MovementControlStyle.JOYSTICK) {
                    VirtualTouchJoystick(
                        horizontalMode = effectiveHorizontalMode,
                        onStateChanged = onTouchJoystickStateChange,
                        diameter = joystickDiameter,
                        onDiscreteStep = { direction ->
                            when (resolveTouchJoystickDiscreteStep(camMode, joystickHorizontalMode, direction)) {
                                WorldAction.MOVE_FORWARD -> onPulseForwardStep(1)
                                WorldAction.MOVE_BACKWARD -> onPulseForwardStep(-1)
                                WorldAction.TURN_LEFT -> onPulseTurnStep(1)
                                WorldAction.TURN_RIGHT -> onPulseTurnStep(-1)
                                WorldAction.STRAFE_LEFT -> onPulseStrafeStep(1)
                                WorldAction.STRAFE_RIGHT -> onPulseStrafeStep(-1)
                                else -> Unit
                            }
                        },
                        onSwitchToDpad = {
                            onTouchJoystickStateChange(TouchJoystickState.NEUTRAL)
                            host.setMovementControlStyle(MovementControlStyle.DPAD)
                        },
                    )
                } else {
                    val isDpadStrafeMode = camMode == CameraMode.MOUSELOOK
                    Column(
                        modifier = Modifier.testTag("world_dpad"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        DirectionalPadButton(
                            icon = Icons.Filled.KeyboardArrowUp,
                            label = stringResource(R.string.world_touch_joystick_action_forward),
                            interactionSource = fwdInteraction,
                            onStepClick = { onPulseForwardStep(1) },
                            testTag = "world_move_forward",
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DirectionalPadButton(
                                    icon = if (isDpadStrafeMode) {
                                        Icons.Filled.KeyboardDoubleArrowLeft
                                    } else {
                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft
                                    },
                                    label = stringResource(
                                        if (isDpadStrafeMode) {
                                            R.string.world_touch_joystick_action_strafe_left
                                        } else {
                                            R.string.world_touch_joystick_action_turn_left
                                        },
                                    ),
                                    interactionSource = leftInteraction,
                                    onStepClick = {
                                        when (resolveDpadHorizontalTapAction(camMode, isLeft = true)) {
                                            WorldAction.STRAFE_LEFT -> onPulseStrafeStep(1)
                                            WorldAction.TURN_LEFT -> onPulseTurnStep(1)
                                            else -> Unit
                                        }
                                    },
                                    testTag = "world_turn_left",
                                )
                                AlwaysRunToggleButton(
                                    alwaysRun = alwaysRun,
                                    enabled = rlvaCanAlwaysRun,
                                    onToggle = {
                                        val nextRun = !alwaysRun
                                        LinkpointHaptics.performToggle(hostWindowView, nextRun, hapticsEnabled)
                                        host.session.setAlwaysRun(nextRun)
                                    },
                                )
                                DirectionalPadButton(
                                    icon = if (isDpadStrafeMode) {
                                        Icons.Filled.KeyboardDoubleArrowRight
                                    } else {
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight
                                    },
                                    label = stringResource(
                                        if (isDpadStrafeMode) {
                                            R.string.world_touch_joystick_action_strafe_right
                                        } else {
                                            R.string.world_touch_joystick_action_turn_right
                                        },
                                    ),
                                    interactionSource = rightInteraction,
                                    onStepClick = {
                                        when (resolveDpadHorizontalTapAction(camMode, isLeft = false)) {
                                            WorldAction.STRAFE_RIGHT -> onPulseStrafeStep(-1)
                                            WorldAction.TURN_RIGHT -> onPulseTurnStep(-1)
                                            else -> Unit
                                        }
                                    },
                                    testTag = "world_turn_right",
                                )
                            }
                        }
                        DirectionalPadButton(
                            icon = Icons.Filled.KeyboardArrowDown,
                            label = stringResource(R.string.world_touch_joystick_action_backward),
                            interactionSource = backInteraction,
                            onStepClick = { onPulseForwardStep(-1) },
                            testTag = "world_move_back",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.WorldCamFlyActionCluster(
    host: ViewerHost,
    renderer: WorldRenderEngine,
    bottomSlots: WorldHudBottomSlots,
    extraHudPadH: Dp,
    trailingDrawerClearance: Dp,
    hudBottomClearance: Dp,
    chatMiniFeedExpanded: Boolean,
    displayedHud: Long?,
    rlvaCanShowHud: Boolean,
    hudPanExpanded: Boolean,
    onHudPanExpandedChange: (Boolean) -> Unit,
    hudEditLayoutMode: Boolean,
    onHudEditLayoutModeChange: (Boolean) -> Unit,
    onHudScalePercentChange: (Int) -> Unit,
    isNarrowActionStack: Boolean,
    isSeated: Boolean,
    isFlying: Boolean,
    isConnected: Boolean,
    isGroundSitting: Boolean,
    parcelAllowsFly: Boolean,
    rlvaCanFly: Boolean,
    rlvaCanSitGround: Boolean,
    rlvaCanUnsit: Boolean,
    hapticsEnabled: Boolean,
    scriptControls: ScriptControlState,
    upInteraction: MutableInteractionSource,
    downInteraction: MutableInteractionSource,
    onPulseVerticalStep: (Int) -> Unit,
    onCancelVerticalStep: () -> Unit,
    camMode: CameraMode,
    touchFirePressed: Boolean,
    onTouchFirePressedChange: (Boolean) -> Unit,
    camControlsExpanded: Boolean,
    onToggleCameraControls: () -> Unit,
    isCameraDecoupled: Boolean,
    localHoverHeight: Float,
    visibleHudIds: List<Long>,
    wornHuds: List<HudOption>,
    detachedSessionHuds: List<HudOption>,
    onOpenHudMenu: () -> Unit,
    onSizeChanged: (Int, Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val hostWindowView = LocalView.current
    val performHaptic = rememberHapticPerformer()
    Column(
        Modifier
            .align(bottomSlots.camFlyAlignment)
            .padding(
                start = 12.dp + extraHudPadH,
                end = if (bottomSlots.camFlyHorizontalAlignment == Alignment.End) {
                    maxOf(12.dp + extraHudPadH, trailingDrawerClearance)
                } else {
                    12.dp + extraHudPadH
                },
                top = 12.dp,
                bottom = hudBottomClearance,
            )
            .onSizeChanged { onSizeChanged(it.width, it.height) }
            .alpha(if (chatMiniFeedExpanded) 0.3f else 1f),
        horizontalAlignment = bottomSlots.camFlyHorizontalAlignment,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (displayedHud != null && rlvaCanShowHud) {
            AnimatedVisibility(
                visible = hudPanExpanded || hudEditLayoutMode,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.testTag("world_hud_pan_cluster"),
                ) {
                    ThemedFilledTonalIconButton(
                        onClick = {
                            performHaptic(HapticEffect.SLIDER_STEP)
                            renderer.nudgeHudOffset(0f, HUD_PAN_STEP)
                        },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = cs.surface.copy(alpha = 0.86f),
                            contentColor = cs.onSurface,
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_hud_pan_up"),
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.world_hud_pan_up_cd),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedFilledTonalIconButton(
                            onClick = {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                renderer.nudgeHudOffset(HUD_PAN_STEP, 0f)
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = cs.surface.copy(alpha = 0.86f),
                                contentColor = cs.onSurface,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("world_hud_pan_left"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.world_hud_pan_left_cd),
                            )
                        }
                        ThemedFilledTonalIconButton(
                            onClick = {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                renderer.nudgeHudOffset(0f, -HUD_PAN_STEP)
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = cs.surface.copy(alpha = 0.86f),
                                contentColor = cs.onSurface,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("world_hud_pan_down"),
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.world_hud_pan_down_cd),
                            )
                        }
                        ThemedFilledTonalIconButton(
                            onClick = {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                renderer.nudgeHudOffset(-HUD_PAN_STEP, 0f)
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = cs.surface.copy(alpha = 0.86f),
                                contentColor = cs.onSurface,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("world_hud_pan_right"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.world_hud_pan_right_cd),
                            )
                        }
                    }
                }
            }
            val renderHudPanToggle: @Composable () -> Unit = {
                ThemedFilledTonalIconButton(
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        onHudPanExpandedChange(!hudPanExpanded)
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (hudPanExpanded || hudEditLayoutMode) cs.primaryContainer else cs.surface.copy(alpha = 0.82f),
                        contentColor = if (hudPanExpanded || hudEditLayoutMode) cs.onPrimaryContainer else cs.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_pan_toggle"),
                ) {
                    Icon(
                        Icons.Filled.ControlCamera,
                        contentDescription = stringResource(R.string.world_hud_pan_toggle_cd),
                    )
                }
            }
            val renderHudScaleDown: @Composable () -> Unit = {
                ThemedFilledTonalIconButton(
                    onClick = {
                        renderer.adjustHudScale(-HUD_SCALE_STEP)
                        onHudScalePercentChange((renderer.hudScaleFactor * 100f).roundToInt())
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surface.copy(alpha = 0.82f),
                        contentColor = cs.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_scale_down"),
                ) {
                    Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.world_hud_scale_decrease_cd))
                }
            }
            val renderHudScaleUp: @Composable () -> Unit = {
                ThemedFilledTonalIconButton(
                    onClick = {
                        renderer.adjustHudScale(HUD_SCALE_STEP)
                        onHudScalePercentChange((renderer.hudScaleFactor * 100f).roundToInt())
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surface.copy(alpha = 0.82f),
                        contentColor = cs.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_scale_up"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.world_hud_scale_increase_cd))
                }
            }
            val renderHudResetLayout: @Composable () -> Unit = {
                ThemedFilledTonalIconButton(
                    onClick = {
                        renderer.resetHudLayout()
                        onHudScalePercentChange((renderer.hudScaleFactor * 100f).roundToInt())
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surface.copy(alpha = 0.82f),
                        contentColor = cs.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_reset_layout"),
                ) {
                    Icon(Icons.Filled.CenterFocusWeak, contentDescription = stringResource(R.string.world_hud_scale_reset_cd))
                }
            }
            if (isNarrowActionStack) {
                // On narrow phones (< 430dp), collapse worn-HUD scale/pan buttons behind Adjust HUD until active.
                AnimatedVisibility(
                    visible = hudEditLayoutMode,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column(
                        horizontalAlignment = bottomSlots.camFlyHorizontalAlignment,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            renderHudPanToggle()
                            renderHudResetLayout()
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            renderHudScaleDown()
                            renderHudScaleUp()
                        }
                    }
                }
                ThemedChip(
                    selected = hudEditLayoutMode,
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        onHudEditLayoutModeChange(!hudEditLayoutMode)
                    },
                    shape = MaterialTheme.shapes.small,
                    leadingIcon = {
                        Icon(Icons.Filled.OpenWith, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text(stringResource(R.string.world_world_adjust_hud)) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_adjust_toggle"),
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedChip(
                        selected = hudEditLayoutMode,
                        onClick = {
                            performHaptic(HapticEffect.CHIP_TAP)
                            onHudEditLayoutModeChange(!hudEditLayoutMode)
                        },
                        shape = MaterialTheme.shapes.small,
                        leadingIcon = {
                            Icon(Icons.Filled.OpenWith, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(stringResource(R.string.world_world_adjust_hud)) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_hud_adjust_toggle"),
                    )
                    renderHudPanToggle()
                    renderHudScaleDown()
                    renderHudScaleUp()
                    renderHudResetLayout()
                }
            }
        }

        if (shouldShowVerticalButtons(isSeated, scriptControls)) {
            val useFlightLabels = shouldUseFlightVerticalLabels(isFlying, isSeated, scriptControls)
            val upLabel = stringResource(if (useFlightLabels) R.string.world_world_up else R.string.world_world_jump)
            val downLabel = stringResource(if (useFlightLabels) R.string.world_world_down else R.string.world_world_crouch)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VerticalMovementButton(
                    label = upLabel,
                    interactionSource = upInteraction,
                    onStepClick = { onPulseVerticalStep(1) },
                    onSustainedHoldRelease = onCancelVerticalStep,
                    testTag = "world_fly_up",
                )
                VerticalMovementButton(
                    label = downLabel,
                    interactionSource = downInteraction,
                    onStepClick = { onPulseVerticalStep(-1) },
                    onSustainedHoldRelease = onCancelVerticalStep,
                    testTag = "world_fly_down",
                )
            }
        }

        if (shouldShowFireButton(camMode == CameraMode.MOUSELOOK, scriptControls)) {
            ContextualFireButton(
                pressed = touchFirePressed,
                onPressedChanged = { pressed ->
                    if (pressed && !touchFirePressed) {
                        performHaptic(HapticEffect.CHIP_TAP)
                    }
                    onTouchFirePressedChange(pressed)
                },
            )
        }

        val renderCamChip: @Composable () -> Unit = {
            ThemedChip(
                selected = camControlsExpanded || isCameraDecoupled || abs(localHoverHeight) > 0.004f,
                playInteractionSound = false,
                onClick = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    onToggleCameraControls()
                },
                shape = MaterialTheme.shapes.small,
                leadingIcon = {
                    Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                label = { Text(stringResource(R.string.world_world_cam)) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_cam_controls_toggle"),
            )
        }
        val renderSitChip: @Composable () -> Unit = {
            val sitLockedState = stringResource(R.string.world_rlva_locked_state)
            val locomotion by host.session.locomotion.collectAsState()
            val sitEnabled = isSitChipEnabled(
                isConnected = isConnected,
                isSeated = isSeated,
                rlvaCanSitGround = rlvaCanSitGround,
                rlvaCanUnsit = rlvaCanUnsit,
                isFlying = isFlying || locomotion.isFlying || locomotion.isFlyingSlow,
                isFalling = locomotion.isFalling,
                isJumping = locomotion.isJumping,
            )
            val sitRlvaLocked = isSitChipRlvaLocked(
                isSeated = isSeated,
                rlvaCanSitGround = rlvaCanSitGround,
                rlvaCanUnsit = rlvaCanUnsit,
            )
            ThemedChip(
                selected = false,
                enabled = sitEnabled,
                onClick = {
                    if (host.session.state.value == ConnectionState.CONNECTED && host.session.sitOnGround()) {
                        performHaptic(HapticEffect.CHIP_TAP)
                    }
                },
                shape = MaterialTheme.shapes.small,
                label = { Text(stringResource(R.string.world_world_sit)) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        if (sitRlvaLocked) {
                            stateDescription = sitLockedState
                        }
                    }
                    .testTag("world_sit_ground_chip"),
            )
        }
        val renderFlyChip: @Composable () -> Unit = {
            if (!isSeated) {
                val flyLockedState = stringResource(R.string.world_rlva_locked_state)
                val flyEnabled = isFlyChipEnabled(
                    isConnected = isConnected,
                    isFlying = isFlying,
                    rlvaCanFly = rlvaCanFly,
                )
                val flyRlvaLocked = isFlyChipRlvaLocked(
                    isFlying = isFlying,
                    rlvaCanFly = rlvaCanFly,
                )
                ThemedChip(
                    selected = isFlying,
                    enabled = flyEnabled,
                    onClick = {
                        if (host.session.state.value == ConnectionState.CONNECTED) {
                            val nextFly = !host.session.isFlying.value
                            host.session.setFlying(nextFly)
                            if (host.session.isFlying.value == nextFly) {
                                LinkpointHaptics.performToggle(hostWindowView, nextFly, hapticsEnabled)
                                if (!nextFly) {
                                    onCancelVerticalStep()
                                }
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.small,
                    label = { Text(stringResource(R.string.world_world_fly)) },
                    modifier = run {
                        val flyContentDescription = if (!parcelAllowsFly) {
                            stringResource(R.string.world_fly_parcel_restricted_cd)
                        } else {
                            stringResource(R.string.world_world_fly)
                        }
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics {
                                contentDescription = flyContentDescription
                                if (flyRlvaLocked) {
                                    stateDescription = flyLockedState
                                }
                            }
                            .testTag("world_fly_chip")
                    },
                )
            }
        }
        val renderHudMenuChip: @Composable () -> Unit = {
            ThemedChip(
                selected = visibleHudIds.isNotEmpty(),
                onClick = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    onOpenHudMenu()
                },
                shape = MaterialTheme.shapes.small,
                label = {
                    Text(
                        if (visibleHudIds.size > 1) {
                            stringResource(R.string.world_hud_count_label, visibleHudIds.size)
                        } else {
                            stringResource(R.string.world_hud_label)
                        },
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_hud_button"),
            )
        }

        if (isNarrowActionStack) {
            // Stack bottom-end action chips into two compact rows on narrow phones (< 430dp).
            val showSitChip = !isGroundSitting && !isFlying
            val showHudChip = wornHuds.isNotEmpty() || detachedSessionHuds.isNotEmpty()
            if (showSitChip || showHudChip) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showSitChip) renderSitChip()
                    if (showHudChip) renderHudMenuChip()
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                renderCamChip()
                renderFlyChip()
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                renderCamChip()
                if (!isGroundSitting && !isFlying) {
                    renderSitChip()
                }
                renderFlyChip()
                if (wornHuds.isNotEmpty() || detachedSessionHuds.isNotEmpty()) renderHudMenuChip()
            }
        }
    }
}

@Composable
private fun WorldCameraControlsSheetContent(
    host: ViewerHost,
    renderer: WorldRenderEngine,
    camMode: CameraMode,
    savedCameraBookmarks: List<CameraBookmark>,
    savedCustomSnap: CameraSnapAngle?,
    onSavedCustomSnapChange: (CameraSnapAngle) -> Unit,
    pitchUpInteraction: MutableInteractionSource,
    pitchDownInteraction: MutableInteractionSource,
    zoomOutInteraction: MutableInteractionSource,
    zoomInInteraction: MutableInteractionSource,
    localHoverHeight: Float,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    // Camera Mode selector
    Text(
        text = stringResource(R.string.world_cam_section_mode),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = cs.onSurfaceVariant,
        modifier = Modifier.semantics { heading() },
    )
    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
    ) {
        ThemedChip(
            selected = camMode == CameraMode.ORBIT,
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                renderer.cameraRig.selectMode(CameraMode.ORBIT, host.session.bodyYawRadians)
            },
            label = { Text(stringResource(R.string.camera_mode_follow)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_mode_follow"),
        )
        ThemedChip(
            selected = camMode == CameraMode.FOCUS,
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                renderer.cameraRig.selectMode(CameraMode.FOCUS, host.session.bodyYawRadians)
            },
            label = { Text(stringResource(R.string.camera_mode_free_orbit)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_mode_free_orbit"),
        )
        ThemedChip(
            selected = camMode == CameraMode.FREE_PAN,
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                renderer.cameraRig.selectMode(CameraMode.FREE_PAN, host.session.bodyYawRadians)
            },
            label = { Text(stringResource(R.string.camera_mode_pan_only)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_mode_pan_only"),
        )
        ThemedChip(
            selected = camMode == CameraMode.MOUSELOOK,
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                renderer.cameraRig.selectMode(CameraMode.MOUSELOOK, host.session.bodyYawRadians)
            },
            label = { Text(stringResource(R.string.camera_mode_mouselook)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_mode_mouselook"),
        )
    }

    // Angle Snap Presets & Custom Angle
    Text(
        text = stringResource(R.string.world_cam_section_presets),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = cs.onSurfaceVariant,
    )
    ThemedFlowActionRow(
        horizontalSpacing = 6.dp,
    ) {
        for (preset in CameraSnapPreset.entries) {
            ThemedChip(
                selected = false,
                onClick = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    renderer.cameraRig.snapToPreset(preset, host.session.bodyYawRadians)
                },
                label = { Text(stringResource(preset.labelRes())) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_cam_snap_${preset.name.lowercase()}"),
            )
        }
    }
    if (savedCameraBookmarks.isNotEmpty()) {
        ThemedFlowActionRow(
            horizontalSpacing = 6.dp,
        ) {
            for (bookmark in savedCameraBookmarks) {
                ThemedChip(
                    selected = false,
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        renderer.cameraRig.applyBookmark(bookmark)
                    },
                    label = { Text(bookmark.name) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_cam_bookmark_${bookmark.id}"),
                )
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedButton(
            onClick = {
                performHaptic(HapticEffect.CHIP_TAP)
                val captured = renderer.cameraRig.captureCustomAngle(host.session.bodyYawRadians)
                host.saveCustomCameraSnap(captured)
                onSavedCustomSnapChange(captured)
            },
            variant = ThemedButtonVariant.TONAL,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_set_angle"),
        ) {
            Icon(
                imageVector = Icons.Filled.BookmarkAdd,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.camera_snap_set_angle))
        }
        ThemedButton(
            enabled = savedCustomSnap != null,
            onClick = {
                val angle = savedCustomSnap ?: return@ThemedButton
                performHaptic(HapticEffect.CHIP_TAP)
                renderer.cameraRig.snapToCustomAngle(angle, host.session.bodyYawRadians)
            },
            variant = ThemedButtonVariant.TONAL,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_cam_my_angle"),
        ) {
            Text(stringResource(R.string.camera_snap_my_angle))
        }
    }

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

    // Single-pointer Pitch & Zoom controls (all >= 48dp)
    Text(
        text = stringResource(R.string.world_cam_section_adjust),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = cs.onSurfaceVariant,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedFilledTonalIconButton(
            onClick = { renderer.nudgeCameraPitch(CAMERA_PITCH_STEP_RADIANS) },
            interactionSource = pitchUpInteraction,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_pitch_up"),
        ) {
            Icon(
                Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(R.string.world_cam_pitch_up_cd),
            )
        }
        ThemedFilledTonalIconButton(
            onClick = { renderer.nudgeCameraPitch(-CAMERA_PITCH_STEP_RADIANS) },
            interactionSource = pitchDownInteraction,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_pitch_down"),
        ) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.world_cam_pitch_down_cd),
            )
        }
        ThemedFilledTonalIconButton(
            onClick = {
                renderer.cameraRig.zoom(CAMERA_ZOOM_STEP_METERS)
            },
            interactionSource = zoomOutInteraction,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_zoom_out"),
        ) {
            Icon(Icons.Filled.ZoomOut, contentDescription = stringResource(R.string.world_map_action_zoom_out))
        }
        ThemedFilledTonalIconButton(
            onClick = {
                renderer.cameraRig.zoom(-CAMERA_ZOOM_STEP_METERS)
            },
            interactionSource = zoomInInteraction,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_zoom_in"),
        ) {
            Icon(Icons.Filled.ZoomIn, contentDescription = stringResource(R.string.world_map_action_zoom_in))
        }
    }

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

    // Integrated Hover Height controls (single canonical location)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("world_hover_chip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "${stringResource(R.string.world_cam_section_hover)} · ${LocaleFormatters.formatSignedMeters(localHoverHeight)}",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = cs.onSurface,
        )
        ThemedButton(
            onClick = {
                performHaptic(HapticEffect.CONFIRM)
                host.setLocalHoverHeight(0f, syncImmediately = true)
            },
            enabled = abs(localHoverHeight) > 0.004f,
            variant = ThemedButtonVariant.TEXT,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("world_hover_reset"),
        ) {
            Text(stringResource(R.string.hover_height_reset))
        }
    }
    ThemedLabeledSlider(
        label = stringResource(R.string.world_cam_section_hover),
        value = localHoverHeight.coerceIn(-2.0f, 2.0f),
        onValueChange = { next ->
            val prevZero = abs(localHoverHeight) < 0.005f
            val snapped = if (abs(next) < 0.015f) 0f else next
            if (!prevZero && snapped == 0f) {
                performHaptic(HapticEffect.SLIDER_STEP)
            }
            host.setLocalHoverHeight(snapped)
        },
        valueRange = -2.0f..2.0f,
        valueFormatter = AccessibleControlsDefaults::formatSignedMeters,
        showHeader = false,
        sliderModifier = Modifier.testTag("world_hover_slider"),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedFilledTonalIconButton(
            onClick = {
                performHaptic(HapticEffect.SLIDER_STEP)
                host.setLocalHoverHeight(localHoverHeight - 0.01f, syncImmediately = true)
            },
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_hover_minus"),
        ) {
            Icon(
                imageVector = Icons.Filled.Remove,
                contentDescription = stringResource(R.string.hover_height_decrease_cd),
            )
        }
        ThemedFilledTonalIconButton(
            onClick = {
                performHaptic(HapticEffect.SLIDER_STEP)
                host.setLocalHoverHeight(localHoverHeight + 0.01f, syncImmediately = true)
            },
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("world_hover_plus"),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.hover_height_increase_cd),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

internal fun shouldTriggerTapStepPulse(
    pressStartedAtMs: Long,
    releaseAtMs: Long,
    holdThresholdMs: Long = DPAD_HOLD_THRESHOLD_MS,
): Boolean {
    val wasSustainedHold = pressStartedAtMs > 0L && (releaseAtMs - pressStartedAtMs) >= holdThresholdMs
    return !wasSustainedHold
}

@Composable
private fun VerticalMovementButton(
    label: String,
    interactionSource: MutableInteractionSource,
    onStepClick: () -> Unit,
    onSustainedHoldRelease: () -> Unit,
    testTag: String,
) {
    val performHaptic = rememberHapticPerformer()
    val isPressed by interactionSource.collectIsPressedAsState()
    var pressStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPressed) {
        if (isPressed) {
            pressStartedAtMs = SystemClock.uptimeMillis()
            performHaptic(HapticEffect.MOVEMENT_PRESS)
        }
    }
    ThemedButton(
        onClick = {
            val started = pressStartedAtMs
            pressStartedAtMs = 0L
            if (shouldTriggerTapStepPulse(started, SystemClock.uptimeMillis())) {
                onStepClick()
            } else {
                onSustainedHoldRelease()
            }
        },
        interactionSource = interactionSource,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = label }
            .testTag(testTag),
        variant = ThemedButtonVariant.TONAL,
    ) {
        Text(label)
    }
}

@Composable
private fun AlwaysRunToggleButton(
    alwaysRun: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val runStateText = stringResource(
        when {
            !enabled -> R.string.world_always_run_state_locked
            alwaysRun -> R.string.world_always_run_state_on
            else -> R.string.world_always_run_state_off
        },
    )
    Box(modifier = modifier.size(48.dp)) {
        ThemedFilledTonalIconButton(
            onClick = onToggle,
            enabled = enabled,
            shape = look.buttonShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (alwaysRun) cs.primaryContainer else cs.surfaceContainerLow.copy(alpha = 0.78f),
                contentColor = if (alwaysRun) cs.onPrimaryContainer else cs.onSurface,
                disabledContainerColor = cs.surfaceContainerLow.copy(alpha = 0.42f),
                disabledContentColor = cs.onSurface.copy(alpha = 0.38f),
            ),
            modifier = Modifier
                .size(48.dp)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .border(
                    width = layout.borderWidth.coerceAtLeast(1.dp),
                    color = when {
                        !enabled -> cs.outlineVariant.copy(alpha = 0.35f)
                        alwaysRun -> cs.primary.copy(alpha = 0.7f)
                        else -> cs.outlineVariant.copy(alpha = 0.7f)
                    },
                    shape = look.buttonShape,
                )
                .semantics {
                    stateDescription = runStateText
                }
                .testTag("world_always_run_toggle"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.DirectionsRun,
                contentDescription = stringResource(
                    when {
                        !enabled -> R.string.world_always_run_locked_cd
                        alwaysRun -> R.string.world_always_run_on_cd
                        else -> R.string.world_always_run_off_cd
                    },
                ),
                modifier = Modifier.size(22.dp),
            )
        }
        if (!enabled) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp)
                    .background(cs.surfaceContainerHigh, look.badgeShape)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.6f), look.badgeShape),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = cs.tertiary,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}

@Composable
private fun DirectionalPadButton(
    icon: ImageVector,
    label: String,
    interactionSource: MutableInteractionSource,
    onStepClick: () -> Unit,
    testTag: String,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val isPressed by interactionSource.collectIsPressedAsState()
    var pressStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPressed) {
        if (isPressed) {
            pressStartedAtMs = SystemClock.uptimeMillis()
            performHaptic(HapticEffect.MOVEMENT_PRESS)
        }
    }
    ThemedFilledTonalIconButton(
        onClick = {
            val started = pressStartedAtMs
            pressStartedAtMs = 0L
            if (shouldTriggerTapStepPulse(started, SystemClock.uptimeMillis())) {
                onStepClick()
            }
        },
        interactionSource = interactionSource,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = cs.surface.copy(alpha = 0.80f),
            contentColor = cs.onSurface,
        ),
        modifier = Modifier
            .size(48.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(testTag),
    ) {
        Icon(imageVector = icon, contentDescription = label)
    }
}

@Composable
internal fun WorldStatsAndPerformanceOverlay(
    perfMonitorEnabled: Boolean,
    showRenderStats: Boolean,
    latestWorldStatsFlow: StateFlow<WorldStats>,
    preloadTelemetryFlow: StateFlow<PredictivePreloadTelemetry>,
    vramBudgetMb: Int,
    developerMode: Boolean,
    onDisablePerfMonitor: () -> Unit,
    modifier: Modifier = Modifier,
    maxOverlayWidth: Dp = HUD_PERF_OVERLAY_MAX_WIDTH,
    showLagMeter: Boolean = false,
    simTelemetry: SimTelemetry = SimTelemetry(),
    regionName: String? = null,
    onDisableLagMeter: () -> Unit = {},
    assetTelemetryProvider: () -> AssetPipelineTelemetry? = { null },
    streamerStatsProvider: () -> TextureStreamerTelemetry? = { null },
    networkTelemetryProvider: () -> NetworkTelemetry? = { null },
) {
    if (showLagMeter) {
        WorldScopedLagMeterOverlay(
            latestWorldStatsFlow = latestWorldStatsFlow,
            simTelemetry = simTelemetry,
            regionName = regionName,
            vramBudgetMb = vramBudgetMb,
            onDisableOverlay = onDisableLagMeter,
            modifier = modifier,
            maxOverlayWidth = maxOverlayWidth,
        )
    }
    if (!perfMonitorEnabled && !showRenderStats) return
    val stats by latestWorldStatsFlow.collectAsState()
    if (perfMonitorEnabled) {
        WorldScopedPerformanceMonitorOverlay(
            stats = stats,
            vramBudgetMb = vramBudgetMb,
            preloadTelemetryFlow = preloadTelemetryFlow,
            diagnosticHudEnabled = developerMode,
            onDisableOverlay = onDisablePerfMonitor,
            modifier = modifier,
            maxOverlayWidth = maxOverlayWidth,
            assetTelemetryProvider = assetTelemetryProvider,
            streamerStatsProvider = streamerStatsProvider,
            networkTelemetryProvider = networkTelemetryProvider,
            simTelemetry = simTelemetry,
        )
    } else if (showRenderStats) {
        val cs = MaterialTheme.colorScheme
        val layout = LocalLinkpointLayout.current
        // Compact telemetry strip (toggled via World Tools -> Stats)
        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.surface.copy(alpha = 0.78f),
            contentColor = cs.onSurface,
            border = if (layout.borderWidth > 0.dp) BorderStroke(layout.borderWidth, cs.outlineVariant.copy(alpha = 0.75f)) else null,
            modifier = modifier
                .widthIn(max = maxOverlayWidth)
                .testTag("world_render_stats_overlay"),
        ) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                val cullSuffix = if (stats.culled > 0) " (${stats.culled} culled)" else ""
                val syncSuffix = when {
                    stats.batterySaverActive -> " · Eco ${stats.maxRenderScalePercent}%"
                    stats.vsyncStatus.isNotBlank() -> " · ${stats.vsyncStatus}"
                    else -> ""
                }
                Text(
                    stringResource(
                        R.string.world_world_objs_fps_mb,
                        stats.engineLabel,
                        stats.drawn,
                        stats.objectsInRegion,
                        cullSuffix,
                        stats.fps,
                        syncSuffix,
                        stats.vramUsedMb,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                )
                val jellySuffix = if (stats.jellyDolls > 0) stringResource(R.string.world_hud_stats_jelly_dolls_suffix, stats.jellyDolls) else ""
                val attachSuffix = if (stats.attachments > 0) stringResource(R.string.world_hud_stats_attachments_suffix, stats.attachments) else ""
                val gpuSuffix = if (stats.gpuSkinned > 0) stringResource(R.string.world_hud_stats_gpu_skin_suffix, stats.gpuSkinned) else ""
                val particlesLabel = stringResource(R.string.world_hud_stats_particles, stats.particles)
                val shadowSuffix = if (stats.sunShadowsActive) stringResource(R.string.world_hud_stats_shadows_suffix) else ""
                Text(
                    stringResource(
                        R.string.world_world_avatars_particles,
                        stats.avatars,
                        attachSuffix,
                        gpuSuffix,
                        jellySuffix,
                        particlesLabel,
                        shadowSuffix,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                )
                if (stats.meshesPending > 0 || stats.texturesPending > 0) {
                    Text(
                        stringResource(
                            R.string.world_world_loading_meshes_textures,
                            stats.meshesPending,
                            stats.texturesPending,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldScopedPerformanceMonitorOverlay(
    stats: WorldStats,
    vramBudgetMb: Int,
    preloadTelemetryFlow: StateFlow<PredictivePreloadTelemetry>,
    diagnosticHudEnabled: Boolean,
    onDisableOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    maxOverlayWidth: Dp = HUD_PERF_OVERLAY_MAX_WIDTH,
    assetTelemetryProvider: () -> AssetPipelineTelemetry? = { null },
    streamerStatsProvider: () -> TextureStreamerTelemetry? = { null },
    networkTelemetryProvider: () -> NetworkTelemetry? = { null },
    simTelemetry: SimTelemetry = SimTelemetry(),
) {
    val preloadTelemetry by preloadTelemetryFlow.collectAsState()
    val assetTelemetry = remember(stats) { assetTelemetryProvider() }
    val streamerStats = remember(stats) { streamerStatsProvider() }
    val networkTelemetry = remember(stats) { networkTelemetryProvider() }
    WorldPerformanceMonitorOverlay(
        stats = stats,
        vramBudgetMb = vramBudgetMb,
        preloadTelemetry = preloadTelemetry,
        diagnosticHudEnabled = diagnosticHudEnabled,
        onDisableOverlay = onDisableOverlay,
        modifier = modifier,
        maxWidth = maxOverlayWidth,
        assetTelemetry = assetTelemetry,
        streamerStats = streamerStats,
        networkTelemetry = networkTelemetry,
        simTelemetry = simTelemetry,
    )
}

@Composable
private fun WorldScopedLagMeterOverlay(
    latestWorldStatsFlow: StateFlow<WorldStats>,
    simTelemetry: SimTelemetry,
    regionName: String?,
    vramBudgetMb: Int,
    onDisableOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    maxOverlayWidth: Dp = HUD_PERF_OVERLAY_MAX_WIDTH,
) {
    val stats by latestWorldStatsFlow.collectAsState()
    WorldLagMeterOverlay(
        worldStats = stats,
        simTelemetry = simTelemetry,
        regionName = regionName,
        vramBudgetMb = vramBudgetMb,
        onDisableOverlay = onDisableOverlay,
        modifier = modifier,
        maxWidth = maxOverlayWidth,
    )
}

@Composable
internal fun BoxScope.WorldMinimapHud(
    host: ViewerHost,
    miniMapState: MiniMapState,
    cameraYawFlow: StateFlow<Float>,
    rlvaEnabled: Boolean,
    showMinimap: Boolean,
    topClearance: Dp,
    endPadding: Dp = 10.dp,
    compact: Boolean = false,
    canvasSizeOverride: Dp? = null,
    collapsedToPill: Boolean = false,
    minimapRestoreFocusRequester: FocusRequester? = null,
    onOpenAboutLand: () -> Unit = {},
    onOpenWorldMap: () -> Unit = {},
) {
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()
    val rlvaCanShowMinimap = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canShowMinimap()
    }
    val rlvaCanShowLocation = remember(rlvaEnabled, rlvaRestrictions, privacyShield.isActive) {
        !privacyShield.effectiveHideLocation(rlvaHidesLocation = rlvaEnabled && !host.session.rlva.canShowLocation())
    }
    val rlvaCanShowNames = remember(rlvaEnabled, rlvaRestrictions, privacyShield.isActive) {
        (!rlvaEnabled || host.session.rlva.canShowNames()) && !privacyShield.isActive
    }
    if (!showMinimap || !miniMapState.visible || !rlvaCanShowMinimap) return
    val nearbyAvatars by host.session.nearby.collectAsState()
    val agentPosState = host.session.agentPosition.collectAsState()
    val selfPosState = remember(agentPosState) {
        derivedStateOf { agentPosState.value ?: Vec3(128f, 128f, 25f) }
    }
    val cameraYawRadState = cameraYawFlow.collectAsState()
    val region by host.session.region.collectAsState()
    val mapServerUrl by host.session.mapServerUrl.collectAsState()
    val friends by host.session.friends.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val contactSetState by host.contactSetState.collectAsState()
    val avatarMarkColors by host.avatarMarkColors.collectAsState()
    val parcelOverlaySnapshot by host.session.parcelOverlaySnapshot.collectAsState()
    val showPropertyLines by host.showPropertyLines.collectAsState()
    val showLandOwners by host.showLandOwners.collectAsState()
    val capabilityProfile by host.session.gridCapabilityProfile.collectAsState()
    val parcelOverlay by host.session.parcelOverlay.collectAsState()
    val sceneStructuralRevision by host.session.scene.structuralRevision.collectAsState()
    val friendIds = remember(friends) { friends.mapTo(HashSet()) { it.id } }
    val chatRanges = remember(capabilityProfile.serverLimits) {
        MiniMapNavigation.resolveChatRanges(capabilityProfile.serverLimits)
    }
    val sceneObjects = remember(sceneStructuralRevision, miniMapState.showObjects) {
        if (miniMapState.showObjects) {
            MiniMapNavigation.extractSceneObjectDots(host.session.scene.snapshot())
        } else {
            emptyList()
        }
    }
    LaunchedEffect(region?.handle) {
        host.recenterMiniMap()
    }
    val miniMapWaypointLabel = stringResource(R.string.world_minimap_waypoint_label)
    val residentFallbackLabel = stringResource(R.string.world_minimap_resident_fallback)
    val trackedAvatarId = miniMapState.trackedAvatarId
    val trackedAvatar = remember(nearbyAvatars, trackedAvatarId) {
        trackedAvatarId?.let { id -> nearbyAvatars.firstOrNull { it.id == id } }
    }
    LaunchedEffect(trackedAvatarId, trackedAvatar?.x, trackedAvatar?.y, trackedAvatar?.z, rlvaCanShowNames) {
        val av = trackedAvatar ?: return@LaunchedEffect
        val label = if (!rlvaCanShowNames) {
            MinimapAccessibility.MASKED_RESIDENT_NAME
        } else {
            av.name?.takeIf { it.isNotBlank() } ?: residentFallbackLabel
        }
        host.syncTrackedMiniMapAvatarBeacon(
            avatarId = av.id,
            displayLabel = label,
            position = Vec3(av.x.toFloat(), av.y.toFloat(), av.z.toFloat()),
        )
    }
    WorldMinimapOverlay(
        state = miniMapState,
        selfPosState = selfPosState,
        selfId = host.session.selfId,
        cameraYawRadState = cameraYawRadState,
        nearbyAvatars = nearbyAvatars,
        rlvaCanShowMinimap = rlvaCanShowMinimap,
        rlvaCanShowLocation = rlvaCanShowLocation,
        rlvaCanShowNames = rlvaCanShowNames,
        region = region,
        mapServerUrl = mapServerUrl,
        terrainTileBitmapFlow = host.terrainTileBitmap,
        parcelOverlaySnapshot = parcelOverlaySnapshot,
        showPropertyLines = showPropertyLines,
        showLandOwners = showLandOwners,
        friendIds = friendIds,
        mutedIds = mutedIds,
        contactSetState = contactSetState,
        avatarMarkColors = avatarMarkColors,
        onSetAvatarMarkColor = host::setAvatarMarkColor,
        onClearAvatarMarkColor = host::clearAvatarMarkColor,
        onClearAllAvatarMarkColors = host::clearAllAvatarMarkColors,
        chatRanges = chatRanges,
        parcelOverlay = parcelOverlay,
        sceneObjects = sceneObjects,
        onTapWalk = { x, y ->
            if (host.session.state.value == ConnectionState.CONNECTED) {
                host.startWalkToWaypoint(x, y, z = null, label = miniMapWaypointLabel)
            }
        },
        onLongPressTeleport = { x, y ->
            if (host.session.state.value == ConnectionState.CONNECTED) {
                val liveZ = (agentPosState.value ?: Vec3(128f, 128f, 25f)).z
                host.session.teleportLocal(x, y, liveZ)
            }
        },
        onTeleportToAvatar = { pip ->
            if (host.session.state.value == ConnectionState.CONNECTED) {
                val _ = host.session.teleportToAvatar(pip.id)
            }
        },
        onFocusAvatar = { pip ->
            val sceneObj = host.session.scene.findByFullId(pip.id)
            val fallbackPos = sceneObj?.let { host.session.scene.interpolatedWorldTransform(it)?.first }
                ?: Vec3(pip.x, pip.y, pip.z)
            host.focusCameraTarget.value = CameraFocusTarget(
                fallbackPosition = fallbackPos,
                localId = sceneObj?.localId,
                fullId = pip.id,
                displayName = pip.name.takeIf { it.isNotBlank() },
            )
        },
        onOpenProfile = { pip ->
            host.openProfile(pip.id, pip.name)
        },
        onStartIm = { pip ->
            host.imTarget.value = pip.id to pip.name.ifBlank { "—" }
        },
        onPan = host::panMiniMap,
        onRecenter = host::recenterMiniMap,
        onToggleAutoCenter = host::setMiniMapAutoCenter,
        onToggleChatRings = host::setMiniMapShowChatRings,
        onToggleWhisperRing = host::setMiniMapShowWhisperRing,
        onToggleChatRing = host::setMiniMapShowChatRing,
        onToggleShoutRing = host::setMiniMapShowShoutRing,
        onToggleShowObjects = host::setMiniMapShowObjects,
        onToggleShowPropertyLines = host::setMiniMapShowPropertyLines,
        onToggleShowParcelsForSale = host::setMiniMapShowParcelsForSale,
        onStartTracking = { pip ->
            val label = MinimapAccessibility.displayNameForPip(pip, rlvaCanShowNames)
            host.startTrackingMiniMapAvatar(
                avatarId = pip.id,
                displayLabel = label,
                position = Vec3(pip.x, pip.y, pip.z),
            )
        },
        onStopTracking = host::stopTrackingMiniMapAvatar,
        onOpenAboutLand = onOpenAboutLand,
        onOpenWorldMap = {
            val regionName = region?.name?.trim().orEmpty()
            if (regionName.isNotEmpty()) {
                host.previewRegionOnMap(regionName)
            } else {
                onOpenWorldMap()
            }
        },
        onCycleZoom = host::cycleMiniMapZoom,
        onToggleRotate = host::toggleMiniMapRotation,
        onClose = { host.setMiniMapVisible(false) },
        compact = compact,
        canvasSizeOverride = canvasSizeOverride,
        collapsedToPill = collapsedToPill,
        restoreFocusRequester = minimapRestoreFocusRequester,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = topClearance, end = endPadding),
    )
}

@Composable
internal fun WorldAutopilotTopBanner(
    host: ViewerHost,
    waypoint: WaypointTarget?,
    autoPilotState: AutoPilotState,
) {
    val agentPos by host.session.agentPosition.collectAsState()
    val selfPosVec = agentPos ?: Vec3(128f, 128f, 25f)
    WaypointAutopilotStrip(
        selfPos = selfPosVec,
        waypoint = waypoint,
        autoPilotState = autoPilotState,
        onStop = { host.stopWalkToWaypoint("Cancelled by user") },
    )
}

internal fun resolveWorldToolsGridColumns(
    availableWidthDp: Dp,
    fontScale: Float,
): Int = if (availableWidthDp < 360.dp || fontScale >= 1.15f) 2 else 3

private data class WorldToolChipSpec(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val onClick: () -> Unit,
    val modifier: Modifier = Modifier,
)

@Composable
private fun WorldToolChipGrid(
    chips: List<WorldToolChipSpec>,
    columns: Int,
    modifier: Modifier = Modifier,
) {
    val safeColumns = columns.coerceAtLeast(1)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chips.chunked(safeColumns).forEach { rowChips ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowChips.forEach { chip ->
                    WorldToolGridChip(
                        label = chip.label,
                        icon = chip.icon,
                        selected = chip.selected,
                        onClick = chip.onClick,
                        modifier = Modifier
                            .weight(1f)
                            .then(chip.modifier),
                    )
                }
                repeat(safeColumns - rowChips.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun WorldToolGridChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (selected) cs.primaryContainer else null
    val contentColor = if (selected) cs.onPrimaryContainer else null
    val border = if (selected) BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)) else null
    ThemedCard(
        onClick = onClick,
        containerColor = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 56.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(
                LocalLinkpointLook.current.densityTokens.listSpacing / 2,
                Alignment.CenterVertically,
            ),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.labelMedium.copy(lineHeight = 1.2.em),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorldToolSafetyPill(
    label: String,
    icon: ImageVector,
    isDestructive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (isDestructive) cs.errorContainer else cs.secondaryContainer
    val contentColor = if (isDestructive) cs.onErrorContainer else cs.onSecondaryContainer
    val borderColor = if (isDestructive) cs.error.copy(alpha = 0.5f) else cs.secondary.copy(alpha = 0.4f)
    ThemedClickableSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorldToolMoreLinkPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedCard(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private val customSnapshotSizeSaver = listSaver<CustomSnapshotSize, Any>(
    save = { listOf(it.width, it.height, it.lockAspectRatio) },
    restore = { saved ->
        CustomSnapshotSize(
            width = (saved.getOrNull(0) as? Int) ?: SnapshotCapture.DEFAULT_CUSTOM_WIDTH_PX,
            height = (saved.getOrNull(1) as? Int) ?: SnapshotCapture.DEFAULT_CUSTOM_HEIGHT_PX,
            lockAspectRatio = (saved.getOrNull(2) as? Boolean) ?: true,
        )
    },
)

@Composable
internal fun PhototoolsCompositionOverlay(
    visible: Boolean,
    guideMode: CompositionGuideMode,
    showAspectFrameMask: Boolean,
    resolution: SnapshotResolution,
    customSnapshotSize: CustomSnapshotSize,
    deviceTier: app.linkpoint.core.DeviceTier,
    modifier: Modifier = Modifier,
) {
    if (!visible || (guideMode == CompositionGuideMode.OFF && !showAspectFrameMask)) return
    val cs = MaterialTheme.colorScheme
    val scrimColor = cs.surface.copy(alpha = 0.60f)
    val haloColor = cs.scrim.copy(alpha = 0.58f)
    val lineColor = cs.onSurface.copy(alpha = 0.78f)
    val borderColor = cs.onSurface
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("world_phototools_composition_overlay"),
    ) {
        val canvasW = size.width.roundToInt()
        val canvasH = size.height.roundToInt()
        if (canvasW <= 0 || canvasH <= 0) return@Canvas

        val (targetW, targetH) = SnapshotCapture.computeTargetDimensions(
            srcWidth = canvasW,
            srcHeight = canvasH,
            resolution = resolution,
            deviceTier = deviceTier,
            customSize = customSnapshotSize,
        )
        val crop = SnapshotCapture.computeCenterCropRect(
            srcWidth = canvasW,
            srcHeight = canvasH,
            targetWidth = targetW,
            targetHeight = targetH,
        )
        val frameLeft = crop.left.toFloat()
        val frameTop = crop.top.toFloat()
        val frameW = crop.width.toFloat()
        val frameH = crop.height.toFloat()
        val frameRight = frameLeft + frameW
        val frameBottom = frameTop + frameH

        if (showAspectFrameMask) {
            if (frameTop > 0f) {
                drawRect(
                    color = scrimColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width, frameTop),
                )
            }
            if (frameBottom < size.height) {
                drawRect(
                    color = scrimColor,
                    topLeft = Offset(0f, frameBottom),
                    size = Size(size.width, size.height - frameBottom),
                )
            }
            if (frameLeft > 0f) {
                drawRect(
                    color = scrimColor,
                    topLeft = Offset(0f, frameTop),
                    size = Size(frameLeft, frameH),
                )
            }
            if (frameRight < size.width) {
                drawRect(
                    color = scrimColor,
                    topLeft = Offset(frameRight, frameTop),
                    size = Size(size.width - frameRight, frameH),
                )
            }
            drawRect(
                color = haloColor,
                topLeft = Offset(frameLeft, frameTop),
                size = Size(frameW, frameH),
                style = Stroke(width = 3.dp.toPx()),
            )
            drawRect(
                color = borderColor,
                topLeft = Offset(frameLeft, frameTop),
                size = Size(frameW, frameH),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }

        val haloWidth = 2.5.dp.toPx()
        val lineWidth = 1.dp.toPx()

        fun drawDualLine(start: Offset, end: Offset) {
            drawLine(color = haloColor, start = start, end = end, strokeWidth = haloWidth)
            drawLine(color = lineColor, start = start, end = end, strokeWidth = lineWidth)
        }

        when (guideMode) {
            CompositionGuideMode.OFF -> Unit

            CompositionGuideMode.RULE_OF_THIRDS -> {
                val fractions = floatArrayOf(1f / 3f, 2f / 3f)
                for (f in fractions) {
                    val x = frameLeft + frameW * f
                    drawDualLine(Offset(x, frameTop), Offset(x, frameBottom))
                    val y = frameTop + frameH * f
                    drawDualLine(Offset(frameLeft, y), Offset(frameRight, y))
                }
            }

            CompositionGuideMode.GOLDEN_RATIO -> {
                val fractions = floatArrayOf(0.381966f, 0.618034f)
                for (f in fractions) {
                    val x = frameLeft + frameW * f
                    drawDualLine(Offset(x, frameTop), Offset(x, frameBottom))
                    val y = frameTop + frameH * f
                    drawDualLine(Offset(frameLeft, y), Offset(frameRight, y))
                }
            }

            CompositionGuideMode.CENTER_CROSSHAIR -> {
                val cx = frameLeft + frameW * 0.5f
                val cy = frameTop + frameH * 0.5f
                drawDualLine(Offset(cx, frameTop), Offset(cx, frameBottom))
                drawDualLine(Offset(frameLeft, cy), Offset(frameRight, cy))
                val radius = 10.dp.toPx()
                drawCircle(
                    color = haloColor,
                    radius = radius,
                    center = Offset(cx, cy),
                    style = Stroke(width = haloWidth),
                )
                drawCircle(
                    color = lineColor,
                    radius = radius,
                    center = Offset(cx, cy),
                    style = Stroke(width = lineWidth),
                )
            }
        }
    }
}

@Composable
private fun BoxScope.WorldCenterReticle(
    capturing360: Boolean,
    isMouselook: Boolean,
    hardwareActiveFlow: StateFlow<Boolean>,
) {
    val hardwareActive by hardwareActiveFlow.collectAsState()
    if (!capturing360 && (isMouselook || hardwareActive)) {
        val cs = MaterialTheme.colorScheme
        val lp = LocalLinkpoint.current
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(20.dp)
                .border(2.dp, lp.reticleHalo, CircleShape)
                .testTag("world_mouselook_reticle"),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .border(1.5.dp, cs.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun WorldMovementPadContainer(
    hardwareActiveFlow: StateFlow<Boolean>,
    hudEditLayoutMode: Boolean,
    hardwareInputEnabled: Boolean,
    chatMiniFeedExpanded: Boolean = false,
    content: @Composable (padAlpha: Float) -> Unit,
) {
    val hardwareActive by hardwareActiveFlow.collectAsState()
    val padAlpha = when {
        chatMiniFeedExpanded -> 0.3f
        hudEditLayoutMode -> 0.45f
        hardwareActive && hardwareInputEnabled -> 0.45f
        else -> 1f
    }
    content(padAlpha)
}

internal data class RemappedHardwareAxes(
    val strafeAxis: Float,
    val turnAxis: Float,
)

internal fun remapHardwareTurnRateForCameraMode(mode: CameraMode, turnYaw: Float): Float = if (mode == CameraMode.MOUSELOOK) 0f else turnYaw

internal fun remapHardwareMoveAxesForCameraMode(
    mode: CameraMode,
    moveStrafe: Float,
    turnYaw: Float,
): RemappedHardwareAxes = if (mode == CameraMode.MOUSELOOK) {
    RemappedHardwareAxes(
        strafeAxis = (moveStrafe + turnYaw).coerceIn(-1f, 1f),
        turnAxis = 0f,
    )
} else {
    RemappedHardwareAxes(
        strafeAxis = moveStrafe,
        turnAxis = turnYaw,
    )
}

internal fun remapHardwareMovementPulseForCameraMode(
    mode: CameraMode,
    action: WorldAction,
): WorldAction = if (mode == CameraMode.MOUSELOOK) {
    when (action) {
        WorldAction.TURN_LEFT -> WorldAction.STRAFE_LEFT
        WorldAction.TURN_RIGHT -> WorldAction.STRAFE_RIGHT
        else -> action
    }
} else {
    action
}

internal fun effectiveJoystickHorizontalMode(
    mode: CameraMode,
    preferred: JoystickHorizontalMode,
): JoystickHorizontalMode = if (mode == CameraMode.MOUSELOOK) {
    JoystickHorizontalMode.STRAFE
} else {
    preferred
}

internal data class ResolvedTouchHorizontalMovement(
    val activeTurnRate: Float,
    val strafe: Int,
    val turn: Int,
    val stepTurn: Int,
)

internal fun resolveDpadStrafeActive(
    theaterCockpitActive: Boolean,
    mode: CameraMode,
    preferredHorizontalMode: JoystickHorizontalMode,
): Boolean = theaterCockpitActive &&
    effectiveJoystickHorizontalMode(mode, preferredHorizontalMode) == JoystickHorizontalMode.STRAFE

internal fun resolveTouchHorizontalMovementForCameraMode(
    mode: CameraMode,
    stick: TouchJoystickState,
    uiTurn: Int,
    stepStrafe: Int,
    stepTurn: Int,
    dpadStrafeActive: Boolean = false,
): ResolvedTouchHorizontalMovement {
    val stickTurnDir = if (stick.active) analogTurnDirection(stick.turnRate) else 0
    return if (mode == CameraMode.MOUSELOOK) {
        val strafe = when {
            stick.active && stick.strafeDir != 0 -> stick.strafeDir
            stickTurnDir != 0 -> stickTurnDir
            uiTurn != 0 -> uiTurn
            stepStrafe != 0 -> stepStrafe
            else -> stepTurn
        }
        ResolvedTouchHorizontalMovement(
            activeTurnRate = 0f,
            strafe = strafe,
            turn = 0,
            stepTurn = 0,
        )
    } else {
        val activeTurnRate = when {
            stick.active && abs(stick.turnRate) > ANALOG_TURN_THRESHOLD -> stick.turnRate
            !dpadStrafeActive && uiTurn != 0 -> uiTurn.toFloat()
            else -> 0f
        }
        val strafe = when {
            stick.active && stick.strafeDir != 0 -> stick.strafeDir
            dpadStrafeActive && uiTurn != 0 -> uiTurn
            else -> stepStrafe
        }
        val turn = when {
            stickTurnDir != 0 -> stickTurnDir
            !dpadStrafeActive && uiTurn != 0 -> uiTurn
            else -> stepTurn
        }
        ResolvedTouchHorizontalMovement(
            activeTurnRate = activeTurnRate,
            strafe = strafe,
            turn = turn,
            stepTurn = stepTurn,
        )
    }
}

internal fun resolveTouchJoystickDiscreteStep(
    mode: CameraMode,
    preferred: JoystickHorizontalMode,
    direction: JoystickDirection,
): WorldAction = when (direction) {
    JoystickDirection.FORWARD -> WorldAction.MOVE_FORWARD

    JoystickDirection.BACKWARD -> WorldAction.MOVE_BACKWARD

    JoystickDirection.LEFT -> if (effectiveJoystickHorizontalMode(mode, preferred) == JoystickHorizontalMode.TURN) {
        WorldAction.TURN_LEFT
    } else {
        WorldAction.STRAFE_LEFT
    }

    JoystickDirection.RIGHT -> if (effectiveJoystickHorizontalMode(mode, preferred) == JoystickHorizontalMode.TURN) {
        WorldAction.TURN_RIGHT
    } else {
        WorldAction.STRAFE_RIGHT
    }
}

internal fun resolveDpadHorizontalTapAction(
    mode: CameraMode,
    isLeft: Boolean,
): WorldAction = remapHardwareMovementPulseForCameraMode(
    mode = mode,
    action = if (isLeft) WorldAction.TURN_LEFT else WorldAction.TURN_RIGHT,
)

internal fun shouldDispatchWorldInput(
    isWorldResumed: Boolean,
    isWindowFocused: Boolean,
): Boolean = isWorldResumed && isWindowFocused

internal fun shouldShowReleaseKeysChip(scriptControls: ScriptControlState): Boolean = scriptControls.hasCapturedControls

internal fun shouldShowFireButton(
    isMouselook: Boolean,
    scriptControls: ScriptControlState,
): Boolean = isMouselook || scriptControls.hasButtonCapture

internal fun shouldShowVerticalButtons(
    isSeated: Boolean,
    scriptControls: ScriptControlState,
): Boolean = !isSeated || scriptControls.hasVerticalCapture

internal fun shouldUseFlightVerticalLabels(
    isFlying: Boolean,
    isSeated: Boolean,
    scriptControls: ScriptControlState,
): Boolean = isFlying || (isSeated && scriptControls.hasVerticalCapture)

/**
 * Resolves whether primary fire is active for the current frame.
 *
 * [rightTriggerPressed] is the contextual Mouselook / script button-capture fire fallback emitted
 * only when `KEYCODE_BUTTON_R2` keeps its default [WorldAction.ZOOM_IN] binding; explicit
 * [WorldAction.PRIMARY_FIRE] bindings (on R2 or any other control) arrive via [hardwarePrimaryFire].
 */
internal fun resolvePrimaryFireActive(
    touchFirePressed: Boolean,
    hardwarePrimaryFire: Boolean,
    rightTriggerPressed: Boolean,
    isMouselook: Boolean,
    scriptControls: ScriptControlState,
): Boolean = touchFirePressed ||
    hardwarePrimaryFire ||
    ((isMouselook || scriptControls.hasButtonCapture) && rightTriggerPressed)

internal fun resolveActiveZoomRate(
    axes: InputAxesState,
    uiZoom: Float,
    isMouselook: Boolean,
    scriptControls: ScriptControlState,
): Float {
    val hardwareZoomDelta = if (isMouselook || scriptControls.hasButtonCapture) {
        axes.zoomDeltaWithoutRightTrigger
    } else {
        axes.zoomDelta
    }
    return if (abs(hardwareZoomDelta) > 0.01f) hardwareZoomDelta else uiZoom
}

internal fun isLocalTurnBlocked(
    turnDirection: Int,
    scriptControls: ScriptControlState,
): Boolean = when {
    turnDirection > 0 -> scriptControls.isBlocked(AgentControl.YAW_POS)
    turnDirection < 0 -> scriptControls.isBlocked(AgentControl.YAW_NEG)
    else -> false
}

internal fun resolveLocalTurnRate(
    activeTurnRate: Float,
    scriptControls: ScriptControlState,
): Float = when {
    activeTurnRate > 0f && scriptControls.isBlocked(AgentControl.YAW_POS) -> 0f
    activeTurnRate < 0f && scriptControls.isBlocked(AgentControl.YAW_NEG) -> 0f
    else -> activeTurnRate
}

@Composable
internal fun HudAdjustModeBanner(
    activeHudLabel: String,
    hudScalePercent: Int,
    onReset: () -> Unit,
    onDone: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    Surface(
        shape = look.buttonShape,
        color = cs.surfaceContainer.copy(alpha = 0.88f),
        contentColor = cs.onSurface,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.85f)),
        shadowElevation = 6.dp,
        modifier = Modifier
            .widthIn(max = 368.dp)
            .linkpointPoliteStatus("Adjusting $activeHudLabel. Drag to move or pinch to scale.")
            .testTag("world_hud_adjust_bar"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(cs.primary, CircleShape),
                )
                Text(
                    text = stringResource(R.string.world_world_adjusting, activeHudLabel),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Surface(
                    shape = look.badgeShape,
                    color = cs.primaryContainer.copy(alpha = 0.92f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
                    contentColor = cs.onPrimaryContainer,
                    modifier = Modifier.testTag("world_hud_scale_badge"),
                ) {
                    Text(
                        text = "$hudScalePercent%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ThemedButton(
                    onClick = onReset,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_adjust_reset"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.world_lsl_script_editor_reset), color = cs.onSurfaceVariant)
                }
                ThemedButton(
                    onClick = onDone,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = cs.primaryContainer,
                        contentColor = cs.onPrimaryContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_hud_adjust_done"),
                    variant = ThemedButtonVariant.TONAL,
                ) {
                    Text(stringResource(R.string.world_world_ao_done), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticPickModeBanner(
    onInspectReticle: () -> Unit,
    onCancel: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.tertiaryContainer.copy(alpha = 0.95f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
        contentColor = cs.onTertiaryContainer,
        border = BorderStroke(1.5.dp, cs.tertiary),
        modifier = Modifier
            .linkpointPoliteStatus("Tap any 3D object or attachment to inspect")
            .testTag("world_diagnostic_pick_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.TouchApp, contentDescription = null)
                Text(
                    text = stringResource(R.string.world_world_tap_any_3d_object_or),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ThemedButton(
                    onClick = onInspectReticle,
                    variant = ThemedButtonVariant.TONAL,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_diagnostic_pick_reticle"),
                ) {
                    Text(stringResource(R.string.world_diagnostic_inspect_reticle))
                }
                ThemedButton(
                    onClick = onCancel,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_diagnostic_pick_cancel"),
                ) {
                    Text(stringResource(R.string.world_world_ao_cancel))
                }
            }
        }
    }
}

@Composable
internal fun RenderFallbackModeBanner(
    fallbackMessage: String,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.tertiaryContainer.copy(alpha = 0.94f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
        contentColor = cs.onTertiaryContainer,
        border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.55f)),
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("render_fallback_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = cs.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.render_fallback_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = fallbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ThemedButton(
                    onClick = onOpenSettings,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("render_fallback_settings_button"),
                ) {
                    Text(
                        text = stringResource(R.string.render_fallback_settings_action),
                        color = cs.onTertiaryContainer,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("render_fallback_dismiss_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.render_fallback_dismiss_cd),
                        tint = cs.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ContextualFireButton(
    pressed: Boolean,
    onPressedChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val scope = rememberCoroutineScope()
    val fireCd = stringResource(R.string.world_fire_button_cd)
    val fireStateDesc = stringResource(
        if (pressed) R.string.world_fire_button_state_firing else R.string.world_fire_button_state_ready,
    )
    val latestOnPressedChanged by rememberUpdatedState(onPressedChanged)
    var firePulseJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            firePulseJob?.cancel()
            latestOnPressedChanged(false)
        }
    }
    ThemedHoldActionButton(
        active = pressed,
        onHoldStart = {
            firePulseJob?.cancel()
            latestOnPressedChanged(true)
        },
        onHoldEnd = {
            firePulseJob?.cancel()
            latestOnPressedChanged(false)
        },
        onAccessibleActivate = {
            firePulseJob?.cancel()
            latestOnPressedChanged(true)
            firePulseJob = scope.launch {
                try {
                    delay(KEY_TAP_PULSE_MS)
                } finally {
                    latestOnPressedChanged(false)
                }
            }
        },
        contentDescription = fireCd,
        stateDescription = fireStateDesc,
        shape = look.buttonShape,
        containerColor = if (pressed) cs.primary else cs.surface.copy(alpha = 0.84f),
        contentColor = if (pressed) cs.onPrimary else cs.primary,
        border = BorderStroke(2.dp, cs.primary),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = modifier
            .defaultMinSize(minWidth = 64.dp, minHeight = 64.dp)
            .testTag("world_fire_button"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.MyLocation,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = stringResource(R.string.world_fire_button),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun isFlyChipEnabled(
    isConnected: Boolean,
    isFlying: Boolean,
    rlvaCanFly: Boolean,
): Boolean = isConnected && (isFlying || rlvaCanFly)

internal fun isFlyChipRlvaLocked(
    isFlying: Boolean,
    rlvaCanFly: Boolean,
): Boolean = !isFlying && !rlvaCanFly

internal fun isStandUpButtonEnabled(
    isConnected: Boolean,
    rlvaCanUnsit: Boolean,
): Boolean = isConnected && rlvaCanUnsit

internal fun isSitChipEnabled(
    isConnected: Boolean,
    isSeated: Boolean,
    rlvaCanSitGround: Boolean,
    rlvaCanUnsit: Boolean,
    isFlying: Boolean = false,
    isFalling: Boolean = false,
    isJumping: Boolean = false,
): Boolean = isConnected && !isFlying && !isFalling && !isJumping && rlvaCanSitGround && (!isSeated || rlvaCanUnsit)

internal fun isSitChipRlvaLocked(
    isSeated: Boolean,
    rlvaCanSitGround: Boolean,
    rlvaCanUnsit: Boolean,
): Boolean = !rlvaCanSitGround || (isSeated && !rlvaCanUnsit)

internal fun resolveSitTargetId(hit: PickHit?): java.util.UUID? {
    if (hit == null || hit.isAvatar) return null
    return hit.fullId ?: hit.obj.fullId
}

internal data class QuickTouchOutcome(
    val bannerMessage: UiText?,
    val performHaptic: Boolean,
)

internal fun resolveEffectiveClickAction(obj: SimObject, scene: SceneStore): Int {
    if (obj.clickAction == ClickAction.TOUCH && obj.parentId != 0L) {
        return scene.get(obj.parentId)?.clickAction ?: obj.clickAction
    }
    return obj.clickAction
}

internal fun dispatchQuickTouch(
    hit: PickHit,
    liveObj: SimObject,
    scene: SceneStore,
    label: String,
    rlvaEnabled: Boolean,
    evaluateTouchReach: () -> ViewerSession.RlvaTouchReach = { ViewerSession.RlvaTouchReach(allowed = true) },
    evaluateSitReach: (UUID) -> ViewerSession.RlvaSitReach = { ViewerSession.RlvaSitReach(allowed = true) },
    canSit: Boolean,
    isSeated: Boolean,
    canUnsit: Boolean,
    onSit: (targetId: UUID, offset: Vec3) -> Boolean,
    onTouch: () -> Boolean,
    onPay: (targetId: UUID) -> Unit = {},
    onBuy: (targetId: UUID) -> Unit = {},
    onOpenContents: () -> Unit = {},
    onPlayMedia: () -> String? = { null },
    onOpenMedia: () -> String? = { null },
    onZoom: () -> Unit = {},
    disconnectedBannerProvider: () -> String? = { null },
): QuickTouchOutcome {
    fun dispatchTouch(): QuickTouchOutcome {
        val touchReach = if (rlvaEnabled) evaluateTouchReach() else ViewerSession.RlvaTouchReach(allowed = true)
        if (touchReach.blockedByRlva) {
            val maxTouch = touchReach.maxDistanceMeters
            val blockedMessage = if (maxTouch != null && maxTouch.isFinite() && maxTouch >= 0f) {
                UiText.StringResource(
                    R.string.world_screen_banner_touch_blocked_rlva,
                    maxTouch,
                )
            } else {
                UiText.StringResource(R.string.world_screen_banner_touch_blocked_rlva_simple)
            }
            return QuickTouchOutcome(
                bannerMessage = blockedMessage,
                performHaptic = false,
            )
        }
        val touched = onTouch()
        val disconnected = disconnectedBannerProvider()
        if (disconnected != null) {
            return QuickTouchOutcome(bannerMessage = UiText.DynamicString(disconnected), performHaptic = false)
        }
        val message = when {
            touched -> UiText.StringResource(R.string.world_screen_banner_touched_face, label, hit.faceIndex)
            rlvaEnabled -> UiText.StringResource(R.string.world_screen_banner_touch_blocked_rlva_simple)
            else -> UiText.StringResource(R.string.world_screen_banner_unable_to_touch, label)
        }
        return QuickTouchOutcome(bannerMessage = message, performHaptic = touched)
    }

    val effectiveClickAction = resolveEffectiveClickAction(liveObj, scene)
    val targetId = hit.fullId ?: liveObj.fullId
    return when (effectiveClickAction) {
        ClickAction.DISABLED, ClickAction.IGNORE -> QuickTouchOutcome(
            bannerMessage = null,
            performHaptic = false,
        )

        ClickAction.SIT -> {
            val sitTargetId = resolveSitTargetId(hit)
            if (sitTargetId != null) {
                val sitOffset = WorldPicker.localSitOffset(hit, scene)
                val sat = onSit(sitTargetId, sitOffset)
                val disconnected = disconnectedBannerProvider()
                if (disconnected != null) {
                    return QuickTouchOutcome(bannerMessage = UiText.DynamicString(disconnected), performHaptic = false)
                }
                val message = when {
                    sat -> UiText.StringResource(R.string.world_screen_banner_sitting_on, label)

                    rlvaEnabled && !canSit -> UiText.StringResource(R.string.world_action_sit_blocked_rlva)

                    rlvaEnabled && isSeated && !canUnsit -> UiText.StringResource(R.string.world_action_stand_blocked_rlva)

                    rlvaEnabled -> {
                        val sitReach = evaluateSitReach(sitTargetId)
                        when {
                            sitReach.blockedByDistance -> {
                                val maxSit = sitReach.maxDistanceMeters
                                if (maxSit != null && maxSit.isFinite() && maxSit >= 0f) {
                                    UiText.StringResource(R.string.world_action_sit_blocked_rlva_max, maxSit)
                                } else {
                                    UiText.StringResource(R.string.world_action_sit_blocked_rlva)
                                }
                            }

                            sitReach.blockedBySitRestriction -> {
                                UiText.StringResource(R.string.world_action_sit_blocked_rlva)
                            }

                            else -> {
                                UiText.StringResource(R.string.world_screen_banner_unable_to_sit_on, label)
                            }
                        }
                    }

                    else -> UiText.StringResource(R.string.world_screen_banner_unable_to_sit_on, label)
                }
                QuickTouchOutcome(bannerMessage = message, performHaptic = sat)
            } else {
                dispatchTouch()
            }
        }

        ClickAction.PAY -> {
            if (targetId == null) {
                QuickTouchOutcome(
                    bannerMessage = UiText.StringResource(R.string.world_screen_banner_unable_to_pay, label),
                    performHaptic = false,
                )
            } else {
                onPay(targetId)
                QuickTouchOutcome(bannerMessage = null, performHaptic = true)
            }
        }

        ClickAction.BUY -> {
            if (targetId == null) {
                QuickTouchOutcome(
                    bannerMessage = UiText.StringResource(R.string.world_screen_banner_unable_to_buy, label),
                    performHaptic = false,
                )
            } else {
                onBuy(targetId)
                QuickTouchOutcome(bannerMessage = null, performHaptic = true)
            }
        }

        ClickAction.OPEN -> {
            onOpenContents()
            QuickTouchOutcome(bannerMessage = null, performHaptic = true)
        }

        ClickAction.PLAY -> {
            val message = onPlayMedia()?.let { UiText.DynamicString(it) }
            QuickTouchOutcome(bannerMessage = message, performHaptic = true)
        }

        ClickAction.OPEN_MEDIA -> {
            val message = onOpenMedia()?.let { UiText.DynamicString(it) }
            QuickTouchOutcome(bannerMessage = message, performHaptic = true)
        }

        ClickAction.ZOOM -> {
            onZoom()
            QuickTouchOutcome(
                bannerMessage = UiText.StringResource(R.string.world_screen_banner_focused_on, label),
                performHaptic = true,
            )
        }

        ClickAction.TOUCH -> dispatchTouch()

        else -> dispatchTouch()
    }
}

internal fun resolveViewportHoldsFocus(
    theaterCockpitActive: Boolean,
    theaterCockpitTab: TouchCockpitTab,
    composeHudFocused: Boolean,
    surfaceHasViewFocus: Boolean,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
    imeVisible: Boolean,
): Boolean = if (theaterCockpitActive) {
    theaterCockpitTab == TouchCockpitTab.TRACKPAD &&
        !composeHudFocused &&
        !anyOverlayOpen &&
        !textInputFocused &&
        !imeVisible
} else {
    !composeHudFocused && surfaceHasViewFocus
}

internal fun resolveWorldInputOverlaySuppressed(
    anyOverlayOpen: Boolean,
    theaterCockpitActive: Boolean,
    theaterCockpitTab: TouchCockpitTab,
): Boolean = anyOverlayOpen || (theaterCockpitActive && theaterCockpitTab != TouchCockpitTab.TRACKPAD)

internal fun shouldClearTheaterCockpitFocusOnEscape(
    theaterCockpitActive: Boolean,
    theaterCockpitTab: TouchCockpitTab,
    composeHudFocused: Boolean,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
    imeVisible: Boolean,
): Boolean = theaterCockpitActive &&
    theaterCockpitTab == TouchCockpitTab.TRACKPAD &&
    composeHudFocused &&
    !anyOverlayOpen &&
    !textInputFocused &&
    !imeVisible

internal fun shouldRestoreViewportFocusAfterTheaterCockpitTouch(
    isTouchMode: Boolean,
    theaterCockpitTab: TouchCockpitTab,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
): Boolean = theaterCockpitTab == TouchCockpitTab.TRACKPAD &&
    shouldRestoreViewportFocusAfterHudTouch(
        isTouchMode = isTouchMode,
        anyOverlayOpen = anyOverlayOpen,
        textInputFocused = textInputFocused,
    )

internal fun Modifier.theaterCockpitFocusAndEscape(
    onFocusChanged: (Boolean) -> Unit,
    canClearFocusOnEscape: () -> Boolean,
    onClearFocusOnEscape: () -> Unit,
): Modifier = this
    .onKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown &&
            event.key == Key.Escape &&
            !event.isShiftPressed &&
            !event.isCtrlPressed &&
            !event.isAltPressed &&
            canClearFocusOnEscape()
        ) {
            onClearFocusOnEscape()
            true
        } else {
            false
        }
    }
    .onFocusChanged { focusState ->
        onFocusChanged(focusState.hasFocus)
    }

internal fun shouldRestoreViewportFocusAfterHudTouch(
    isTouchMode: Boolean,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
): Boolean = isTouchMode && !anyOverlayOpen && !textInputFocused

internal fun shouldRestoreViewportFocusAfterOverlayClose(
    isActive: Boolean,
    isTouchMode: Boolean,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
): Boolean = isActive && isTouchMode && !anyOverlayOpen && !textInputFocused

internal fun shouldRestoreViewportFocusAfterChatDismissal(
    isActive: Boolean,
    anyOverlayOpen: Boolean,
    textInputFocused: Boolean,
    isTouchMode: Boolean,
    composeHudFocused: Boolean,
): Boolean = isActive && !anyOverlayOpen && !textInputFocused && (isTouchMode || !composeHudFocused)
private const val STEP_NUDGE_MS = 350L
private const val STEP_TURN_RAD = 0.28f
private const val KEY_TAP_PULSE_MS = 160L
private const val KEY_TAP_TURN_RAD = 0.08f
private const val DPAD_HOLD_THRESHOLD_MS = 220L
private const val CAMERA_ZOOM_STEP_METERS = 1.4f
private const val CAMERA_PITCH_STEP_RADIANS = 0.14f
private const val HUD_SCALE_STEP = 0.15f
private const val HUD_PAN_STEP = 0.12f
private const val MAX_FOCUS_PILL_NAME_CHARS = 24

@Composable
internal fun DecoupledCameraResetPill(
    camMode: CameraMode,
    focusTarget: CameraFocusTarget?,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!camMode.isDecoupled) return
    val rawName = focusTarget?.displayName?.trim()?.takeIf { it.isNotEmpty() }
    val targetName = rawName?.let { name ->
        if (name.length > MAX_FOCUS_PILL_NAME_CHARS) {
            name.take(MAX_FOCUS_PILL_NAME_CHARS - 1).trimEnd() + "…"
        } else {
            name
        }
    }
    val label = when {
        camMode == CameraMode.FREE_PAN -> stringResource(R.string.world_cam_reset_pill_pan)
        targetName != null -> stringResource(R.string.world_cam_reset_pill_following, LocaleFormatters.isolateBidi(targetName))
        else -> stringResource(R.string.world_cam_reset_pill_orbit)
    }
    val stateDesc = when {
        camMode == CameraMode.FREE_PAN -> stringResource(R.string.world_cam_state_pan)
        targetName != null -> stringResource(R.string.world_cam_state_following, LocaleFormatters.isolateBidi(targetName))
        else -> stringResource(R.string.world_cam_state_orbit)
    }
    val contentDesc = stringResource(R.string.world_cam_reset_pill_cd, label)
    ThemedHudChip(
        label = label,
        icon = Icons.Filled.Refresh,
        active = true,
        accent = MaterialTheme.colorScheme.primary,
        contentDescription = contentDesc,
        stateDescription = stateDesc,
        playInteractionSound = false,
        onClick = onReset,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("world_cam_reset_pill"),
    )
}

@Composable
internal fun WorldFrozenBanner(
    onResume: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    Surface(
        shape = look.badgeShape,
        color = cs.surfaceContainer.copy(alpha = 0.88f),
        contentColor = cs.onSurface,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 6.dp,
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("world_frozen_banner"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.AcUnit,
                contentDescription = null,
                tint = cs.secondary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.world_frozen_banner_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
                maxLines = 1,
            )
            val resumeCd = stringResource(R.string.world_frozen_banner_resume_cd)
            ThemedClickableSurface(
                onClick = onResume,
                shape = look.buttonShape,
                color = cs.secondary.copy(alpha = 0.20f),
                contentColor = cs.secondary,
                border = BorderStroke(1.dp, cs.secondary.copy(alpha = 0.50f)),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = resumeCd }
                    .testTag("world_frozen_resume_button"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp),
                ) {
                    Text(
                        text = stringResource(R.string.world_frozen_banner_resume),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun WorldCaptureStatusBanner(
    status: String,
    captureInProgress: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.secondaryContainer.copy(alpha = 0.92f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
        contentColor = cs.onSecondaryContainer,
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("world_capture_status"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = status,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(
                        start = 10.dp,
                        end = if (captureInProgress) 10.dp else 2.dp,
                        top = 6.dp,
                        bottom = 6.dp,
                    ),
            )
            if (!captureInProgress) {
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_capture_status_dismiss_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.capture_status_dismiss_cd),
                        tint = cs.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun WorldQuickTouchBanner(
    message: String,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surface.copy(alpha = 0.92f),
        contentColor = cs.onSurface,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.75f)),
        modifier = modifier.testTag("world_quick_touch_banner"),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .linkpointPoliteStatus(),
            )
            ThemedButton(
                onClick = onOpenMenu,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_quick_touch_open_sheet"),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.world_world_menu))
            }
        }
    }
}

@Composable
internal fun WorldVideoRecordingSideEffects(
    videoRecordingStateFlow: StateFlow<VideoRecordingSnapshot>,
    context: Context,
    isFreezeFrameEnabled: () -> Boolean,
    onDisableFreezeFrame: () -> Unit,
    getCaptureStatus: () -> String?,
    onCaptureStatusChange: (String?) -> Unit,
    onHaptic: (HapticEffect) -> Unit,
) {
    val currentIsFreezeFrameEnabled by rememberUpdatedState(isFreezeFrameEnabled)
    val currentOnDisableFreezeFrame by rememberUpdatedState(onDisableFreezeFrame)
    val currentGetCaptureStatus by rememberUpdatedState(getCaptureStatus)
    val currentOnCaptureStatusChange by rememberUpdatedState(onCaptureStatusChange)
    val currentOnHaptic by rememberUpdatedState(onHaptic)

    LaunchedEffect(videoRecordingStateFlow, context) {
        var lastObservedVideoState = VideoRecordingState.IDLE
        var lastHandledVideoClipUri: String? = null
        videoRecordingStateFlow.collect { snapshot ->
            if (snapshot.isRecording && currentIsFreezeFrameEnabled()) {
                currentOnDisableFreezeFrame()
            }
            val currentState = snapshot.state
            val clip = snapshot.lastSavedClip
            when {
                currentState == VideoRecordingState.RECORDING && lastObservedVideoState != VideoRecordingState.RECORDING -> {
                    currentOnCaptureStatusChange(
                        context.getString(
                            R.string.phototools_video_status_recording,
                            context.getString(snapshot.resolution.labelRes),
                            ViewportVideoMediaStore.formatDurationLabel(snapshot.elapsedMs),
                        ),
                    )
                }

                currentState == VideoRecordingState.IDLE && lastObservedVideoState != VideoRecordingState.IDLE -> {
                    val clipUriStr = clip?.uri?.toString()
                    val newClipSaved = clip != null && clipUriStr != lastHandledVideoClipUri
                    if (newClipSaved) {
                        lastHandledVideoClipUri = clipUriStr
                        currentOnHaptic(HapticEffect.CONFIRM)
                    }
                    val nextStatus = when (snapshot.lastStopReason) {
                        VideoStopReason.BACKGROUNDED -> context.getString(R.string.phototools_video_status_stopped_background)

                        VideoStopReason.SEVERE_THERMAL -> context.getString(R.string.phototools_video_status_stopped_thermal)

                        VideoStopReason.DURATION_LIMIT -> context.getString(R.string.phototools_video_status_stopped_duration)

                        VideoStopReason.LOW_STORAGE -> context.getString(R.string.phototools_video_status_stopped_storage)

                        VideoStopReason.POWER_OR_THERMAL_POLICY -> context.getString(R.string.phototools_video_status_stopped_policy)

                        else -> if (newClipSaved) {
                            context.getString(
                                R.string.phototools_video_status_saved,
                                LocaleFormatters.isolateBidi(clip.displayName),
                            )
                        } else {
                            currentGetCaptureStatus()
                        }
                    }
                    currentOnCaptureStatusChange(nextStatus)
                }

                currentState == VideoRecordingState.ERROR && lastObservedVideoState != VideoRecordingState.ERROR -> {
                    currentOnHaptic(HapticEffect.REJECT)
                    val reason = resolveVideoRecordingErrorReason(context, snapshot)
                    currentOnCaptureStatusChange(context.getString(R.string.phototools_video_status_failed, reason))
                }
            }
            lastObservedVideoState = currentState
        }
    }
}

internal fun resolveVideoRecordingErrorReason(
    ctx: Context,
    snapshot: VideoRecordingSnapshot,
): String {
    val blockReasonString = when (snapshot.lastBlockReason) {
        VideoPolicyBlockReason.CONSTRAINED_DEVICE ->
            ctx.getString(R.string.phototools_video_block_constrained_device)

        VideoPolicyBlockReason.LOW_GRAPHICS_PRESET ->
            ctx.getString(R.string.phototools_video_block_low_graphics_preset)

        VideoPolicyBlockReason.BATTERY_SAVER ->
            ctx.getString(R.string.phototools_video_block_battery_saver)

        VideoPolicyBlockReason.THERMAL_THROTTLING ->
            ctx.getString(R.string.phototools_video_block_thermal_throttling)

        VideoPolicyBlockReason.CONSERVE_BUDGET ->
            ctx.getString(R.string.phototools_video_block_conserve_budget)

        VideoPolicyBlockReason.GPU_OVERLOADED ->
            ctx.getString(R.string.phototools_video_block_gpu_overloaded)

        VideoPolicyBlockReason.INSUFFICIENT_STORAGE ->
            ctx.getString(R.string.phototools_video_block_insufficient_storage)

        null -> null
    }
    if (blockReasonString != null) return blockReasonString

    val stopReasonString = when (snapshot.lastStopReason) {
        VideoStopReason.BACKGROUNDED -> ctx.getString(R.string.phototools_video_status_stopped_background)
        VideoStopReason.SEVERE_THERMAL -> ctx.getString(R.string.phototools_video_status_stopped_thermal)
        VideoStopReason.DURATION_LIMIT -> ctx.getString(R.string.phototools_video_status_stopped_duration)
        VideoStopReason.LOW_STORAGE -> ctx.getString(R.string.phototools_video_status_stopped_storage)
        VideoStopReason.POWER_OR_THERMAL_POLICY -> ctx.getString(R.string.phototools_video_status_stopped_policy)
        else -> null
    }
    if (stopReasonString != null) return stopReasonString

    return snapshot.errorMessage?.takeIf { it.isNotBlank() }
        ?: ctx.getString(R.string.phototools_error_unknown)
}

private data class SharedMediaTarget(
    val hit: PickHit,
    val faceIndex: Int,
    val isHud: Boolean = false,
)

private class WorldDragAndStylusState {
    var stylusHoverState by mutableStateOf<StylusHoverState?>(null)
    var activeWorldDropPreview by mutableStateOf<WorldDropAction?>(null)
    var viewportOriginInRoot: Offset = Offset.Zero
    private var stylusHoverPickJob: Job? = null
    private var worldDropPickJob: Job? = null

    fun clearStylusHover() {
        stylusHoverPickJob?.cancel()
        stylusHoverPickJob = null
        stylusHoverState = null
    }

    fun clearAllJobs() {
        stylusHoverPickJob?.cancel()
        stylusHoverPickJob = null
        worldDropPickJob?.cancel()
        worldDropPickJob = null
    }

    fun onStylusHover(
        action: Int,
        x: Float,
        y: Float,
        enabled: Boolean,
        renderer: WorldRenderEngine,
        host: ViewerHost,
        scope: CoroutineScope,
    ) {
        if (action == MotionEvent.ACTION_HOVER_EXIT || !enabled) {
            val _ = renderer.onGizmoStylusHover(MotionEvent.ACTION_HOVER_EXIT, x, y)
            clearStylusHover()
            return
        }
        val gizmoHit = renderer.onGizmoStylusHover(action, x, y)
        if (gizmoHit != null) {
            stylusHoverPickJob?.cancel()
            stylusHoverPickJob = null
            val handleLabel = when (gizmoHit) {
                is GizmoHandleId.Axis -> gizmoHit.axis.name
                is GizmoHandleId.JointPin -> gizmoHit.displayName
            }
            stylusHoverState = StylusHoverState(
                xPx = x,
                yPx = y,
                targetLabel = handleLabel,
                isHudTarget = true,
            )
            return
        }
        val prev = stylusHoverState
        stylusHoverState = StylusHoverState(
            xPx = x,
            yPx = y,
            targetLabel = prev?.targetLabel,
            isHudTarget = prev?.isHudTarget == true,
        )
        stylusHoverPickJob?.cancel()
        stylusHoverPickJob = scope.launch {
            val resolved = withContext(Dispatchers.Default) {
                val hudLabel = renderer.pickHudLabelAtScreen(x, y)
                if (hudLabel != null) {
                    hudLabel to true
                } else {
                    val hit = renderer.pickAtScreen(x, y)
                    if (hit != null) {
                        if (!hit.isAvatar) {
                            val targetId = hit.fullId ?: hit.obj.fullId
                            if (host.session.objectPropertiesFor(hit.obj.localId, targetId) == null) {
                                host.session.requestObjectProperties(hit.obj.localId, targetId)
                            }
                        }
                        resolveWorldPickTargetName(host, hit) to false
                    } else {
                        null
                    }
                }
            }
            if (stylusHoverState != null) {
                stylusHoverState = StylusHoverState(
                    xPx = x,
                    yPx = y,
                    targetLabel = resolved?.first,
                    isHudTarget = resolved?.second == true,
                )
            }
        }
    }

    fun createDropTarget(
        context: Context,
        renderer: WorldRenderEngine,
        host: ViewerHost,
        scope: CoroutineScope,
        onFeedback: (message: String, isError: Boolean) -> Unit,
    ): DragAndDropTarget = object : DragAndDropTarget {
        private fun updatePreview(event: DragAndDropEvent) {
            val payload = InventoryDragPayload.fromDragEvent(event) ?: return
            val androidEvent = event.toAndroidDragEvent()
            val (localX, localY) = CockpitDropRouter.toViewportLocalCoordinates(
                rootX = androidEvent.x,
                rootY = androidEvent.y,
                viewportOriginX = viewportOriginInRoot.x,
                viewportOriginY = viewportOriginInRoot.y,
            )
            val inv = host.session.inventory.value
            val item = inv.findItem(payload.itemId)
            val effType = item?.let { inv.effectiveAssetType(it) } ?: payload.assetType
            val needsRayPick = effType == InventoryActionLogic.ASSET_TEXTURE ||
                effType == InventoryActionLogic.ASSET_OBJECT ||
                effType == InventoryActionLogic.ASSET_MESH
            if (!needsRayPick) {
                worldDropPickJob?.cancel()
                activeWorldDropPreview = evaluateWorldDrop(host, payload, hit = null)
                return
            }
            worldDropPickJob?.cancel()
            worldDropPickJob = scope.launch {
                val hit = withContext(Dispatchers.Default) {
                    renderer.pickAtScreen(localX, localY)
                }
                if (effType == InventoryActionLogic.ASSET_TEXTURE && hit != null && !hit.isAvatar) {
                    val targetId = hit.fullId ?: hit.obj.fullId
                    if (host.session.objectPropertiesFor(hit.obj.localId, targetId) == null) {
                        host.session.requestObjectProperties(hit.obj.localId, targetId)
                    }
                }
                activeWorldDropPreview = evaluateWorldDrop(host, payload, hit)
            }
        }

        override fun onEntered(event: DragAndDropEvent) {
            updatePreview(event)
        }

        override fun onMoved(event: DragAndDropEvent) {
            updatePreview(event)
        }

        override fun onExited(event: DragAndDropEvent) {
            worldDropPickJob?.cancel()
            worldDropPickJob = null
            activeWorldDropPreview = null
        }

        override fun onEnded(event: DragAndDropEvent) {
            worldDropPickJob?.cancel()
            worldDropPickJob = null
            activeWorldDropPreview = null
        }

        override fun onDrop(event: DragAndDropEvent): Boolean {
            worldDropPickJob?.cancel()
            worldDropPickJob = null
            activeWorldDropPreview = null
            val payload = InventoryDragPayload.fromDragEvent(event) ?: return false
            val androidEvent = event.toAndroidDragEvent()
            val (dropX, dropY) = CockpitDropRouter.toViewportLocalCoordinates(
                rootX = androidEvent.x,
                rootY = androidEvent.y,
                viewportOriginX = viewportOriginInRoot.x,
                viewportOriginY = viewportOriginInRoot.y,
            )
            scope.launch {
                val (hit, terrainPoint) = withContext(Dispatchers.Default) {
                    val eye = renderer.currentEyePosition()
                    val picked = renderer.pickAtScreen(dropX, dropY)
                    val terrain = renderer.pickTerrainAtScreen(dropX, dropY)
                    CockpitDropRouter.resolveOccludedWorldDropTarget(
                        picked = picked,
                        terrainPoint = terrain,
                        eyePosition = eye,
                    )
                }
                val inv = host.session.inventory.value
                val droppedItem = inv.findItem(payload.itemId)
                val isTextureDrop = droppedItem != null &&
                    inv.effectiveAssetType(droppedItem) == InventoryActionLogic.ASSET_TEXTURE
                val isConnected = host.session.state.value == ConnectionState.CONNECTED
                var loadedInspectInfo: ObjectPropertiesInfo? = null
                if (hit != null && !hit.isAvatar) {
                    val nilUuid = UUID(0L, 0L)
                    val resolvedTargetId = hit.fullId?.takeIf { it != nilUuid }
                        ?: hit.obj.fullId?.takeIf { it != nilUuid }
                        ?: host.session.scene.get(hit.obj.localId)?.fullId?.takeIf { it != nilUuid }
                    val cachedProps = host.session.objectPropertiesFor(hit.obj.localId, resolvedTargetId)
                    if (cachedProps != null) {
                        loadedInspectInfo = cachedProps
                    } else if (isTextureDrop && isConnected && resolvedTargetId != null) {
                        val awaited = CockpitDropRouter.awaitObjectPropertiesForDrop(
                            targetId = resolvedTargetId,
                            objectProperties = host.session.objectProperties,
                            requestProperties = {
                                host.session.requestObjectProperties(
                                    localId = hit.obj.localId,
                                    fullId = resolvedTargetId,
                                    force = true,
                                )
                            },
                        )
                        if (awaited == null) {
                            if (host.session.state.value == ConnectionState.CONNECTED) {
                                onFeedback(CockpitDropRouter.OBJECT_PROPERTIES_TIMEOUT_REASON, true)
                                return@launch
                            }
                        } else {
                            loadedInspectInfo = awaited
                        }
                    } else if (isConnected) {
                        host.session.requestObjectProperties(hit.obj.localId, resolvedTargetId)
                    }
                }
                when (
                    val action = evaluateWorldDrop(
                        host = host,
                        payload = payload,
                        hit = hit,
                        terrainPoint = terrainPoint,
                        hitInspectInfoOverride = loadedInspectInfo,
                    )
                ) {
                    is WorldDropAction.RezObject -> {
                        val result = host.session.rezInventoryItemResult(
                            item = action.item,
                            targetPosition = action.targetPosition,
                            rayStart = renderer.currentEyePosition(),
                            rayTargetId = action.rayTargetId,
                            rayEndIsIntersection = action.targetPosition != null,
                        )
                        val msg = InventoryActionLogic.formatOutfitActionResult(context, result) { ok ->
                            ok.detail?.takeIf { it.isNotBlank() } ?: context.getString(R.string.world_drop_rezzed_in_world, action.item.name)
                        }
                        onFeedback(msg, !result.isSuccess)
                    }

                    is WorldDropAction.WearItem -> {
                        val result = host.session.wearItemResult(action.item, replace = false)
                        val msg = InventoryActionLogic.formatOutfitActionResult(context, result) { ok ->
                            ok.detail?.takeIf { it.isNotBlank() } ?: context.getString(R.string.world_drop_wearing_item, action.item.name)
                        }
                        onFeedback(msg, !result.isSuccess)
                    }

                    is WorldDropAction.ApplyTexture -> {
                        val liveObj = host.session.scene.get(action.targetLocalId)
                        if (liveObj == null) {
                            onFeedback(context.getString(R.string.world_drop_target_out_of_range), true)
                        } else {
                            val te = liveObj.textures ?: TextureEntry(
                                FaceAppearance(
                                    textureId = FaceAppearance.BLANK_ID,
                                    color = floatArrayOf(1f, 1f, 1f, 1f),
                                    repeatU = 1f,
                                    repeatV = 1f,
                                    glow = 0f,
                                ),
                                emptyMap(),
                            )
                            val baseFace = if (action.faceIndex >= 0) {
                                te.face(action.faceIndex)
                            } else {
                                te.default
                            }
                            val updatedFace = baseFace.copy(textureId = action.textureAssetId)
                            val updatedTe = if (action.faceIndex >= 0) {
                                te.withFace(action.faceIndex, updatedFace)
                            } else {
                                te.copyWithDefault(updatedFace, clearExplicit = true)
                            }
                            host.session.updateObjectTextureEntry(liveObj.localId, updatedTe)
                            onFeedback(action.label.asString(context), false)
                        }
                    }

                    is WorldDropAction.Rejected -> {
                        onFeedback(action.reason.asString(context), true)
                    }
                }
            }
            return true
        }
    }
}

private fun resolveWorldPickTargetName(
    host: ViewerHost,
    hit: PickHit,
    unnamedObjectLabel: String = "Unnamed object",
    nearbyResidentLabel: String = "Nearby resident",
): String {
    val targetId = hit.fullId ?: hit.obj.fullId
    if (hit.isAvatar) {
        return targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
            ?: hit.obj.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: nearbyResidentLabel
    }
    val props = host.session.objectPropertiesFor(hit.obj.localId, targetId)
    return props?.name?.takeIf { it.isNotBlank() }
        ?: targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
        ?: hit.obj.text?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
        ?: unnamedObjectLabel
}

private fun evaluateWorldDrop(
    host: ViewerHost,
    payload: InventoryDragPayload,
    hit: PickHit?,
    terrainPoint: Vec3? = null,
    hitInspectInfoOverride: ObjectPropertiesInfo? = null,
): WorldDropAction {
    val rlvaOn = host.rlvaEnabled.value
    val rlvaEngine = host.session.rlva
    val targetId = hit?.fullId ?: hit?.obj?.fullId
    val inspectInfo = hitInspectInfoOverride ?: if (hit != null && !hit.isAvatar) {
        host.session.objectPropertiesFor(hit.obj.localId, targetId)
    } else {
        null
    }
    val targetName = hit?.let {
        hitInspectInfoOverride?.name?.takeIf { name -> name.isNotBlank() }
            ?: resolveWorldPickTargetName(host, it)
    }
    return CockpitDropRouter.resolveWorldDropAction(
        payload = payload,
        inv = host.session.inventory.value,
        isConnected = host.session.state.value == ConnectionState.CONNECTED,
        hit = hit,
        hitTargetName = targetName,
        hitInspectInfo = inspectInfo,
        selfId = host.session.selfId,
        activeGroupId = host.session.activeGroupId.value,
        rlvaEnabled = rlvaOn,
        rlvaAllowsRez = rlvaEngine.canRez(),
        rlvaAllowsEdit = !rlvaEngine.isRestricted("edit"),
        rlvaAllowsAddOutfit = rlvaEngine.canAddOutfit(),
        rlvaAllowsAddAttach = rlvaEngine.canAddAttach(),
        terrainPoint = terrainPoint,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorldModalToolSheet(
    onDismissRequest: () -> Unit,
    isToolsMenu: Boolean,
    paneTitleText: String,
    sheetState: SheetState,
    accentColor: Color,
    closeTestTag: String,
    playTransitionSound: Boolean,
    headerFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (isToolsMenu) {
        ThemedBottomSheet(
            onDismissRequest = onDismissRequest,
            title = stringResource(R.string.world_tools_sheet_title),
            sheetState = sheetState,
            accentColor = accentColor,
            onClose = onDismissRequest,
            closeTestTag = closeTestTag,
            closeContentDescription = stringResource(R.string.world_tools_close_cd),
            scrollableBody = true,
            playTransitionSound = playTransitionSound,
            playHeaderCloseSound = false,
            headerFocusRequester = headerFocusRequester,
            modifier = modifier,
            content = content,
        )
    } else {
        ThemedBottomSheet(
            onDismissRequest = onDismissRequest,
            paneTitleText = paneTitleText,
            sheetState = sheetState,
            accentColor = accentColor,
            playTransitionSound = playTransitionSound,
            delegateHeaderFocus = true,
            headerFocusRequester = headerFocusRequester,
            modifier = modifier,
            content = content,
        )
    }
}

@Composable
internal fun WorldToolsMenuSheetContent(
    avatarPoseEnabled: Boolean,
    aoEnabled: Boolean,
    aoSlotShortLabel: String,
    activeTool: ActiveWorldTool,
    miniMapVisible: Boolean,
    quickTouch: Boolean,
    statsVisible: Boolean,
    lagMeterVisible: Boolean = false,
    pictureInPictureEnabled: Boolean,
    developerMode: Boolean,
    diagnosticPickMode: Boolean,
    rlvaEnabled: Boolean,
    rlvaRestrictionsCount: Int,
    lovenseEnabled: Boolean,
    lovensePanicStopped: Boolean,
    mcpActiveOrKilled: Boolean,
    recentTeleports: List<TeleportHistoryEntry>,
    canTeleportNow: Boolean,
    rlvaTeleportBlocked: Boolean,
    isOffline: Boolean,
    onSelectTool: (ActiveWorldTool) -> Unit,
    onCaptureSnapshot: () -> Unit = {},
    onOpenCameraPresets: () -> Unit = {},
    onOpenWorldMap: () -> Unit = {},
    onToggleMiniMap: () -> Unit,
    onToggleQuickTouch: () -> Unit,
    onTogglePictureInPicture: () -> Unit,
    onToggleStats: () -> Unit,
    onToggleLagMeter: () -> Unit = {},
    onToggleDiagnosticPick: () -> Unit,
    onPanicStopLovense: () -> Unit,
    onTriggerMcpKillSwitch: () -> Unit,
    onOpenMoreDestination: (String) -> Unit,
    onOpenAreaSearch: () -> Unit,
    onOpenDiagnosticsMore: () -> Unit,
    onTeleportHistoryEntry: (TeleportHistoryEntry) -> Unit,
    onOpenFullTeleportHistory: () -> Unit,
    onClose: () -> Unit,
    onHapticChipTap: () -> Unit,
    griefPanicShieldActive: Boolean = false,
    griefGuardIncidentCount: Int = 0,
    onToggleGriefPanicShield: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    var showTeleportHistorySubPanel by remember(activeTool) { mutableStateOf(false) }
    val hasSafetyIntegrations = true
    if (showTeleportHistorySubPanel) {
        WorldToolsTeleportHistoryPanel(
            entries = recentTeleports,
            canTeleport = canTeleportNow,
            rlvaBlocked = rlvaTeleportBlocked,
            isOffline = isOffline,
            onBack = { showTeleportHistorySubPanel = false },
            onClose = onClose,
            onTeleport = onTeleportHistoryEntry,
            onOpenFullHistory = onOpenFullTeleportHistory,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val gridColumns = resolveWorldToolsGridColumns(maxWidth, fontScale)
            val cameraPhotoChips = listOf(
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_photo),
                    icon = Icons.Filled.CameraAlt,
                    selected = false,
                    onClick = { onSelectTool(ActiveWorldTool.PHOTOTOOLS) },
                    modifier = Modifier.testTag("world_phototools_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_snapshot),
                    icon = Icons.Filled.PhotoCamera,
                    selected = false,
                    onClick = onCaptureSnapshot,
                    modifier = Modifier.testTag("world_snapshot_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_camera_presets),
                    icon = Icons.Filled.Videocam,
                    selected = false,
                    onClick = onOpenCameraPresets,
                    modifier = Modifier.testTag("world_camera_presets_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(
                        if (pictureInPictureEnabled) {
                            R.string.world_tools_pip_on
                        } else {
                            R.string.world_tools_pip
                        },
                    ),
                    icon = Icons.Filled.PictureInPictureAlt,
                    selected = pictureInPictureEnabled,
                    onClick = onTogglePictureInPicture,
                    modifier = Modifier.testTag("world_pip_chip"),
                ),
            )
            val avatarAppearanceChips = listOf(
                WorldToolChipSpec(
                    label = stringResource(
                        if (avatarPoseEnabled) {
                            R.string.world_tools_poser_on
                        } else {
                            R.string.world_tools_poser
                        },
                    ),
                    icon = Icons.Filled.AccessibilityNew,
                    selected = avatarPoseEnabled,
                    onClick = { onSelectTool(ActiveWorldTool.POSER) },
                    modifier = Modifier.testTag("world_poser_chip"),
                ),
                WorldToolChipSpec(
                    label = if (aoEnabled) {
                        "${stringResource(R.string.world_tools_ao)} · $aoSlotShortLabel"
                    } else {
                        stringResource(R.string.world_tools_ao)
                    },
                    icon = Icons.AutoMirrored.Filled.DirectionsRun,
                    selected = aoEnabled,
                    onClick = { onSelectTool(ActiveWorldTool.AO) },
                    modifier = Modifier.testTag("world_ao_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.settings_outfits_appearance_outfits),
                    icon = Icons.Filled.Checkroom,
                    selected = activeTool == ActiveWorldTool.OUTFITS,
                    onClick = { onSelectTool(ActiveWorldTool.OUTFITS) },
                    modifier = Modifier.testTag("world_outfits_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.settings_outfits_appearance_body_shape),
                    icon = Icons.Filled.Tune,
                    selected = activeTool == ActiveWorldTool.BODY_SHAPE,
                    onClick = { onSelectTool(ActiveWorldTool.BODY_SHAPE) },
                    modifier = Modifier.testTag("world_body_shape_chip"),
                ),
            )
            val navigationWorldChips = listOf(
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_places),
                    icon = Icons.Filled.Place,
                    selected = activeTool == ActiveWorldTool.PLACES,
                    onClick = { onSelectTool(ActiveWorldTool.PLACES) },
                    modifier = Modifier.testTag("world_places_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_world_map),
                    icon = Icons.Filled.Public,
                    selected = false,
                    onClick = onOpenWorldMap,
                    modifier = Modifier.testTag("world_map_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_teleports),
                    icon = Icons.Filled.Explore,
                    selected = false,
                    onClick = {
                        onHapticChipTap()
                        showTeleportHistorySubPanel = true
                    },
                    modifier = Modifier.testTag("world_teleports_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(
                        if (miniMapVisible) {
                            R.string.world_tools_minimap_on
                        } else {
                            R.string.world_tools_minimap
                        },
                    ),
                    icon = Icons.Filled.Map,
                    selected = miniMapVisible,
                    onClick = onToggleMiniMap,
                    modifier = Modifier.testTag("world_minimap_chip"),
                ),
                WorldToolChipSpec(
                    label = stringResource(R.string.world_tools_quick_touch),
                    icon = Icons.Filled.TouchApp,
                    selected = quickTouch,
                    onClick = onToggleQuickTouch,
                    modifier = Modifier.testTag("world_quick_touch_chip"),
                ),
            )
            val lagMeterStateDescription = if (lagMeterVisible) {
                stringResource(R.string.world_lag_meter_visible_state)
            } else {
                stringResource(R.string.world_lag_meter_hidden_state)
            }
            val statsStateDescription = if (statsVisible) {
                stringResource(R.string.world_render_stats_visible_state)
            } else {
                stringResource(R.string.world_render_stats_hidden_state)
            }
            val diagnosticsChips = buildList {
                add(
                    WorldToolChipSpec(
                        label = stringResource(R.string.world_tools_quick_routines),
                        icon = Icons.Filled.AutoAwesome,
                        selected = activeTool == ActiveWorldTool.QUICK_PREFS,
                        onClick = { onSelectTool(ActiveWorldTool.QUICK_PREFS) },
                        modifier = Modifier.testTag("world_quick_routines_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(
                            if (lagMeterVisible) {
                                R.string.world_tools_lag_meter_on
                            } else {
                                R.string.world_tools_lag_meter
                            },
                        ),
                        icon = Icons.Filled.NetworkCheck,
                        selected = lagMeterVisible,
                        onClick = onToggleLagMeter,
                        modifier = Modifier
                            .semantics { stateDescription = lagMeterStateDescription }
                            .testTag("world_lag_meter_toggle_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(
                            if (statsVisible) {
                                R.string.world_tools_stats_on
                            } else {
                                R.string.world_tools_stats
                            },
                        ),
                        icon = Icons.Filled.Speed,
                        selected = statsVisible,
                        onClick = onToggleStats,
                        modifier = Modifier
                            .semantics { stateDescription = statsStateDescription }
                            .testTag("world_stats_toggle_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(R.string.world_tools_cache_assets),
                        icon = Icons.Filled.Storage,
                        selected = false,
                        onClick = { onOpenMoreDestination("CACHE") },
                        modifier = Modifier.testTag("world_cache_assets_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(R.string.world_tools_avatar_health),
                        icon = Icons.Filled.HealthAndSafety,
                        selected = activeTool == ActiveWorldTool.AVATAR_HEALTH,
                        onClick = { onSelectTool(ActiveWorldTool.AVATAR_HEALTH) },
                        modifier = Modifier.testTag("world_avatar_health_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(R.string.world_tools_animation_explorer),
                        icon = Icons.Filled.Animation,
                        selected = activeTool == ActiveWorldTool.ANIMATION_EXPLORER,
                        onClick = { onSelectTool(ActiveWorldTool.ANIMATION_EXPLORER) },
                        modifier = Modifier.testTag("world_animation_explorer_chip"),
                    ),
                )
                add(
                    WorldToolChipSpec(
                        label = stringResource(R.string.world_script_debug_hud_chip),
                        icon = Icons.Filled.BugReport,
                        selected = activeTool == ActiveWorldTool.SCRIPT_DEBUG,
                        onClick = { onSelectTool(ActiveWorldTool.SCRIPT_DEBUG) },
                        modifier = Modifier.testTag("world_script_debug_tools_chip"),
                    ),
                )
                if (developerMode) {
                    add(
                        WorldToolChipSpec(
                            label = stringResource(R.string.world_world_diagnostics_inspect),
                            icon = Icons.Filled.CenterFocusWeak,
                            selected = diagnosticPickMode,
                            onClick = onToggleDiagnosticPick,
                            modifier = Modifier.testTag("world_inspect_3d_button"),
                        ),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("world_tools_bottom_sheet_content"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Category 1: Camera & Photo
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_tools_category_camera_photo"),
                ) {
                    Text(
                        text = stringResource(R.string.world_tools_category_camera_photo),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    WorldToolChipGrid(chips = cameraPhotoChips, columns = gridColumns)
                }

                // Category 2: Avatar & Appearance
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_tools_category_avatar_appearance"),
                ) {
                    Text(
                        text = stringResource(R.string.world_tools_category_avatar_appearance),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    WorldToolChipGrid(chips = avatarAppearanceChips, columns = gridColumns)
                }

                // Category 3: Navigation & World
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_tools_category_navigation_world"),
                ) {
                    Text(
                        text = stringResource(R.string.world_tools_category_navigation_world),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    WorldToolChipGrid(chips = navigationWorldChips, columns = gridColumns)
                }

                // Category 4: Diagnostics
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_tools_category_diagnostics"),
                ) {
                    Text(
                        text = stringResource(R.string.world_tools_category_diagnostics),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    WorldToolChipGrid(chips = diagnosticsChips, columns = gridColumns)
                }

                // Section 5: Safety & Integrations (shown only when enabled/active; <= 2 taps from HUD)
                if (hasSafetyIntegrations) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.world_tools_section_safety),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.semantics { heading() },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WorldToolSafetyPill(
                                label = stringResource(
                                    if (griefPanicShieldActive) {
                                        R.string.world_tools_grief_panic_shield_active
                                    } else {
                                        R.string.world_tools_grief_panic_shield
                                    },
                                ),
                                icon = Icons.Filled.Shield,
                                isDestructive = true,
                                onClick = onToggleGriefPanicShield,
                                modifier = Modifier.testTag("world_grief_panic_shield_chip"),
                            )
                            if (griefPanicShieldActive || griefGuardIncidentCount > 0) {
                                WorldToolSafetyPill(
                                    label = if (griefGuardIncidentCount > 0) {
                                        stringResource(
                                            R.string.world_tools_grief_quarantine_tray_count,
                                            griefGuardIncidentCount,
                                        )
                                    } else {
                                        stringResource(R.string.world_tools_grief_quarantine_tray)
                                    },
                                    icon = Icons.Filled.Shield,
                                    isDestructive = false,
                                    onClick = { onSelectTool(ActiveWorldTool.GRIEF_GUARD_TRAY) },
                                    modifier = Modifier.testTag("world_grief_guard_tray_chip"),
                                )
                            }
                            if (rlvaEnabled) {
                                WorldToolSafetyPill(
                                    label = if (rlvaRestrictionsCount == 0) {
                                        stringResource(R.string.world_tools_rlva)
                                    } else {
                                        stringResource(R.string.world_tools_rlva_count, rlvaRestrictionsCount)
                                    },
                                    icon = Icons.Filled.Shield,
                                    isDestructive = false,
                                    onClick = { onSelectTool(ActiveWorldTool.RLVA_AUDIT) },
                                    modifier = Modifier.testTag("world_rlva_badge"),
                                )
                            }
                            if (lovenseEnabled) {
                                WorldToolSafetyPill(
                                    label = stringResource(
                                        if (lovensePanicStopped) {
                                            R.string.world_tools_lovense_paused
                                        } else {
                                            R.string.world_tools_lovense
                                        },
                                    ),
                                    icon = Icons.Filled.Vibration,
                                    isDestructive = false,
                                    onClick = { onSelectTool(ActiveWorldTool.LOVENSE_CONTROL) },
                                    modifier = Modifier.testTag("world_lovense_badge"),
                                )
                                WorldToolSafetyPill(
                                    label = stringResource(R.string.world_tools_panic_stop),
                                    icon = Icons.Filled.StopCircle,
                                    isDestructive = true,
                                    onClick = onPanicStopLovense,
                                    modifier = Modifier.testTag("world_lovense_panic_stop_chip"),
                                )
                            }
                            if (mcpActiveOrKilled) {
                                WorldToolSafetyPill(
                                    label = stringResource(R.string.world_tools_kill_switch),
                                    icon = Icons.Filled.PowerSettingsNew,
                                    isDestructive = true,
                                    onClick = onTriggerMcpKillSwitch,
                                    modifier = Modifier.testTag("world_mcp_kill_switch_chip"),
                                )
                            }
                        }
                    }
                }

                // Section 6: Open in More (canonical deep links with 1-tap Return to World)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.world_tools_section_more),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WorldToolMoreLinkPill(
                            label = stringResource(R.string.world_tools_more_gestures),
                            onClick = { onOpenMoreDestination("GESTURES") },
                            modifier = Modifier.testTag("world_gestures_chip"),
                        )
                        WorldToolMoreLinkPill(
                            label = stringResource(R.string.world_tools_more_area_search),
                            onClick = onOpenAreaSearch,
                            modifier = Modifier.testTag("world_area_search_chip"),
                        )
                        WorldToolMoreLinkPill(
                            label = stringResource(R.string.world_tools_more_asset_blacklist),
                            onClick = { onOpenMoreDestination("ASSET_BLACKLIST") },
                            modifier = Modifier.testTag("world_asset_blacklist_chip"),
                        )
                        WorldToolMoreLinkPill(
                            label = stringResource(R.string.world_tools_more_mcp_agent),
                            onClick = { onOpenMoreDestination("MCP_AGENT") },
                            modifier = Modifier.testTag("world_mcp_agent_chip"),
                        )
                        WorldToolMoreLinkPill(
                            label = stringResource(R.string.world_tools_more_diagnostics),
                            onClick = onOpenDiagnosticsMore,
                            modifier = Modifier.testTag("world_diagnostics_more_chip"),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorldWornHudSheet(
    host: ViewerHost,
    renderer: WorldRenderEngine,
    ctx: android.content.Context,
    connectionState: ConnectionState,
    surfaceViewHeightPx: Int?,
    wornHuds: List<HudOption>,
    visibleHudIds: List<Long>,
    detachedSessionHuds: List<HudOption>,
    hudGlobalScale: Float,
    performHaptic: (HapticEffect) -> Unit,
    onDetachedSessionHudsChanged: (List<HudOption>) -> Unit,
    onSyncHudState: () -> Unit,
    onHideAllHuds: () -> Unit,
    onOpenScaleAndPadding: () -> Unit,
    onOpenHudMediaTarget: (SharedMediaTarget) -> Unit,
    onStartEditingHud: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hudSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val viewportHeightPx = surfaceViewHeightPx ?: LocalView.current.height
    val inventoryState by host.session.inventory.collectAsState()
    val isOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val canMutateAttachments = connectionState == ConnectionState.CONNECTED && !isOutfitMutationBusy
    val mutationBlockedNotice = when {
        connectionState != ConnectionState.CONNECTED -> stringResource(R.string.outfits_action_not_connected)
        isOutfitMutationBusy -> stringResource(R.string.core_notice_outfit_op_in_progress)
        else -> null
    }
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val rlvaCanShowHuds = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canShowHud()
    }
    val rlvaTouchHudRestricted = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canTouchHud(null)
    }
    val rlvaRestrictionNotice = when {
        !rlvaCanShowHuds -> stringResource(R.string.world_hud_rlva_hidden_notice)
        rlvaTouchHudRestricted -> stringResource(R.string.world_hud_rlva_touch_locked_notice)
        else -> null
    }
    val hudSceneStructuralRevision by host.session.scene.structuralRevision.collectAsState()
    val hudMediaByLocalId = remember(host.session.scene, wornHuds, hudSceneStructuralRevision) {
        wornHuds.associate { option ->
            option.localId to SharedMediaLogic.findFirstLinksetMediaFace(
                scene = host.session.scene,
                rootLocalId = option.localId,
            )
        }
    }
    var hudPanelStatusMessage by remember { mutableStateOf<String?>(null) }
    var hudPanelStatusIsError by remember { mutableStateOf(false) }
    LaunchedEffect(connectionState) {
        if (connectionState == ConnectionState.DISCONNECTED) {
            hudPanelStatusMessage = null
            hudPanelStatusIsError = false
        }
    }
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        paneTitleText = stringResource(R.string.world_hud_panel_title),
        sheetState = hudSheetState,
        playTransitionSound = true,
        delegateHeaderFocus = true,
        modifier = Modifier.testTag("world_worn_hud_sheet"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            WornHudPanel(
                wornHuds = wornHuds,
                visibleHudIds = visibleHudIds,
                detachedHuds = detachedSessionHuds,
                viewportHeightPx = viewportHeightPx,
                hudScaleFor = { hudGlobalScale },
                canReattach = { option ->
                    resolveHudReattachAvailability(option, inventoryState) == HudReattachAvailability.Available
                },
                reattachAvailability = { option ->
                    resolveHudReattachAvailability(option, inventoryState)
                },
                hasSharedMedia = { option ->
                    hudMediaByLocalId[option.localId] != null
                },
                statusMessage = hudPanelStatusMessage,
                statusIsError = hudPanelStatusIsError,
                canShowHuds = rlvaCanShowHuds,
                canTouchHud = { option -> !rlvaEnabled || host.session.rlva.canTouchHud(option.fullId) },
                rlvaRestrictionNotice = rlvaRestrictionNotice,
                canMutateAttachments = canMutateAttachments,
                mutationBlockedNotice = mutationBlockedNotice,
                showAllTestTag = "world_hud_show_all",
                hideAllTestTag = "world_hud_hide_all",
                onShowAll = {
                    if (!rlvaCanShowHuds) return@WornHudPanel
                    performHaptic(HapticEffect.CHIP_TAP)
                    renderer.showAllHuds()
                    onSyncHudState()
                },
                onHideAll = {
                    if (!rlvaCanShowHuds) return@WornHudPanel
                    performHaptic(HapticEffect.CHIP_TAP)
                    renderer.hideAllHuds()
                    onHideAllHuds()
                },
                onOpenScaleAndPadding = {
                    performHaptic(HapticEffect.CHIP_TAP)
                    onOpenScaleAndPadding()
                },
                onToggleHudVisibility = { option ->
                    if (!rlvaCanShowHuds) return@WornHudPanel
                    performHaptic(HapticEffect.CHIP_TAP)
                    renderer.toggleHudVisibility(option.localId)
                    onSyncHudState()
                },
                onBringHudToFront = { option ->
                    if (!rlvaCanShowHuds) return@WornHudPanel
                    if (renderer.bringHudToFront(option.localId)) {
                        performHaptic(HapticEffect.CHIP_TAP)
                    }
                    onSyncHudState()
                },
                onOpenHudMedia = { option ->
                    if (!rlvaCanShowHuds || (rlvaEnabled && !host.session.rlva.canTouchHud(option.fullId))) {
                        return@WornHudPanel
                    }
                    val hudMediaMatch = hudMediaByLocalId[option.localId]
                        ?: SharedMediaLogic.findFirstLinksetMediaFace(
                            scene = host.session.scene,
                            rootLocalId = option.localId,
                        )
                    if (hudMediaMatch != null) {
                        performHaptic(HapticEffect.CHIP_TAP)
                        val (mediaObj, faceIndex) = hudMediaMatch
                        host.session.requestObjectProperties(mediaObj.localId, mediaObj.fullId)
                        onOpenHudMediaTarget(
                            SharedMediaTarget(
                                hit = SharedMediaLogic.buildHudMenuMediaPickHit(mediaObj, faceIndex),
                                faceIndex = faceIndex,
                                isHud = true,
                            ),
                        )
                    }
                },
                onAdjustHud = { option ->
                    if (!rlvaCanShowHuds) return@WornHudPanel
                    performHaptic(HapticEffect.CHIP_TAP)
                    renderer.startEditingHud(option.localId)
                    onStartEditingHud()
                },
                onDetachHud = { option ->
                    if (!canMutateAttachments) return@WornHudPanel
                    val result = host.session.detachWornObjectResult(
                        localId = option.localId,
                        attachmentPointName = option.pointName,
                    )
                    performHaptic(if (result.isSuccess) HapticEffect.CONFIRM else HapticEffect.REJECT)
                    val errorMessage = formatHudOutfitActionError(ctx, result)
                    if (errorMessage == null) {
                        onDetachedSessionHudsChanged(recordDetachedHud(detachedSessionHuds, option))
                        hudPanelStatusMessage = null
                        hudPanelStatusIsError = false
                    } else {
                        hudPanelStatusMessage = errorMessage
                        hudPanelStatusIsError = true
                    }
                },
                onReattachHud = { option ->
                    if (!canMutateAttachments) return@WornHudPanel
                    when (resolveHudReattachAvailability(option, inventoryState)) {
                        HudReattachAvailability.NotInInventory -> {
                            performHaptic(HapticEffect.REJECT)
                            hudPanelStatusMessage = ctx.getString(R.string.world_hud_reattach_unavailable)
                            hudPanelStatusIsError = true
                        }

                        HudReattachAvailability.InTrash -> {
                            performHaptic(HapticEffect.REJECT)
                            hudPanelStatusMessage = ctx.getString(R.string.core_notice_item_in_trash_attach, option.label)
                            hudPanelStatusIsError = true
                        }

                        HudReattachAvailability.Available -> {
                            val item = option.attachItemId?.let { inventoryState.findItem(it) }
                            if (item == null) {
                                performHaptic(HapticEffect.REJECT)
                                hudPanelStatusMessage = ctx.getString(R.string.world_hud_reattach_unavailable)
                                hudPanelStatusIsError = true
                            } else {
                                val result = host.session.attachInventoryItemResult(
                                    item = item,
                                    attachmentPt = option.pointId,
                                    add = true,
                                )
                                performHaptic(if (result.isSuccess) HapticEffect.CONFIRM else HapticEffect.REJECT)
                                val errorMessage = formatHudOutfitActionError(ctx, result)
                                if (errorMessage == null) {
                                    onDetachedSessionHudsChanged(
                                        detachedSessionHuds.filterNot {
                                            it.attachItemId == option.attachItemId && it.localId == option.localId
                                        },
                                    )
                                    hudPanelStatusMessage = null
                                    hudPanelStatusIsError = false
                                } else {
                                    hudPanelStatusMessage = errorMessage
                                    hudPanelStatusIsError = true
                                }
                            }
                        }
                    }
                },
                onClose = onDismiss,
            )
        }
    }
}

@Composable
internal fun WorldToolsTeleportHistoryPanel(
    entries: List<TeleportHistoryEntry>,
    canTeleport: Boolean,
    rlvaBlocked: Boolean,
    isOffline: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onTeleport: (TeleportHistoryEntry) -> Unit,
    onOpenFullHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedToolPanel(
        title = stringResource(R.string.world_tools_teleport_history_title),
        accentColor = cs.primary,
        onClose = onClose,
        closeTestTag = "world_tools_close_button",
        closeContentDescription = stringResource(R.string.world_tools_close_cd),
        scrollableBody = true,
        embeddedInSheet = true,
        modifier = modifier.testTag("world_tools_teleport_history_panel"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = onBack,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_tools_teleport_history_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_tools_teleport_history_back))
            }
            ThemedButton(
                onClick = onOpenFullHistory,
                variant = ThemedButtonVariant.TONAL,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_tools_open_full_places_history"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Explore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_tools_teleport_history_open_full))
            }
        }

        if (rlvaBlocked) {
            Text(
                text = stringResource(R.string.world_tools_teleport_history_rlva_blocked),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier.testTag("world_tools_teleport_history_rlva_notice"),
            )
        } else if (isOffline) {
            Text(
                text = stringResource(R.string.world_area_search_teleport_disconnected),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_tools_teleport_history_offline_notice"),
            )
        }

        if (entries.isEmpty()) {
            Text(
                text = stringResource(R.string.world_places_empty_history),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .testTag("world_tools_teleport_history_empty"),
            )
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                for ((index, entry) in entries.withIndex()) {
                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("world_tools_teleport_history_row_$index"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = entry.regionName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = entry.coordinatesLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            ThemedButton(
                                onClick = { onTeleport(entry) },
                                enabled = canTeleport,
                                variant = ThemedButtonVariant.TONAL,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("world_tools_teleport_history_go_$index"),
                            ) {
                                Text(stringResource(R.string.world_area_search_action_teleport))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private suspend fun captureViewportSnapshotBitmap(
    sv: WorldSurfaceView,
    renderer: WorldRenderEngine,
    requestHdr: Boolean,
    batterySaver: Boolean,
    passthroughCameraBackgroundProvider: (() -> Bitmap?)? = null,
): Bitmap? {
    val preferredColorSpace = if (renderer.isDisplayP3OutputActive) {
        ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    } else {
        null
    }
    val bmp = if (passthroughCameraBackgroundProvider != null) {
        SnapshotCapture.capturePassthroughCompositeBitmap(
            surfaceView = sv,
            cameraBackgroundProvider = passthroughCameraBackgroundProvider,
            preferredColorSpace = preferredColorSpace,
        )
    } else {
        SnapshotCapture.captureSurfaceBitmap(
            surfaceView = sv,
            preferredColorSpace = preferredColorSpace,
        )
    } ?: return null
    if (requestHdr && renderer.isHdrSnapshotEligible(batterySaver)) {
        val hdrFrame = renderer.captureHdrLinearFrame()
        if (hdrFrame != null) {
            val _ = withContext(Dispatchers.Default) {
                SnapshotCapture.attachUltraHdrGainmap(bmp, hdrFrame)
            }
        }
    }
    return bmp
}

@Composable
private fun CameraPassthroughPreviewLayer(
    lens: CameraPassthroughLens,
    lifecycleOwner: LifecycleOwner,
    onPreviewViewChanged: (PreviewView?) -> Unit,
    onCameraError: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        onDispose {
            onPreviewViewChanged(null)
            val _ = runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() }
        }
    }
    AndroidView(
        factory = { viewCtx ->
            PreviewView(viewCtx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }.also { pv ->
                onPreviewViewChanged(pv)
            }
        },
        update = { previewView ->
            onPreviewViewChanged(previewView)
            val providerFuture = ProcessCameraProvider.getInstance(previewView.context)
            providerFuture.addListener(
                {
                    runCatching {
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().apply {
                            surfaceProvider = previewView.surfaceProvider
                        }
                        provider.unbindAll()
                        val preferred = if (lens == CameraPassthroughLens.FRONT) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }
                        val fallback = if (lens == CameraPassthroughLens.FRONT) {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        } else {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        }
                        val selector = if (provider.hasCamera(preferred)) preferred else fallback
                        val _ = provider.bindToLifecycle(lifecycleOwner, selector, preview)
                        onCameraError(null)
                    }.onFailure { err ->
                        onCameraError(err.message ?: ctx.getString(R.string.world_phototools_passthrough_camera_error))
                    }
                },
                ContextCompat.getMainExecutor(previewView.context),
            )
        },
        onRelease = {
            onPreviewViewChanged(null)
            val _ = runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() }
        },
        modifier = modifier,
    )
}

@Composable
private fun WorldScriptDebugHudChip(
    host: ViewerHost,
    active: Boolean,
    onClick: () -> Unit,
) {
    val state by host.session.scriptDebugState.collectAsState()
    if (!active && state.entries.isEmpty()) return
    val lp = LocalLinkpoint.current
    val badgeCount = if (state.unreadCount > 0) state.unreadCount else state.entries.size
    val chipCd = stringResource(R.string.world_script_debug_hud_chip_cd, badgeCount)
    ThemedHudChip(
        label = badgeCount.toString(),
        icon = Icons.Filled.BugReport,
        checked = active,
        active = state.unreadCount > 0,
        accent = lp.warn,
        playInteractionSound = false,
        onClick = onClick,
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .semantics { contentDescription = chipCd }
            .testTag("world_script_debug_chip"),
    )
}

@Composable
private fun WorldScriptDebugSheetHost(
    host: ViewerHost,
    selectedObjectId: UUID?,
    onSelectObjectTab: (UUID?) -> Unit,
    onInspectSceneObject: (SimObject) -> Unit,
    onClose: () -> Unit,
    collapsedOverride: Boolean,
    onToggleCollapsedOverride: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by host.session.scriptDebugState.collectAsState()
    val mirrorToLocalChat by host.scriptDebugMirrorToLocalChat.collectAsState()
    val clearOnClose by host.scriptDebugClearOnClose.collectAsState()

    LaunchedEffect(selectedObjectId, state.unreadCount) {
        if (state.unreadCount > 0) {
            host.session.markScriptDebugRead(selectedObjectId)
        }
    }

    ScriptDebugConsoleSheet(
        state = state,
        selectedObjectId = selectedObjectId,
        onSelectObjectTab = onSelectObjectTab,
        canInspectObject = { objectId -> host.session.scene.findByFullId(objectId) != null },
        onInspectObject = { objectId ->
            host.session.scene.findByFullId(objectId)?.let { obj ->
                onInspectSceneObject(obj)
            }
        },
        onMuteObject = { objectId, objectName ->
            val _ = runConnectedSessionAction(host.session) {
                host.session.muteEntity(objectId, objectName, isObject = true)
            }
        },
        onClearObject = { objectId ->
            host.session.clearScriptDebugObject(objectId)
        },
        onClearAll = {
            host.session.clearAllScriptDebug()
        },
        mirrorToLocalChat = mirrorToLocalChat,
        onToggleMirrorToLocalChat = host::setScriptDebugMirrorToLocalChat,
        clearOnClose = clearOnClose,
        onToggleClearOnClose = host::setScriptDebugClearOnClose,
        onClose = {
            if (clearOnClose) {
                host.session.clearAllScriptDebug()
            }
            onClose()
        },
        embeddedInSheet = true,
        collapsedOverride = collapsedOverride,
        onToggleCollapsedOverride = onToggleCollapsedOverride,
        modifier = modifier,
    )
}

@Composable
internal fun GyroViewfinderLifecycleEffect(
    gyroViewfinder: HandheldGyroViewfinderController,
    cameraRig: CameraRig,
    isWorldResumed: Boolean,
    activeTool: ActiveWorldTool,
    gyroViewfinderState: GyroViewfinderState,
    cameraPassthroughActive: Boolean = false,
) {
    DisposableEffect(gyroViewfinder, cameraRig) {
        gyroViewfinder.onCameraDelta = { delta, applyRoll ->
            cameraRig.applyGyroViewfinderDelta(
                deltaYawRad = delta.deltaYawRad,
                deltaPitchRad = delta.deltaPitchRad,
                deltaRollDeg = delta.deltaRollDeg,
                applyRoll = applyRoll,
            )
        }
        onDispose {
            gyroViewfinder.stopTracking()
            gyroViewfinder.onCameraDelta = null
            cameraRig.endGyroViewfinder()
        }
    }
    DisposableEffect(
        gyroViewfinder,
        cameraRig,
        isWorldResumed,
        activeTool,
        gyroViewfinderState.enabled,
        gyroViewfinderState.locked,
        cameraPassthroughActive,
    ) {
        val phototoolsOpen = activeTool == ActiveWorldTool.PHOTOTOOLS
        val wantsGyro = (phototoolsOpen && gyroViewfinderState.enabled) || cameraPassthroughActive
        val canTrack = isWorldResumed && wantsGyro
        val locked = !cameraPassthroughActive && gyroViewfinderState.locked
        if (wantsGyro) {
            if (!cameraRig.gyroViewfinderActive) {
                cameraRig.beginGyroViewfinder()
            }
            if (canTrack && !locked) {
                gyroViewfinder.syncTracking(true)
            } else {
                gyroViewfinder.syncTracking(false)
            }
        } else {
            gyroViewfinder.syncTracking(false)
            cameraRig.endGyroViewfinder()
        }
        onDispose {}
    }
}

internal fun syncCameraRigForCreatedEngine(
    cameraRig: CameraRig,
    previousCameraRig: CameraRig?,
    sessionBodyYawRadians: Float,
) {
    if (previousCameraRig != null && previousCameraRig !== cameraRig) {
        cameraRig.copyFrom(previousCameraRig)
    } else if (previousCameraRig == null) {
        cameraRig.applyForcedAvatarYaw(CameraRig.wrapAngle(sessionBodyYawRadians))
    }
}

/**
 * Consumes leftover [PointerEventType.Scroll] events on [PointerEventPass.Main] after child
 * scrollables have had a chance to scroll, preventing mouse-wheel gestures over docked panel
 * headers, drag handles, padding, or overscrolled list edges from leaking to `WorldSurfaceView`.
 */
internal fun Modifier.consumeUnconsumedScrollEvents(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            if (event.type == PointerEventType.Scroll) {
                event.changes.forEach { change ->
                    if (!change.isConsumed) {
                        change.consume()
                    }
                }
            }
        }
    }
}
