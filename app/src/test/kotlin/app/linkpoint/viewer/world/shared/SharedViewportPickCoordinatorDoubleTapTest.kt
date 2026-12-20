package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.HudPick
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.viewer.world.HudPickHit
import app.linkpoint.viewer.world.MultiHudState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Executor

class SharedViewportPickCoordinatorDoubleTapTest {

    private fun buildHudControls(
        scene: SceneStore,
        hudHitAt: (Float, Float, Int, Int) -> Boolean = { _, _, _, _ -> false },
    ): SharedHudControlCoordinator = SharedHudControlCoordinator(
        multiHudState = MultiHudState(),
        wornHudTracker = SharedWornHudTracker(scene) { null },
        isDestroyed = { false },
        isStereoPreviewEnabled = { false },
        isDiagnosticPickMode = { false },
        surfaceProvider = { null },
        invalidateVirtualNodes = {},
        performHaptic = { _, _ -> },
        focusedHudNodeProvider = { null },
        surfaceSizeProvider = { 1000 to 1000 },
        pickAt = { x, y, w, h ->
            if (hudHitAt(x, y, w, h)) {
                HudPickHit(
                    hudRootId = 900L,
                    point = AttachmentPoint(id = AttachmentPoint.HUD_CENTER, name = "HUD Center", isHud = true),
                    position = Vec3.ZERO,
                    pick = HudPick(
                        localId = 901L,
                        faceIndex = 0,
                        position = Vec3.ZERO,
                        uv = Vec3.ZERO,
                        st = Vec3.ZERO,
                        depth = 0.5f,
                    ),
                )
            } else {
                null
            }
        },
        pickHud = { _, _, _, _, _ -> null },
        onTap = { _, _, _, _ -> HudTapOutcome.MISS },
        activateVirtualPrim = { _, _, _, _, _ -> false },
        beginTouchObject = { _, _, _, _, _, _, _ -> false },
        updateTouchObject = { _, _, _, _, _, _, _ -> },
        endTouchObject = { _, _, _, _, _, _, _ -> },
    )

    private fun buildCoordinator(
        scene: SceneStore,
        heightmap: Heightmap,
        pose: CameraPose,
        hudControls: SharedHudControlCoordinator = buildHudControls(scene),
        isDiagnosticPickMode: () -> Boolean = { false },
        onDoubleTap: (Vec3) -> Unit,
    ): Pair<SharedViewportPickCoordinator, SharedRenderResourcePool> {
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        val coordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { pose },
            targetProvider = { pose.center },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = isDiagnosticPickMode,
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { null },
            onDiagnosticPickProvider = { null },
            pickExecutor = Executor { it.run() },
            heightmapProvider = { heightmap },
            onWorldDoubleTapProvider = { onDoubleTap },
        )
        return coordinator to pool
    }

    @Test
    fun doubleTapOnOpenTerrainResolvesHeightmapCoordinates() {
        val scene = SceneStore()
        val heightmap = Heightmap().apply {
            // Patch (4, 4) covers x in [64..79], y in [64..79] at z = 22m.
            put(TerrainPatch(4, 4, FloatArray(256) { 22f }))
        }
        val pose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 22f),
            up = Vec3(0f, 0f, 1f),
        )
        val hits = ArrayList<Vec3>()
        val (coordinator, pool) = buildCoordinator(scene, heightmap, pose) { hits += it }
        try {
            assertTrue(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertEquals(1, hits.size)
            assertEquals(70f, hits[0].x, 0.05f)
            assertEquals(75f, hits[0].y, 0.05f)
            assertEquals(22f, hits[0].z, 0.05f)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun doubleTapPrefersCloserElevatedPrimOverTerrainBehindIt() {
        val scene = SceneStore()
        // Skybox/bridge floor prim at (70, 70, 27) directly along the ray from (70, 65, 32) to (70, 75, 22).
        scene.putForTest(
            SimObject(
                localId = 401L,
                fullId = UUID(0xB001L, 401L),
                pcode = PCode.PRIM,
                position = Vec3(70f, 70f, 27f),
                scale = Vec3(4f, 4f, 0.5f),
                params = PrimParams(),
            ),
        )
        val heightmap = Heightmap().apply {
            put(TerrainPatch(4, 4, FloatArray(256) { 22f }))
        }
        val pose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 22f),
            up = Vec3(0f, 0f, 1f),
        )
        val hits = ArrayList<Vec3>()
        val (coordinator, pool) = buildCoordinator(scene, heightmap, pose) { hits += it }
        try {
            assertTrue(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertEquals(1, hits.size)
            // Top surface of prim is at z = 27.25, much closer than terrain at z = 22.
            assertEquals(27.25f, hits[0].z, 0.05f)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun doubleTapIgnoresAvatarAndResolvesTerrainBehindThem() {
        val scene = SceneStore()
        // Another avatar standing right along the center ray at (70, 70, 27).
        scene.putForTest(
            SimObject(
                localId = 501L,
                fullId = UUID(0xC001L, 501L),
                pcode = PCode.AVATAR,
                position = Vec3(70f, 70f, 27f),
                scale = Vec3(0.6f, 0.6f, 2.0f),
            ),
        )
        val heightmap = Heightmap().apply {
            put(TerrainPatch(4, 4, FloatArray(256) { 22f }))
        }
        val pose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 22f),
            up = Vec3(0f, 0f, 1f),
        )
        val hits = ArrayList<Vec3>()
        val (coordinator, pool) = buildCoordinator(scene, heightmap, pose) { hits += it }
        try {
            assertTrue(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertEquals(1, hits.size)
            // Must resolve terrain at z = 22, ignoring the avatar at z = 27.
            assertEquals(70f, hits[0].x, 0.05f)
            assertEquals(75f, hits[0].y, 0.05f)
            assertEquals(22f, hits[0].z, 0.05f)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun doubleTapIsBlockedByVisibleHudDiagnosticModeOrHudEditMode() {
        val scene = SceneStore()
        val heightmap = Heightmap().apply {
            put(TerrainPatch(4, 4, FloatArray(256) { 22f }))
        }
        val pose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 22f),
            up = Vec3(0f, 0f, 1f),
        )
        var hudHit = true
        val hudControls = buildHudControls(scene) { _, _, _, _ -> hudHit }
        hudControls.setHudVisible(900L, true)
        var diagMode = false
        val hits = ArrayList<Vec3>()
        val (coordinator, pool) = buildCoordinator(
            scene = scene,
            heightmap = heightmap,
            pose = pose,
            hudControls = hudControls,
            isDiagnosticPickMode = { diagMode },
            onDoubleTap = { hits += it },
        )
        try {
            // Visible HUD prim under tap blocks double-tap.
            assertFalse(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertTrue(hits.isEmpty())

            // HUD edit mode blocks double-tap.
            hudHit = false
            hudControls.startEditingHud(900L)
            assertFalse(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertTrue(hits.isEmpty())
            hudControls.hudEditLayoutMode = false

            // Diagnostic pick mode blocks double-tap.
            diagMode = true
            assertFalse(coordinator.dispatchViewportDoubleTap(null, 500f, 500f, 1000, 1000) { it() })
            assertTrue(hits.isEmpty())
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun pickTerrainAtScreenResolvesHeightmapPointAndReturnsNullOnSkyOrInvalidViewport() {
        val scene = SceneStore()
        val heightmap = Heightmap().apply {
            // Patch (4, 4) covers x in [64..79], y in [64..79] at z = 22m.
            put(TerrainPatch(4, 4, FloatArray(256) { 22f }))
        }
        val groundPose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 22f),
            up = Vec3(0f, 0f, 1f),
        )
        val (groundCoordinator, groundPool) = buildCoordinator(scene, heightmap, groundPose) {}
        try {
            val hit = groundCoordinator.pickTerrainAtScreen(500f, 500f, 1000, 1000)
            assertTrue("Expected terrain hit, got null", hit != null)
            assertEquals(70f, hit!!.x, 0.05f)
            assertEquals(75f, hit.y, 0.05f)
            assertEquals(22f, hit.z, 0.05f)
            assertEquals(null, groundCoordinator.pickTerrainAtScreen(500f, 500f, 0, 1000))
            assertEquals(null, groundCoordinator.pickTerrainAtScreen(500f, 500f, 1000, 0))
        } finally {
            groundPool.shutdown()
        }

        val skyPose = CameraPose(
            eye = Vec3(70f, 65f, 32f),
            center = Vec3(70f, 75f, 60f),
            up = Vec3(0f, 0f, 1f),
        )
        val (skyCoordinator, skyPool) = buildCoordinator(scene, heightmap, skyPose) {}
        try {
            assertEquals(null, skyCoordinator.pickTerrainAtScreen(500f, 500f, 1000, 1000))
        } finally {
            skyPool.shutdown()
        }
    }
}
