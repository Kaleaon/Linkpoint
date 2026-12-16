package app.linkpoint.viewer.world

import androidx.annotation.StringRes
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.R
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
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

/**
 * Selectable 3D rendering backend for Linkpoint's World viewport.
 */
enum class RenderEngineBackend(
    val key: String,
    @param:StringRes val displayNameRes: Int,
    val shortLabel: String,
    @param:StringRes val subtitleRes: Int,
) {
    FILAMENT(
        key = "filament",
        displayNameRes = R.string.render_engine_filament_name,
        shortLabel = "Filament",
        subtitleRes = R.string.render_engine_filament_subtitle,
    ),
    OPENGL_ES(
        key = "opengl_es",
        displayNameRes = R.string.render_engine_gles_name,
        shortLabel = "OpenGL ES",
        subtitleRes = R.string.render_engine_gles_subtitle,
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
) {
    AUTO(
        key = "auto",
        displayNameRes = R.string.filament_api_auto_name,
        shortLabel = "Auto",
        subtitleRes = R.string.filament_api_auto_subtitle,
    ),
    VULKAN(
        key = "vulkan",
        displayNameRes = R.string.filament_api_vulkan_name,
        shortLabel = "Vulkan",
        subtitleRes = R.string.filament_api_vulkan_subtitle,
    ),
    OPENGL_ES(
        key = "opengl_es",
        displayNameRes = R.string.filament_api_opengl_es_name,
        shortLabel = "OpenGL ES",
        subtitleRes = R.string.filament_api_opengl_es_subtitle,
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
) {
    VULKAN(
        label = "Vulkan",
        engineLabel = "Filament (Vulkan)",
    ),
    OPENGL_ES(
        label = "OpenGL ES",
        engineLabel = "Filament (OpenGL ES)",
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
    val latestWeatherFrame: WeatherFrame

    var activeBeacon: WorldBeacon?
    var cubemapPoseOverride: CameraPose?
    var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)?
    var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)?
    var onWorldPick: ((PickHit) -> Unit)?
    var doubleTapLandEnabled: Boolean
        get() = false
        set(_) {}
    var onWorldDoubleTap: ((Vec3) -> Unit)?
        get() = null
        set(_) {}
    var onWorldSecondaryPick: ((PickHit) -> Unit)?
        get() = null
        set(_) {}
    var onHudMediaPick: ((PickHit) -> Unit)?
    var onHudClickAction: ((PickHit, Int) -> Unit)?
    var diagnosticPickMode: Boolean
    var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)?
    var renderDebugFilter: RenderDebugFilter
    var selectedLocalIds: Set<Long>
        get() = emptySet()
        set(_) {}
    var showHoverTextLabels: Boolean
    var showAvatarNameplateLabels: Boolean
    var allowAvatarNameplateLabels: Boolean
    val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>>
    val hoveredWorldTarget: StateFlow<ViewportHoverTarget?>
        get() = DefaultEmptyHoverTargetState

    val stats: WorldStats
    val supportsViewportVideoRecording: Boolean
        get() = false
    val videoRecordingState: StateFlow<VideoRecordingSnapshot>
        get() = DefaultUnavailableVideoRecordingState

    fun startVideoRecording(
        resolution: VideoResolution,
        metadata: SnapshotMetadata? = null,
    ): Boolean = false

    fun stopVideoRecording(reason: VideoStopReason = VideoStopReason.USER_STOPPED) = Unit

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
    fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport?
    fun resetAvatarSkeleton(ownAvatarId: UUID? = null)

    fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter)
    fun resetRenderDebugFilter(preserveMouselookPref: Boolean = true)

    fun selectHud(id: Long?)
    fun setHudVisible(id: Long, visible: Boolean)
    fun toggleHudVisibility(id: Long)
    fun showAllHuds()
    fun hideAllHuds()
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
    fun pickDiagnosticCenter(): Boolean
    fun captureSceneDiagnostics(
        includeMeshIntegrityCheck: Boolean = true,
        includeAllRegionObjects: Boolean = false,
    ): SceneDiagnosticsSnapshot

    fun attach(sv: WorldSurfaceView)
    fun start()
    fun stop()
    fun trimMemory(aggressive: Boolean)
    override fun trimMemory(tier: MemoryTrimTier) = trimMemory(tier.isAggressive)
    fun invalidateGpuCaches(flushTextures: Boolean = true, flushGeometry: Boolean = true)
    fun destroy()
}
