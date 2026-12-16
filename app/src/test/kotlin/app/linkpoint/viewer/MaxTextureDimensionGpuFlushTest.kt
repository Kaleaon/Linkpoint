package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.env.WeatherSettings
import app.linkpoint.core.image.TextureData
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
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MaxTextureDimensionGpuFlushTest {

    private fun createHost(name: String, defaultMaxDim: Int = 512): Pair<ViewerHost, RecordingRenderEngine> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("max_tex_gpu_flush_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        prefs.maxTextureDimension = defaultMaxDim
        val host = ViewerHost(app, prefs)
        val engine = RecordingRenderEngine()
        host.registerActiveRenderEngine(engine)
        return host to engine
    }

    private fun sampleTexture(dim: Int, targetMaxDimension: Int = dim): TextureData = TextureData(
        width = dim,
        height = dim,
        hasAlpha = false,
        levels = listOf(ByteArray(dim * dim * 4) { 0x42 }),
        targetMaxDimension = targetMaxDimension,
    )

    @Test
    fun `setMaxTextureDimension flushes GPU textures on decrease and increase while keeping geometry intact`() {
        val (host, engine) = createHost("decrease_increase", defaultMaxDim = 512)
        try {
            val largeId = UUID.randomUUID()
            host.sharedRenderPool.putTexture(largeId, sampleTexture(512))
            assertEquals(1, host.sharedRenderPool.textureCount)

            // Decrease 512 -> 256: purges oversized pooled textures and flushes GPU textures only.
            host.setMaxTextureDimension(256)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(0, host.sharedRenderPool.textureCount)
            assertEquals(listOf(true to false), engine.flushCalls)

            // Seed a 256px pooled texture, then raise 256 -> 1024.
            val smallId = UUID.randomUUID()
            host.sharedRenderPool.putTexture(smallId, sampleTexture(256))
            assertEquals(1, host.sharedRenderPool.textureCount)

            host.setMaxTextureDimension(1024)
            assertEquals(1024, host.textures.maxDimension)
            assertEquals(0, host.sharedRenderPool.textureCount)
            assertEquals(listOf(true to false, true to false), engine.flushCalls)
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun `setMaxTextureDimension skips GPU flush when effective cap is unchanged or hardware clamped`() {
        val (host, engine) = createHost("noop_clamped", defaultMaxDim = 512)
        try {
            // Re-applying the same dimension is a no-op.
            host.setMaxTextureDimension(512)
            assertTrue("Unchanged cap must not flush GPU textures", engine.flushCalls.isEmpty())

            // Simulate a GPU hardware ceiling of 512: requesting 1024 keeps effective maxDimension at 512.
            host.textures.updateHardwareMaxDimension(512)
            assertEquals(512, host.textures.maxDimension)

            host.setMaxTextureDimension(1024)
            assertEquals(512, host.textures.maxDimension)
            assertTrue("Hardware-clamped no-op must not flush GPU textures", engine.flushCalls.isEmpty())

            // Lowering below the hardware ceiling still flushes.
            host.setMaxTextureDimension(256)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(listOf(true to false), engine.flushCalls)
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun `graphics presets and snapshots flush GPU textures only when effective cap changes`() {
        val (host, engine) = createHost("presets", defaultMaxDim = 512)
        try {
            // Snapshot changing only draw distance (same maxTextureDimension = 512) must not flush.
            val sameCapSnapshot = host.currentGraphicsSnapshot().copy(drawDistanceMeters = 96f)
            host.applyGraphicsSnapshot(sameCapSnapshot)
            assertTrue("Snapshot with unchanged texture cap must not flush GPU textures", engine.flushCalls.isEmpty())

            // Preset LOW lowers maxTextureDimension 512 -> 256.
            host.applyGraphicsPreset(GraphicsPreset.LOW)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(listOf(true to false), engine.flushCalls)

            // Re-applying LOW keeps cap at 256 -> no extra flush.
            host.applyGraphicsPreset(GraphicsPreset.LOW)
            assertEquals(1, engine.flushCalls.size)

            // Resetting to recommended raises cap back above 256 -> flushes once.
            val recommendedDim = host.recommendedGraphicsPreset.maxTextureDimension
            host.resetGraphicsToRecommended()
            assertEquals(recommendedDim, host.textures.maxDimension)
            val expectedCount = if (recommendedDim != 256) 2 else 1
            assertEquals(expectedCount, engine.flushCalls.size)
            assertTrue(engine.flushCalls.all { (textures, geometry) -> textures && !geometry })
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun `settings backup import, reset, and rollback flush GPU textures only when effective cap changes`() {
        val (host, engine) = createHost("backup_reset_rollback", defaultMaxDim = 1024)
        try {
            // Export a backup captured at maxTextureDimension = 1024.
            val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS))
            val parsed = SettingsBackupCodec.decode(backupJson)
            assertTrue("Expected valid backup parse, got $parsed", parsed is SettingsBackupParseResult.Success)
            val document = (parsed as SettingsBackupParseResult.Success).document

            // Importing the same 1024 cap must not trigger a GPU flush.
            val _ = host.importSettingsBackup(document, setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS))
            assertTrue("Importing unchanged cap must not flush GPU textures", engine.flushCalls.isEmpty())

            // Lower cap to 256 via setter (1 flush), then import the 1024 backup (2nd flush).
            host.setMaxTextureDimension(256)
            assertEquals(listOf(true to false), engine.flushCalls)

            val _ = host.importSettingsBackup(document, setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS))
            assertEquals(1024, host.textures.maxDimension)
            assertEquals(listOf(true to false, true to false), engine.flushCalls)

            // Resetting GRAPHICS_PHOTOTOOLS resets maxTextureDimension from 1024 back to DEFAULT_MAX_TEXTURE_DIMENSION (512).
            val rollback = host.resetSettingsCategories(setOf(SettingsCategory.GRAPHICS_PHOTOTOOLS))
            assertEquals(WorldRenderOptimization.DEFAULT_MAX_TEXTURE_DIMENSION, host.textures.maxDimension)
            assertEquals(3, engine.flushCalls.size)
            assertEquals(true to false, engine.flushCalls.last())

            // Restoring rollback brings maxTextureDimension back to 1024 -> 4th texture-only flush.
            host.restoreSettingsRollback(rollback)
            assertEquals(1024, host.textures.maxDimension)
            assertEquals(4, engine.flushCalls.size)
            assertTrue(engine.flushCalls.all { (textures, geometry) -> textures && !geometry })
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    private class RecordingRenderEngine(
        override val backend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    ) : WorldRenderEngine {
        val flushCalls = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()

        override val cameraRig = CameraRig()
        override var yaw: Float = 0f
        override var pitch: Float = 0f
        override var distance: Float = 5f
        override var fovDegrees: Float = 60f
        override var dynamicSkyIbl: Boolean = true
        override var shadowDetail: Int = 1
        override var shadowResolutionScale: Float = 1f
        override var glowOn: Boolean = true
        override var antiAliasingMode: AntiAliasingMode = AntiAliasingMode.DEFAULT
        override var ssaoQuality: SsaoQuality = SsaoQuality.DEFAULT
        override var ssrEnabled: Boolean = false
        override var bounceLightLevel: Int = 0
        override var adaptiveExposureEnabled: Boolean = false
        override var gpuSkinningEnabled: Boolean = true
        override var stereoPreviewEnabled: Boolean = false
        override var stereoHeadTrackingPaused: Boolean = false
        override var drawDistanceMeters: Float = 128f
        override var maxDrawnObjects: Int = 500
        override var lodFactor: Float = 1f
        override var dynamicResolutionEnabled: Boolean = true
        override var batterySaverEnabled: Boolean = false
        override var pictureInPictureMode: Boolean = false
        override var vsyncMode: VSyncMode = VSyncMode.DEFAULT
        override var frameRateCap: FrameRateCap = FrameRateCap.DEFAULT
        override var hapticsEnabled: Boolean = true
        override var predictiveTexturePreloadingEnabled: Boolean = true
        override var backgroundWarmupEnabled: Boolean = true
        override var auroraSettings: AuroraRenderSettings = AuroraRenderSettings.DEFAULT
        override var weatherSettings: WeatherSettings = WeatherSettings.DEFAULT
        override var cinematicLook: CinematicLookSettings = CinematicLookSettings.DEFAULT
        override var avatarPoseState: AvatarPoseState = AvatarPoseState.INACTIVE
        override val latestWeatherFrame: WeatherFrame = WeatherFrame.CLEAR
        override var activeBeacon: WorldBeacon? = null
        override var cubemapPoseOverride: CameraPose? = null
        override var onCameraPoseUpdated: ((eye: Vec3, center: Vec3) -> Unit)? = null
        override var onSpatialPoseUpdated: ((eye: Vec3, center: Vec3, avatarPos: Vec3) -> Unit)? = null
        override var onWorldPick: ((PickHit) -> Unit)? = null
        override var onHudMediaPick: ((PickHit) -> Unit)? = null
        override var onHudClickAction: ((PickHit, Int) -> Unit)? = null
        override var diagnosticPickMode: Boolean = false
        override var onDiagnosticPick: ((List<DiagnosticPickHit>) -> Unit)? = null
        override var renderDebugFilter: RenderDebugFilter = RenderDebugFilter()
        override var showHoverTextLabels: Boolean = true
        override var showAvatarNameplateLabels: Boolean = true
        override var allowAvatarNameplateLabels: Boolean = true
        override val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>> = MutableStateFlow(emptyList())
        override val stats: WorldStats = WorldStats()
        override val wornHuds: List<HudOption> = emptyList()
        override val visibleHudIds: List<Long> = emptyList()
        override val displayedHudId: Long? = null
        override var hudEditLayoutMode: Boolean = false
        override val hudScaleFactor: Float = 1f
        override val hudOffsetX: Float = 0f
        override val hudOffsetY: Float = 0f

        override fun setVramBudgetMb(mb: Int) = Unit
        override fun setAvatarComplexitySettings(maxArc: Int, overrides: Map<UUID, AvatarRenderOverride>) = Unit
        override fun setAssetBlacklist(snapshot: AssetBlacklistSnapshot) = Unit
        override fun avatarComplexityOf(avatarId: UUID): AvatarComplexityReport? = null
        override fun resetAvatarSkeleton(ownAvatarId: UUID?) = Unit
        override fun updateRenderDebugFilter(transform: (RenderDebugFilter) -> RenderDebugFilter) = Unit
        override fun resetRenderDebugFilter(preserveMouselookPref: Boolean) = Unit
        override fun selectHud(id: Long?) = Unit
        override fun setHudVisible(id: Long, visible: Boolean) = Unit
        override fun toggleHudVisibility(id: Long) = Unit
        override fun showAllHuds() = Unit
        override fun hideAllHuds() = Unit
        override fun startEditingHud(id: Long) = Unit
        override fun hudTransformFor(id: Long): HudLayoutTransform = HudLayoutTransform()
        override fun hudLayoutSnapshots(): Map<Long, HudLayoutTransform> = emptyMap()
        override fun adjustHudScale(delta: Float) = Unit
        override fun nudgeHudOffset(deltaX: Float, deltaY: Float) = Unit
        override fun nudgeCameraPitch(deltaRadians: Float) = Unit
        override fun activateFocusedHudPrim(): Boolean = false
        override fun resetHudLayout() = Unit
        override fun restoreHudLayout(
            displayedHudId: Long?,
            scaleFactor: Float,
            offsetX: Float,
            offsetY: Float,
            visibleHudIds: List<Long>,
            layouts: Map<Long, HudLayoutTransform>,
            knownWornHudIds: List<Long>,
        ) = Unit
        override fun currentEyePosition(): Vec3 = Vec3.ZERO
        override fun pickCenter(): PickHit? = null
        override fun pickDiagnosticCenter(): Boolean = false
        override fun captureSceneDiagnostics(
            includeMeshIntegrityCheck: Boolean,
            includeAllRegionObjects: Boolean,
        ): SceneDiagnosticsSnapshot = throw UnsupportedOperationException()

        override fun attach(sv: WorldSurfaceView) = Unit
        override fun start() = Unit
        override fun stop() = Unit
        override fun trimMemory(aggressive: Boolean) = Unit
        override fun invalidateGpuCaches(flushTextures: Boolean, flushGeometry: Boolean) {
            flushCalls.add(flushTextures to flushGeometry)
        }
        override fun destroy() = Unit
    }
}
