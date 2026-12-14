package app.linkpoint.viewer.world

import android.os.Build
import app.linkpoint.core.diagnostics.DiagnosticPickHit
import app.linkpoint.core.diagnostics.RayTestableEntity
import app.linkpoint.core.diagnostics.SceneObjectCategory
import app.linkpoint.core.diagnostics.SceneObjectDiagnostics
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.*
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedPendingRayTarget
import app.linkpoint.viewer.world.shared.SharedPredictivePreloadCoordinator
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSurfaceFrameRateApplier
import app.linkpoint.viewer.world.shared.SharedViewportPickCoordinator
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import app.linkpoint.viewer.world.shared.SharedWornHudTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors

class SharedWorldHelpersTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("app/$relativePath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$relativePath not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    private fun sampleMeshFace(rigged: Boolean = false): MeshFace {
        val pos = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
        val norm = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)
        val uv = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
        val idx = intArrayOf(0, 1, 2)
        return if (rigged) {
            MeshFace(
                faceIndex = 0,
                positions = pos,
                normals = norm,
                uvs = uv,
                indices = idx,
                skinJoints = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                skinWeights = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
            )
        } else {
            MeshFace(faceIndex = 0, positions = pos, normals = norm, uvs = uv, indices = idx)
        }
    }

    private fun sampleSkin(): LlMesh.MeshSkin {
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        return LlMesh.MeshSkin(
            jointNames = listOf("mPelvis"),
            bindShape = identity,
            inverseBind = listOf(identity),
            altInverseBind = null,
            pelvisOffset = null,
        )
    }

    // ---- SharedWorldPickingSupport ----

    @Test
    fun `meshRadius matches half the length of object scale vector`() {
        val obj = SimObject(localId = 1L, scale = Vec3(3f, 4f, 0f))
        assertEquals(2.5f, SharedWorldPickingSupport.meshRadius(obj), 1e-5f)

        val small = SimObject(localId = 2L, scale = Vec3(0.2f, 0.2f, 0.2f))
        assertEquals(0.5f * small.scale.length(), SharedWorldPickingSupport.meshRadius(small), 1e-5f)
    }

    @Test
    fun `cpuFacesForPick caches prim faces via WorldPicker and selects mesh LOD using shared meshRadius`() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val meshAssetId = UUID.randomUUID()
        val requestedLods = ArrayList<String?>()
        val requestedAssets = ArrayList<UUID>()
        val meshFaces = listOf(sampleMeshFace(rigged = false))

        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { id, lod ->
                if (id == meshAssetId) {
                    requestedLods += lod
                    LlMesh.Decoded(lod = lod ?: "high_lod", faces = meshFaces, hasSkin = false, skin = null)
                } else {
                    null
                }
            },
            requestMesh = { requestedAssets += it },
            requestSculpt = { false },
            peekSculpt = { null },
        )

        try {
            // 1. Standard prim uses WorldPicker.primFaces (same cached list instance)
            val prim = SimObject(localId = 10L, pcode = PCode.PRIM, params = PrimParams())
            val expectedCached = WorldPicker.primFaces(prim.params)
            val actualPrim = support.cpuFacesForPick(prim, distance = 5f)
            assertSame("Procedural prim picking must reuse WorldPicker.primFaces cache", expectedCached, actualPrim)

            // 2. Mesh uses 0.5f * scale.length() for LOD selection
            val meshObj = SimObject(
                localId = 11L,
                pcode = PCode.PRIM,
                scale = Vec3(0.2f, 0.2f, 0.2f),
                sculpt = SculptInfo(assetId = meshAssetId, type = 5), // type 5 == SculptKind.MESH
            )
            val expectedLod = MeshLod.selectLodName(10f, SharedWorldPickingSupport.meshRadius(meshObj), 1.0f)
            val actualMesh = support.cpuFacesForPick(meshObj, distance = 10f)
            assertEquals(meshFaces, actualMesh)
            assertEquals(listOf(meshAssetId), requestedAssets)
            assertEquals(listOf(expectedLod), requestedLods)

            // 3. Avatar returns null
            val avatar = SimObject(localId = 12L, pcode = PCode.AVATAR)
            assertNull(support.cpuFacesForPick(avatar, distance = 5f))
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `cpuFacesForPick caches sculpt faces across LRU and SharedRenderResourcePool`() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val sculptAssetId = UUID.randomUUID()
        var sculptRequests = 0
        val sculptImg = J2kImage(width = 4, height = 4, components = 3, data = ByteArray(4 * 4 * 3) { 0x80.toByte() })

        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { _, _ -> null },
            requestMesh = {},
            requestSculpt = {
                sculptRequests++
                true
            },
            peekSculpt = { if (it == sculptAssetId) sculptImg else null },
        )

        try {
            val sculptObj = SimObject(
                localId = 20L,
                pcode = PCode.PRIM,
                sculpt = SculptInfo(assetId = sculptAssetId, type = 1), // sphere sculpt
            )
            val first = support.cpuFacesForPick(sculptObj, distance = 4f)
            assertNotNull(first)
            assertEquals(1, sculptRequests)

            // Second call hits local LRU cache without re-requesting
            val second = support.cpuFacesForPick(sculptObj, distance = 4f)
            assertSame(first, second)
            assertEquals(1, sculptRequests)

            // Clearing local cache falls back to SharedRenderResourcePool without re-requesting
            support.clearSculptFaceCache()
            assertNotNull(pool.getGeometry(SharedGeometryKey.Sculpt(sculptAssetId, 1, 0)))
            val third = support.cpuFacesForPick(sculptObj, distance = 4f)
            assertSame(first, third)
            assertEquals(1, sculptRequests)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `isRiggedMeshObject and pickTransformForObject handle body attachments, HUDs, and Animesh`() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val riggedMeshId = UUID.randomUUID()
        val decodedRigged = LlMesh.Decoded(
            lod = "high_lod",
            faces = listOf(sampleMeshFace(rigged = true)),
            hasSkin = true,
            skin = sampleSkin(),
        )

        val avPos = Vec3(100f, 120f, 25f)
        val avRot = Quat.IDENTITY
        val avatar = SimObject(localId = 1L, pcode = PCode.AVATAR, position = avPos, rotation = avRot, scale = Vec3(0.5f, 0.5f, 1.8f))
        val riggedBodyAttach = SimObject(
            localId = 2L,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = 1, // Chest
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val hudAttach = SimObject(
            localId = 3L,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )
        val animesh = SimObject(
            localId = 4L,
            pcode = PCode.PRIM,
            position = Vec3(105f, 120f, 25f),
            isAnimesh = true,
            sculpt = SculptInfo(assetId = riggedMeshId, type = 5),
        )

        scene.putForTest(avatar)
        scene.putForTest(riggedBodyAttach)
        scene.putForTest(hudAttach)
        scene.putForTest(animesh)

        val support = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1.0f },
            peekMesh = { id, _ -> if (id == riggedMeshId) decodedRigged else null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
        )

        try {
            assertTrue("Rigged body attachment must be recognized", support.isRiggedMeshObject(riggedBodyAttach))
            assertTrue("Rigged Animesh must be recognized", support.isRiggedMeshObject(animesh))
            assertFalse("HUD attachment must not be treated as rigged body mesh", support.isRiggedMeshObject(hudAttach))

            // Rigged body attachment resolves to owner avatar's world transform
            assertEquals(avPos to avRot, support.pickTransformForObject(riggedBodyAttach))
            // HUD attachment is excluded from world picking
            assertNull(support.pickTransformForObject(hudAttach))
            // Rigged mesh faces are skinned for body attachments and Animesh
            val skinnedAttach = support.cpuFacesForPick(riggedBodyAttach, distance = 5f)
            assertNotNull(skinnedAttach)
            assertEquals(1, skinnedAttach!!.size)
            val skinnedAnimesh = support.cpuFacesForPick(animesh, distance = 5f)
            assertNotNull(skinnedAnimesh)
            assertEquals(1, skinnedAnimesh!!.size)
        } finally {
            pool.shutdown()
        }
    }

    // ---- SharedWornHudTracker ----

    @Test
    fun `SharedWornHudTracker filters hidden HUDs, auto-displays first worn HUD, and hides detached HUD`() {
        val scene = SceneStore()
        val names = HashMap<UUID, String>()
        val tracker = SharedWornHudTracker(scene, names::get)

        val avatar = SimObject(localId = 1L, pcode = PCode.AVATAR)
        scene.putForTest(avatar)

        var wornHuds: List<HudOption> = emptyList()
        var displayedHudId: Long? = null
        val selectCalls = ArrayList<Long?>()
        val selectHud: (Long?) -> Unit = { id ->
            displayedHudId = id
            selectCalls += id
        }

        // 1. Null ownLocalId clears list and does not select
        tracker.update(null, displayedHudId, { wornHuds = it }, selectHud)
        assertTrue(wornHuds.isEmpty())
        assertTrue(selectCalls.isEmpty())

        // 2. Wear a '#' hidden HUD + one visible HUD -> '#' filtered out, 0->1 triggers auto-display
        val hiddenUuid = UUID.randomUUID()
        val visibleUuid = UUID.randomUUID()
        names[hiddenUuid] = "#HiddenControlHud"
        names[visibleUuid] = "Radar HUD"

        scene.putForTest(
            SimObject(
                localId = 10L,
                parentId = 1L,
                fullId = hiddenUuid,
                pcode = PCode.PRIM,
                attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 11L,
                parentId = 1L,
                fullId = visibleUuid,
                pcode = PCode.PRIM,
                attachmentPoint = AttachmentPoint.HUD_BOTTOM,
            ),
        )

        tracker.update(1L, displayedHudId, { wornHuds = it }, selectHud)
        assertEquals(1, wornHuds.size)
        assertEquals(11L, wornHuds[0].localId)
        assertEquals("Radar HUD", wornHuds[0].label)
        assertEquals(11L, displayedHudId)
        assertEquals(listOf<Long?>(11L), selectCalls)

        // 3. Manually hiding the HUD while still wearing it does NOT re-auto-display it
        displayedHudId = null
        tracker.update(1L, displayedHudId, { wornHuds = it }, selectHud)
        assertNull(displayedHudId)
        assertEquals(1, selectCalls.size)

        // 4. Displaying HUD 11 and then detaching it hides the active HUD
        displayedHudId = 11L
        scene.clear()
        scene.putForTest(avatar)
        tracker.update(1L, displayedHudId, { wornHuds = it }, selectHud)
        assertTrue(wornHuds.isEmpty())
        assertNull(displayedHudId)
        assertEquals(listOf<Long?>(11L, null), selectCalls)

        // 5. Unnamed HUD falls back to "HUD · <point.name>"
        scene.putForTest(
            SimObject(
                localId = 12L,
                parentId = 1L,
                fullId = UUID.randomUUID(),
                pcode = PCode.PRIM,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
            ),
        )
        tracker.update(1L, displayedHudId, { wornHuds = it }, selectHud)
        assertEquals(1, wornHuds.size)
        val expectedPointName = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!.name
        assertEquals("HUD · $expectedPointName", wornHuds[0].label)
        assertEquals(12L, displayedHudId)
    }

    // ---- SharedSurfaceFrameRateApplier ----

    private fun testDecision(hint: Float, fixedCompat: Boolean) = VSyncDecision(
        mode = VSyncMode.ADAPTIVE,
        displayRefreshHz = 60f,
        vsyncInterval = 1,
        targetFps = 60f,
        surfaceFrameRateHint = hint,
        headRoomRatio = 0.1f,
        scaleRate = 0.05f,
        historySize = 15,
        fixedSourceCompatibility = fixedCompat,
        steppedDownForLoad = false,
        statusBadge = "60Hz",
    )

    @Test
    fun `SharedSurfaceFrameRateApplier respects API guards, caching, error recovery, and reset`() {
        val applier = SharedSurfaceFrameRateApplier()
        val api30Calls = ArrayList<Pair<Float, Boolean>>()
        val api31Calls = ArrayList<Pair<Float, Boolean>>()

        // Invalid surface -> no-op
        applier.applyInternal(false, Build.VERSION_CODES.S, testDecision(60f, true), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertTrue(api30Calls.isEmpty() && api31Calls.isEmpty())

        // Below API 30 -> no-op
        applier.applyInternal(true, Build.VERSION_CODES.Q, testDecision(60f, true), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertTrue(api30Calls.isEmpty() && api31Calls.isEmpty())

        // API 30 -> dispatches API 30 branch and caches
        applier.applyInternal(true, Build.VERSION_CODES.R, testDecision(60f, false), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertEquals(listOf(60f to false), api30Calls)
        assertTrue(api31Calls.isEmpty())

        // Duplicate decision -> skipped by cache guard
        applier.applyInternal(true, Build.VERSION_CODES.R, testDecision(60f, false), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertEquals(1, api30Calls.size)

        // Changing fixedSourceCompatibility re-applies on API 31+
        applier.applyInternal(true, Build.VERSION_CODES.S, testDecision(60f, true), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertEquals(listOf(60f to true), api31Calls)

        // Exception inside setFrameRate is swallowed and does NOT poison cache
        applier.applyInternal(
            true,
            Build.VERSION_CODES.S,
            testDecision(30f, true),
            { _, _ -> },
            { _, _ -> throw IllegalStateException("Surface abandoned") },
        )
        applier.applyInternal(true, Build.VERSION_CODES.S, testDecision(30f, true), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertEquals(listOf(60f to true, 30f to true), api31Calls)

        // reset() clears cache so same decision re-applies
        applier.reset()
        applier.applyInternal(true, Build.VERSION_CODES.S, testDecision(30f, true), { r, f -> api30Calls += r to f }, { r, f -> api31Calls += r to f })
        assertEquals(3, api31Calls.size)
    }

    // ---- SharedPredictivePreloadCoordinator ----

    @Test
    fun `SharedPredictivePreloadCoordinator respects budget, disabled state, warm cap, and returns warmed count`() {
        val worker = BackgroundFramePrepWorker("test-shared-preload")
        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val pool = SharedRenderResourcePool()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))
        }
        val fetcher = TextureFetcher(http, scope, { "https://sim.test/GetTexture" }, maxDimension = 64)
        val scene = SceneStore()
        val pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f)

        val coordinator = SharedPredictivePreloadCoordinator(
            bgPrepWorker = worker,
            preloader = preloader,
            scene = scene,
            selfIdProvider = { null },
            sharedPool = pool,
            textureFetcher = fetcher,
            peekMaterial = { null },
            prepareTopDownSlab = false,
            maxWarmQueueSize = 4,
        )

        try {
            // Budget disallowed -> scheduleAsync does not update lastScheduleNanos
            coordinator.scheduleAsync(
                nowNanos = 1_000_000L,
                allowed = false,
                enabled = true,
                pose = pose,
                aspect = 1.5f,
                fovDegrees = 60f,
                drawDistanceMeters = 96f,
                batterySaver = false,
                isResidentFull = { false },
            )
            assertEquals(0L, coordinator.lastScheduleNanos)

            // Disabled -> run returns 0 without scheduling
            val disabledWarmed = coordinator.run(
                nowNanos = 2_000_000L,
                allowed = true,
                enabled = false,
                pose = pose,
                aspect = 1.5f,
                fovDegrees = 60f,
                drawDistanceMeters = 96f,
                batterySaver = false,
                isResidentFull = { false },
                warmReadyPrefetches = { 2 },
                warmPreviewMip = { true },
                isResident = { false },
            )
            assertEquals(0, disabledWarmed)
            assertEquals(0L, coordinator.lastScheduleNanos)

            // Enabled & allowed -> updates lastScheduleNanos and returns streamerWarmed count
            val warmed = coordinator.run(
                nowNanos = 3_000_000L,
                allowed = true,
                enabled = true,
                pose = pose,
                aspect = 1.5f,
                fovDegrees = 60f,
                drawDistanceMeters = 96f,
                batterySaver = false,
                isResidentFull = { false },
                warmReadyPrefetches = { 1 },
                warmPreviewMip = { false },
                isResident = { false },
            )
            assertEquals(3_000_000L, coordinator.lastScheduleNanos)
            assertEquals(1, warmed)
        } finally {
            coordinator.clearAll()
            worker.shutdown()
            pool.shutdown()
            scope.cancel()
        }
    }

    // ---- SharedViewportPickCoordinator ----

    private fun testHudControls(
        scene: SceneStore,
        onTap: (Float, Float, Int, Int) -> Boolean,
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
        pickAt = { _, _, _, _ -> null },
        pickHud = { _, _, _, _, _ -> null },
        onTap = onTap,
        activateVirtualPrim = { _, _, _, _, _ -> false },
        beginTouchObject = { _, _, _, _, _ -> true },
        updateTouchObject = { _, _, _, _, _ -> },
        endTouchObject = { _, _, _, _, _ -> },
    )

    private fun sampleDiagnosticObject(localId: Long, pos: Vec3, scale: Vec3 = Vec3(1f, 1f, 1f)): SceneObjectDiagnostics = SceneObjectDiagnostics(
        localId = localId,
        fullId = null,
        displayName = "Box #$localId",
        rawSimName = "Box #$localId",
        hoverText = null,
        category = SceneObjectCategory.WORLD_PRIM,
        renderState = "DRAWN",
        ownerAvatarId = null,
        ownerName = null,
        attachmentPointName = null,
        worldPos = pos,
        worldRot = Quat.IDENTITY,
        scale = scale,
        boundingRadius = scale.length() * 0.5f,
        distanceMeters = 5f,
        screenFillPercent = 10f,
        inFrustum = true,
        cameraInsideBounds = false,
        geometryKind = "Prim",
        assetId = null,
        lod = null,
        skinningMode = "Static",
        meshAnomalySummary = null,
        labels = emptyList(),
        suspectScore = 0,
        faces = emptyList(),
    )

    @Test
    fun `SharedViewportPickCoordinator gates HUD hits and falls through HUD misses to 3D ray picking`() {
        val scene = SceneStore()
        val box = SimObject(localId = 101L, pcode = PCode.PRIM, position = Vec3(0f, 5f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        scene.putForTest(box)
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        var hudHitResult = true
        val hudControls = testHudControls(scene) { _, _, _, _ -> hudHitResult }
        hudControls.setHudVisible(900L, true)

        val queued = ArrayDeque<Runnable>()
        val worldHits = ArrayList<PickHit>()
        val coordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { CameraPose(Vec3(0f, 0f, 0f), Vec3(0f, 5f, 0f), Vec3(0f, 0f, 1f)) },
            targetProvider = { Vec3(0f, 5f, 0f) },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { false },
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { { hit -> worldHits += hit } },
            onDiagnosticPickProvider = { null },
            pickExecutor = Executor { queued.addLast(it) },
        )

        try {
            // 1. Invalid dimensions return false immediately
            assertFalse(coordinator.dispatchViewportTap(null, 50f, 50f, 0, 100) { it() })
            assertTrue(queued.isEmpty())

            // 2. HUD hit consumes tap and does not enqueue 3D pick
            assertTrue(coordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
            assertTrue(queued.isEmpty())

            // 3. HUD edit mode suppresses tap (returns false) and does not enqueue 3D pick
            hudControls.startEditingHud(900L)
            assertFalse(coordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
            assertTrue(queued.isEmpty())
            hudControls.hudEditLayoutMode = false

            // 4. HUD miss falls through to 3D ray picking and delivers PickHit
            hudHitResult = false
            assertTrue(coordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
            assertEquals(1, queued.size)
            queued.removeFirst().run()
            assertEquals(1, worldHits.size)
            assertEquals(101L, worldHits[0].obj.localId)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `SharedViewportPickCoordinator cancels stale in-flight picks when superseded by newer tap`() {
        val scene = SceneStore()
        val leftBox = SimObject(localId = 201L, pcode = PCode.PRIM, position = Vec3(-4f, 6f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        val rightBox = SimObject(localId = 202L, pcode = PCode.PRIM, position = Vec3(4f, 6f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        scene.putForTest(leftBox)
        scene.putForTest(rightBox)
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        val hudControls = testHudControls(scene) { _, _, _, _ -> false }

        val queued = ArrayDeque<Runnable>()
        val delivered = ArrayList<Long>()
        var activePose = CameraPose(Vec3(-4f, 0f, 0f), Vec3(-4f, 6f, 0f), Vec3(0f, 0f, 1f))
        val coordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { activePose },
            targetProvider = { Vec3(0f, 6f, 0f) },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { false },
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { { hit -> delivered += hit.obj.localId } },
            onDiagnosticPickProvider = { null },
            pickExecutor = Executor { queued.addLast(it) },
        )

        try {
            assertTrue(coordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
            activePose = CameraPose(Vec3(4f, 0f, 0f), Vec3(4f, 6f, 0f), Vec3(0f, 0f, 1f))
            assertTrue(coordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
            assertEquals(2, queued.size)

            // Running the stale first task must be ignored
            queued.removeFirst().run()
            assertTrue("Superseded pick must not deliver callback", delivered.isEmpty())

            // Running the latest task delivers only the second hit
            queued.removeFirst().run()
            assertEquals(listOf(202L), delivered)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `SharedViewportPickCoordinator resolves stereo eye viewports for tap, pickAtScreen, and pickCenter`() {
        val scene = SceneStore()
        val leftObj = SimObject(localId = 301L, pcode = PCode.PRIM, position = Vec3(-10f, 5f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        val rightObj = SimObject(localId = 302L, pcode = PCode.PRIM, position = Vec3(10f, 5f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        scene.putForTest(leftObj)
        scene.putForTest(rightObj)
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        val hudControls = testHudControls(scene) { _, _, _, _ -> false }

        val leftEye = CameraPose(Vec3(-10f, 0f, 0f), Vec3(-10f, 5f, 0f), Vec3(0f, 0f, 1f))
        val rightEye = CameraPose(Vec3(10f, 0f, 0f), Vec3(10f, 5f, 0f), Vec3(0f, 0f, 1f))
        val delivered = ArrayList<Long>()
        val coordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { true },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { leftEye to rightEye },
            lastCameraPoseProvider = { CameraPose(Vec3(0f, 0f, 0f), Vec3(0f, 5f, 0f), Vec3(0f, 0f, 1f)) },
            targetProvider = { Vec3(0f, 5f, 0f) },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { false },
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { { hit -> delivered += hit.obj.localId } },
            onDiagnosticPickProvider = { null },
            pickExecutor = Executor { it.run() },
        )

        try {
            // Left-eye half tap -> leftObj, right-eye half tap -> rightObj
            assertTrue(coordinator.dispatchViewportTap(null, 250f, 500f, 1000, 1000) { it() })
            assertTrue(coordinator.dispatchViewportTap(null, 750f, 500f, 1000, 1000) { it() })
            assertEquals(listOf(301L, 302L), delivered)

            // Synchronous pickAtScreen matches stereo eye mapping
            assertEquals(301L, coordinator.pickAtScreen(250f, 500f, 1000, 1000)?.obj?.localId)
            assertEquals(302L, coordinator.pickAtScreen(750f, 500f, 1000, 1000)?.obj?.localId)

            // Center reticle in stereo mode casts from left eye
            assertEquals(301L, coordinator.pickCenter(1000, 1000, 1f)?.obj?.localId)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `SharedViewportPickCoordinator hydrates diagnostic ray targets and toggles diagnosticPickMode in pickDiagnosticCenter`() {
        val scene = SceneStore()
        val boxPos = Vec3(0f, 5f, 0f)
        val box = SimObject(localId = 401L, pcode = PCode.PRIM, position = boxPos, scale = Vec3(2f, 2f, 2f), params = PrimParams())
        scene.putForTest(box)
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        val hudControls = testHudControls(scene) { _, _, _, _ -> false }

        var diagnosticMode = false
        val diagHits = ArrayList<List<DiagnosticPickHit>>()
        val targetEntity = RayTestableEntity(
            diagnostics = sampleDiagnosticObject(401L, boxPos, Vec3(2f, 2f, 2f)),
            worldCenter = boxPos,
            worldRot = Quat.IDENTITY,
            scale = Vec3(2f, 2f, 2f),
            boundingHalfExtents = Vec3(1f, 1f, 1f),
            faces = null,
        )
        val coordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { CameraPose(Vec3(0f, 0f, 0f), boxPos, Vec3(0f, 0f, 1f)) },
            targetProvider = { boxPos },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { diagnosticMode },
            setDiagnosticPickMode = { diagnosticMode = it },
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ ->
                assertTrue("diagnosticPickMode must be active while building diagnostic targets", diagnosticMode)
                listOf(SharedPendingRayTarget(targetEntity, box, 5f))
            },
            onWorldPickProvider = { null },
            onDiagnosticPickProvider = { { hits -> diagHits += hits } },
            pickExecutor = Executor { it.run() },
        )

        try {
            assertTrue(coordinator.pickDiagnosticCenter(null, 1000, 1000) { it() })
            assertFalse("pickDiagnosticCenter must restore diagnosticPickMode in finally", diagnosticMode)
            assertEquals(1, diagHits.size)
            assertEquals(1, diagHits[0].size)
            assertEquals(401L, diagHits[0][0].obj.localId)
            assertEquals("Triangle", diagHits[0][0].hitSource)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `SharedViewportPickCoordinator shutdown invalidates queued picks and shuts down executor service`() {
        val scene = SceneStore()
        val box = SimObject(localId = 501L, pcode = PCode.PRIM, position = Vec3(0f, 5f, 0f), scale = Vec3(2f, 2f, 2f), params = PrimParams())
        scene.putForTest(box)
        val pool = SharedRenderResourcePool()
        val support = SharedWorldPickingSupport(scene, pool, { 1f }, { _, _ -> null }, {}, { false }, { null })
        val hudControls = testHudControls(scene) { _, _, _, _ -> false }

        // 1. Queued pick suppressed after shutdown() even if executed manually
        val queued = ArrayDeque<Runnable>()
        val delivered = ArrayList<PickHit>()
        val manualCoordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { CameraPose(Vec3(0f, 0f, 0f), Vec3(0f, 5f, 0f), Vec3(0f, 0f, 1f)) },
            targetProvider = { Vec3(0f, 5f, 0f) },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { false },
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { { delivered += it } },
            onDiagnosticPickProvider = { null },
            pickExecutor = Executor { queued.addLast(it) },
        )
        assertTrue(manualCoordinator.dispatchViewportTap(null, 500f, 500f, 1000, 1000) { it() })
        manualCoordinator.shutdown()
        queued.removeFirst().run()
        assertTrue("shutdown() must increment pickGeneration and suppress queued callbacks", delivered.isEmpty())

        // 2. ExecutorService is shut down by shutdown()
        val executorService = Executors.newSingleThreadExecutor()
        val serviceCoordinator = SharedViewportPickCoordinator(
            scene = scene,
            cameraRig = CameraRig(),
            hudControls = hudControls,
            pickingSupport = support,
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isStereoHeadTrackingPaused = { false },
            lastStereoEyesProvider = { null },
            lastCameraPoseProvider = { CameraPose(Vec3(0f, 0f, 0f), Vec3(0f, 5f, 0f), Vec3(0f, 0f, 1f)) },
            targetProvider = { Vec3(0f, 5f, 0f) },
            fovDegreesProvider = { 60f },
            isDiagnosticPickMode = { false },
            setDiagnosticPickMode = {},
            ownLocalIdProvider = { null },
            selfAvatarIdProvider = { null },
            assetBlacklistProvider = { AssetBlacklistSnapshot.EMPTY },
            buildDiagnosticRayTargets = { _, _ -> emptyList() },
            onWorldPickProvider = { null },
            onDiagnosticPickProvider = { null },
            pickExecutor = executorService,
        )
        try {
            assertFalse(executorService.isShutdown)
            serviceCoordinator.shutdown()
            assertTrue("shutdown() must shut down the underlying ExecutorService", executorService.isShutdown)
        } finally {
            executorService.shutdownNow()
            pool.shutdown()
        }
    }

    // ---- Cross-backend delegation & drift prevention contract ----

    @Test
    fun `both renderers delegate all seven helpers to shared modules without picking drift`() {
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val hudControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedHudControlCoordinator.kt")
        val pickingSupport = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedWorldPickingSupport.kt")

        assertTrue("SharedHudControlCoordinator must use SharedWornHudTracker", hudControls.contains("SharedWornHudTracker("))

        for ((name, src) in listOf("WorldRenderer" to filament, "GlesWorldRenderer" to gles)) {
            assertTrue("$name must use SharedWorldPickingSupport", src.contains("SharedWorldPickingSupport("))
            assertTrue("$name must use SharedViewportPickCoordinator", src.contains("SharedViewportPickCoordinator("))
            assertTrue("$name must use SharedHudControlCoordinator", src.contains("SharedHudControlCoordinator("))
            assertTrue("$name must use SharedSurfaceFrameRateApplier", src.contains("SharedSurfaceFrameRateApplier("))
            assertTrue("$name must use SharedPredictivePreloadCoordinator", src.contains("SharedPredictivePreloadCoordinator("))
            assertTrue("$name must delegate isRiggedMeshObject", src.contains("= pickingSupport.isRiggedMeshObject(o)"))
            assertTrue("$name must delegate pickTransformForObject", src.contains("= pickingSupport.pickTransformForObject(o)"))
            assertTrue("$name must delegate cpuFacesForPick", src.contains("= pickingSupport.cpuFacesForPick(o, distance)"))
            assertTrue("$name must delegate dispatchViewportTap to SharedViewportPickCoordinator", src.contains("viewportPicker.dispatchViewportTap("))
            assertTrue("$name must delegate pickCenter to SharedViewportPickCoordinator", src.contains("viewportPicker.pickCenter("))
            assertTrue("$name must delegate pickDiagnosticCenter to SharedViewportPickCoordinator", src.contains("viewportPicker.pickDiagnosticCenter("))
            assertTrue("$name must delegate pick executor teardown to SharedViewportPickCoordinator", src.contains("viewportPicker.shutdown()"))
            assertFalse("$name must not keep a local pickExecutor field", src.contains("private val pickExecutor"))
            assertFalse("$name must not keep a local pickGeneration field", src.contains("private val pickGeneration"))
        }

        assertTrue(
            "SharedWorldPickingSupport must use cached WorldPicker.primFaces",
            pickingSupport.contains("WorldPicker.primFaces(o.params)"),
        )
        assertTrue(
            "SharedWorldPickingSupport must compute meshRadius as 0.5f * o.scale.length()",
            pickingSupport.contains("0.5f * o.scale.length()"),
        )
        assertFalse(
            "SharedWorldPickingSupport must not call uncached PrimVolume.build during picking",
            pickingSupport.contains("PrimVolume.build("),
        )
    }
}
