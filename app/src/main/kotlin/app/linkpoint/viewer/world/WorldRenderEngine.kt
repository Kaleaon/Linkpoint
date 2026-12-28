package app.linkpoint.viewer.world

import androidx.annotation.StringRes
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.parcel.BanLineMode
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.LiveFacialOverride
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.R
import app.linkpoint.viewer.world.shared.GizmoHandleId
import app.linkpoint.viewer.world.shared.ProjectedGizmoState
import app.linkpoint.viewer.world.shared.ProjectedScriptErrorBadge
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ViewportGizmoCallbacks
import app.linkpoint.viewer.world.shared.ViewportGizmoConfig
import com.google.android.filament.Engine
import com.google.android.filament.filamat.MaterialBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

private val DefaultUnavailableVideoRecordingState: StateFlow<VideoRecordingSnapshot> =
    MutableStateFlow(VideoRecordingSnapshot()).asStateFlow()

private val DefaultEmptyHoverTargetState: StateFlow<ViewportHoverTarget?> =
    MutableStateFlow<ViewportHoverTarget?>(null).asStateFlow()

private val DefaultEmptyScriptErrorBadgesState: StateFlow<List<ProjectedScriptErrorBadge>> =
    MutableStateFlow<List<ProjectedScriptErrorBadge>>(emptyList()).asStateFlow()

private val DefaultInactiveGizmoState: StateFlow<ProjectedGizmoState> =
    MutableStateFlow(ProjectedGizmoState.INACTIVE).asStateFlow()

private val DefaultStudioLightThermalCapState: StateFlow<Boolean> =
    MutableStateFlow(false).asStateFlow()

private val DefaultLiveDofFocusDistanceState: StateFlow<Float> =
    MutableStateFlow(CinematicLookSettings.DEFAULT.dofFocusDistanceMeters).asStateFlow()

/**
 * Selectable 3D rendering backend for Linkpoint's World viewport.
 */
enum class RenderEngineBackend(
    val key: String,
    @param:StringRes val displayNameRes: Int,
    val shortLabel: String,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val shortLabelRes: Int,
) {
    FILAMENT(
        key = "filament",
        displayNameRes = R.string.render_engine_filament_name,
        shortLabel = "Filament",
        subtitleRes = R.string.render_engine_filament_subtitle,
        shortLabelRes = R.string.enum_render_engine_backend_filament_short_label,
    ),
    OPENGL_ES(
        key = "opengl_es",
        displayNameRes = R.string.render_engine_gles_name,
        shortLabel = "OpenGL ES",
        subtitleRes = R.string.render_engine_gles_subtitle,
        shortLabelRes = R.string.enum_render_engine_backend_opengl_es_short_label,
    ),
    ;

    companion object {
        val DEFAULT: RenderEngineBackend = FILAMENT

        fun byKey(key: String?): RenderEngineBackend = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * User-selectable graphics API preference for Filament's [WorldRenderer].
 */
enum class FilamentGraphicsApi(
    val key: String,
    @param:StringRes val displayNameRes: Int,
    val shortLabel: String,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val shortLabelRes: Int,
) {
    AUTO(
        key = "auto",
        displayNameRes = R.string.filament_api_auto_name,
        shortLabel = "Auto",
        subtitleRes = R.string.filament_api_auto_subtitle,
        shortLabelRes = R.string.enum_filament_graphics_api_auto_short_label,
    ),
    VULKAN(
        key = "vulkan",
        displayNameRes = R.string.filament_api_vulkan_name,
        shortLabel = "Vulkan",
        subtitleRes = R.string.filament_api_vulkan_subtitle,
        shortLabelRes = R.string.enum_filament_graphics_api_vulkan_short_label,
    ),
    OPENGL_ES(
        key = "opengl_es",
        displayNameRes = R.string.filament_api_opengl_es_name,
        shortLabel = "OpenGL ES",
        subtitleRes = R.string.filament_api_opengl_es_subtitle,
        shortLabelRes = R.string.enum_filament_graphics_api_opengl_es_short_label,
    ),
    ;

    companion object {
        val DEFAULT: FilamentGraphicsApi = AUTO

        fun byKey(key: String?): FilamentGraphicsApi = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Resolved native Filament graphics backend API active in [WorldRenderer].
 */
enum class FilamentBackendApi(
    val label: String,
    val engineLabel: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val engineLabelRes: Int,
) {
    VULKAN(
        label = "Vulkan",
        engineLabel = "Filament (Vulkan)",
        labelRes = R.string.enum_filament_backend_api_vulkan,
        engineLabelRes = R.string.enum_filament_backend_api_vulkan_engine_label,
    ),
    OPENGL_ES(
        label = "OpenGL ES",
        engineLabel = "Filament (OpenGL ES)",
        labelRes = R.string.enum_filament_backend_api_opengl_es,
        engineLabelRes = R.string.enum_filament_backend_api_opengl_es_engine_label,
    ),
    ;

    fun toEngineBackend(): Engine.Backend = when (this) {
        VULKAN -> Engine.Backend.VULKAN
        OPENGL_ES -> Engine.Backend.OPENGL
    }

    fun toMaterialTargetApi(): MaterialBuilder.TargetApi = when (this) {
        VULKAN -> MaterialBuilder.TargetApi.VULKAN
        OPENGL_ES -> MaterialBuilder.TargetApi.OPENGL
    }
}

/**
 * Shared contract implemented by both Linkpoint's Filament renderer ([WorldRenderer])
 * and the Lumiya-inspired OpenGL ES 3.0/2.0 renderer (`GlesWorldRenderer`).
 */
interface WorldRenderEngine : RenderMemoryTrimmable {
    val backend: RenderEngineBackend
    val cameraRig: CameraRig
    var yaw: Float
    var pitch: Float
    var distance: Float
    var fovDegrees: Float

    var dynamicSkyIbl: Boolean
    var shadowDetail: Int
    var shadowResolutionScale: Float
    var glowOn: Boolean
    var antiAliasingMode: AntiAliasingMode
    var ssaoQuality: SsaoQuality
    var ssrEnabled: Boolean

    /**
     * Whether glTF 2.0 PBR prim/mesh materials and PBR terrain layers are active.
     * When false, renderers fall back cleanly to standard non-PBR legacy diffuse rendering.
     */
    var pbrMaterialsEnabled: Boolean
        get() = true
        set(_) {}

    /** Interior bounce-light level 0..2 (core/scene/InteriorLight.kt). */
    var bounceLightLevel: Int

    /** Adaptive exposure + filmic tonemap (core/scene/InteriorLight.kt). */
    var adaptiveExposureEnabled: Boolean
    var gpuSkinningEnabled: Boolean
    var stereoPreviewEnabled: Boolean
    var stereoHeadTrackingPaused: Boolean
    var drawDistanceMeters: Float
    var maxDrawnObjects: Int
    var lodFactor: Float
    var dynamicResolutionEnabled: Boolean
    var batterySaverEnabled: Boolean
    var pictureInPictureMode: Boolean
    var vsyncMode: VSyncMode
    var frameRateCap: FrameRateCap
    var hapticsEnabled: Boolean
    var predictiveTexturePreloadingEnabled: Boolean
    var backgroundWarmupEnabled: Boolean
    var auroraSettings: AuroraRenderSettings
    var weatherSettings: WeatherSettings
    var cinematicLook: CinematicLookSettings
    var avatarPoseState: AvatarPoseState

    /** Ephemeral live camera facial overrides for the local avatar (isolated from [avatarPoseState]). */
    var selfLiveFaceOverrides: LiveFacialOverride

    /** Ephemeral per-avatar voice lip-sync overrides keyed by resident UUID. */
    var voiceLipSyncOverrides: Map<UUID, LiveFacialOverride>

    val latestWeatherFrame: WeatherFrame

    /**
     * When true, holds local world simulation clocks (`elapsedSeconds`, `envTimeSeconds`)
     * constant and pauses avatar animations, Animesh, flexi prims, texture animations,
     * water surfaces, weather, and particles while keeping camera controls, EEP lighting,
     * and post-processing interactive.
     */
    var freezeFrameEnabled: Boolean

    var activeBeacon: WorldBeacon?
    var cubemapPoseOverride: CameraPose?

    /**
     * Suspend until at least one post-sync frame has finished rendering for the active
     * [cubemapPoseOverride], or return `false` if [timeoutMs] elapses or the renderer stops.
     */
    suspend fun awaitCubemapFaceReady(
        timeoutMs: Long = app.linkpoint.viewer.world.shared.CubemapCaptureCoordinator.DEFAULT_FACE_READY_TIMEOUT_MS,
    ): Boolean
    var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)?
    var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)?
    var onWorldPick: ((PickHit) -> Unit)?
    var onStylusContextMenu: ((PickHit) -> Unit)?
        get() = null
        set(_) {}
    var doubleTapLandEnabled: Boolean
        get() = false
        set(_) {}
    var sharedMediaEnabled: Boolean
    var onWorldDoubleTap: ((Vec3) -> Unit)?
        get() = null
        set(_) {}
    var onWorldSecondaryPick: ((PickHit) -> Unit)?
        get() = null
        set(_) {}
    var onHudMediaPick: ((PickHit) -> Unit)?
        get() = null
        set(_) {}
    var onHudClickAction: ((PickHit, Int) -> Unit)?
        get() = null
        set(_) {}
    var diagnosticPickMode: Boolean
    var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)?
    var renderDebugFilter: RenderDebugFilter
    var selectedLocalIds: Set<Long>
        get() = emptySet()
        set(_) {}
    var showHoverTextLabels: Boolean
    var showAvatarNameplateLabels: Boolean
    var allowAvatarNameplateLabels: Boolean
    var showPropertyLines: Boolean
        get() = false
        set(_) {}
    var showLandOwners: Boolean
        get() = false
        set(_) {}
    var banLineMode: BanLineMode
        get() = BanLineMode.HIDE
        set(_) {}
    val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>>
    val projectedScriptErrorBadges: StateFlow<List<ProjectedScriptErrorBadge>>
        get() = DefaultEmptyScriptErrorBadgesState
    val projectedGizmoState: StateFlow<ProjectedGizmoState>
        get() = DefaultInactiveGizmoState
    val hoveredWorldTarget: StateFlow<ViewportHoverTarget?>
        get() = DefaultEmptyHoverTargetState

    fun configureGizmo(config: ViewportGizmoConfig) = Unit

    fun setGizmoCallbacks(callbacks: ViewportGizmoCallbacks?) = Unit

    fun onGizmoStylusHover(action: Int, xPx: Float, yPx: Float): GizmoHandleId? = null

    /**
     * True exactly while the renderer is reducing the client-only studio
     * light's effective intensity below the requested value for thermal
     * protection. Renderers without a studio light report false.
     */
    val studioLightThermalCapActive: StateFlow<Boolean>
        get() = DefaultStudioLightThermalCapState

    /**
     * Live resolved Depth of Field focus distance in meters (tracking the active camera target in
     * [app.linkpoint.core.scene.DofFocusMode.AUTO] or the locked/manual distance otherwise).
     */
    val liveDofFocusDistanceMeters: StateFlow<Float>
        get() = DefaultLiveDofFocusDistanceState

    val stats: WorldStats
    val isDisplayP3OutputActive: Boolean
        get() = false

    fun isHdrSnapshotEligible(batterySaverActive: Boolean = batterySaverEnabled): Boolean = false

    suspend fun captureHdrLinearFrame(
        maxEdgePx: Int = 2048,
        timeoutMs: Long = 3_000L,
    ): HdrLinearFrame? = null

    val supportsViewportVideoRecording: Boolean
        get() = false
    val videoRecordingState: StateFlow<VideoRecordingSnapshot>
        get() = DefaultUnavailableVideoRecordingState

    fun startVideoRecording(
        resolution: VideoResolution,
        metadata: SnapshotMetadata? = null,
        audioMode: VideoAudioMode = VideoAudioMode.WORLD_AUDIO,
    ): Boolean = false

    fun stopVideoRecording(reason: VideoStopReason = VideoStopReason.USER_STOPPED) = Unit

    fun armReplayBuffer(
        resolution: VideoResolution,
        windowSeconds: Int = app.linkpoint.core.scene.VideoRecordingPolicy.DEFAULT_REPLAY_WINDOW_SECONDS,
        audioMode: VideoAudioMode = VideoAudioMode.WORLD_AUDIO,
    ): Boolean = false

    fun disarmReplayBuffer(reason: VideoStopReason = VideoStopReason.USER_STOPPED) = Unit

    fun saveReplayClip(metadata: SnapshotMetadata? = null): Boolean = false

    suspend fun extractTrailingReplayMp4(
        trailingDurationMs: Long = ViewportVideoRecorder.DEFAULT_MOTION_PHOTO_DURATION_MS,
    ): ReplayMicroVideoClip? = null

    val wornHuds: List<HudOption>
    val visibleHudIds: List<Long>
    val displayedHudId: Long?
    var hudEditLayoutMode: Boolean
    val hudScaleFactor: Float
    val hudOffsetX: Float
    val hudOffsetY: Float

    fun setVramBudgetMb(mb: Int)
    fun updateDeviceTier(tier: app.linkpoint.core.DeviceTier) = Unit
    override fun applyDeviceTier(tier: app.linkpoint.core.DeviceTier) = updateDeviceTier(tier)
    fun setAvatarComplexitySettings(maxArc: Int, overrides: Map<UUID, AvatarRenderOverride>)
    fun setAssetBlacklist(snapshot: AssetBlacklistSnapshot)
    fun setGriefGuard(coordinator: app.linkpoint.core.scene.GriefGuardCoordinator?) = Unit
    fun setGriefPanicShieldActive(active: Boolean) = Unit
    fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport?
    var onSelfComplexityUpdated: ((AvatarComplexityReport?) -> Unit)?
    fun selfComplexityReport(): AvatarComplexityReport?
    fun resetAvatarSkeleton(ownAvatarId: UUID? = null)

    fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter)
    fun resetRenderDebugFilter(preserveMouselookPref: Boolean = true)

    fun selectHud(id: Long?)
    fun setHudVisible(id: Long, visible: Boolean)
    fun toggleHudVisibility(id: Long)
    fun bringHudToFront(id: Long): Boolean = false
    fun showAllHuds()
    fun hideAllHuds()
    fun onRlvaRestrictionsChanged() = Unit
    fun suppressAllHudsTemporarily(): MultiHudState.HudVisibilitySnapshot = MultiHudState.HudVisibilitySnapshot(emptyList(), null)
    fun restoreTemporaryHudSuppression(snapshot: MultiHudState.HudVisibilitySnapshot) = Unit
    fun startEditingHud(id: Long)
    fun hudTransformFor(id: Long): HudLayoutTransform
    fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform>
    fun adjustHudScale(delta: Float)
    fun nudgeHudOffset(deltaX: Float, deltaY: Float)
    fun nudgeCameraPitch(deltaRadians: Float)
    fun activateFocusedHudPrim(): Boolean
    fun resetHudLayout()
    fun setGlobalHudLayout(
        globalScale: Float,
        paddingH: Float,
        paddingTop: Float,
        paddingBottom: Float,
    ) = Unit
    fun restoreHudLayout(
        displayedHudId: Long?,
        scaleFactor: Float,
        offsetX: Float,
        offsetY: Float,
        visibleHudIds: List<Long> = listOfNotNull(displayedHudId),
        layouts: Map<Long, HudLayoutTransform> = emptyMap(),
        knownWornHudIds: List<Long> = emptyList(),
    )

    fun currentEyePosition(): Vec3
    fun pickCenter(): PickHit?
    fun pickAtScreen(xPx: Float, yPx: Float): PickHit? = null
    fun pickTerrainAtScreen(xPx: Float, yPx: Float): Vec3? = null
    fun pickHudLabelAtScreen(xPx: Float, yPx: Float): String? = null
    fun requestStylusContextPick(xPx: Float, yPx: Float): Boolean = false
    fun pickDiagnosticCenter(): Boolean
    fun captureSceneDiagnostics(
        includeMeshIntegrityCheck: Boolean = true,
        includeAllRegionObjects: Boolean = false,
    ): SceneDiagnosticsSnapshot

    fun attach(sv: WorldSurfaceView)

    /** True when this renderer supports presenting onto a secondary Android `Presentation` display. */
    val supportsExternalPresentationDisplay: Boolean
        get() = false

    /** True when this renderer supports transparent SwapChain + BlendMode.TRANSLUCENT camera passthrough. */
    val supportsCameraPassthrough: Boolean
        get() = false

    /** Callback invoked on viewport tap-to-recenter while Camera Passthrough mode is active. */
    var onCameraPassthroughRecenter: (() -> Unit)?
        get() = null
        set(_) {}

    /**
     * When true and an external presentation surface is attached and ready, skip redundant primary
     * 3D viewport rendering while the primary screen hosts the Touch Cockpit.
     */
    var externalDisplayOnlyMode: Boolean
        get() = false
        set(_) {}

    /**
     * Controls whether worn 3D Second Life HUD prims are composited on the external presentation
     * display (false = clean HUD-free theater output, true = HUD-visible demo projection).
     */
    var showWornHudsOnExternalDisplay: Boolean
        get() = false
        set(_) {}

    /** Attach a secondary `SurfaceView` hosted inside an `android.app.Presentation` window. */
    fun attachExternalDisplay(
        surfaceView: android.view.SurfaceView,
        display: android.view.Display? = null,
        onSurfaceReadyChanged: ((ready: Boolean, widthPx: Int, heightPx: Int) -> Unit)? = null,
    ) = Unit

    /** Detach the secondary external `Presentation` surface and tear down its SwapChain cleanly. */
    fun detachExternalDisplay() = Unit

    fun start()
    fun stop()
    fun trimMemory(aggressive: Boolean)
    override fun trimMemory(tier: MemoryTrimTier) = trimMemory(tier.isAggressive)
    fun invalidateGpuCaches(
        flushTextures: Boolean = true,
        flushGeometry: Boolean = true,
        flushMedia: Boolean = false,
    )

    /** Schedule GPU eviction of specific texture UUIDs on the owning render/GL thread. */
    fun evictTextures(ids: Collection<UUID>) = Unit

    /** Schedule GPU eviction of all synthetic Local Texture UUIDs on the owning render/GL thread. */
    fun evictLocalTextures() = Unit
    fun destroy()
}
