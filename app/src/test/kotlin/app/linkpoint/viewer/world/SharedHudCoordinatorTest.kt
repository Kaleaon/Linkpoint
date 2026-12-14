package app.linkpoint.viewer.world

import android.graphics.Rect
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPick
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import app.linkpoint.viewer.world.shared.SharedWorldPickingSupport
import app.linkpoint.viewer.world.shared.SharedWornHudTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SharedHudCoordinatorTest {

    private data class RecordedTouch(
        val phase: String,
        val localId: Long,
        val faceIndex: Int,
        val position: Vec3,
        val uv: Vec3,
        val st: Vec3,
    )

    private fun quadMeshFace(faceIndex: Int): MeshFace = MeshFace(
        faceIndex = faceIndex,
        positions = floatArrayOf(
            0f, -0.5f, -0.5f,
            0f, 0.5f, -0.5f,
            0f, 0.5f, 0.5f,
            0f, -0.5f, 0.5f,
        ),
        normals = floatArrayOf(
            -1f, 0f, 0f,
            -1f, 0f, 0f,
            -1f, 0f, 0f,
            -1f, 0f, 0f,
        ),
        uvs = floatArrayOf(
            0f,
            0f,
            1f,
            0f,
            1f,
            1f,
            0f,
            1f,
        ),
        indices = intArrayOf(0, 1, 2, 0, 2, 3),
    )

    // ---- 1. Sparse appearancesFor & ST calculation via HudLayout.pick ----

    @Test
    fun `appearancesFor builds sparse list indexed by faceIndex so HudLayout pick computes exact ST`() {
        val scene = SceneStore()
        val meshId = UUID.randomUUID()
        val face3Appearance = FaceAppearance(
            textureId = UUID.randomUUID(),
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2.0f,
            repeatV = 3.0f,
            glow = 0f,
            offsetU = 0.25f,
            offsetV = -0.15f,
            rotation = 0f,
        )
        val defaultAppearance = FaceAppearance(
            textureId = UUID.randomUUID(),
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1.0f,
            repeatV = 1.0f,
            glow = 0f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
        )
        val textures = TextureEntry(
            default = defaultAppearance,
            faces = mapOf(3 to face3Appearance),
        )
        val hudRoot = SimObject(
            localId = 100L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            position = Vec3(0f, 0f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.1f, 0.5f, 0.5f),
            sculpt = SculptInfo(assetId = meshId, type = 5),
            textures = textures,
        )
        scene.putForTest(hudRoot)

        val sparseFace = quadMeshFace(faceIndex = 3)
        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { id, lod ->
                if (id == meshId) LlMesh.Decoded(lod = lod, faces = listOf(sparseFace), hasSkin = false, skin = null) else null
            },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { it.params.hashCode() },
        )

        val sparseAppearances = coordinator.appearancesFor(hudRoot, listOf(sparseFace))
        assertEquals(4, sparseAppearances.size)
        assertNull(sparseAppearances[0])
        assertNull(sparseAppearances[1])
        assertNull(sparseAppearances[2])
        assertEquals(face3Appearance, sparseAppearances[3])

        val hit = coordinator.pickHud(
            hudRootId = 100L,
            transform = HudLayoutTransform(),
            x = 500f,
            y = 500f,
            viewWidth = 1000,
            viewHeight = 1000,
        )
        assertNotNull("Expected center ray to pick sparse face 3", hit)
        assertEquals(3, hit!!.pick.faceIndex)
        val expectedSt = HudLayout.stCoords(hit.pick.uv.x, hit.pick.uv.y, face3Appearance)
        assertEquals(expectedSt.x, hit.pick.st.x, 1e-4f)
        assertEquals(expectedSt.y, hit.pick.st.y, 1e-4f)
    }

    // ---- 2. Geometry signature inside fingerprint ----

    @Test
    fun `fingerprint reflects backend geometrySignature changes without transform changes`() {
        val scene = SceneStore()
        var sigVersion = 1
        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { o -> o.params.hashCode() * 31 + sigVersion },
        )

        val root = SimObject(localId = 10L, pcode = PCode.PRIM, params = PrimParams())
        val child = SimObject(localId = 11L, parentId = 10L, pcode = PCode.PRIM, params = PrimParams())
        val members = listOf(root, child)

        val fp1 = coordinator.fingerprint(root, members)
        sigVersion = 2
        val fp2 = coordinator.fingerprint(root, members)

        assertNotEquals("Fingerprint must change when backend geometrySignature changes", fp1, fp2)
    }

    // ---- 3. Permanent asset failure gating ----

    @Test
    fun `isPermanentAssetFailure distinguishes permanently failed meshes and sculpts from pending assets`() {
        val scene = SceneStore()
        val failedMeshId = UUID.randomUUID()
        val pendingMeshId = UUID.randomUUID()
        val failedSculptId = UUID.randomUUID()
        val pendingSculptId = UUID.randomUUID()

        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { it == failedMeshId },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { it == failedSculptId },
            lodFactorProvider = { 2.0f },
            geometrySignature = { 0 },
        )

        val failedMeshObj = SimObject(localId = 1L, sculpt = SculptInfo(failedMeshId, 5))
        val pendingMeshObj = SimObject(localId = 2L, sculpt = SculptInfo(pendingMeshId, 5))
        val failedSculptObj = SimObject(localId = 3L, sculpt = SculptInfo(failedSculptId, 1))
        val pendingSculptObj = SimObject(localId = 4L, sculpt = SculptInfo(pendingSculptId, 1))
        val regularPrim = SimObject(localId = 5L, pcode = PCode.PRIM)

        assertTrue(coordinator.isPermanentAssetFailure(failedMeshObj))
        assertFalse(coordinator.isPermanentAssetFailure(pendingMeshObj))
        assertTrue(coordinator.isPermanentAssetFailure(failedSculptObj))
        assertFalse(coordinator.isPermanentAssetFailure(pendingSculptObj))
        assertFalse(coordinator.isPermanentAssetFailure(regularPrim))
    }

    // ---- 4. Dynamic MeshLod selection ----

    @Test
    fun `selectMeshLodName and cpuFacesFor use dynamic MeshLod with meshRadius and lodFactorProvider`() {
        val scene = SceneStore()
        val meshId = UUID.randomUUID()
        var currentLodFactor = 0.5f
        val requestedLods = ArrayList<String>()

        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { id, lod ->
                if (id == meshId) {
                    requestedLods += lod
                    LlMesh.Decoded(lod = lod, faces = listOf(quadMeshFace(0)), hasSkin = false, skin = null)
                } else {
                    null
                }
            },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { currentLodFactor },
            geometrySignature = { 0 },
        )

        val meshObj = SimObject(
            localId = 42L,
            pcode = PCode.PRIM,
            scale = Vec3(0.2f, 0.4f, 0.3f),
            sculpt = SculptInfo(assetId = meshId, type = 5),
        )

        val expectedLow = MeshLod.selectLodName(0f, SharedWorldPickingSupport.meshRadius(meshObj), 0.5f)
        assertEquals(expectedLow, coordinator.selectMeshLodName(meshObj))
        assertNotNull(coordinator.cpuFacesFor(meshObj))

        currentLodFactor = 3.0f
        val expectedHigh = MeshLod.selectLodName(0f, SharedWorldPickingSupport.meshRadius(meshObj), 3.0f)
        assertEquals(expectedHigh, coordinator.selectMeshLodName(meshObj))
        assertNotNull(coordinator.cpuFacesFor(meshObj))

        assertEquals(listOf(expectedLow, expectedHigh), requestedLods)

        val avatarObj = SimObject(localId = 99L, pcode = PCode.AVATAR)
        assertNull("Avatars must not produce HUD CPU faces", coordinator.cpuFacesFor(avatarObj))
    }

    // ---- 5. TalkBack virtualNodes formatting, HUD button role, and activateVirtualPrim fallback ----

    @Test
    fun `virtualNodes formats TalkBack labels with knownName hoverText rootLabel link suffix and HUD button role`() {
        val scene = SceneStore()
        val rootUuid = UUID.randomUUID()
        val childUuid = UUID.randomUUID()
        val names = mapOf(
            rootUuid to "Dance HUD",
            childUuid to "Stop",
        )
        val root = SimObject(
            localId = 200L,
            fullId = rootUuid,
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
            position = Vec3(0f, 0f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 0.3f, 0.2f),
            text = "Main Menu",
        )
        val child = SimObject(
            localId = 201L,
            fullId = childUuid,
            parentId = 200L,
            pcode = PCode.PRIM,
            position = Vec3(0f, 0.1f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 0.1f, 0.1f),
            text = "All Animations",
        )
        scene.putForTest(root)
        scene.putForTest(child)

        val touches = ArrayList<RecordedTouch>()
        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = names::get,
            touchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("tap", localId, faceIndex, position, uv, st)
            },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { 0 },
        )

        val placements = listOf(
            HudPrimPlacement(root, Vec3.ZERO, Quat.IDENTITY),
            HudPrimPlacement(child, Vec3(0f, 0.1f, 0f), Quat.IDENTITY),
        )
        val extents = HudLayout.extents(placements)!!
        coordinator.publishSnapshots(listOf(200L)) { id -> if (id == 200L) placements to extents else null }

        val nodes = coordinator.virtualNodes(
            visibleIds = listOf(200L),
            transformFor = { HudLayoutTransform() },
            viewWidth = 1080,
            viewHeight = 1920,
        )
        assertEquals(2, nodes.size)
        val byId = nodes.associateBy { it.localId }
        assertEquals("Dance HUD: Main Menu (Dance HUD, Link 1)", byId[200L]!!.label)
        assertEquals("Stop: All Animations (Dance HUD, Link 2)", byId[201L]!!.label)
        assertEquals("HUD button", byId[200L]!!.roleDescription)
        assertEquals("HUD button", byId[201L]!!.roleDescription)

        // Verify activateVirtualPrim fallback uses HudLayout.stCoords when mesh geometry is streaming
        val meshAssetId = UUID.randomUUID()
        val face0 = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2f,
            repeatV = 0.5f,
            glow = 0f,
            offsetU = 0.1f,
            offsetV = -0.2f,
        )
        val streamingMeshPrim = SimObject(
            localId = 202L,
            parentId = 200L,
            pcode = PCode.PRIM,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 0.2f, 0.2f),
            sculpt = SculptInfo(meshAssetId, 5),
            textures = TextureEntry(default = face0, faces = emptyMap()),
        )
        scene.putForTest(streamingMeshPrim)
        val streamingPlacements = listOf(
            HudPrimPlacement(root, Vec3.ZERO, Quat.IDENTITY),
            HudPrimPlacement(streamingMeshPrim, Vec3.ZERO, Quat.IDENTITY),
        )
        coordinator.publishSnapshots(listOf(200L)) { streamingPlacements to HudLayout.extents(streamingPlacements) }

        val activated = coordinator.activateVirtualPrim(
            visibleIds = listOf(200L),
            transformFor = { HudLayoutTransform() },
            localId = 202L,
            centerX = 540f,
            centerY = 960f,
            viewWidth = 1080,
            viewHeight = 1920,
        )
        assertTrue(activated)
        assertEquals(1, touches.size)
        assertEquals(202L, touches[0].localId)
        assertEquals(0, touches[0].faceIndex)
        assertEquals(Vec3(0.5f, 0.5f, 0f), touches[0].uv)
        val expectedFallbackSt = HudLayout.stCoords(0.5f, 0.5f, face0)
        assertEquals(expectedFallbackSt.x, touches[0].st.x, 1e-4f)
        assertEquals(expectedFallbackSt.y, touches[0].st.y, 1e-4f)

        coordinator.clearSnapshots()
    }

    // ---- 6. SharedHudControlCoordinator unified tap guard & touch-grab lifecycle ----

    @Test
    fun `dispatchHudTap unifies visibleHudIds guard, suppresses in edit mode, and falls through on miss`() {
        val scene = SceneStore()
        val multiHudState = MultiHudState()
        val haptics = ArrayList<HapticEffect>()
        var tapResult = true
        var tapInvocations = 0

        val controls = SharedHudControlCoordinator(
            multiHudState = multiHudState,
            wornHudTracker = SharedWornHudTracker(scene) { null },
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isDiagnosticPickMode = { false },
            surfaceProvider = { null },
            invalidateVirtualNodes = {},
            performHaptic = { _, effect -> haptics += effect },
            focusedHudNodeProvider = { null },
            surfaceSizeProvider = { 1000 to 1000 },
            pickAt = { _, _, _, _ -> null },
            pickHud = { _, _, _, _, _ -> null },
            onTap = { _, _, _, _ ->
                tapInvocations++
                tapResult
            },
            activateVirtualPrim = { _, _, _, _, _ -> false },
            beginTouchObject = { _, _, _, _, _ -> true },
            updateTouchObject = { _, _, _, _, _ -> },
            endTouchObject = { _, _, _, _, _ -> },
        )

        // 1. No visible HUDs -> returns null (fall through to 3D world picking)
        assertNull(controls.dispatchHudTap(null, 500f, 500f, 1000, 1000, isDiagnosticPick = false))
        assertEquals(0, tapInvocations)

        // 2. Visible HUD + tap hits -> returns true and triggers HUD_TAP haptic
        controls.setHudVisible(300L, true)
        assertEquals(true, controls.dispatchHudTap(null, 500f, 500f, 1000, 1000, isDiagnosticPick = false))
        assertEquals(1, tapInvocations)
        assertEquals(listOf(HapticEffect.HUD_TAP), haptics)

        // 3. Visible HUD + tap misses -> returns null (fall through to 3D world picking)
        tapResult = false
        assertNull(controls.dispatchHudTap(null, 10f, 10f, 1000, 1000, isDiagnosticPick = false))
        assertEquals(2, tapInvocations)

        // 4. Adjust HUD edit mode suppresses tap (returns false without calling onTap)
        controls.startEditingHud(300L)
        assertEquals(false, controls.dispatchHudTap(null, 500f, 500f, 1000, 1000, isDiagnosticPick = false))
        assertEquals(2, tapInvocations)

        // 5. Diagnostic pick mode bypasses HUD guard (returns null)
        assertNull(controls.dispatchHudTap(null, 500f, 500f, 1000, 1000, isDiagnosticPick = true))
        assertEquals(2, tapInvocations)
    }

    @Test
    fun `touch grab lifecycle streams begin update end and cancels when HUD is hidden or edited`() {
        val scene = SceneStore()
        val multiHudState = MultiHudState()
        val touches = ArrayList<RecordedTouch>()
        val haptics = ArrayList<HapticEffect>()
        var invalidations = 0
        val hudCenterPoint = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!

        val initialHit = HudPickHit(
            hudRootId = 400L,
            point = hudCenterPoint,
            pick = HudPick(401L, 2, Vec3(0f, 0.1f, 0.1f), Vec3(0.2f, 0.3f, 0f), Vec3(0.2f, 0.3f, 0f), 0.1f),
            position = Vec3(0f, 0.1f, 0.1f),
        )
        val movedHit = HudPickHit(
            hudRootId = 400L,
            point = hudCenterPoint,
            pick = HudPick(401L, 2, Vec3(0f, 0.2f, 0.2f), Vec3(0.6f, 0.7f, 0f), Vec3(0.6f, 0.7f, 0f), 0.1f),
            position = Vec3(0f, 0.2f, 0.2f),
        )
        var repickResult: HudPickHit? = movedHit

        val controls = SharedHudControlCoordinator(
            multiHudState = multiHudState,
            wornHudTracker = SharedWornHudTracker(scene) { null },
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isDiagnosticPickMode = { false },
            surfaceProvider = { null },
            invalidateVirtualNodes = { invalidations++ },
            performHaptic = { _, effect -> haptics += effect },
            focusedHudNodeProvider = {
                VirtualWorldNode(
                    virtualId = WorldSurfaceView.hudVirtualId(401L),
                    boundsInParent = Rect(0, 0, 100, 100),
                    label = "Btn",
                    roleDescription = "HUD button",
                    isHudPrim = true,
                    localId = 401L,
                    centerXPx = 50f,
                    centerYPx = 50f,
                    hitPriority = 1f,
                )
            },
            surfaceSizeProvider = { 1000 to 1000 },
            pickAt = { _, _, _, _ -> initialHit },
            pickHud = { _, _, _, _, _ -> repickResult },
            onTap = { _, _, _, _ -> true },
            activateVirtualPrim = { localId, _, _, _, _ -> localId == 401L },
            beginTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("begin", localId, faceIndex, position, uv, st)
                true
            },
            updateTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("update", localId, faceIndex, position, uv, st)
            },
            endTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("end", localId, faceIndex, position, uv, st)
            },
        )

        controls.setHudVisible(400L, true)
        assertTrue(controls.onHudGrabDown(null, 1000, 1000, 500f, 500f))
        assertEquals(initialHit, controls.activeHudGrab)
        assertEquals(listOf(HapticEffect.HUD_TAP), haptics)

        controls.onHudGrabMove(1000, 1000, 520f, 480f)
        assertEquals(movedHit, controls.activeHudGrab)

        // Repick miss falls back to HudLayout.touchPosition while preserving face/UV/ST
        repickResult = null
        controls.onHudGrabUp(1000, 1000, 540f, 460f)
        assertNull(controls.activeHudGrab)

        assertEquals(listOf("begin", "update", "end"), touches.map { it.phase })
        assertEquals(401L, touches[2].localId)
        assertEquals(2, touches[2].faceIndex)

        // Hiding a HUD with an active grab cancels it cleanly
        assertTrue(controls.onHudGrabDown(null, 1000, 1000, 500f, 500f))
        controls.setHudVisible(400L, false)
        assertNull(controls.activeHudGrab)
        assertEquals("end", touches.last().phase)

        // Focused HUD prim activation triggers haptic
        controls.setHudVisible(400L, true)
        assertTrue(controls.activateFocusedHudPrim())
        assertTrue(invalidations > 0)
    }

    @Test
    fun `onHudPan moves compact and large HUDs by identical view-space distance`() {
        val scene = SceneStore()
        val multiHudState = MultiHudState()
        val controls = SharedHudControlCoordinator(
            multiHudState = multiHudState,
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
            onTap = { _, _, _, _ -> false },
            activateVirtualPrim = { _, _, _, _, _ -> false },
            beginTouchObject = { _, _, _, _, _ -> false },
            updateTouchObject = { _, _, _, _, _ -> },
            endTouchObject = { _, _, _, _, _ -> },
        )

        val compactExtents = HudLayout.extents(
            listOf(
                HudPrimPlacement(
                    SimObject(localId = 501L, scale = Vec3(0.01f, 0.05f, 0.05f)),
                    Vec3.ZERO,
                    Quat.IDENTITY,
                ),
            ),
        )!!
        val largeExtents = HudLayout.extents(
            listOf(
                HudPrimPlacement(
                    SimObject(localId = 502L, scale = Vec3(0.5f, 2.0f, 1.5f)),
                    Vec3.ZERO,
                    Quat.IDENTITY,
                ),
            ),
        )!!

        val viewHeight = 1000
        val panDx = 150f
        val panDy = -100f
        val expectedDeltaViewX = panDx / (viewHeight / 2f)
        val expectedDeltaViewY = -panDy / (viewHeight / 2f)

        controls.setHudVisible(501L, true)
        controls.setHudVisible(502L, true)

        controls.startEditingHud(501L)
        val compactBefore = HudLayout.applyMatrix(
            HudLayout.fitMatrix(compactExtents, 1f, controls.hudOffsetX, controls.hudOffsetY),
            Vec3(compactExtents.min.x, compactExtents.centreY, compactExtents.centreZ),
        )
        controls.onHudPan(panDx, panDy, viewHeight)
        val compactAfter = HudLayout.applyMatrix(
            HudLayout.fitMatrix(compactExtents, 1f, controls.hudOffsetX, controls.hudOffsetY),
            Vec3(compactExtents.min.x, compactExtents.centreY, compactExtents.centreZ),
        )

        controls.startEditingHud(502L)
        val largeBefore = HudLayout.applyMatrix(
            HudLayout.fitMatrix(largeExtents, 1f, controls.hudOffsetX, controls.hudOffsetY),
            Vec3(largeExtents.min.x, largeExtents.centreY, largeExtents.centreZ),
        )
        controls.onHudPan(panDx, panDy, viewHeight)
        val largeAfter = HudLayout.applyMatrix(
            HudLayout.fitMatrix(largeExtents, 1f, controls.hudOffsetX, controls.hudOffsetY),
            Vec3(largeExtents.min.x, largeExtents.centreY, largeExtents.centreZ),
        )

        assertEquals(expectedDeltaViewX, compactAfter.x - compactBefore.x, 1e-5f)
        assertEquals(expectedDeltaViewY, compactAfter.y - compactBefore.y, 1e-5f)
        assertEquals(compactAfter.x - compactBefore.x, largeAfter.x - largeBefore.x, 1e-5f)
        assertEquals(compactAfter.y - compactBefore.y, largeAfter.y - largeBefore.y, 1e-5f)
    }

    @Test
    fun `pickAt order matches rendered Z order for stacked thick HUDs and keeps invisible click targets pickable`() {
        val scene = SceneStore()
        val backHud = SimObject(
            localId = 601L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.4f, 0.4f),
        )
        val frontInvisibleFace = FaceAppearance(
            textureId = AvatarTextureSlots.IMG_INVISIBLE,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val frontHud = SimObject(
            localId = 602L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.4f, 0.4f),
            textures = TextureEntry(default = frontInvisibleFace, faces = emptyMap()),
        )
        scene.putForTest(backHud)
        scene.putForTest(frontHud)

        val coordinator = SharedHudPassCoordinator(
            scene = scene,
            knownName = { null },
            touchObject = { _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2.0f },
            geometrySignature = { it.params.hashCode() },
        )

        val visibleIds = listOf(601L, 602L)
        val backSnap = coordinator.snapshotFor(601L)!!
        val frontSnap = coordinator.snapshotFor(602L)!!

        // Verify rendered Z slabs match visibleIds stacking order (602L strictly in front of 601L).
        val backFit = HudLayout.fitMatrix(
            extents = backSnap.extents,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
            zOffset = 0 * SharedHudPassCoordinator.HUD_LAYER_Z_STEP,
            maxDepth = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
        )
        val frontFit = HudLayout.fitMatrix(
            extents = frontSnap.extents,
            userScale = 1f,
            offsetH = 0f,
            offsetV = 0f,
            zOffset = 1 * SharedHudPassCoordinator.HUD_LAYER_Z_STEP,
            maxDepth = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
        )
        val backMaxZ = HudLayout.applyMatrix(backFit, Vec3(backSnap.extents.min.x, 0f, 0f)).z
        val frontMinZ = HudLayout.applyMatrix(frontFit, Vec3(frontSnap.extents.max.x, 0f, 0f)).z
        assertTrue("Front HUD slab ($frontMinZ) must sit strictly in front of back HUD ($backMaxZ)", frontMinZ > backMaxZ)

        // Tap at viewport center must hit the front-most HUD (602L) even though its texture is IMG_INVISIBLE.
        val hit = coordinator.pickAt(
            visibleIds = visibleIds,
            transformFor = { HudLayoutTransform() },
            x = 500f,
            y = 500f,
            viewWidth = 1000,
            viewHeight = 1000,
        )
        assertNotNull("Expected center tap to pick front invisible click-catcher HUD", hit)
        assertEquals(602L, hit!!.hudRootId)
        assertEquals(602L, hit.pick.localId)
    }

    @Test
    fun `cross-prim drag stays locked to initial prim on move, release, and cancel`() {
        val scene = SceneStore()
        val multiHudState = MultiHudState()
        val touches = ArrayList<RecordedTouch>()
        val hudCenterPoint = AttachmentPoint.of(AttachmentPoint.HUD_CENTER)!!

        val initialHit = HudPickHit(
            hudRootId = 400L,
            point = hudCenterPoint,
            pick = HudPick(401L, 2, Vec3(0f, 0.1f, 0.1f), Vec3(0.2f, 0.3f, 0f), Vec3(0.25f, 0.35f, 0f), 0.1f),
            position = Vec3(0f, 0.1f, 0.1f),
        )
        val otherPrimHit = HudPickHit(
            hudRootId = 400L,
            point = hudCenterPoint,
            pick = HudPick(402L, 5, Vec3(0f, 0.4f, 0.4f), Vec3(0.8f, 0.9f, 0f), Vec3(0.85f, 0.95f, 0f), 0.1f),
            position = Vec3(0f, 0.4f, 0.4f),
        )
        val samePrimUpdatedHit = HudPickHit(
            hudRootId = 400L,
            point = hudCenterPoint,
            pick = HudPick(401L, 3, Vec3(0f, 0.15f, 0.15f), Vec3(0.5f, 0.6f, 0f), Vec3(0.55f, 0.65f, 0f), 0.1f),
            position = Vec3(0f, 0.15f, 0.15f),
        )
        var repickResult: HudPickHit? = otherPrimHit

        val controls = SharedHudControlCoordinator(
            multiHudState = multiHudState,
            wornHudTracker = SharedWornHudTracker(scene) { null },
            isDestroyed = { false },
            isStereoPreviewEnabled = { false },
            isDiagnosticPickMode = { false },
            surfaceProvider = { null },
            invalidateVirtualNodes = {},
            performHaptic = { _, _ -> },
            focusedHudNodeProvider = { null },
            surfaceSizeProvider = { 1000 to 1000 },
            pickAt = { _, _, _, _ -> initialHit },
            pickHud = { _, _, _, _, _ -> repickResult },
            onTap = { _, _, _, _ -> true },
            activateVirtualPrim = { _, _, _, _, _ -> false },
            beginTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("begin", localId, faceIndex, position, uv, st)
                true
            },
            updateTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("update", localId, faceIndex, position, uv, st)
            },
            endTouchObject = { localId, faceIndex, position, uv, st ->
                touches += RecordedTouch("end", localId, faceIndex, position, uv, st)
            },
        )

        controls.setHudVisible(400L, true)
        assertTrue(controls.onHudGrabDown(null, 1000, 1000, 500f, 500f))

        // Dragging onto another prim keeps activeHudGrab locked to 401L and uses live touchPosition
        repickResult = otherPrimHit
        controls.onHudGrabMove(1000, 1000, 600f, 400f)
        val expectedCrossPos = HudLayout.touchPosition(hudCenterPoint, 600f, 400f, 1000f, 1000f)
        assertEquals(401L, controls.activeHudGrab?.pick?.localId)
        assertEquals(2, controls.activeHudGrab?.pick?.faceIndex)
        assertEquals(expectedCrossPos, controls.activeHudGrab?.position)
        val crossMoveTouch = touches.last()
        assertEquals("update", crossMoveTouch.phase)
        assertEquals(401L, crossMoveTouch.localId)
        assertEquals(2, crossMoveTouch.faceIndex)
        assertEquals(initialHit.pick.uv, crossMoveTouch.uv)
        assertEquals(initialHit.pick.st, crossMoveTouch.st)
        assertEquals(expectedCrossPos, crossMoveTouch.position)

        // Moving back onto the initial prim updates face, UV, and ST
        repickResult = samePrimUpdatedHit
        controls.onHudGrabMove(1000, 1000, 520f, 480f)
        assertEquals(samePrimUpdatedHit, controls.activeHudGrab)
        val sameMoveTouch = touches.last()
        assertEquals(401L, sameMoveTouch.localId)
        assertEquals(3, sameMoveTouch.faceIndex)
        assertEquals(samePrimUpdatedHit.pick.uv, sameMoveTouch.uv)
        assertEquals(samePrimUpdatedHit.pick.st, sameMoveTouch.st)

        // Releasing over another prim still releases 401L with its last valid face/UV/ST
        repickResult = otherPrimHit
        controls.onHudGrabUp(1000, 1000, 650f, 350f)
        assertNull(controls.activeHudGrab)
        val expectedUpPos = HudLayout.touchPosition(hudCenterPoint, 650f, 350f, 1000f, 1000f)
        val upTouch = touches.last()
        assertEquals("end", upTouch.phase)
        assertEquals(401L, upTouch.localId)
        assertEquals(3, upTouch.faceIndex)
        assertEquals(samePrimUpdatedHit.pick.uv, upTouch.uv)
        assertEquals(samePrimUpdatedHit.pick.st, upTouch.st)
        assertEquals(expectedUpPos, upTouch.position)

        // Cancelling after a cross-prim move also releases the original prim
        assertTrue(controls.onHudGrabDown(null, 1000, 1000, 500f, 500f))
        repickResult = otherPrimHit
        controls.onHudGrabMove(1000, 1000, 700f, 300f)
        controls.cancelActiveHudGrab()
        assertNull(controls.activeHudGrab)
        val cancelTouch = touches.last()
        assertEquals("end", cancelTouch.phase)
        assertEquals(401L, cancelTouch.localId)
        assertEquals(2, cancelTouch.faceIndex)
    }
}
