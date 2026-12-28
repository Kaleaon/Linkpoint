package app.linkpoint.viewer.world

import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.linkpoint.viewer.MemoryTrimTier

/**
 * Snapshot of graphics quality, power, V-Sync, and backend preferences forwarded from
 * [app.linkpoint.viewer.ViewerHost] to Linkpoint Worlds planet renderers.
 */
data class PlanetRenderSettings(
    val drawDistanceMeters: Float = GraphicsPreset.RECOMMENDED.drawDistanceMeters,
    val maxDrawnObjects: Int = GraphicsPreset.RECOMMENDED.maxDrawnObjects,
    val lodFactor: Float = GraphicsPreset.RECOMMENDED.lodFactor,
    val dynamicResolutionEnabled: Boolean = GraphicsPreset.RECOMMENDED.dynamicResolutionEnabled,
    val antiAliasingMode: AntiAliasingMode = GraphicsPreset.RECOMMENDED.antiAliasingMode,
    val batterySaverEnabled: Boolean = false,
    val vsyncMode: VSyncMode = VSyncMode.DEFAULT,
    val frameRateCap: FrameRateCap = FrameRateCap.DEFAULT,
    val renderEngineBackend: RenderEngineBackend = RenderEngineBackend.DEFAULT,
    val filamentGraphicsApi: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
) {
    companion object {
        val DEFAULT: PlanetRenderSettings = PlanetRenderSettings()

        fun fromPreset(
            preset: GraphicsPreset,
            batterySaverEnabled: Boolean = false,
            vsyncMode: VSyncMode = VSyncMode.DEFAULT,
            frameRateCap: FrameRateCap = FrameRateCap.DEFAULT,
            renderEngineBackend: RenderEngineBackend = RenderEngineBackend.DEFAULT,
            filamentGraphicsApi: FilamentGraphicsApi = FilamentGraphicsApi.DEFAULT,
        ): PlanetRenderSettings = PlanetRenderSettings(
            drawDistanceMeters = preset.drawDistanceMeters,
            maxDrawnObjects = preset.maxDrawnObjects,
            lodFactor = preset.lodFactor,
            dynamicResolutionEnabled = preset.dynamicResolutionEnabled,
            antiAliasingMode = preset.antiAliasingMode,
            batterySaverEnabled = batterySaverEnabled,
            vsyncMode = vsyncMode,
            frameRateCap = frameRateCap,
            renderEngineBackend = renderEngineBackend,
            filamentGraphicsApi = filamentGraphicsApi,
        )
    }
}

/**
 * Resolved cubesphere mesh densities for Linkpoint Worlds terrain and sea spheres.
 */
data class PlanetMeshResolution(
    val terrain: Int,
    val sea: Int,
)

/**
 * Common surface lifecycle and live-settings contract implemented by both Filament
 * ([PlanetRenderer]) and OpenGL ES ([app.linkpoint.viewer.world.gles.GlesPlanetRenderer])
 * planet renderers.
 */
interface PlanetRenderSurface :
    SurfaceHolder.Callback,
    RenderMemoryTrimmable {
    /** Attach the hosted [SurfaceView], register holder callbacks, and track its display. */
    fun attachSurface(surfaceView: SurfaceView)

    /** Update the hosted [Display] for refresh-rate, VSync, and wide-color telemetry. */
    fun updateDisplay(display: Display?)

    /** Apply live graphics, power, and V-Sync preference updates without recreating the session. */
    fun updateSettings(settings: PlanetRenderSettings)

    /** Update Picture-in-Picture state for 30 FPS pacing and dynamic resolution scaling. */
    fun updatePictureInPictureMode(inPip: Boolean)

    override fun trimMemory(tier: MemoryTrimTier)

    /** Release all GPU/surface resources and stop frame callbacks. Idempotent. */
    fun destroy()
}
