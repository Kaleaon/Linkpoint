package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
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
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.ui.awaitSharedRenderBackendProbe
import app.linkpoint.viewer.world.ActiveRenderEngineRegistry
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudOption
import app.linkpoint.viewer.world.PendingDeviceTierSignal
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VSyncMode
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.WorldRenderEngine
import app.linkpoint.viewer.world.WorldStats
import app.linkpoint.viewer.world.WorldSurfaceView
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LiveDeviceTierPropagationTest {

    @Test
    fun `applyRenderMemoryBudget forwards texture cache byte caps to TextureFetcher`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_budget_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        val host = ViewerHost(app, prefs)

        host.applyRenderMemoryBudget(64)
        val expected = MemoryBudgetProfile.forAndroidContext(context = app, vramBudgetMb = 64)
        assertEquals(expected.textureDecodedCacheBytes, host.textures.maxDecodedCacheBytes)
        assertEquals(expected.textureMipCacheBytes, host.textures.maxMipCacheBytes)
        assertEquals(expected.textureStagedRawBytes, host.textures.maxStagedRawBytesLimit)
    }

    @Test
    fun `applyRuntimeDeviceTierReclassification updates TextureFetcher and active renderer even with persisted max_texture_dimension`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("live_tier_persisted_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(sp, DeviceTierDefaults.STANDARD)
        // Simulate a user who explicitly persisted a 1024px texture cap before weak GPU reclassification.
        prefs.maxTextureDimension = 1024
        assertTrue(prefs.hasPersistedKey("max_texture_dimension"))

        val host = ViewerHost(app, prefs)
        val engine = TierTrackingRenderEngine()
        host.registerActiveRenderEngine(engine)
        try {
            assertEquals(1024, host.textures.maxDimension)
            assertEquals(1024, host.textures.tierMaxDimension)

            host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

            // Stored user preference is preserved, while effective TextureFetcher ceilings are clamped to 256.
            assertEquals(1024, prefs.maxTextureDimension)
            assertEquals(256, host.textures.tierMaxDimension)
            assertEquals(256, host.textures.maxDimension)
            assertEquals(256, host.maxTextureDimension.value)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTier)
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTierState.value)

            // Active registered renderer receives both GPU texture cache invalidation and live tier update.
            assertEquals(listOf(true to false), engine.flushCalls)
            assertEquals(listOf(DeviceTier.CONSTRAINED), engine.tierUpdates)
        } finally {
            host.unregisterActiveRenderEngine(engine)
        }
    }

    @Test
    fun `PendingDeviceTierSignal coalesces updates and ActiveRenderEngineRegistry dispatches updateDeviceTier`() {
        val signal = PendingDeviceTierSignal()
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        signal.request(DeviceTier.STANDARD)
        signal.request(DeviceTier.CONSTRAINED)
        assertTrue(signal.isPending)
        assertEquals(DeviceTier.CONSTRAINED, signal.consume())
        assertFalse(signal.isPending)
        assertNull(signal.consume())

        val registry = ActiveRenderEngineRegistry()
        assertFalse(registry.dispatchUpdateDeviceTier(DeviceTier.CONSTRAINED))

        val engine = TierTrackingRenderEngine()
        registry.register(engine)
        assertTrue(registry.dispatchUpdateDeviceTier(DeviceTier.CONSTRAINED))
        assertEquals(listOf(DeviceTier.CONSTRAINED), engine.tierUpdates)

        registry.unregister(engine)
        assertFalse(registry.dispatchUpdateDeviceTier(DeviceTier.STANDARD))
    }

    @Test
    fun `awaitSharedRenderBackendProbe awaits completing probe job and falls back cleanly on bounded timeout`() = runBlocking {
        // 1. Completing job: awaits until finished and reuses the updated RenderBackendStatus.
        val statusFlow = MutableStateFlow(
            RenderBackendStatus(
                detectedGlesMajor = 3,
                detectedGlesMinor = 0,
                vulkanCapability = VulkanCapabilityInfo(gpuRenderer = ""),
            ),
        )
        val probeJob = launch(Dispatchers.Default) {
            delay(20L)
            statusFlow.value = RenderBackendStatus(
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
                vulkanCapability = VulkanCapabilityInfo(
                    supported = true,
                    major = 1,
                    minor = 3,
                    gpuRenderer = "PowerVR Rogue GE8320",
                ),
            )
        }
        val (major, minor, capability) = awaitSharedRenderBackendProbe(
            probeJob = probeJob,
            statusProvider = { statusFlow.value },
            timeoutMs = 500L,
        )
        assertEquals(3, major)
        assertEquals(2, minor)
        assertEquals("PowerVR Rogue GE8320", capability.gpuRenderer)

        // 2. Stalled job: returns after bounded timeout with existing non-blocking status.
        val gate = CompletableDeferred<Unit>()
        val stalledJob = launch(Dispatchers.Default) {
            gate.await()
        }
        val fallbackStatus = RenderBackendStatus(
            detectedGlesMajor = 3,
            detectedGlesMinor = 1,
            vulkanCapability = VulkanCapabilityInfo(supported = false, gpuRenderer = ""),
        )
        try {
            val (fbMajor, fbMinor, fbCap) = awaitSharedRenderBackendProbe(
                probeJob = stalledJob,
                statusProvider = { fallbackStatus },
                timeoutMs = 30L,
            )
            assertEquals(3, fbMajor)
            assertEquals(1, fbMinor)
            assertEquals("", fbCap.gpuRenderer)
            assertTrue("Stalled job should still be active after bounded timeout", stalledJob.isActive)
        } finally {
            gate.complete(Unit)
            stalledJob.cancel()
        }
    }

    private class TierTrackingRenderEngine(
        override val backend: RenderEngineBackend = RenderEngineBackend.FILAMENT,
    ) : WorldRenderEngine {
        val flushCalls = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
        val tierUpdates = CopyOnWriteArrayList<DeviceTier>()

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
        override fun updateDeviceTier(tier: DeviceTier) {
            tierUpdates.add(tier)
        }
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
