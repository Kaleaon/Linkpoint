package app.linkpoint.viewer.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.activity.compose.PredictiveBackHandler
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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CameraAlt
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PanoramaPhotosphere
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.viewer.McpRuntimeStatus
import app.linkpoint.viewer.PictureInPicturePolicy
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.DoubleTapLandAction
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.input.InputAxesState
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.resolveActiveDisplayRotation
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AudioMuteHudChip
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.MasterAudioMuteButton
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDockedSheetSurface
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSheetDragHandle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.predictiveBackSheetPreview
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberPredictiveBackPreviewState
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.world.CapturedSnapshot
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.GyroCameraController
import app.linkpoint.viewer.world.HudLayoutTransform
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
import app.linkpoint.viewer.world.VideoRecordingSnapshot
import app.linkpoint.viewer.world.VideoRecordingState
import app.linkpoint.viewer.world.VideoResolution
import app.linkpoint.viewer.world.VideoStopReason
import app.linkpoint.viewer.world.ViewportVideoMediaStore
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderer
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.xr.HandheldGyroViewfinderController
import app.linkpoint.viewer.xr.OpenXrSessionManager
import kotlinx.coroutines.CancellationException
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
    BUILD_STUDIO(WorldToolPresentationMode.DOCKED_VIEWPORT),
}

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
    ThemedFilledTonalIconButton(
        onClick = {
            val nextZen = !zenMode
            LinkpointHaptics.performToggle(hostWindowView, nextZen, hapticsEnabled)
            LinkpointUiAudio.performToggle(performUiAudio, nextZen)
            onToggleZen()
        },
        shape = look.buttonShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = cs.surface.copy(alpha = 0.78f),
            contentColor = cs.onSurface,
        ),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), look.buttonShape),
        playInteractionSound = false,
    ) {
        Icon(
            imageVector = if (zenMode) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
            contentDescription = if (zenMode) "Exit Zen 3D mode" else "Enter Zen 3D mode",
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
) {
    val ctx = LocalContext.current.applicationContext
    val focusManager = LocalFocusManager.current
    val hostWindowView = LocalView.current
    val scope = rememberCoroutineScope()
    val audioSettings by host.audioSettings.collectAsState()
    val renderEngineBackend by host.renderEngineBackend.collectAsState()
    val filamentGraphicsApi by host.filamentGraphicsApi.collectAsState()
    val renderBackendStatus by host.renderBackendStatus.collectAsState()
    val engineHolder = remember { arrayOfNulls<WorldRenderEngine>(1) }
    val composedRendererHolder = remember { arrayOfNulls<WorldRenderEngine>(1) }
    var engineSelection by remember { mutableStateOf<Pair<WorldRenderEngine, RenderBackendStatus>?>(null) }
    val isActiveFlow = remember { MutableStateFlow(isActive) }
    SideEffect {
        isActiveFlow.value = isActive
    }

    LaunchedEffect(renderEngineBackend, filamentGraphicsApi) {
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
                if (previous != null && previous !== engine) {
                    engine.cameraRig.copyFrom(previous.cameraRig)
                    val activeRawTransform = previous.displayedHudId
                        ?.let { previous.hudLayoutSnapshots()[it] }
                        ?: HudLayoutTransform()
                    engine.restoreHudLayout(
                        displayedHudId = previous.displayedHudId,
                        scaleFactor = activeRawTransform.scaleFactor,
                        offsetX = activeRawTransform.offsetX,
                        offsetY = activeRawTransform.offsetY,
                        visibleHudIds = previous.visibleHudIds,
                        layouts = previous.hudLayoutSnapshots(),
                        knownWornHudIds = previous.wornHuds.map { it.localId },
                    )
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
                )
                needsCorePreload = preFlight.activeBackend == RenderEngineBackend.FILAMENT
                preFlightTargetApi = preFlight.activeFilamentApi.toMaterialTargetApi()
            },
            preloadCore = { MobileMaterialCompiler.prepareCoreMaterialPayloads(ctx, targetApi = preFlightTargetApi) },
            createEngine = { corePayloads -> createSelection(renderEngineBackend, corePayloads) },
            requiresFirstFrame = { (engine, _) -> engine is WorldRenderer },
            attachFirstFrameListener = { (engine, _), onRendered ->
                (engine as? WorldRenderer)?.onFirstFrameRendered = onRendered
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

    var surfaceViewRef by remember { mutableStateOf<WorldSurfaceView?>(null) }
    var composeHudFocused by remember { mutableStateOf(false) }
    var surfaceHasViewFocus by remember { mutableStateOf(true) }
    val worldChatFocusRequester = remember { FocusRequester() }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // Synchronize graphics & power-user settings into the active WorldRenderEngine (including across swaps).
    val deviceTier by host.deviceTierState.collectAsState()
    LaunchedEffect(renderer, deviceTier) { renderer.updateDeviceTier(deviceTier) }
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
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    LaunchedEffect(renderer, antiAliasingMode) { renderer.antiAliasingMode = antiAliasingMode }
    val ssaoQuality by host.ssaoQuality.collectAsState()
    LaunchedEffect(renderer, ssaoQuality) { renderer.ssaoQuality = ssaoQuality }
    val ssrEnabled by host.ssrEnabled.collectAsState()
    LaunchedEffect(renderer, ssrEnabled) { renderer.ssrEnabled = ssrEnabled }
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
    val vramBudgetMb by host.vramBudgetMb.collectAsState()
    LaunchedEffect(renderer, vramBudgetMb) { renderer.setVramBudgetMb(vramBudgetMb) }
    val maxArc by host.maxAvatarComplexity.collectAsState()
    val avatarOverrides by host.avatarOverrides.collectAsState()
    LaunchedEffect(renderer, maxArc, avatarOverrides) { renderer.setAvatarComplexitySettings(maxArc, avatarOverrides) }
    val assetBlacklist by host.assetBlacklist.collectAsState()
    LaunchedEffect(renderer, assetBlacklist) { renderer.setAssetBlacklist(assetBlacklist) }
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
    val hideSelfMouselook by host.hideSelfInMouselook.collectAsState()
    val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
    LaunchedEffect(renderer, hapticsEnabled) { renderer.hapticsEnabled = hapticsEnabled }
    val doubleTapLandAction by host.doubleTapLandAction.collectAsState()
    LaunchedEffect(renderer, doubleTapLandAction) {
        renderer.doubleTapLandEnabled = doubleTapLandAction.isEnabled
    }
    val performHaptic = rememberHapticPerformer()
    val xrIpdMm by host.xrIpdMm.collectAsState()
    LaunchedEffect(renderer, xrIpdMm, stereoEnabled) {
        renderer.cameraRig.stereo = renderer.cameraRig.stereo.copy(
            enabled = stereoEnabled,
            ipdMeters = xrIpdMm / 1000f,
        )
    }
    val xrHeadTracking by host.xrHeadTrackingEnabled.collectAsState()
    var stereoHeadTrackingPaused by remember { mutableStateOf(false) }
    LaunchedEffect(stereoEnabled) {
        if (!stereoEnabled) stereoHeadTrackingPaused = false
    }
    LaunchedEffect(renderer, stereoHeadTrackingPaused) {
        renderer.stereoHeadTrackingPaused = stereoHeadTrackingPaused
    }
    val xrManager = remember(ctx, hostWindowView) {
        OpenXrSessionManager(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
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
    var touchFirePressed by remember { mutableStateOf(false) }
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
    val rlvaCanSitGround = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || (host.session.rlva.canSit() && host.session.rlva.canSitGround())
    }
    LaunchedEffect(renderer, allowAvatarNames, privacyShield.isActive) {
        renderer.allowAvatarNameplateLabels = allowAvatarNames && !privacyShield.isActive
    }
    val rlvaVisionSphere by host.session.rlvaVisionSphere.collectAsState()
    val lovenseConfig by host.lovenseConfig.collectAsState()
    val lovenseStatus by host.lovenseStatus.collectAsState()
    val pendingTeleportPrompt by host.pendingTeleportPrompt.collectAsState()
    val pendingChatCommandPrompt by host.pendingChatCommandPrompt.collectAsState()
    val groupInspectorState by host.groupInspectorState.collectAsState()
    val parcelInspectorState by host.parcelInspectorState.collectAsState()
    val activeTeleport by host.session.teleportSession.collectAsState()
    val activeError by host.errorRecoveryManager.activeError.collectAsState()
    val inputConfig by host.worldInput.config.collectAsState()

    var selectedPick by remember { mutableStateOf<PickHit?>(null) }
    var selectedPickPresentation by remember { mutableStateOf(WorldPickPresentation.ACTION_SHEET) }
    var radialProfileTarget by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var sharedMediaTarget by remember { mutableStateOf<SharedMediaTarget?>(null) }
    var quickBuyTarget by remember { mutableStateOf<PickHit?>(null) }
    var buildStudioTarget by remember { mutableStateOf<Pair<PickHit?, BuildStudioTab>?>(null) }
    var buildMultiSelectMode by remember { mutableStateOf(false) }
    var buildMultiSelectedIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var buildEditLinkedMode by remember { mutableStateOf(false) }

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
    LaunchedEffect(renderer, selectedPick, buildStudioTarget, buildMultiSelectedIds, quickBuyTarget, sharedMediaTarget) {
        val ids = LinkedHashSet<Long>()
        selectedPick?.obj?.localId?.let { ids += it }
        buildStudioTarget?.first?.obj?.localId?.let { ids += it }
        ids += buildMultiSelectedIds
        quickBuyTarget?.obj?.localId?.let { ids += it }
        sharedMediaTarget?.hit?.obj?.localId?.let { ids += it }
        renderer.selectedLocalIds = ids
    }
    var quickTouchBanner by remember { mutableStateOf<Pair<PickHit, String>?>(null) }
    var activeTool by remember { mutableStateOf(ActiveWorldTool.NONE) }
    var previousActiveTool by remember { mutableStateOf(ActiveWorldTool.NONE) }
    var placesDestinationsExpanded by remember { mutableStateOf(false) }
    val placesDrawerOpen by host.placesDrawerOpen.collectAsState()
    var wasActiveForPlaces by remember { mutableStateOf(isActive) }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val worldSubView = subViewSelections[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_WORLD] ?: "cam"
    LaunchedEffect(worldSubView) {
        when (worldSubView) {
            "gfx" -> activeTool = ActiveWorldTool.QUICK_PREFS

            "cam" -> if (activeTool == ActiveWorldTool.QUICK_PREFS) {
                activeTool = ActiveWorldTool.NONE
            }
        }
    }
    val currentSplitCockpitDocked by rememberUpdatedState(isSplitCockpitDocked)
    val currentOnOpenDockedPane by rememberUpdatedState(onOpenDockedPane)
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
    val mcpWorldToolReq by host.pendingWorldToolNavigation.collectAsState()
    val camMode by renderer.cameraRig.modeFlow.collectAsState()
    val camFocusTarget by renderer.cameraRig.focusTargetFlow.collectAsState()
    val camModeLabel = camMode.label
    val isCameraDecoupled = camMode.isDecoupled
    val sitCamera by host.session.sitCamera.collectAsState()
    LaunchedEffect(renderer, sitCamera) {
        val cfg = sitCamera
        if (cfg != null) {
            renderer.cameraRig.applySitCamera(cfg.cameraEyeOffset, cfg.cameraAtOffset, cfg.forceMouselook)
        } else {
            renderer.cameraRig.clearSitCamera()
        }
    }
    val followCam by host.session.followCam.collectAsState()
    LaunchedEffect(renderer, followCam) {
        renderer.cameraRig.applyFollowCam(followCam)
    }
    val cameraConstraintPlane by host.session.cameraConstraintPlane.collectAsState()
    LaunchedEffect(renderer, cameraConstraintPlane) {
        renderer.cameraRig.applyCameraConstraint(cameraConstraintPlane)
    }
    var savedCustomSnap by remember { mutableStateOf(host.savedCustomCameraSnap()) }
    var capturingPhoto by remember { mutableStateOf(false) }
    var capturing360 by remember { mutableStateOf(false) }
    var captureStatus by remember { mutableStateOf<String?>(null) }
    var selectedSnapshotFormat by rememberSaveable { mutableStateOf(SnapshotFormat.JPEG) }
    var selectedSnapshotResolution by rememberSaveable { mutableStateOf(SnapshotResolution.NATIVE) }
    var phototoolsCaptureMode by rememberSaveable { mutableStateOf(PhototoolsCaptureMode.PHOTO) }
    var selectedVideoResolution by rememberSaveable {
        mutableStateOf(VideoResolution.defaultForTier(deviceTier))
    }
    LaunchedEffect(deviceTier) {
        val clampedSnapshot = SnapshotCapture.clampResolutionForTier(selectedSnapshotResolution, deviceTier)
        if (clampedSnapshot != selectedSnapshotResolution) {
            selectedSnapshotResolution = clampedSnapshot
        }
        val clampedVideo = VideoResolution.clampForTier(selectedVideoResolution, deviceTier)
        if (clampedVideo != selectedVideoResolution) {
            selectedVideoResolution = clampedVideo
        }
    }
    val videoRecordingState by renderer.videoRecordingState.collectAsState()
    var lastHandledVideoClipUri by remember { mutableStateOf<String?>(null) }
    var lastObservedVideoState by remember { mutableStateOf(VideoRecordingState.IDLE) }
    LaunchedEffect(
        videoRecordingState.state,
        videoRecordingState.lastSavedClip,
        videoRecordingState.lastStopReason,
        videoRecordingState.lastBlockReason,
        videoRecordingState.errorMessage,
    ) {
        val currentState = videoRecordingState.state
        val clip = videoRecordingState.lastSavedClip
        when {
            currentState == VideoRecordingState.RECORDING && lastObservedVideoState != VideoRecordingState.RECORDING -> {
                captureStatus = ctx.getString(
                    R.string.phototools_video_status_recording,
                    videoRecordingState.resolution.label,
                    ViewportVideoMediaStore.formatDurationLabel(videoRecordingState.elapsedMs),
                )
            }

            currentState == VideoRecordingState.IDLE && lastObservedVideoState != VideoRecordingState.IDLE -> {
                val clipUriStr = clip?.uri?.toString()
                val newClipSaved = clip != null && clipUriStr != lastHandledVideoClipUri
                if (newClipSaved) {
                    lastHandledVideoClipUri = clipUriStr
                    performHaptic(HapticEffect.CONFIRM)
                }
                captureStatus = when (videoRecordingState.lastStopReason) {
                    VideoStopReason.BACKGROUNDED -> ctx.getString(R.string.phototools_video_status_stopped_background)

                    VideoStopReason.SEVERE_THERMAL -> ctx.getString(R.string.phototools_video_status_stopped_thermal)

                    VideoStopReason.DURATION_LIMIT -> ctx.getString(R.string.phototools_video_status_stopped_duration)

                    VideoStopReason.LOW_STORAGE -> ctx.getString(R.string.phototools_video_status_stopped_storage)

                    VideoStopReason.POWER_OR_THERMAL_POLICY -> ctx.getString(R.string.phototools_video_status_stopped_policy)

                    else -> if (newClipSaved) {
                        ctx.getString(R.string.phototools_video_status_saved, clip.displayName)
                    } else {
                        captureStatus
                    }
                }
            }

            currentState == VideoRecordingState.ERROR && lastObservedVideoState != VideoRecordingState.ERROR -> {
                performHaptic(HapticEffect.REJECT)
                val reason = resolveVideoRecordingErrorReason(ctx, videoRecordingState)
                captureStatus = ctx.getString(R.string.phototools_video_status_failed, reason)
            }
        }
        lastObservedVideoState = currentState
    }
    var showSnapshotPreview by remember { mutableStateOf(false) }
    var snapshotPreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var snapshotPreviewIs360 by remember { mutableStateOf(false) }
    var hideHudBeforeSnapshotCapture by remember { mutableStateOf(false) }
    var retakingSnapshotPreview by remember { mutableStateOf(false) }
    DisposableEffect(snapshotPreviewBitmap) {
        val current = snapshotPreviewBitmap
        onDispose {
            if (current != null && !current.isRecycled) {
                current.recycle()
            }
        }
    }
    val connectionState by host.session.state.collectAsState()
    val currentRegion by host.session.region.collectAsState()
    val regionIdentity = currentRegion?.let { it.regionId to it.handle }
    var lastRegionIdentity by remember { mutableStateOf(regionIdentity) }
    var hudMenuOpen by remember { mutableStateOf(false) }
    var hudEditLayoutMode by remember { mutableStateOf(false) }
    var hudPanExpanded by remember { mutableStateOf(false) }
    var hudScalePercent by remember { mutableIntStateOf((renderer.hudScaleFactor * 100f).roundToInt()) }
    val hudOverlayLayout by host.hudOverlayLayoutSettings.collectAsState()
    LaunchedEffect(renderer, hudOverlayLayout) {
        renderer.setGlobalHudLayout(
            globalScale = hudOverlayLayout.globalScale,
            paddingH = hudOverlayLayout.horizontalPadding,
            paddingTop = hudOverlayLayout.topPadding,
            paddingBottom = hudOverlayLayout.bottomPadding,
        )
        hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
    }
    val localHoverHeight by host.localHoverHeight.collectAsState()
    val movementControlStyle by host.movementControlStyle.collectAsState()
    val joystickHorizontalMode by host.joystickHorizontalMode.collectAsState()
    val thumbstickPlacement by host.thumbstickPlacement.collectAsState()
    val savedCameraBookmarks by host.cameraBookmarks.collectAsState()
    val doNotDisturb by host.session.doNotDisturb.collectAsState()
    val aoRuntime by host.aoRuntime.collectAsState()
    var touchJoystickState by remember { mutableStateOf(TouchJoystickState.NEUTRAL) }
    val activeDrawerFocusRequester = remember { FocusRequester() }
    val quickPrefsTriggerFocusRequester = remember { FocusRequester() }
    val toolsMenuTriggerFocusRequester = remember { FocusRequester() }
    val mcpKillChipFocusRequester = remember { FocusRequester() }
    var lastToolTriggerFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val performUiAudio = rememberUiAudioPerformer()
    var prevActiveTool by remember { mutableStateOf(ActiveWorldTool.NONE) }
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
    var camControlsExpanded by remember { mutableStateOf(false) }
    var prevCamControlsExpanded by remember { mutableStateOf(false) }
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
    var dockedDetent by rememberSaveable { mutableStateOf(DockedViewportDetent.EXPANDED) }
    var lastNonPeekDetent by rememberSaveable { mutableStateOf(DockedViewportDetent.EXPANDED) }
    var dockedDragDeltaPx by remember { mutableFloatStateOf(0f) }
    var isDockedDragging by remember { mutableStateOf(false) }
    LaunchedEffect(activeTool, camControlsExpanded) {
        if (activeTool.presentationMode == WorldToolPresentationMode.DOCKED_VIEWPORT || camControlsExpanded) {
            dockedDetent = DockedViewportDetent.EXPANDED
            lastNonPeekDetent = DockedViewportDetent.EXPANDED
            dockedDragDeltaPx = 0f
            isDockedDragging = false
        }
    }
    var movementPadRevealed by remember { mutableStateOf(false) }
    var diagnosticPickMode by remember { mutableStateOf(false) }
    var chatMiniFeedExpanded by remember { mutableStateOf(false) }
    var topHudHeightPx by remember { mutableIntStateOf(0) }
    var topEndHudWidthPx by remember { mutableIntStateOf(0) }
    var topBannerHeightPx by remember { mutableIntStateOf(0) }
    var movementPadHeightPx by remember { mutableIntStateOf(0) }
    var actionClusterHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val hudTopClearance = computeHudTopClearance(
        measuredTopHudHeight = with(density) { topHudHeightPx.toDp() },
    )
    val topStartEndPadding = computeHudTopStartEndPadding(
        measuredTopEndWidth = with(density) { topEndHudWidthPx.toDp() },
    )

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
            movementPadRevealed = false
            touchFirePressed = false
        }
    }
    LaunchedEffect(currentRegion?.regionId, currentRegion?.handle) {
        val previous = lastRegionIdentity
        if (regionIdentity != null) {
            val regionChanged = previous != null && (
                previous.second != regionIdentity.second ||
                    (previous.first != null && regionIdentity.first != null && previous.first != regionIdentity.first)
                )
            if (regionChanged) {
                selectedPick = null
                radialProfileTarget = null
                sharedMediaTarget = null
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
            lastRegionIdentity = regionIdentity
        }
    }
    LaunchedEffect(connectionState) {
        if (connectionState == ConnectionState.DISCONNECTED || connectionState == ConnectionState.LOGGING_OUT) {
            applyOverlayState(WorldHudOverlayState(), nextPick = null)
            radialProfileTarget = null
            buildStudioTarget = null
            buildMultiSelectMode = false
            buildMultiSelectedIds = emptyList()
            buildEditLinkedMode = false
            sharedMediaTarget = null
            quickBuyTarget = null
            quickTouchBanner = null
            hudPanExpanded = false
            showSnapshotPreview = false
            snapshotPreviewBitmap = null
            snapshotPreviewIs360 = false
            captureStatus = null
            movementPadRevealed = false
            lastRegionIdentity = null
        }
    }
    LaunchedEffect(captureStatus, capturingPhoto, capturing360) {
        if (!captureStatus.isNullOrBlank() && !capturingPhoto && !capturing360) {
            delay(4_000L)
            captureStatus = null
        }
    }
    LaunchedEffect(rlvaEnabled, rlvaRestrictions) {
        if (!canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
            if (activeTool == ActiveWorldTool.EEP_EDITOR) {
                activeTool = ActiveWorldTool.NONE
            }
        }
    }
    val pendingOpenEepEditor by host.pendingOpenEepEditor.collectAsState()
    LaunchedEffect(pendingOpenEepEditor, rlvaEnabled, rlvaRestrictions) {
        if (pendingOpenEepEditor && host.consumePendingOpenEepEditor()) {
            if (canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
                activeTool = ActiveWorldTool.EEP_EDITOR
            }
        }
    }

    LaunchedEffect(renderer, hideSelfMouselook, renderDebugFilter) {
        renderer.updateRenderDebugFilter { current ->
            current.copy(
                hideSelfInMouselook = hideSelfMouselook,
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

    val inputModeManager = LocalInputModeManager.current
    var hudTouchRestoreNonce by remember { mutableIntStateOf(0) }
    var wasImeVisible by remember { mutableStateOf(false) }

    val anyOverlayOpen = selectedPick != null ||
        radialProfileTarget != null ||
        sharedMediaTarget != null ||
        quickBuyTarget != null ||
        activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET ||
        hudMenuOpen ||
        hudEditLayoutMode ||
        chatMiniFeedExpanded ||
        showSnapshotPreview ||
        capturing360 ||
        pendingTeleportPrompt != null ||
        pendingChatCommandPrompt != null ||
        groupInspectorState != null ||
        parcelInspectorState != null ||
        activeTeleport != null ||
        activeError != null

    val currentAnyOverlayOpen by rememberUpdatedState(anyOverlayOpen)
    val viewportHoldsFocus = !composeHudFocused && surfaceHasViewFocus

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

    LaunchedEffect(isActive, anyOverlayOpen) {
        host.worldInput.overlayOpen = if (isActive) anyOverlayOpen else false
    }
    val windowHasFocus by host.worldInput.windowHasFocus.collectAsState()
    val pointerCaptured by host.worldInput.pointerCaptured.collectAsState()
    LaunchedEffect(
        surfaceViewRef,
        camMode,
        isActive,
        windowHasFocus,
        anyOverlayOpen,
        imeVisible,
        isInPip,
    ) {
        val shouldCapture = PointerCapturePolicy.shouldCapture(
            isMouselook = camMode == CameraMode.MOUSELOOK,
            worldActive = isActive,
            windowHasFocus = windowHasFocus,
            overlayOpen = anyOverlayOpen,
            textInputFocused = host.worldInput.textInputFocused || imeVisible,
            isInPip = isInPip,
        )
        surfaceViewRef?.syncPointerCapture(shouldCapture)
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

    LaunchedEffect(quickTouchBanner) {
        if (quickTouchBanner != null) {
            delay(3200)
            quickTouchBanner = null
        }
    }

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
                val mediaImpl = targetId?.let { host.session.mediaImplFor(it, hit.faceIndex) }
                val firstClickMedia = SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(
                    obj = liveObj,
                    pickedFaceIndex = hit.faceIndex,
                    mediaImpl = mediaImpl,
                    settingAllows = true,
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
                } else {
                    val props = host.session.objectPropertiesFor(hit.obj.localId, targetId)
                    val label = props?.name?.takeIf { it.isNotBlank() }
                        ?: targetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                        ?: "Object #${hit.obj.localId}"
                    val disconnectedMsg = ctx.getString(R.string.shell_reconnecting_action_unavailable)
                    var disconnectedBanner: String? = null
                    val outcome = dispatchQuickTouch(
                        hit = hit,
                        liveObj = liveObj,
                        scene = host.session.scene,
                        label = label,
                        rlvaEnabled = host.rlvaEnabled.value,
                        maxTouchDistanceMeters = if (host.rlvaEnabled.value) host.session.rlva.maxTouchDistanceMeters() else null,
                        canSit = host.session.rlva.canSit(),
                        isSeated = host.session.isSeated.value,
                        canUnsit = host.session.rlva.canUnsit(),
                        onSit = { sitTargetId, sitOffset -> host.session.sitOn(sitTargetId, sitOffset) },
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
                            quickBuyTarget = hit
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
                    quickTouchBanner = outcome.bannerMessage?.let { hit to it }
                }
            } else if (activeTool == ActiveWorldTool.BUILD_STUDIO && !hit.isAvatar) {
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
                LinkpointHaptics.perform(
                    view = surfaceViewRef ?: hostWindowView,
                    effect = HapticEffect.VIEWPORT_PICK,
                    enabled = host.hapticFeedbackEnabled.value,
                )
                quickTouchBanner = null
                openPick(hit)
            }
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
                ?: "Object #${liveObj.localId}"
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
                    if (targetId == null) {
                        quickTouchBanner = hit to "Unable to buy $label"
                    } else {
                        quickTouchBanner = null
                        selectedPick = null
                        sharedMediaTarget = null
                        hudMenuOpen = false
                        hudEditLayoutMode = false
                        activeTool = ActiveWorldTool.NONE
                        quickBuyTarget = hit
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

    val latestIsActive by rememberUpdatedState(isActive)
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

    val worldBackPreviewState = rememberPredictiveBackPreviewState()
    val worldReducedMotion = rememberReducedMotionEnabled()
    // Back button closes diagnostic pick mode, HUD Adjust mode, snapshot preview, HUD menu, Cam sheet, shared media sheet, profile dialog, buy sheet, pick sheet, active bottom sheet, or expanded chat mini-feed first, then resets a decoupled camera.
    PredictiveBackHandler(enabled = isActive && (diagnosticPickMode || hudEditLayoutMode || showSnapshotPreview || hudMenuOpen || camControlsExpanded || radialProfileTarget != null || sharedMediaTarget != null || quickBuyTarget != null || selectedPick != null || activeTool != ActiveWorldTool.NONE || chatMiniFeedExpanded || isCameraDecoupled)) { progressFlow ->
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
                }

                hudMenuOpen -> hudMenuOpen = false

                camControlsExpanded -> camControlsExpanded = false

                sharedMediaTarget != null -> sharedMediaTarget = null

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

    var stepFwd by remember { mutableIntStateOf(0) }
    var stepStrafe by remember { mutableIntStateOf(0) }
    var stepTurn by remember { mutableIntStateOf(0) }
    var stepUp by remember { mutableIntStateOf(0) }
    var fwdStepJob by remember { mutableStateOf<Job?>(null) }
    var strafeStepJob by remember { mutableStateOf<Job?>(null) }
    var turnStepJob by remember { mutableStateOf<Job?>(null) }
    var upStepJob by remember { mutableStateOf<Job?>(null) }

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

    val owner = LocalLifecycleOwner.current
    val latestIsInPip by rememberUpdatedState(isInPip)
    var isLifecycleResumed by remember(owner) {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val isWorldResumed = isActive && isLifecycleResumed
    val gyroViewfinder = remember(ctx, hostWindowView) {
        HandheldGyroViewfinderController(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
    val gyroViewfinderState by gyroViewfinder.state.collectAsState()
    DisposableEffect(
        gyroViewfinder,
        renderer,
        isWorldResumed,
        activeTool,
        gyroViewfinderState.enabled,
        gyroViewfinderState.locked,
    ) {
        gyroViewfinder.onCameraDelta = { delta, applyRoll ->
            renderer.cameraRig.applyGyroViewfinderDelta(
                deltaYawRad = delta.deltaYawRad,
                deltaPitchRad = delta.deltaPitchRad,
                deltaRollDeg = delta.deltaRollDeg,
                applyRoll = applyRoll,
            )
        }
        val phototoolsOpen = activeTool == ActiveWorldTool.PHOTOTOOLS
        val canTrack = isWorldResumed && phototoolsOpen
        if (canTrack && gyroViewfinderState.enabled && !gyroViewfinderState.locked) {
            if (!renderer.cameraRig.gyroViewfinderActive) {
                renderer.cameraRig.beginGyroViewfinder()
            }
            gyroViewfinder.syncTracking(true)
        } else {
            gyroViewfinder.syncTracking(false)
            if (!phototoolsOpen || !gyroViewfinderState.enabled) {
                renderer.cameraRig.endGyroViewfinder()
            }
        }
        onDispose {
            gyroViewfinder.stopTracking()
            gyroViewfinder.onCameraDelta = null
            renderer.cameraRig.endGyroViewfinder()
        }
    }
    val handheldGyroEnabled by host.handheldGyroEnabled.collectAsState()
    val gyroController = remember(ctx, hostWindowView) {
        GyroCameraController(
            context = ctx,
            displayRotationProvider = { resolveActiveDisplayRotation(ctx, hostWindowView) },
        )
    }
    val phototoolsGyroViewfinderActive = activeTool == ActiveWorldTool.PHOTOTOOLS &&
        gyroViewfinderState.enabled
    val shouldTrackHandheldGyro = isActive && handheldGyroEnabled && !stereoEnabled &&
        !phototoolsGyroViewfinderActive &&
        !isInPip &&
        !capturing360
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
            renderer.onWorldDoubleTap = null
            renderer.doubleTapLandEnabled = false
            renderer.onWorldSecondaryPick = null
            renderer.onHudMediaPick = null
            renderer.onHudClickAction = null
            renderer.destroy()
            if (engineHolder[0] === renderer) {
                engineHolder[0] = null
            }
            if (composedRendererHolder[0] === renderer) {
                composedRendererHolder[0] = null
            }
        }
    }

    var wornHuds by remember { mutableStateOf(renderer.wornHuds) }
    var displayedHud by remember { mutableStateOf(renderer.displayedHudId) }
    var visibleHudIds by remember { mutableStateOf(renderer.visibleHudIds) }
    LaunchedEffect(displayedHud) {
        if (displayedHud == null) {
            hudEditLayoutMode = false
            hudPanExpanded = false
        }
    }

    // Accessible single-pointer press-and-hold + onClick step nudge state (zero drag slop required).
    val fwdInteraction = remember { MutableInteractionSource() }
    val backInteraction = remember { MutableInteractionSource() }
    val leftInteraction = remember { MutableInteractionSource() }
    val rightInteraction = remember { MutableInteractionSource() }
    val upInteraction = remember { MutableInteractionSource() }
    val downInteraction = remember { MutableInteractionSource() }
    val zoomInInteraction = remember { MutableInteractionSource() }
    val zoomOutInteraction = remember { MutableInteractionSource() }
    val pitchUpInteraction = remember { MutableInteractionSource() }
    val pitchDownInteraction = remember { MutableInteractionSource() }

    val fwdPressed by fwdInteraction.collectIsPressedAsState()
    val backPressed by backInteraction.collectIsPressedAsState()
    val leftPressed by leftInteraction.collectIsPressedAsState()
    val rightPressed by rightInteraction.collectIsPressedAsState()
    val upPressed by upInteraction.collectIsPressedAsState()
    val downPressed by downInteraction.collectIsPressedAsState()
    val zoomInPressed by zoomInInteraction.collectIsPressedAsState()
    val zoomOutPressed by zoomOutInteraction.collectIsPressedAsState()
    val pitchUpPressed by pitchUpInteraction.collectIsPressedAsState()
    val pitchDownPressed by pitchDownInteraction.collectIsPressedAsState()

    LaunchedEffect(zoomInPressed) { if (zoomInPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(zoomOutPressed) { if (zoomOutPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(pitchUpPressed) { if (pitchUpPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }
    LaunchedEffect(pitchDownPressed) { if (pitchDownPressed) performHaptic(HapticEffect.MOVEMENT_PRESS) }

    val decoupledYawState = remember(host.session) { DecoupledYawAccumulator(host.session.bodyYawRadians) }
    LaunchedEffect(isSeated, isFlying, scriptControls.hasVerticalCapture) {
        if (!shouldShowVerticalButtons(isSeated, scriptControls) || (!isFlying && !scriptControls.hasVerticalCapture)) {
            upStepJob?.cancel()
            stepUp = 0
        }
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
                renderer.cameraRig.orbit(deltaYaw = dir * orbitStepRad, deltaPitch = 0f)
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
                        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                            ctx,
                            android.Manifest.permission.RECORD_AUDIO,
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            launch { val _ = runCatching { voice.rejoinActiveWithMicrophone() } }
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
    LaunchedEffect(isWorldResumed, renderer) {
        if (!isWorldResumed) {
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
            val activeTurnRate = when {
                abs(activeHwTurnAxis) > ANALOG_TURN_THRESHOLD -> activeHwTurnAxis
                stick.active && abs(stick.turnRate) > ANALOG_TURN_THRESHOLD -> stick.turnRate
                uiTurn != 0 -> uiTurn.toFloat()
                else -> 0f
            }
            val currentScriptControls = host.session.scriptControls.value
            val localTurnRate = resolveLocalTurnRate(activeTurnRate, currentScriptControls)
            if (abs(localTurnRate) > ANALOG_TURN_THRESHOLD && activeCamMode.couplesAvatarHeading) {
                renderer.cameraRig.orbit(deltaYaw = localTurnRate * cfg.turnSpeedRadPerSec * dt, deltaPitch = 0f)
            }
            val decoupledAvatarYaw = decoupledYawState.step(
                sessionBodyYaw = host.session.bodyYawRadians,
                coupled = activeCamMode.couplesAvatarHeading,
                activeTurnRate = localTurnRate,
                turnSpeedRadPerSec = cfg.turnSpeedRadPerSec,
                dt = dt,
                decoupledTurnActive = abs(localTurnRate) > ANALOG_TURN_THRESHOLD ||
                    (stepTurn != 0 && !isLocalTurnBlocked(stepTurn, currentScriptControls)),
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
            val touchStrafe = if (stick.active && stick.strafeDir != 0) stick.strafeDir else stepStrafe
            val stickTurnDir = analogTurnDirection(stick.turnRate)
            val touchTurn = when {
                stick.active && stickTurnDir != 0 -> stickTurnDir
                uiTurn != 0 -> uiTurn
                else -> stepTurn
            }
            val currentFly = host.session.isFlying.value
            val touchUp = when {
                upPressed && !downPressed -> 1
                downPressed && !upPressed -> -1
                else -> stepUp
            }

            val currentMode = renderer.cameraRig.mode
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

    fun currentSnapshotMetadata(): SnapshotMetadata {
        val pos = host.session.agentPosition.value
        return SnapshotMetadata(
            regionName = host.session.region.value?.name,
            parcelName = host.session.parcel.value?.name,
            x = pos?.x?.roundToInt(),
            y = pos?.y?.roundToInt(),
            z = pos?.z?.roundToInt(),
            photographerName = host.session.selfName,
            includeLocation = true,
            includePhotographer = false,
        )
    }

    fun trigger2dSnapshot() {
        if (capturingPhoto) return
        val sv = surfaceViewRef ?: return
        val format = selectedSnapshotFormat
        val resolution = SnapshotCapture.clampResolutionForTier(selectedSnapshotResolution, deviceTier)
        val metadata = currentSnapshotMetadata()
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
                val bmp = SnapshotCapture.captureSurfaceBitmap(sv)
                if (bmp != null) {
                    host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                    snapshotPreviewIs360 = false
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
                val bmp = SnapshotCapture.captureSurfaceBitmap(sv)
                if (bmp != null) {
                    host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                    snapshotPreviewIs360 = false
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
        captureStatus = "Capturing 360° panorama…"
        val metadata = currentSnapshotMetadata()
        scope.launch {
            try {
                // Allow the static scrim to compose before flipping the 6 cubemap camera directions (WCAG 2.3.1).
                delay(32)
                val tierDefaults = DeviceTierDefaults.forTier(deviceTier)
                val faceSize = tierDefaults.panoramaFaceSizePx
                val outWidth = tierDefaults.panoramaOutputWidth
                val outHeight = tierDefaults.panoramaOutputHeight
                val origin = renderer.currentEyePosition()
                val poses = renderer.cameraRig.cubemapPoses(origin)
                val captured = ArrayList<Bitmap>(6)
                for (pose in poses) {
                    renderer.cubemapPoseOverride = pose
                    delay(80) // allow Filament to draw 2+ clean frames at this face pose
                    val bmp = SnapshotCapture.captureSurfaceBitmap(sv, targetWidth = faceSize, targetHeight = faceSize)
                        ?: break
                    captured += bmp
                }
                renderer.cubemapPoseOverride = null
                if (captured.size == 6) {
                    captureStatus = "Stitching 360° equirectangular JPEG…"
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
                        )
                        host.playUiSound(UiSoundEffect.SNAPSHOT_SHUTTER, respectDoNotDisturb = false)
                        performHaptic(if (saved != null) HapticEffect.CONFIRM else HapticEffect.REJECT)
                        captureStatus = if (saved != null) "Saved 360° $saved" else "360° stitch failed"
                        snapshotPreviewIs360 = true
                        snapshotPreviewBitmap = stitched
                        showSnapshotPreview = true
                        activeTool = ActiveWorldTool.NONE
                    } else {
                        performHaptic(HapticEffect.REJECT)
                        captureStatus = "360° stitch failed"
                    }
                } else {
                    captured.forEach { it.recycle() }
                    performHaptic(HapticEffect.REJECT)
                    captureStatus = "360° capture interrupted"
                }
            } finally {
                renderer.cubemapPoseOverride = null
                capturing360 = false
                capturingPhoto = false
            }
        }
    }

    val cs = MaterialTheme.colorScheme
    val layout by host.activeLayoutPack.collectAsState()
    val look = LocalLinkpointLook.current
    val hudInsetModifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)

    Box(Modifier.fillMaxSize()) {
        key(renderEngineBackend, filamentGraphicsApi) {
            if (selection.second.requestedBackend == renderEngineBackend &&
                selection.second.requestedFilamentApi == filamentGraphicsApi
            ) {
                AndroidView(
                    factory = { c ->
                        WorldSurfaceView(c).also { sv ->
                            sv.visibility = if (isActive) View.VISIBLE else View.GONE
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
                            sv.onCapturedPointerDelta = { dx, dy ->
                                val cfg = host.worldInput.config.value
                                val sens = cfg.lookSensitivity
                                val signedDy = if (cfg.invertLookY) -dy else dy
                                renderer.cameraRig.handleTouchDrag(dx * sens, signedDy * sens)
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
                        val desiredVisibility = if (isActive) View.VISIBLE else View.GONE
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
                        if (isActive) {
                            val currentFocus = hostWindowView.findFocus()
                            if (currentFocus == null || currentFocus === sv) {
                                surfaceHasViewFocus = true
                            }
                        }
                    },
                    onRelease = { sv ->
                        sv.syncPointerCapture(false)
                        if (surfaceViewRef === sv) {
                            surfaceViewRef = null
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("world_surface_view"),
                )
            }
        }

        if (isActive && !isInPip) {
            // Projected 2D hover text & avatar nameplate overlay: strictly above WorldSurfaceView
            // and beneath the RLVa vision-sphere scrim, center reticle, and HUD controls.
            ProjectedWorldLabelOverlay(
                labelsFlow = renderer.projectedWorldLabels,
                visible = !zenMode && !capturing360 && (effectiveShowHoverText || effectiveShowAvatarNameplates),
                allowAvatarNames = allowAvatarNames && !privacyShield.isActive,
            )

            ViewportHoverTooltipOverlay(
                hoveredTargetFlow = renderer.hoveredWorldTarget,
                visible = !zenMode && !capturing360 && !anyOverlayOpen && !pointerCaptured,
            )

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

            // Dual-ring center reticle crosshair in Mouselook or when using a game controller
            // (outer reticleHalo + inner primary ring holds >= 3.0:1 over both sunlit and dark 3D scenes).
            WorldCenterReticle(
                capturing360 = capturing360,
                isMouselook = renderer.cameraRig.mode == CameraMode.MOUSELOOK,
                hardwareActiveFlow = host.worldInput.hardwareActive,
            )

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
                val hudBottomClearance = (if (chatBarVisible) 70.dp else 16.dp) + extraHudPadBottom
                val anyBottomSheetExpanded = camControlsExpanded ||
                    activeTool != ActiveWorldTool.NONE ||
                    pick != null ||
                    sharedMediaTarget != null ||
                    quickBuyTarget != null ||
                    chatMiniFeedExpanded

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
                        ) || quickTouch || showRenderStats || perfMonitorEnabled || miniMapState.visible || avatarPoseState.enabled || aoRuntime.enabled || (mcpStatus is McpRuntimeStatus.Running) || (rlvaEnabled && rlvaRestrictions.isNotEmpty()) || lovenseStatus.isActiveOutput
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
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
                                    if (isSplitCockpitDocked && onOpenDockedPane != null) {
                                        if (activeTool == ActiveWorldTool.VOICE_MIXER) activeTool = ActiveWorldTool.NONE
                                        onOpenDockedPane(SplitCockpitPane.VOICE)
                                    } else {
                                        activeTool = if (activeTool == ActiveWorldTool.VOICE_MIXER) ActiveWorldTool.NONE else ActiveWorldTool.VOICE_MIXER
                                    }
                                },
                            )
                            ThemedHudChip(
                                label = "Quick",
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
                                label = "Tools",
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
                            if (stereoEnabled) {
                                ThemedHudChip(
                                    label = "Recenter XR",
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
                                    label = "Exit Stereo",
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
                                    label = "Beacon",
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
                if (!zenMode && hudEditLayoutMode && displayedHud != null) {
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
                    hudAdjustActive = !zenMode && hudEditLayoutMode && displayedHud != null,
                    diagnosticPickActive = !zenMode && diagnosticPickMode,
                    mcpApprovalPending = mcpPendingApprovals.isNotEmpty(),
                    lovenseConsentPending = !zenMode && !doNotDisturb && lovenseStatus.enabled && lovenseStatus.pendingPrompts.isNotEmpty(),
                    renderFallbackVisible = !zenMode && renderBackendStatus.showFallbackBanner,
                    autopilotActive = !zenMode && (miniMapState.activeWaypoint != null || autoPilotState !is AutoPilotState.Idle),
                    captureStatusVisible = !zenMode && !captureStatus.isNullOrBlank(),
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
                val fallbackRightBottomHeight = if (bottomSlots.camFlyHorizontalAlignment == Alignment.End) {
                    if (isNarrowActionStack) 156.dp else 102.dp
                } else {
                    joystickDiameter + 56.dp
                }
                val bottomReservedForMinimap = if (!zenMode && !imeVisible) {
                    hudBottomClearance + maxOf(measuredRightBottomClusterHeight, fallbackRightBottomHeight) + HUD_SLOT_VERTICAL_GUTTER
                } else {
                    hudBottomClearance + HUD_SLOT_VERTICAL_GUTTER
                }
                val minimapBudget = computeMinimapBudget(
                    viewportWidthDp = maxWidth,
                    availableHeightDp = (viewportMaxHeight - minimapTopClearance - bottomReservedForMinimap).coerceAtLeast(0.dp),
                )
                val topBannerMaxWidth = computeTopBannerMaxWidth(
                    viewportWidthDp = maxWidth,
                    minimapVisible = !zenMode && miniMapState.visible && !anyBottomSheetExpanded,
                    minimapWidthDp = minimapBudget.widthDp,
                    trailingOcclusionWidthDp = trailingDrawerClearance,
                )
                if (activeTopBanner != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(
                                top = if (zenMode) computeHudTopClearance(0.dp) else hudTopClearance,
                                start = 12.dp,
                                end = 12.dp,
                            )
                            .widthIn(max = topBannerMaxWidth)
                            .onSizeChanged { topBannerHeightPx = it.height }
                            .testTag("world_top_center_banner_slot"),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        when (activeTopBanner) {
                            TopCenterBannerKind.HUD_ADJUST -> {
                                val activeHudLabel = wornHuds.firstOrNull { it.localId == displayedHud }?.label ?: "HUD"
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
                                    Row(
                                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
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
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Surface(
                                            shape = look.badgeShape,
                                            color = cs.primaryContainer.copy(alpha = 0.92f),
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
                                        ThemedButton(
                                            onClick = {
                                                renderer.resetHudLayout()
                                                hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("world_hud_adjust_reset"),
                                            variant = ThemedButtonVariant.TEXT,
                                        ) {
                                            Text(stringResource(R.string.world_lsl_script_editor_reset), color = cs.onSurfaceVariant)
                                        }
                                        ThemedButton(
                                            onClick = {
                                                performHaptic(HapticEffect.CONFIRM)
                                                hudEditLayoutMode = false
                                            },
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

                            TopCenterBannerKind.DIAGNOSTIC_PICK -> {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = cs.tertiaryContainer.copy(alpha = 0.95f),
                                    contentColor = cs.onTertiaryContainer,
                                    border = BorderStroke(1.5.dp, cs.tertiary),
                                    modifier = Modifier
                                        .linkpointPoliteStatus("Tap any 3D object or attachment to inspect")
                                        .testTag("world_diagnostic_pick_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Icons.Filled.TouchApp, contentDescription = null)
                                        Text(
                                            text = stringResource(R.string.world_world_tap_any_3d_object_or),
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        ThemedButton(
                                            onClick = { renderer.pickDiagnosticCenter() },
                                            variant = ThemedButtonVariant.TONAL,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("world_diagnostic_pick_reticle"),
                                        ) {
                                            Text(stringResource(R.string.world_diagnostic_inspect_reticle))
                                        }
                                        ThemedButton(
                                            onClick = { diagnosticPickMode = false },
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

                            TopCenterBannerKind.RENDER_FALLBACK -> {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = cs.tertiaryContainer.copy(alpha = 0.94f),
                                    contentColor = cs.onTertiaryContainer,
                                    border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                        .testTag("render_fallback_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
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
                                            )
                                            Text(
                                                text = renderBackendStatus.fallbackReason?.formatLocalized()
                                                    ?: stringResource(
                                                        R.string.render_fallback_running_gles,
                                                        renderBackendStatus.detectedGlesLabel,
                                                    ),
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        ThemedButton(
                                            onClick = {
                                                host.dismissRenderFallbackNotice()
                                                onOpenGraphicsSettings()
                                            },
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
                                            onClick = { host.dismissRenderFallbackNotice() },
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

                            TopCenterBannerKind.AUTOPILOT -> {
                                WorldAutopilotTopBanner(
                                    host = host,
                                    waypoint = miniMapState.activeWaypoint,
                                    autoPilotState = autoPilotState,
                                )
                            }

                            TopCenterBannerKind.CAPTURE_STATUS -> {
                                val activeStatus = captureStatus
                                if (!activeStatus.isNullOrBlank()) {
                                    val captureInProgress = capturingPhoto || capturing360
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = cs.secondaryContainer.copy(alpha = 0.92f),
                                        contentColor = cs.onSecondaryContainer,
                                        modifier = Modifier
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                            .testTag("world_capture_status"),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = activeStatus,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.padding(
                                                    start = 10.dp,
                                                    end = if (captureInProgress) 10.dp else 2.dp,
                                                    top = 6.dp,
                                                    bottom = 6.dp,
                                                ),
                                            )
                                            if (!captureInProgress) {
                                                ThemedIconButton(
                                                    onClick = { captureStatus = null },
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

                // Slot 4 (Bottom Thumb-Zone): Configurable Movement Pad + opposing compact Cam/Fly cluster
                // Accessible >= 48dp Movement Pad (mirrored cleanly between BottomStart and BottomEnd via ThumbstickPlacement)
                LaunchedEffect(zenMode, imeVisible) {
                    if (zenMode || imeVisible) {
                        movementPadHeightPx = 0
                        actionClusterHeightPx = 0
                    }
                }
                if (!zenMode && !imeVisible) {
                    val layout = LocalLinkpointLayout.current
                    WorldMovementPadContainer(
                        hardwareActiveFlow = host.worldInput.hardwareActive,
                        hudEditLayoutMode = hudEditLayoutMode,
                        hardwareInputEnabled = inputConfig.keyboardEnabled || inputConfig.gamepadEnabled,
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
                                .onSizeChanged { movementPadHeightPx = it.height }
                                .alpha(padAlpha),
                        ) {
                            if (bottomSlots.autoHideWhenIdle && !movementPadRevealed) {
                                ThemedFilledTonalIconButton(
                                    onClick = {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        movementPadRevealed = true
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
                                            touchJoystickState = TouchJoystickState.NEUTRAL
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
                                            contentDescription = if (movementControlStyle == MovementControlStyle.JOYSTICK) "Switch to D-Pad" else "Switch to Touch Joystick",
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
                                val horizontalModeButton: @Composable () -> Unit = {
                                    val isStrafe = joystickHorizontalMode == JoystickHorizontalMode.STRAFE
                                    val modeStateText = stringResource(
                                        if (isStrafe) {
                                            R.string.world_joystick_mode_strafe
                                        } else {
                                            R.string.world_joystick_mode_turn
                                        },
                                    )
                                    ThemedFilledTonalIconButton(
                                        onClick = {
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
                                        },
                                        shape = look.buttonShape,
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = if (isStrafe) {
                                                cs.primaryContainer
                                            } else {
                                                cs.surfaceContainerLow.copy(alpha = 0.78f)
                                            },
                                            contentColor = if (isStrafe) cs.onPrimaryContainer else cs.onSurface,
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
                                                if (isStrafe) {
                                                    R.string.world_joystick_mode_strafe_cd
                                                } else {
                                                    R.string.world_joystick_mode_turn_cd
                                                },
                                            ),
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                val hideMovementPadButton: @Composable () -> Unit = {
                                    ThemedFilledTonalIconButton(
                                        onClick = {
                                            touchJoystickState = TouchJoystickState.NEUTRAL
                                            movementPadRevealed = false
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
                                        horizontalMode = joystickHorizontalMode,
                                        onStateChanged = { touchJoystickState = it },
                                        diameter = joystickDiameter,
                                        onDiscreteStep = { direction ->
                                            when (direction) {
                                                JoystickDirection.FORWARD -> pulseForwardStep(1)

                                                JoystickDirection.BACKWARD -> pulseForwardStep(-1)

                                                JoystickDirection.LEFT -> if (joystickHorizontalMode == app.linkpoint.viewer.data.JoystickHorizontalMode.TURN) {
                                                    pulseTurnStep(1)
                                                } else {
                                                    pulseStrafeStep(1)
                                                }

                                                JoystickDirection.RIGHT -> if (joystickHorizontalMode == app.linkpoint.viewer.data.JoystickHorizontalMode.TURN) {
                                                    pulseTurnStep(-1)
                                                } else {
                                                    pulseStrafeStep(-1)
                                                }
                                            }
                                        },
                                        onSwitchToDpad = {
                                            touchJoystickState = TouchJoystickState.NEUTRAL
                                            host.setMovementControlStyle(MovementControlStyle.DPAD)
                                        },
                                    )
                                } else {
                                    Column(
                                        modifier = Modifier.testTag("world_dpad"),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        DirectionalPadButton(
                                            icon = Icons.Filled.KeyboardArrowUp,
                                            label = "Forward",
                                            interactionSource = fwdInteraction,
                                            onStepClick = { pulseForwardStep(1) },
                                            testTag = "world_move_forward",
                                        )
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                DirectionalPadButton(
                                                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                    label = "Turn Left",
                                                    interactionSource = leftInteraction,
                                                    onStepClick = { pulseTurnStep(1) },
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
                                                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                    label = "Turn Right",
                                                    interactionSource = rightInteraction,
                                                    onStepClick = { pulseTurnStep(-1) },
                                                    testTag = "world_turn_right",
                                                )
                                            }
                                        }
                                        DirectionalPadButton(
                                            icon = Icons.Filled.KeyboardArrowDown,
                                            label = "Back",
                                            interactionSource = backInteraction,
                                            onStepClick = { pulseForwardStep(-1) },
                                            testTag = "world_move_back",
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Opposing bottom-corner clean cluster: Fly + Cam bottom-sheet trigger (+ Up/Down only while flying, HUD only when worn)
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
                            .onSizeChanged { actionClusterHeightPx = it.height }
                            .alpha(if (chatMiniFeedExpanded) 0.3f else 1f),
                        horizontalAlignment = bottomSlots.camFlyHorizontalAlignment,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (displayedHud != null) {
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
                                        hudPanExpanded = !hudPanExpanded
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
                                        hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                    },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = cs.surface.copy(alpha = 0.82f),
                                        contentColor = cs.onSurface,
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("world_hud_scale_down"),
                                ) {
                                    Icon(Icons.Filled.Remove, contentDescription = "Decrease HUD scale")
                                }
                            }
                            val renderHudScaleUp: @Composable () -> Unit = {
                                ThemedFilledTonalIconButton(
                                    onClick = {
                                        renderer.adjustHudScale(HUD_SCALE_STEP)
                                        hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                    },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = cs.surface.copy(alpha = 0.82f),
                                        contentColor = cs.onSurface,
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("world_hud_scale_up"),
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = "Increase HUD scale")
                                }
                            }
                            val renderHudResetLayout: @Composable () -> Unit = {
                                ThemedFilledTonalIconButton(
                                    onClick = {
                                        renderer.resetHudLayout()
                                        hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                    },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = cs.surface.copy(alpha = 0.82f),
                                        contentColor = cs.onSurface,
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("world_hud_reset_layout"),
                                ) {
                                    Icon(Icons.Filled.CenterFocusWeak, contentDescription = "Reset HUD scale and position")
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
                                        hudEditLayoutMode = !hudEditLayoutMode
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
                                            hudEditLayoutMode = !hudEditLayoutMode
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
                                    onStepClick = { pulseVerticalStep(1) },
                                    onSustainedHoldRelease = {
                                        upStepJob?.cancel()
                                        stepUp = 0
                                    },
                                    testTag = "world_fly_up",
                                )
                                VerticalMovementButton(
                                    label = downLabel,
                                    interactionSource = downInteraction,
                                    onStepClick = { pulseVerticalStep(-1) },
                                    onSustainedHoldRelease = {
                                        upStepJob?.cancel()
                                        stepUp = 0
                                    },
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
                                    touchFirePressed = pressed
                                },
                            )
                        }

                        val renderCamChip: @Composable () -> Unit = {
                            ThemedChip(
                                selected = camControlsExpanded || isCameraDecoupled || abs(localHoverHeight) > 0.004f,
                                playInteractionSound = false,
                                onClick = {
                                    performHaptic(HapticEffect.CHIP_TAP)
                                    setCameraControlsExpanded(!camControlsExpanded)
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
                            ThemedChip(
                                selected = false,
                                enabled = rlvaCanSitGround,
                                onClick = {
                                    if (host.session.state.value == ConnectionState.CONNECTED) {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        host.session.sitOnGround()
                                    }
                                },
                                shape = MaterialTheme.shapes.small,
                                label = { Text(stringResource(R.string.world_world_sit)) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics {
                                        if (!rlvaCanSitGround) {
                                            stateDescription = sitLockedState
                                        }
                                    }
                                    .testTag("world_sit_ground_chip"),
                            )
                        }
                        val renderFlyChip: @Composable () -> Unit = {
                            if (!isSeated) {
                                ThemedChip(
                                    selected = isFlying,
                                    onClick = {
                                        val nextFly = !host.session.isFlying.value
                                        LinkpointHaptics.performToggle(hostWindowView, nextFly, hapticsEnabled)
                                        host.session.setFlying(nextFly)
                                        if (!nextFly) {
                                            upStepJob?.cancel()
                                            stepUp = 0
                                        }
                                    },
                                    shape = MaterialTheme.shapes.small,
                                    label = { Text(stringResource(R.string.world_world_fly)) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .semantics {
                                            contentDescription = if (!parcelAllowsFly) {
                                                "Fly (parcel restricts flying)"
                                            } else {
                                                "Fly"
                                            }
                                        }
                                        .testTag("world_fly_chip"),
                                )
                            }
                        }
                        val renderHudMenuChip: @Composable () -> Unit = {
                            Box {
                                ThemedChip(
                                    selected = visibleHudIds.isNotEmpty(),
                                    onClick = {
                                        performHaptic(HapticEffect.CHIP_TAP)
                                        hudMenuOpen = true
                                    },
                                    shape = MaterialTheme.shapes.small,
                                    label = {
                                        Text(
                                            if (visibleHudIds.size > 1) "HUD (${visibleHudIds.size})" else "HUD",
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("world_hud_button"),
                                )
                                DropdownMenu(expanded = hudMenuOpen, onDismissRequest = { hudMenuOpen = false }) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(R.string.world_hud_show_all)) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("world_hud_show_all"),
                                        onClick = {
                                            performHaptic(HapticEffect.CHIP_TAP)
                                            renderer.showAllHuds()
                                            visibleHudIds = renderer.visibleHudIds
                                            displayedHud = renderer.displayedHudId
                                            hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                        },
                                    )
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(R.string.world_hud_hide_all)) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("world_hud_hide_all"),
                                        onClick = {
                                            performHaptic(HapticEffect.CHIP_TAP)
                                            renderer.hideAllHuds()
                                            visibleHudIds = renderer.visibleHudIds
                                            displayedHud = renderer.displayedHudId
                                            hudEditLayoutMode = false
                                            hudMenuOpen = false
                                        },
                                    )
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(R.string.world_hud_menu_scale_padding)) },
                                        leadingIcon = {
                                            Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("world_hud_open_layout_settings"),
                                        onClick = {
                                            performHaptic(HapticEffect.CHIP_TAP)
                                            hudMenuOpen = false
                                            selectedPick = null
                                            camControlsExpanded = false
                                            activeTool = ActiveWorldTool.QUICK_PREFS
                                        },
                                    )
                                    HorizontalDivider()
                                    for (option in wornHuds) {
                                        val isShown = option.localId in visibleHudIds
                                        val statusLabel = stringResource(
                                            if (isShown) R.string.world_hud_shown_badge else R.string.world_hud_hidden_badge,
                                        )
                                        ThemedDropdownMenuItem(
                                            text = { Text("${option.label} · $statusLabel") },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("world_hud_toggle_${option.localId}"),
                                            onClick = {
                                                performHaptic(HapticEffect.CHIP_TAP)
                                                renderer.toggleHudVisibility(option.localId)
                                                visibleHudIds = renderer.visibleHudIds
                                                displayedHud = renderer.displayedHudId
                                                hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                                if (displayedHud == null) hudEditLayoutMode = false
                                            },
                                        )
                                        val hudMediaMatch = SharedMediaLogic.findFirstLinksetMediaFace(
                                            scene = host.session.scene,
                                            rootLocalId = option.localId,
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 2.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (hudMediaMatch != null) {
                                                ThemedButton(
                                                    onClick = {
                                                        performHaptic(HapticEffect.CHIP_TAP)
                                                        val (mediaObj, faceIndex) = hudMediaMatch
                                                        val targetId = mediaObj.fullId
                                                        host.session.requestObjectProperties(mediaObj.localId, targetId)
                                                        quickTouchBanner = null
                                                        selectedPick = null
                                                        quickBuyTarget = null
                                                        hudEditLayoutMode = false
                                                        activeTool = ActiveWorldTool.NONE
                                                        hudMenuOpen = false
                                                        sharedMediaTarget = SharedMediaTarget(
                                                            hit = PickHit(
                                                                obj = mediaObj,
                                                                distance = 0f,
                                                                worldPoint = Vec3.ZERO,
                                                                localPoint = Vec3.ZERO,
                                                                faceIndex = faceIndex,
                                                                uv = Vec3(0.5f, 0.5f, 0f),
                                                                isAvatar = false,
                                                                fullId = targetId,
                                                                st = Vec3(0.5f, 0.5f, 0f),
                                                            ),
                                                            faceIndex = faceIndex,
                                                            isHud = true,
                                                        )
                                                    },
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .testTag("world_hud_media_${option.localId}"),
                                                    variant = ThemedButtonVariant.TEXT,
                                                ) {
                                                    Text(stringResource(R.string.world_shared_media_chip_label))
                                                }
                                            }
                                            ThemedButton(
                                                onClick = {
                                                    performHaptic(HapticEffect.CHIP_TAP)
                                                    renderer.startEditingHud(option.localId)
                                                    visibleHudIds = renderer.visibleHudIds
                                                    displayedHud = renderer.displayedHudId
                                                    hudScalePercent = (renderer.hudScaleFactor * 100f).roundToInt()
                                                    hudEditLayoutMode = true
                                                    hudMenuOpen = false
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("world_hud_adjust_${option.localId}"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.world_hud_action_adjust))
                                            }
                                            ThemedButton(
                                                onClick = {
                                                    val result = host.session.detachWornObjectResult(
                                                        localId = option.localId,
                                                        attachmentPointName = option.pointName,
                                                    )
                                                    performHaptic(if (result.isSuccess) HapticEffect.CONFIRM else HapticEffect.REJECT)
                                                    if (result.isSuccess) {
                                                        hudMenuOpen = false
                                                    }
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("world_hud_detach_${option.localId}"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.world_hud_action_detach))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (isNarrowActionStack) {
                            // Stack bottom-end action chips into two compact rows on narrow phones (< 430dp).
                            val showSitChip = !isGroundSitting && !isFlying
                            val showHudChip = wornHuds.isNotEmpty()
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
                                if (wornHuds.isNotEmpty()) renderHudMenuChip()
                            }
                        }
                    }
                }

                // Persistent bottom-center HUD controls (single Stand button when seated, quick-touch toast, context sheet)
                // and responsive non-modal docked viewport host (bottom sheet on < 600dp phones, 340dp trailing side drawer on >= 600dp tablets).
                if (!zenMode && (isSeated || banner != null || pick != null || dockedViewportHostActive)) {
                    val estimatedMinClusterHeight = if (bottomSlots.autoHideWhenIdle && !movementPadRevealed) {
                        102.dp
                    } else if (movementControlStyle == MovementControlStyle.DPAD) {
                        208.dp
                    } else {
                        168.dp
                    }
                    val bottomCenterBandBottomPadding = computeBottomCenterBandBottomPadding(
                        hudBottomClearance = hudBottomClearance,
                        measuredMovementPadHeight = with(density) { movementPadHeightPx.toDp() },
                        measuredActionClusterHeight = with(density) { actionClusterHeightPx.toDp() },
                        isCompactPhone = isCompactPhone,
                        bottomClustersVisible = !imeVisible,
                        minClusterHeight = estimatedMinClusterHeight,
                    )
                    val dockedBottomSheetActive = dockedViewportHostActive && !dockedTrailingDrawerActive
                    val showBottomCenterBand = isSeated || banner != null || pick != null || dockedBottomSheetActive
                    val renderDockedViewportHost: @Composable () -> Unit = {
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
                                applyNavigationBarsPadding = false,
                                applyImePadding = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = effectiveDockMaxHeight)
                                    .navigationBarsPadding()
                                    .imePadding()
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
                                                .clickable(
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
                                                    subtitle = camModeLabel,
                                                    accentColor = cs.primary,
                                                    onClose = { camControlsExpanded = false },
                                                    playCloseSound = false,
                                                    closeTestTag = "world_cam_sheet_close",
                                                    closeContentDescription = stringResource(R.string.world_cam_sheet_close_cd),
                                                    showBody = !dockedPeekCollapsed,
                                                    headerActions = {
                                                        ThemedButton(
                                                            onClick = {
                                                                performHaptic(HapticEffect.CHIP_TAP)
                                                                renderer.cameraRig.resetToDefault(host.session.bodyYawRadians)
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
                                                        // Camera Mode selector
                                                        Text(
                                                            text = stringResource(R.string.world_cam_section_mode),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = cs.onSurfaceVariant,
                                                            modifier = Modifier.semantics { heading() },
                                                        )
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            ThemedChip(
                                                                selected = camMode == CameraMode.ORBIT,
                                                                onClick = {
                                                                    performHaptic(HapticEffect.CHIP_TAP)
                                                                    renderer.cameraRig.enterMovementFollow(host.session.bodyYawRadians)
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
                                                                    renderer.cameraRig.enterCameraOnlyOrbit()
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
                                                                    renderer.cameraRig.enterCameraOnlyPan()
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
                                                                    if (renderer.cameraRig.mode != CameraMode.MOUSELOOK) {
                                                                        renderer.cameraRig.yaw = CameraRig.wrapAngle(host.session.bodyYawRadians)
                                                                        renderer.cameraRig.toggleMouselook()
                                                                    }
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
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            for (preset in CameraSnapPreset.entries) {
                                                                ThemedChip(
                                                                    selected = false,
                                                                    onClick = {
                                                                        performHaptic(HapticEffect.CHIP_TAP)
                                                                        renderer.cameraRig.snapToPreset(preset, host.session.bodyYawRadians)
                                                                    },
                                                                    label = { Text(preset.label) },
                                                                    modifier = Modifier
                                                                        .defaultMinSize(minHeight = 48.dp)
                                                                        .testTag("world_cam_snap_${preset.name.lowercase()}"),
                                                                )
                                                            }
                                                        }
                                                        if (savedCameraBookmarks.isNotEmpty()) {
                                                            Row(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .horizontalScroll(rememberScrollState()),
                                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                                                    savedCustomSnap = captured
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
                                                            val customSnap = savedCustomSnap
                                                            ThemedButton(
                                                                enabled = customSnap != null,
                                                                onClick = {
                                                                    val angle = customSnap ?: return@ThemedButton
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
                                                                Icon(Icons.Filled.ZoomOut, contentDescription = "Zoom out")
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
                                                                Icon(Icons.Filled.ZoomIn, contentDescription = "Zoom in")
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

                                            activeTool == ActiveWorldTool.PHOTOTOOLS -> PhototoolsDrawer(
                                                host = host,
                                                cameraRig = renderer.cameraRig,
                                                capturing = capturingPhoto,
                                                captureStatus = captureStatus,
                                                selectedFormat = selectedSnapshotFormat,
                                                selectedResolution = selectedSnapshotResolution,
                                                onSelectFormat = { selectedSnapshotFormat = it },
                                                onSelectResolution = { selectedSnapshotResolution = it },
                                                onCapture2d = { trigger2dSnapshot() },
                                                onUploadSnapshotToSl = { triggerUploadSnapshotToSl() },
                                                onCapture360 = { trigger360Panorama() },
                                                onOpenEepEditor = {
                                                    if (canOpenEepEditor(rlvaEnabled, host.session.rlva.canSetEnvironment())) {
                                                        activeTool = ActiveWorldTool.EEP_EDITOR
                                                    }
                                                },
                                                onHideHud = {
                                                    activeTool = ActiveWorldTool.NONE
                                                    onToggleZen()
                                                },
                                                onCameraChanged = {},
                                                onClose = { activeTool = ActiveWorldTool.NONE },
                                                embeddedInSheet = true,
                                                collapsedOverride = dockedPeekCollapsed,
                                                onToggleCollapsedOverride = ::toggleDockedPeek,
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
                                                videoRecordingState = videoRecordingState,
                                                selectedVideoResolution = selectedVideoResolution,
                                                onSelectVideoResolution = { selectedVideoResolution = it },
                                                onStartVideoRecording = {
                                                    performHaptic(HapticEffect.CHIP_TAP)
                                                    val started = renderer.startVideoRecording(
                                                        resolution = selectedVideoResolution,
                                                        metadata = currentSnapshotMetadata(),
                                                    )
                                                    if (!started) {
                                                        performHaptic(HapticEffect.REJECT)
                                                    }
                                                },
                                                onStopVideoRecording = {
                                                    performHaptic(HapticEffect.CHIP_TAP)
                                                    renderer.stopVideoRecording(VideoStopReason.USER_STOPPED)
                                                },
                                                onShareVideoClip = { clip ->
                                                    performHaptic(HapticEffect.CHIP_TAP)
                                                    ViewportVideoMediaStore.launchVideoShareIntent(
                                                        context = ctx,
                                                        clip = clip,
                                                        chooserTitle = ctx.getString(R.string.phototools_video_share_chooser),
                                                    )
                                                },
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
                                                    embeddedInSheet = true,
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
                                ThemedButton(
                                    onClick = {
                                        performHaptic(HapticEffect.CONFIRM)
                                        host.session.standUp()
                                    },
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = cs.tertiaryContainer.copy(alpha = 0.94f),
                                        contentColor = cs.onTertiaryContainer,
                                    ),
                                    border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.7f)),
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 128.dp, minHeight = 48.dp)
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
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.surface.copy(alpha = 0.92f),
                                    contentColor = cs.onSurface,
                                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.75f)),
                                    modifier = Modifier.testTag("world_quick_touch_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = banner.second,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.linkpointPoliteStatus(),
                                        )
                                        ThemedButton(
                                            onClick = {
                                                quickTouchBanner = null
                                                openPick(banner.first)
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_quick_touch_open_sheet"),
                                            variant = ThemedButtonVariant.TEXT,
                                        ) { Text(stringResource(R.string.world_world_menu)) }
                                    }
                                }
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
                                    onDismiss = { selectedPick = null },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            if (dockedBottomSheetActive) {
                                renderDockedViewportHost()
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
                            renderDockedViewportHost()
                        }
                    }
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
                            onDismiss = { sharedMediaTarget = null },
                            isHud = target.isHud,
                        )
                    }
                    quickBuyTarget?.let { buyHit ->
                        val objectProperties by host.session.objectProperties.collectAsState()
                        val buyTargetId = buyHit.fullId ?: buyHit.obj.fullId
                        val buyProps = buyTargetId?.let { objectProperties[it] }
                            ?: host.session.objectPropertiesFor(buyHit.obj.localId, buyTargetId)
                        val buyDisplayName = buyProps?.name?.takeIf { it.isNotBlank() }
                            ?: buyTargetId?.let { host.session.knownName(it) }?.takeIf { it.isNotBlank() }
                            ?: "Object #${buyHit.obj.localId}"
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

                // Bottom Sheet Hub: Categorized World Tools & Utility Modal Sheets (never top-anchored)
                if (!zenMode && pick == null) {
                    if (!showSnapshotPreview && activeTool.presentationMode == WorldToolPresentationMode.MODAL_SHEET) {
                        val toolSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ThemedBottomSheet(
                            onDismissRequest = { activeTool = ActiveWorldTool.NONE },
                            sheetState = toolSheetState,
                            playTransitionSound = false,
                            modifier = Modifier.testTag(
                                if (activeTool == ActiveWorldTool.TOOLS_MENU) "world_tools_drawer" else "world_active_tool_sheet",
                            ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .imePadding()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .predictiveBackSheetPreview(
                                        progress = worldBackPreviewState.progress,
                                        reducedMotion = worldReducedMotion,
                                    ),
                            ) {
                                CompositionLocalProvider(LocalPanelHeaderFocusRequester provides activeDrawerFocusRequester) {
                                    when (activeTool) {
                                        ActiveWorldTool.TOOLS_MENU -> {
                                            val hasSafetyIntegrations = rlvaEnabled ||
                                                lovenseConfig.enabled ||
                                                mcpStatus is McpRuntimeStatus.Running ||
                                                mcpKillSwitchEngaged
                                            val statsVisible = showRenderStats || perfMonitorEnabled
                                            ThemedToolPanel(
                                                title = stringResource(R.string.world_tools_sheet_title),
                                                accentColor = cs.primary,
                                                onClose = { activeTool = ActiveWorldTool.NONE },
                                                closeTestTag = "world_tools_close_button",
                                                closeContentDescription = stringResource(R.string.world_tools_close_cd),
                                                scrollableBody = true,
                                                embeddedInSheet = true,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("world_tools_bottom_sheet_content"),
                                            ) {
                                                // Section 1: In-World Daily (3-column grid of 48dp rounded chips with icons)
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(
                                                        text = stringResource(R.string.world_tools_section_daily),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = cs.onSurfaceVariant,
                                                    )
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.world_tools_photo),
                                                            icon = Icons.Filled.CameraAlt,
                                                            selected = false,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.PHOTOTOOLS
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_phototools_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(
                                                                if (avatarPoseState.enabled) {
                                                                    R.string.world_tools_poser_on
                                                                } else {
                                                                    R.string.world_tools_poser
                                                                },
                                                            ),
                                                            icon = Icons.Filled.AccessibilityNew,
                                                            selected = avatarPoseState.enabled,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.POSER
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_poser_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(
                                                                if (miniMapState.visible) {
                                                                    R.string.world_tools_minimap_on
                                                                } else {
                                                                    R.string.world_tools_minimap
                                                                },
                                                            ),
                                                            icon = Icons.Filled.Map,
                                                            selected = miniMapState.visible,
                                                            onClick = {
                                                                val enable = !miniMapState.visible
                                                                host.setMiniMapVisible(enable)
                                                                if (enable) {
                                                                    selectedPick = null
                                                                    activeTool = ActiveWorldTool.NONE
                                                                }
                                                            },
                                                            modifier = Modifier.weight(1f).testTag("world_minimap_chip"),
                                                        )
                                                    }
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        WorldToolGridChip(
                                                            label = if (aoRuntime.enabled) "${stringResource(R.string.world_tools_ao)} · ${aoRuntime.detectedSlot.shortLabel}" else stringResource(R.string.world_tools_ao),
                                                            icon = Icons.AutoMirrored.Filled.DirectionsRun,
                                                            selected = aoRuntime.enabled,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.AO
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_ao_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.world_tools_quick_touch),
                                                            icon = Icons.Filled.TouchApp,
                                                            selected = quickTouch,
                                                            onClick = { host.setQuickTouchEnabled(!quickTouch) },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_quick_touch_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.world_tools_teleports),
                                                            icon = Icons.Filled.Explore,
                                                            selected = false,
                                                            onClick = {
                                                                host.openPlacesDrawer(PlacesTab.HISTORY)
                                                                openTool(ActiveWorldTool.PLACES)
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_teleports_chip"),
                                                        )
                                                    }
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.settings_outfits_appearance_body_shape),
                                                            icon = Icons.Filled.Tune,
                                                            selected = activeTool == ActiveWorldTool.BODY_SHAPE,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.BODY_SHAPE
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_body_shape_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(
                                                                if (statsVisible) {
                                                                    R.string.world_tools_stats_on
                                                                } else {
                                                                    R.string.world_tools_stats
                                                                },
                                                            ),
                                                            icon = Icons.Filled.Speed,
                                                            selected = statsVisible,
                                                            onClick = {
                                                                if (statsVisible) {
                                                                    host.setShowRenderStats(false)
                                                                    if (perfMonitorEnabled) host.setPerformanceMonitorEnabled(false)
                                                                } else {
                                                                    host.setShowRenderStats(true)
                                                                }
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .semantics {
                                                                    stateDescription = if (statsVisible) {
                                                                        "Filament and OpenGL ES render stats visible"
                                                                    } else {
                                                                        "Filament and OpenGL ES render stats hidden"
                                                                    }
                                                                }
                                                                .testTag("world_stats_toggle_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.world_tools_avatar_health),
                                                            icon = Icons.Filled.HealthAndSafety,
                                                            selected = activeTool == ActiveWorldTool.AVATAR_HEALTH,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.AVATAR_HEALTH
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_avatar_health_chip"),
                                                        )
                                                    }
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.settings_outfits_appearance_outfits),
                                                            icon = Icons.Filled.Checkroom,
                                                            selected = activeTool == ActiveWorldTool.OUTFITS,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.OUTFITS
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_outfits_chip"),
                                                        )
                                                        WorldToolGridChip(
                                                            label = stringResource(R.string.world_tools_quick_routines),
                                                            icon = Icons.Filled.AutoAwesome,
                                                            selected = false,
                                                            onClick = {
                                                                selectedPick = null
                                                                activeTool = ActiveWorldTool.QUICK_PREFS
                                                            },
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .testTag("world_quick_routines_chip"),
                                                        )
                                                        if (developerMode) {
                                                            WorldToolGridChip(
                                                                label = stringResource(R.string.world_world_diagnostics_inspect),
                                                                icon = Icons.Filled.CenterFocusWeak,
                                                                selected = diagnosticPickMode,
                                                                onClick = {
                                                                    diagnosticPickMode = !diagnosticPickMode
                                                                    activeTool = ActiveWorldTool.NONE
                                                                },
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .testTag("world_inspect_3d_button"),
                                                            )
                                                        }
                                                    }
                                                }

                                                // Section 2: Safety & Integrations (shown only when enabled/active; <= 2 taps from HUD)
                                                if (hasSafetyIntegrations) {
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        Text(
                                                            text = stringResource(R.string.world_tools_section_safety),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = cs.onSurfaceVariant,
                                                        )
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        ) {
                                                            if (rlvaEnabled) {
                                                                WorldToolSafetyPill(
                                                                    label = if (rlvaRestrictions.isEmpty()) {
                                                                        stringResource(R.string.world_tools_rlva)
                                                                    } else {
                                                                        stringResource(R.string.world_tools_rlva_count, rlvaRestrictions.size)
                                                                    },
                                                                    icon = Icons.Filled.Shield,
                                                                    isDestructive = false,
                                                                    onClick = {
                                                                        selectedPick = null
                                                                        activeTool = ActiveWorldTool.RLVA_AUDIT
                                                                    },
                                                                    modifier = Modifier.testTag("world_rlva_badge"),
                                                                )
                                                            }
                                                            if (lovenseConfig.enabled) {
                                                                WorldToolSafetyPill(
                                                                    label = stringResource(
                                                                        if (lovenseStatus.panicStopped) {
                                                                            R.string.world_tools_lovense_paused
                                                                        } else {
                                                                            R.string.world_tools_lovense
                                                                        },
                                                                    ),
                                                                    icon = Icons.Filled.Vibration,
                                                                    isDestructive = false,
                                                                    onClick = {
                                                                        selectedPick = null
                                                                        activeTool = ActiveWorldTool.LOVENSE_CONTROL
                                                                    },
                                                                    modifier = Modifier.testTag("world_lovense_badge"),
                                                                )
                                                                WorldToolSafetyPill(
                                                                    label = stringResource(R.string.world_tools_panic_stop),
                                                                    icon = Icons.Filled.StopCircle,
                                                                    isDestructive = true,
                                                                    onClick = { host.panicStopLovense() },
                                                                    modifier = Modifier.testTag("world_lovense_panic_stop_chip"),
                                                                )
                                                            }
                                                            if (mcpStatus is McpRuntimeStatus.Running || mcpKillSwitchEngaged) {
                                                                WorldToolSafetyPill(
                                                                    label = stringResource(R.string.world_tools_kill_switch),
                                                                    icon = Icons.Filled.PowerSettingsNew,
                                                                    isDestructive = true,
                                                                    onClick = {
                                                                        host.triggerMcpKillSwitch("World Tools")
                                                                        activeTool = ActiveWorldTool.NONE
                                                                    },
                                                                    modifier = Modifier.testTag("world_mcp_kill_switch_chip"),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }

                                                // Section 3: Open in More (canonical deep links with 1-tap Return to World)
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(
                                                        text = stringResource(R.string.world_tools_section_more),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = cs.onSurfaceVariant,
                                                    )
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .horizontalScroll(rememberScrollState()),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        WorldToolMoreLinkPill(
                                                            label = stringResource(R.string.world_tools_more_gestures),
                                                            onClick = {
                                                                activeTool = ActiveWorldTool.NONE
                                                                onOpenMoreDestination("GESTURES")
                                                            },
                                                            modifier = Modifier.testTag("world_gestures_chip"),
                                                        )
                                                        WorldToolMoreLinkPill(
                                                            label = stringResource(R.string.world_tools_more_area_search),
                                                            onClick = {
                                                                activeTool = ActiveWorldTool.NONE
                                                                if (isSplitCockpitDocked && onOpenDockedPane != null) {
                                                                    onOpenDockedPane(SplitCockpitPane.OBJECTS)
                                                                } else {
                                                                    onOpenMoreDestination("AREA_SEARCH")
                                                                }
                                                            },
                                                            modifier = Modifier.testTag("world_area_search_chip"),
                                                        )
                                                        WorldToolMoreLinkPill(
                                                            label = stringResource(R.string.world_tools_more_asset_blacklist),
                                                            onClick = {
                                                                activeTool = ActiveWorldTool.NONE
                                                                onOpenMoreDestination("ASSET_BLACKLIST")
                                                            },
                                                            modifier = Modifier.testTag("world_asset_blacklist_chip"),
                                                        )
                                                        WorldToolMoreLinkPill(
                                                            label = stringResource(R.string.world_tools_more_mcp_agent),
                                                            onClick = {
                                                                activeTool = ActiveWorldTool.NONE
                                                                onOpenMoreDestination("MCP_AGENT")
                                                            },
                                                            modifier = Modifier.testTag("world_mcp_agent_chip"),
                                                        )
                                                        WorldToolMoreLinkPill(
                                                            label = stringResource(R.string.world_tools_more_diagnostics),
                                                            onClick = {
                                                                activeTool = ActiveWorldTool.NONE
                                                                scope.launch {
                                                                    surfaceViewRef?.let {
                                                                        SnapshotCapture.captureBugReportSnapshot(it)
                                                                            ?.let(host::updateCachedViewportSnapshot)
                                                                    }
                                                                }
                                                                onOpenMoreDestination("DIAGNOSTICS")
                                                            },
                                                            modifier = Modifier.testTag("world_diagnostics_more_chip"),
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.height(8.dp))
                                            }
                                        }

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
                                            modifier = Modifier.fillMaxWidth(),
                                        )

                                        else -> Unit
                                    }
                                }
                            }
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
                            VoiceLiveCaptionOverlay(
                                host = host,
                                modifier = Modifier.alpha(if (hudEditLayoutMode) 0.45f else 1f),
                            )
                        }
                        if (chatBarVisible && activeTool.presentationMode != WorldToolPresentationMode.DOCKED_VIEWPORT && !camControlsExpanded) {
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
                onHideHudBeforeCaptureChange = { hideHudBeforeSnapshotCapture = it },
                onRetake = { retakeSnapshotPreview() },
                onDismiss = {
                    showSnapshotPreview = false
                    snapshotPreviewBitmap = null
                    snapshotPreviewIs360 = false
                },
                is360Panorama = snapshotPreviewIs360,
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
                    .background(cs.surfaceContainerHigh, CircleShape)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.6f), CircleShape),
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
) {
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
                val jellySuffix = if (stats.jellyDolls > 0) " · ${stats.jellyDolls} JellyDolls" else ""
                val attachSuffix = if (stats.attachments > 0) " · ${stats.attachments} att" else ""
                val gpuSuffix = if (stats.gpuSkinned > 0) " · ${stats.gpuSkinned} GPU-skin" else ""
                val particlesLabel = "${stats.particles} Particles"
                val shadowSuffix = if (stats.sunShadowsActive) " · Shadows" else ""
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
) {
    val preloadTelemetry by preloadTelemetryFlow.collectAsState()
    WorldPerformanceMonitorOverlay(
        stats = stats,
        vramBudgetMb = vramBudgetMb,
        preloadTelemetry = preloadTelemetry,
        diagnosticHudEnabled = diagnosticHudEnabled,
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
    val agentPos by host.session.agentPosition.collectAsState()
    val selfPosVec = agentPos ?: Vec3(128f, 128f, 25f)
    val cameraYawRad by cameraYawFlow.collectAsState()
    val region by host.session.region.collectAsState()
    val mapServerUrl by host.session.mapServerUrl.collectAsState()
    val friends by host.session.friends.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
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
    val trackedAvatarId = miniMapState.trackedAvatarId
    val trackedAvatar = remember(nearbyAvatars, trackedAvatarId) {
        trackedAvatarId?.let { id -> nearbyAvatars.firstOrNull { it.id == id } }
    }
    LaunchedEffect(trackedAvatarId, trackedAvatar?.x, trackedAvatar?.y, trackedAvatar?.z, rlvaCanShowNames) {
        val av = trackedAvatar ?: return@LaunchedEffect
        val label = if (!rlvaCanShowNames) {
            MinimapAccessibility.MASKED_RESIDENT_NAME
        } else {
            av.name?.takeIf { it.isNotBlank() } ?: "Resident"
        }
        host.syncTrackedMiniMapAvatarBeacon(
            avatarId = av.id,
            displayLabel = label,
            position = Vec3(av.x.toFloat(), av.y.toFloat(), av.z.toFloat()),
        )
    }
    WorldMinimapOverlay(
        state = miniMapState,
        selfPos = selfPosVec,
        selfId = host.session.selfId,
        cameraYawRad = cameraYawRad,
        nearbyAvatars = nearbyAvatars,
        rlvaCanShowMinimap = rlvaCanShowMinimap,
        rlvaCanShowLocation = rlvaCanShowLocation,
        rlvaCanShowNames = rlvaCanShowNames,
        region = region,
        mapServerUrl = mapServerUrl,
        terrainTileBitmapFlow = host.terrainTileBitmap,
        friendIds = friendIds,
        mutedIds = mutedIds,
        chatRanges = chatRanges,
        parcelOverlay = parcelOverlay,
        sceneObjects = sceneObjects,
        onTapWalk = { x, y ->
            if (host.session.state.value == ConnectionState.CONNECTED) {
                host.startWalkToWaypoint(x, y, z = null, label = "Mini-Map")
            }
        },
        onLongPressTeleport = { x, y ->
            if (host.session.state.value == ConnectionState.CONNECTED) {
                host.session.teleportLocal(x, y, selfPosVec.z)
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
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
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
private fun ContextualFireButton(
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
            .size(64.dp)
            .testTag("world_fire_button"),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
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
                overflow = TextOverflow.Clip,
            )
        }
    }
}

internal fun resolveSitTargetId(hit: PickHit?): java.util.UUID? {
    if (hit == null || hit.isAvatar) return null
    return hit.fullId ?: hit.obj.fullId
}

internal data class QuickTouchOutcome(
    val bannerMessage: String?,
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
    maxTouchDistanceMeters: Float?,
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
        val maxTouch = if (rlvaEnabled) maxTouchDistanceMeters else null
        if (maxTouch != null && hit.distance > maxTouch + 1e-3f) {
            return QuickTouchOutcome(
                bannerMessage = "Too far to touch (RLVa limit: %.1f m)".format(maxTouch),
                performHaptic = false,
            )
        }
        val touched = onTouch()
        val disconnected = disconnectedBannerProvider()
        if (disconnected != null) {
            return QuickTouchOutcome(bannerMessage = disconnected, performHaptic = false)
        }
        val message = if (touched) {
            "Touched $label · Face ${hit.faceIndex}"
        } else {
            "Touch blocked by RLVa"
        }
        return QuickTouchOutcome(bannerMessage = message, performHaptic = true)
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
                val message = when {
                    sat -> "Sitting on $label"
                    rlvaEnabled && !canSit -> "Sit blocked by RLVa"
                    rlvaEnabled && isSeated && !canUnsit -> "Stand blocked by RLVa"
                    else -> "Unable to sit on $label"
                }
                QuickTouchOutcome(bannerMessage = message, performHaptic = true)
            } else {
                dispatchTouch()
            }
        }

        ClickAction.PAY -> {
            if (targetId == null) {
                QuickTouchOutcome(bannerMessage = "Unable to pay $label", performHaptic = false)
            } else {
                onPay(targetId)
                QuickTouchOutcome(bannerMessage = null, performHaptic = true)
            }
        }

        ClickAction.BUY -> {
            if (targetId == null) {
                QuickTouchOutcome(bannerMessage = "Unable to buy $label", performHaptic = false)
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
            val message = onPlayMedia()
            QuickTouchOutcome(bannerMessage = message, performHaptic = true)
        }

        ClickAction.OPEN_MEDIA -> {
            val message = onOpenMedia()
            QuickTouchOutcome(bannerMessage = message, performHaptic = true)
        }

        ClickAction.ZOOM -> {
            onZoom()
            QuickTouchOutcome(bannerMessage = "Focused on $label", performHaptic = true)
        }

        ClickAction.TOUCH -> dispatchTouch()

        else -> dispatchTouch()
    }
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
        targetName != null -> stringResource(R.string.world_cam_reset_pill_following, targetName)
        else -> stringResource(R.string.world_cam_reset_pill_orbit)
    }
    val stateDesc = when {
        camMode == CameraMode.FREE_PAN -> stringResource(R.string.world_cam_state_pan)
        targetName != null -> stringResource(R.string.world_cam_state_following, targetName)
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
