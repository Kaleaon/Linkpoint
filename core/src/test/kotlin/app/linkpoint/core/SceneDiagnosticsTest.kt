package app.linkpoint.core

import app.linkpoint.core.diagnostics.AssetFetcherTelemetry
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.diagnostics.DrawnFaceDiagnostics
import app.linkpoint.core.diagnostics.FramePerformanceTelemetry
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.NetworkTelemetry
import app.linkpoint.core.diagnostics.RayTestableEntity
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.RenderPipelineTelemetry
import app.linkpoint.core.diagnostics.SceneDiagnosticLabel
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.diagnostics.SceneObjectCategory
import app.linkpoint.core.diagnostics.SceneObjectDiagnostics
import app.linkpoint.core.diagnostics.ScreenCoverageMetrics
import app.linkpoint.core.diagnostics.TextureStreamerTelemetry
import app.linkpoint.core.diagnostics.ThermalGovernorTelemetry
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.StereoConfig
import app.linkpoint.core.scene.Vec3
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SceneDiagnosticsTest {

    @Test
    fun `render debug filter gates mouselook self avatar and attachments, layers, and isolation`() {
        val defaultFilter = RenderDebugFilter()
        assertFalse(defaultFilter.hasActiveOverrides)
        assertFalse(
            defaultFilter.shouldDrawObject(
                localId = 10L,
                isAvatar = true,
                isSelfAvatar = true,
                isAttachment = false,
                isSelfAttachment = false,
                isMesh = false,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
            ),
        )
        assertFalse(
            defaultFilter.shouldDrawObject(
                localId = 11L,
                isAvatar = false,
                isSelfAvatar = false,
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
            ),
        )
        assertTrue(
            defaultFilter.shouldDrawObject(
                localId = 12L,
                isAvatar = false,
                isSelfAvatar = false,
                isAttachment = true,
                isSelfAttachment = false,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
            ),
        )

        val isolated = defaultFilter.copy(isolatedLocalId = 11L, showMeshes = false)
        assertTrue(isolated.hasActiveOverrides)
        assertTrue(
            isolated.shouldDrawObject(
                localId = 11L,
                isAvatar = false,
                isSelfAvatar = false,
                isAttachment = true,
                isSelfAttachment = true,
                isMesh = true,
                isSculpt = false,
                isPrim = false,
                isMouselook = true,
            ),
        )
        assertFalse(
            isolated.shouldDrawObject(
                localId = 99L,
                isAvatar = false,
                isSelfAvatar = false,
                isAttachment = false,
                isSelfAttachment = false,
                isMesh = false,
                isSculpt = false,
                isPrim = true,
                isMouselook = false,
            ),
        )
    }

    @Test
    fun `attachment point classifies exact 14 head-region slots and excludes non-head and HUD slots`() {
        val expectedHeadRegionIds = setOf(2, 11, 12, 13, 14, 15, 16, 17, 47, 48, 49, 50, 51, 52)
        assertEquals(14, expectedHeadRegionIds.size)
        for (id in expectedHeadRegionIds) {
            assertTrue("Expected attachment point $id to be head-region", AttachmentPoint.isHeadRegion(id))
            assertFalse("Head-region point $id must not be HUD", AttachmentPoint.isHud(id))
        }
        // Non-head body points: chest, hands, feet, spine, pelvis, arms, legs, neck (39), avatar center (40), etc.
        val sampleNonHeadIds = listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 39, 40, 41, 42, 43, 44, 45, 46, 53, 54, 55)
        for (id in sampleNonHeadIds) {
            assertFalse("Expected non-head attachment point $id to be false", AttachmentPoint.isHeadRegion(id))
        }
        // HUD slots (31..38) must never be classified as head-region.
        for (hudId in 31..38) {
            assertTrue(AttachmentPoint.isHud(hudId))
            assertFalse("Expected HUD slot $hudId not to be head-region", AttachmentPoint.isHeadRegion(hudId))
        }
        val allMatched = AttachmentPoint.ALL.filter { AttachmentPoint.isHeadRegion(it.id) }.map { it.id }.toSet()
        assertEquals(expectedHeadRegionIds, allMatched)
    }

    @Test
    fun `mouselook visibility modes gate self avatar, head-region vs body attachments, other avatars, and isolation`() {
        val hideAll = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_ALL)
        val hideHead = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)
        val showAll = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.SHOW_ALL)

        assertTrue(hideAll.hideSelfInMouselook)
        assertTrue(hideHead.hideSelfInMouselook)
        assertFalse(showAll.hideSelfInMouselook)

        // Self avatar in Mouselook
        assertFalse(hideAll.shouldDrawObject(1L, isAvatar = true, isSelfAvatar = true, isAttachment = false, isSelfAttachment = false, isMesh = false, isSculpt = false, isPrim = false, isMouselook = true))
        assertTrue(hideHead.shouldDrawObject(1L, isAvatar = true, isSelfAvatar = true, isAttachment = false, isSelfAttachment = false, isMesh = false, isSculpt = false, isPrim = false, isMouselook = true))
        assertTrue(showAll.shouldDrawObject(1L, isAvatar = true, isSelfAvatar = true, isAttachment = false, isSelfAttachment = false, isMesh = false, isSculpt = false, isPrim = false, isMouselook = true))

        // Self head-region attachments (e.g., Skull = 2, Jaw = 47, Tongue = 52)
        for (headSlot in AttachmentPoint.HEAD_REGION_IDS) {
            assertFalse(hideAll.shouldDrawObject(2L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = headSlot))
            assertFalse(hideHead.shouldDrawObject(2L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = headSlot))
            assertTrue(showAll.shouldDrawObject(2L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = headSlot))
            // Outside Mouselook, head-region attachments remain visible in all modes.
            assertTrue(hideHead.shouldDrawObject(2L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = false, attachmentPoint = headSlot))
        }

        // Non-head self body attachments (Right Hand = 6, Chest = 1, Neck = 39, Avatar Center = 40)
        for (bodySlot in listOf(1, 5, 6, 10, 19, 26, 39, 40)) {
            assertFalse(hideAll.shouldDrawObject(3L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = bodySlot))
            assertTrue(hideHead.shouldDrawObject(3L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = bodySlot))
            assertTrue(showAll.shouldDrawObject(3L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = bodySlot))
        }

        // Other avatars and their head attachments are never hidden by Mouselook self visibility
        assertTrue(hideAll.shouldDrawObject(4L, isAvatar = true, isSelfAvatar = false, isAttachment = false, isSelfAttachment = false, isMesh = false, isSculpt = false, isPrim = false, isMouselook = true))
        assertTrue(hideHead.shouldDrawObject(5L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = false, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = 2))

        // isolatedLocalId overrides HIDE_HEAD_ONLY even for head-region self attachments
        val isolatedHead = hideHead.copy(isolatedLocalId = 2L)
        assertTrue(isolatedHead.shouldDrawObject(2L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = 2))
        assertFalse(isolatedHead.shouldDrawObject(3L, isAvatar = false, isSelfAvatar = false, isAttachment = true, isSelfAttachment = true, isMesh = true, isSculpt = false, isPrim = false, isMouselook = true, attachmentPoint = 6))

        // Classic system avatar face hiding in HIDE_HEAD_ONLY Mouselook
        assertTrue(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.HEAD_BAKED, isMouselook = true))
        assertTrue(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.EYES_BAKED, isMouselook = true))
        assertFalse(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.UPPER_BAKED, isMouselook = true))
        assertFalse(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.LOWER_BAKED, isMouselook = true))
        assertFalse(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.HEAD_BAKED, isMouselook = false))
        assertFalse(hideHead.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = false, bakedSlot = AvatarTextureSlots.HEAD_BAKED, isMouselook = true))
        assertFalse(showAll.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.HEAD_BAKED, isMouselook = true))
        assertFalse(hideAll.shouldHideClassicAvatarSlotInMouselook(isSelfAvatar = true, bakedSlot = AvatarTextureSlots.HEAD_BAKED, isMouselook = true))
    }

    @Test
    fun `avatar rig classifies mHead and descendants as head-region joints while excluding neck and body`() {
        val expectedHeadJoints = listOf(
            "mHead",
            "mSkull",
            "mEyeLeft",
            "mEyeRight",
            "HEAD",
            "mFaceRoot",
            "mFaceJaw",
            "mFaceChin",
            "mFaceTongueTip",
            "mFaceEar2Left",
            "mFaceEyeLidUpperRight",
            "mFaceForeheadCenter",
        )
        for (joint in expectedHeadJoints) {
            assertTrue("Expected $joint to be head-region", AvatarRig.isHeadRegionJoint(joint))
        }
        val expectedNonHeadJoints = listOf(
            "mNeck",
            "NECK",
            "mChest",
            "CHEST",
            "mTorso",
            "mPelvis",
            "PELVIS",
            "mCollarLeft",
            "mWristRight",
            "mHandThumb1Left",
            "mWingsRoot",
            "mTail1",
            "UnknownCustomBone",
        )
        for (joint in expectedNonHeadJoints) {
            assertFalse("Expected $joint not to be head-region", AvatarRig.isHeadRegionJoint(joint))
        }
        // Every Bento mFace* joint in AvatarRig.JOINTS must be classified as head-region.
        val faceJoints = AvatarRig.JOINTS.filter { it.name.startsWith("mFace") }
        assertTrue("Expected Bento mFace* joints in AvatarRig.JOINTS", faceJoints.isNotEmpty())
        for (joint in faceJoints) {
            assertTrue("Expected Bento face joint ${joint.name} to be head-region", AvatarRig.isHeadRegionJoint(joint.name))
        }
    }

    @Test
    fun `decoded mesh classifies head-weighted rigged meshes and rejects zero or minor neck-seam weights`() {
        fun identityMatrix() = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )

        fun riggedMesh(
            jointNames: List<String>,
            skinJoints: IntArray,
            skinWeights: FloatArray,
        ): LlMesh.Decoded {
            val vertexCount = skinJoints.size / 4
            val face = MeshFace(
                faceIndex = 0,
                positions = FloatArray(vertexCount * 3),
                normals = FloatArray(vertexCount * 3),
                uvs = FloatArray(vertexCount * 2),
                indices = intArrayOf(0, 1, 2),
                skinJoints = skinJoints,
                skinWeights = skinWeights,
            )
            val skin = LlMesh.MeshSkin(
                jointNames = jointNames,
                bindShape = identityMatrix(),
                inverseBind = List(jointNames.size) { identityMatrix() },
                altInverseBind = null,
                pelvisOffset = null,
            )
            return LlMesh.Decoded(lod = "high_lod", faces = listOf(face), hasSkin = true, skin = skin)
        }

        // Unrigged mesh is never head-rigged.
        val unrigged = LlMesh.Decoded(
            lod = "high_lod",
            faces = listOf(MeshFace(0, FloatArray(9), FloatArray(9), FloatArray(6), intArrayOf(0, 1, 2))),
            hasSkin = false,
            skin = null,
        )
        assertFalse(unrigged.isRiggedHeadRegion)

        // Mesh head weighted to mHead and Bento mFaceJaw -> true.
        val headMesh = riggedMesh(
            jointNames = listOf("mNeck", "mHead", "mFaceJaw"),
            skinJoints = intArrayOf(
                1, 0, 0, 0,
                2, 0, 0, 0,
                1, 2, 0, 0,
            ),
            skinWeights = floatArrayOf(
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                0.5f, 0.5f, 0f, 0f,
            ),
        )
        assertTrue(headMesh.isRiggedHeadRegion)

        // Non-head clothing exporting mHead in jointNames with zero vertex weight -> false.
        val pantsWithUnusedHeadBone = riggedMesh(
            jointNames = listOf("mPelvis", "mHipLeft", "mHead"),
            skinJoints = intArrayOf(
                0, 2, 0, 0,
                1, 2, 0, 0,
                0, 1, 0, 0,
            ),
            skinWeights = floatArrayOf(
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                0.5f, 0.5f, 0f, 0f,
            ),
        )
        assertFalse(pantsWithUnusedHeadBone.isRiggedHeadRegion)

        // Mesh body with small neck-seam blend weight on mHead (< 0.25f) -> false.
        // 4 vertices: 3 torso (1.0 mChest), 1 neck seam (0.8 mNeck + 0.2 mHead) => head share = 0.2 / 4.0 = 0.05.
        val meshBodyWithNeckSeam = riggedMesh(
            jointNames = listOf("mChest", "mNeck", "mHead"),
            skinJoints = intArrayOf(
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                1, 2, 0, 0,
            ),
            skinWeights = floatArrayOf(
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f,
                0.8f, 0.2f, 0f, 0f,
            ),
        )
        assertFalse(meshBodyWithNeckSeam.isRiggedHeadRegion)

        // Exact threshold (0.25 head weight share) -> true.
        val exactThresholdMesh = riggedMesh(
            jointNames = listOf("mChest", "mHead"),
            skinJoints = intArrayOf(
                0, 1, 0, 0,
                0, 1, 0, 0,
                0, 1, 0, 0,
            ),
            skinWeights = floatArrayOf(
                0.75f, 0.25f, 0f, 0f,
                0.75f, 0.25f, 0f, 0f,
                0.75f, 0.25f, 0f, 0f,
            ),
        )
        assertTrue(exactThresholdMesh.isRiggedHeadRegion)
    }

    @Test
    fun `render debug filter hides self rigged head attachments on non-head slots in HIDE_HEAD_ONLY mouselook`() {
        val hideHead = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY)
        val showAll = RenderDebugFilter(mouselookSelfVisibility = MouselookSelfVisibility.SHOW_ALL)
        val avatarCenterSlot = 40
        val pelvisSlot = 10

        // Self rigged head mesh worn on Avatar Center or Pelvis is hidden in HIDE_HEAD_ONLY mouselook.
        for (slot in listOf(avatarCenterSlot, pelvisSlot)) {
            assertFalse(
                hideHead.shouldDrawObject(
                    localId = 100L,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = true,
                    isSelfAttachment = true,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = true,
                    attachmentPoint = slot,
                    isRiggedHeadAttachment = true,
                ),
            )
            // Visible outside mouselook.
            assertTrue(
                hideHead.shouldDrawObject(
                    localId = 100L,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = true,
                    isSelfAttachment = true,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = false,
                    attachmentPoint = slot,
                    isRiggedHeadAttachment = true,
                ),
            )
            // Visible in SHOW_ALL mouselook.
            assertTrue(
                showAll.shouldDrawObject(
                    localId = 100L,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = true,
                    isSelfAttachment = true,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = true,
                    attachmentPoint = slot,
                    isRiggedHeadAttachment = true,
                ),
            )
            // Other avatars' rigged head attachments remain visible.
            assertTrue(
                hideHead.shouldDrawObject(
                    localId = 101L,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = true,
                    isSelfAttachment = false,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = true,
                    attachmentPoint = slot,
                    isRiggedHeadAttachment = true,
                ),
            )
            // isolatedLocalId overrides HIDE_HEAD_ONLY for rigged head attachments.
            val isolated = hideHead.copy(isolatedLocalId = 100L)
            assertTrue(
                isolated.shouldDrawObject(
                    localId = 100L,
                    isAvatar = false,
                    isSelfAvatar = false,
                    isAttachment = true,
                    isSelfAttachment = true,
                    isMesh = true,
                    isSculpt = false,
                    isPrim = false,
                    isMouselook = true,
                    attachmentPoint = slot,
                    isRiggedHeadAttachment = true,
                ),
            )
        }
    }

    @Test
    fun `screen coverage flags camera inside enclosing white oval`() {
        val inside = SceneDiagnosticsAnalyzer.estimateScreenCoverage(
            eye = Vec3(128f, 128f, 31f),
            forward = Vec3(0f, 1f, 0f),
            fovYDegrees = 60f,
            center = Vec3(128f, 128.4f, 31f),
            radius = 1.6f,
            halfExtents = Vec3(1.5f, 1.5f, 1.5f),
            worldRot = Quat.IDENTITY,
        )
        assertTrue(inside.cameraInsideBounds)
        assertTrue(inside.inFront)
        assertEquals(100f, inside.screenFillPercent, 0.001f)

        val behind = SceneDiagnosticsAnalyzer.estimateScreenCoverage(
            eye = Vec3(128f, 128f, 31f),
            forward = Vec3(0f, 1f, 0f),
            fovYDegrees = 60f,
            center = Vec3(128f, 108f, 31f),
            radius = 0.5f,
            halfExtents = Vec3(0.5f, 0.5f, 0.5f),
            worldRot = Quat.IDENTITY,
        )
        assertFalse(behind.cameraInsideBounds)
        assertFalse(behind.inFront)
        assertEquals(0f, behind.screenFillPercent, 0.001f)
    }

    @Test
    fun `auto labeler classifies white untextured blocker with suspect score`() {
        val whiteUnlitFace = DrawnFaceDiagnostics(
            faceIndex = 0,
            shaderPath = "prim_blend",
            hidden = false,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            alpha = 1f,
            fullbright = true,
            glow = 0f,
            repeatU = 1f,
            repeatV = 1f,
            textureId = null,
            textureState = "none",
            isBom = false,
            pbrAlphaMode = null,
            isInvisibleTexUuid = false,
        )
        val coverage = ScreenCoverageMetrics(
            distanceMeters = 0.35f,
            inFront = true,
            cameraInsideBounds = true,
            screenFillPercent = 100f,
        )
        val display = SceneDiagnosticsAnalyzer.buildAutoDisplayName(
            localId = 4201L,
            rawSimName = null,
            hoverText = null,
            category = SceneObjectCategory.SELF_ATTACHMENT,
            attachmentPointName = "Skull",
            ownerName = "Resident",
            geometryKind = "LLMesh",
            params = PrimParams(),
        )
        assertEquals("Worn [Skull] #4201", display)

        val (labels, score) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.SELF_ATTACHMENT,
            renderState = "DRAWN",
            scale = Vec3(1.8f, 1.8f, 1.8f),
            boundingRadius = 2.0f,
            coverage = coverage,
            rawSimName = null,
            skinningMode = "GPU",
            geometryKind = "LLMesh",
            meshAnomalySummary = null,
            faces = listOf(whiteUnlitFace),
            pcode = PCode.PRIM,
        )
        assertTrue(SceneDiagnosticLabel.CAMERA_INSIDE_BOUNDS in labels)
        assertTrue(SceneDiagnosticLabel.SCREEN_FILL_DOMINANT in labels)
        assertTrue(SceneDiagnosticLabel.UNLIT_WHITE_UNTEXTURED in labels)
        assertTrue(SceneDiagnosticLabel.UNLIT_ALPHA_BLEND in labels)
        assertTrue(SceneDiagnosticLabel.GPU_SKINNED in labels)
        assertTrue(score > 1500)
    }

    @Test
    fun `multi-hit diagnostic raycast returns camera-inside self shell before background world prims`() {
        val eye = Vec3(0f, 0f, 0f)
        val ray = Ray3(origin = eye, dir = Vec3(0f, 1f, 0f))

        val insideDiag = SceneObjectDiagnostics(
            localId = 100L,
            fullId = "00000000-0000-0000-0000-000000000100",
            displayName = "Worn [Pelvis] #100",
            rawSimName = null,
            hoverText = null,
            category = SceneObjectCategory.SELF_ATTACHMENT,
            renderState = "DRAWN",
            ownerAvatarId = 1L,
            ownerName = "Tester",
            attachmentPointName = "Pelvis",
            worldPos = Vec3(0f, 0.2f, 0f),
            worldRot = Quat.IDENTITY,
            scale = Vec3(2f, 2f, 2f),
            boundingRadius = 1.7f,
            distanceMeters = 0.2f,
            screenFillPercent = 100f,
            inFrustum = true,
            cameraInsideBounds = true,
            geometryKind = "LLMesh",
            assetId = null,
            lod = "HIGH",
            skinningMode = "GPU",
            meshAnomalySummary = null,
            labels = listOf(SceneDiagnosticLabel.CAMERA_INSIDE_BOUNDS),
            suspectScore = 1100,
            faces = emptyList(),
        )
        val farDiag = insideDiag.copy(
            localId = 200L,
            displayName = "Floor Prim #200",
            category = SceneObjectCategory.WORLD_PRIM,
            worldPos = Vec3(0f, 8f, 0f),
            scale = Vec3(1f, 1f, 1f),
            distanceMeters = 8f,
            screenFillPercent = 12f,
            cameraInsideBounds = false,
            suspectScore = 10,
        )

        val quad = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                -1f, -0.5f, -1f,
                1f, -0.5f, -1f,
                1f, -0.5f, 1f,
                -1f, -0.5f, 1f,
            ),
            normals = floatArrayOf(
                0f, -1f, 0f,
                0f, -1f, 0f,
                0f, -1f, 0f,
                0f, -1f, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )

        val hits = SceneDiagnosticsAnalyzer.intersectDiagnosticEntities(
            ray = ray,
            entities = listOf(
                RayTestableEntity(farDiag, Vec3(0f, 8f, 0f), Quat.IDENTITY, Vec3(1f, 1f, 1f), Vec3(1f, 1f, 1f), listOf(quad)),
                RayTestableEntity(insideDiag, Vec3(0f, 0.2f, 0f), Quat.IDENTITY, Vec3(1f, 1f, 1f), Vec3(1.5f, 1.5f, 1.5f), null),
            ),
        )

        assertEquals(2, hits.size)
        assertEquals(100L, hits[0].obj.localId)
        assertEquals(200L, hits[1].obj.localId)
        assertEquals("Triangle", hits[1].hitSource)
    }

    @Test
    fun `markdown formatter includes auto-labeled summary and redacts secrets`() {
        val diagObj = SceneObjectDiagnostics(
            localId = 55L,
            fullId = "11111111-1111-1111-1111-111111111111",
            displayName = "White Dome (password=supersecret)",
            rawSimName = "White Dome",
            hoverText = "token=abc123",
            category = SceneObjectCategory.WORLD_SCULPT,
            renderState = "DRAWN",
            ownerAvatarId = null,
            ownerName = null,
            attachmentPointName = null,
            worldPos = Vec3(128f, 128f, 30f),
            worldRot = Quat.IDENTITY,
            scale = Vec3(24f, 24f, 24f),
            boundingRadius = 20f,
            distanceMeters = 1.5f,
            screenFillPercent = 98f,
            inFrustum = true,
            cameraInsideBounds = true,
            geometryKind = "Sculpt",
            assetId = "22222222-2222-2222-2222-222222222222",
            lod = null,
            skinningMode = "Static",
            meshAnomalySummary = null,
            labels = listOf(SceneDiagnosticLabel.CAMERA_INSIDE_BOUNDS, SceneDiagnosticLabel.UNLIT_WHITE_UNTEXTURED),
            suspectScore = 1318,
            faces = listOf(
                DrawnFaceDiagnostics(
                    faceIndex = 0,
                    shaderPath = "prim",
                    hidden = false,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    alpha = 1f,
                    fullbright = true,
                    glow = 0f,
                    repeatU = 1f,
                    repeatV = 1f,
                    textureId = null,
                    textureState = "none",
                    isBom = false,
                    pbrAlphaMode = null,
                    isInvisibleTexUuid = false,
                ),
            ),
        )
        val snap = SceneDiagnosticsSnapshot(
            timestampMs = 1700000000000L,
            regionName = "Test Region",
            cameraEye = Vec3(128f, 128f, 30f),
            cameraLookAt = Vec3(128f, 129f, 30f),
            cameraMode = "Orbit",
            fovDegrees = 60f,
            drawDistanceMeters = 96f,
            waterHeight = 20f,
            filter = RenderDebugFilter(),
            drawnCount = 1,
            inSightTotalCount = 1,
            regionObjectCount = 1,
            avatarsCount = 0,
            attachmentsCount = 0,
            particlesCount = 0,
            lightsCount = 1,
            skyEnabled = true,
            cloudsActive = true,
            starsActive = true,
            terrainActive = true,
            waterActive = true,
            materialStatuses = listOf(
                MaterialCompileRecord("prim_lit_skinned", "cache", 4096, 12L),
            ),
            objects = listOf(diagObj),
        )
        val md = SceneDiagnosticsFormatter.toMarkdown(snap)
        assertTrue(md.contains("Linkpoint 3D In-Sight Self-Diagnostic Report"))
        assertTrue(md.contains("CAMERA_INSIDE_BOUNDS"))
        assertTrue(md.contains("prim_lit_skinned"))
        assertTrue(md.contains("## Near-Camera Objects (<= 25m)"))
        assertTrue(md.contains("## Geometry, Winding, Scale & Shader Anomalies"))
        assertTrue(md.contains("rot=`("))
        assertFalse(md.contains("supersecret"))
    }

    @Test
    fun `not_drawn and PBR OPAQUE zero-alpha faces do not trigger drawn-shader false positives`() {
        val notDrawnZeroAlphaWhite = DrawnFaceDiagnostics(
            faceIndex = 0,
            shaderPath = "not_drawn",
            hidden = false,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            alpha = 0f,
            fullbright = false,
            glow = 0f,
            repeatU = 1f,
            repeatV = 1f,
            textureId = null,
            textureState = "none",
            isBom = false,
            pbrAlphaMode = null,
            isInvisibleTexUuid = false,
        )
        val drawnPbrOpaqueZeroAlpha = notDrawnZeroAlphaWhite.copy(
            shaderPath = "prim_lit",
            textureId = "11111111-1111-1111-1111-111111111111",
            textureState = "resident",
            pbrAlphaMode = "OPAQUE",
        )
        val coverage = ScreenCoverageMetrics(distanceMeters = 12f, inFront = true, cameraInsideBounds = false, screenFillPercent = 5f)
        val (notDrawnLabels, _) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_PRIM,
            renderState = "FRUSTUM_CULLED",
            scale = Vec3(1f, 1f, 1f),
            boundingRadius = 0.8f,
            coverage = coverage,
            rawSimName = "Culled Box",
            skinningMode = "Static",
            geometryKind = "Prim",
            meshAnomalySummary = null,
            faces = listOf(notDrawnZeroAlphaWhite),
        )
        assertFalse(SceneDiagnosticLabel.ZERO_ALPHA_NOT_HIDDEN in notDrawnLabels)
        assertFalse(SceneDiagnosticLabel.UNLIT_WHITE_UNTEXTURED in notDrawnLabels)
        assertFalse(SceneDiagnosticLabel.UNLIT_ALPHA_BLEND in notDrawnLabels)

        val (pbrOpaqueLabels, _) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_PRIM,
            renderState = "DRAWN",
            scale = Vec3(1f, 1f, 1f),
            boundingRadius = 0.8f,
            coverage = coverage,
            rawSimName = "PBR Wall",
            skinningMode = "Static",
            geometryKind = "Prim",
            meshAnomalySummary = null,
            faces = listOf(drawnPbrOpaqueZeroAlpha),
        )
        assertFalse(SceneDiagnosticLabel.ZERO_ALPHA_NOT_HIDDEN in pbrOpaqueLabels)
    }

    @Test
    fun `near-camera blocker outranks distant sim skybox shell enclosing the region`() {
        val skyboxCoverage = ScreenCoverageMetrics(distanceMeters = 210f, inFront = true, cameraInsideBounds = true, screenFillPercent = 100f)
        val (_, skyboxScore) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_SCULPT,
            renderState = "DRAWN",
            scale = Vec3(512f, 512f, 512f),
            boundingRadius = 443f,
            coverage = skyboxCoverage,
            rawSimName = "Region Surround",
            skinningMode = "Static",
            geometryKind = "Sculpt",
            meshAnomalySummary = null,
            faces = emptyList(),
        )

        val nearBlockerCoverage = ScreenCoverageMetrics(distanceMeters = 10f, inFront = true, cameraInsideBounds = false, screenFillPercent = 35f)
        val (_, nearBlockerScore) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_SCULPT,
            renderState = "DRAWN",
            scale = Vec3(12f, 8f, 9f),
            boundingRadius = 8.5f,
            coverage = nearBlockerCoverage,
            rawSimName = null,
            skinningMode = "Static",
            geometryKind = "Sculpt",
            meshAnomalySummary = "Reversed normals",
            faces = emptyList(),
        )
        assertTrue(
            "Near-camera anomaly ($nearBlockerScore) must outrank distant sim skybox ($skyboxScore)",
            nearBlockerScore > skyboxScore,
        )
    }

    @Test
    fun `full scene markdown formatter includes all objects and faces without truncation`() {
        val manyFaces = (0 until 20).map { fi ->
            DrawnFaceDiagnostics(
                faceIndex = fi,
                shaderPath = "prim_lit",
                hidden = false,
                colorR = 0.8f,
                colorG = 0.8f,
                colorB = 0.8f,
                alpha = 1f,
                fullbright = false,
                glow = 0f,
                repeatU = 1f,
                repeatV = 1f,
                textureId = "11111111-1111-1111-1111-111111111111",
                textureState = "resident",
                isBom = false,
                pbrAlphaMode = null,
                isInvisibleTexUuid = false,
            )
        }
        val objs = (1..200).map { idx ->
            SceneObjectDiagnostics(
                localId = idx.toLong(),
                fullId = null,
                displayName = "ScenePrim #$idx",
                rawSimName = "ScenePrim #$idx",
                hoverText = null,
                category = SceneObjectCategory.WORLD_PRIM,
                renderState = if (idx <= 160) "DRAWN" else "FRUSTUM_CULLED",
                ownerAvatarId = null,
                ownerName = null,
                attachmentPointName = null,
                worldPos = Vec3(128f, 128f + idx, 25f),
                worldRot = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                boundingRadius = 0.8f,
                distanceMeters = idx.toFloat(),
                screenFillPercent = if (idx == 1) 12f else 1f,
                inFrustum = idx <= 160,
                cameraInsideBounds = false,
                geometryKind = "Prim",
                assetId = null,
                lod = null,
                skinningMode = "Static",
                meshAnomalySummary = null,
                labels = listOf(SceneDiagnosticLabel.PROCEDURAL_PRIM),
                suspectScore = 200 - idx,
                faces = if (idx == 1) manyFaces else emptyList(),
            )
        }
        val snap = SceneDiagnosticsSnapshot(
            timestampMs = 1_700_000_000_000L,
            regionName = "Full Scene Region",
            cameraEye = Vec3(128f, 128f, 25f),
            cameraLookAt = Vec3(128f, 130f, 25f),
            cameraMode = "Orbit",
            fovDegrees = 60f,
            drawDistanceMeters = 128f,
            waterHeight = 20f,
            filter = RenderDebugFilter(),
            drawnCount = 160,
            inSightTotalCount = 200,
            regionObjectCount = 200,
            avatarsCount = 1,
            attachmentsCount = 2,
            particlesCount = 0,
            lightsCount = 0,
            skyEnabled = true,
            cloudsActive = true,
            starsActive = true,
            terrainActive = true,
            waterActive = true,
            materialStatuses = emptyList(),
            objects = objs,
        )

        val fullMd = SceneDiagnosticsFormatter.toFullSceneMarkdown(snap)
        assertTrue(fullMd.contains("# Linkpoint Full 3D Scene Diagnostic Report"))
        assertTrue(fullMd.contains("## Full 3D Scene Inventory (All Objects: 200)"))
        assertTrue("First object must be included", fullMd.contains("ScenePrim #1"))
        assertTrue("200th object beyond 150-object default cap must be included", fullMd.contains("ScenePrim #200"))
        assertTrue("20th face (f19) beyond 16-face default cap must be included", fullMd.contains("Face 19:"))
        assertFalse("Full scene output must not truncate object list", fullMd.contains("additional object(s) omitted"))
    }

    @Test
    fun resolveStereoEyes_headTrackingPausedIgnoresHeadRotationWhileKeepingIpd() {
        val rig = CameraRig()
        rig.yaw = 0f
        rig.pitch = 0.25f
        val halfAngle = 0.45f
        rig.stereo = StereoConfig(
            enabled = true,
            ipdMeters = 0.064f,
            headRotation = Quat(0f, 0f, sin(halfAngle), cos(halfAngle)),
        )
        val avatarPos = Vec3(128f, 128f, 24f)

        val (activeLeft, activeRight) = rig.resolveStereoEyes(avatarPos, headTrackingPaused = false)
        val (pausedLeft, pausedRight) = rig.resolveStereoEyes(avatarPos, headTrackingPaused = true)
        val mono = rig.resolveMono(avatarPos)

        val activeFwd = (activeLeft.center - activeLeft.eye).normalized()
        val pausedFwd = (pausedLeft.center - pausedLeft.eye).normalized()
        val monoFwd = (mono.center - mono.eye).normalized()

        // Active tracking rotates forward direction away from mono forward.
        assertTrue(
            "Active stereo head tracking should rotate forward vector",
            (activeFwd - monoFwd).length() > 0.1f,
        )
        // Paused tracking freezes forward direction to mono forward while preserving IPD separation.
        assertEquals(monoFwd.x, pausedFwd.x, 1e-4f)
        assertEquals(monoFwd.y, pausedFwd.y, 1e-4f)
        assertEquals(monoFwd.z, pausedFwd.z, 1e-4f)
        assertEquals(0.064f, (pausedRight.eye - pausedLeft.eye).length(), 1e-4f)
        assertEquals(0.064f, (activeRight.eye - activeLeft.eye).length(), 1e-4f)
    }

    @Test
    fun resolveEyeViewport_mapsMonoAndStereoSideBySideCoordinatesAccurately() {
        val rig = CameraRig()
        rig.stereo = StereoConfig(enabled = true, ipdMeters = 0.064f)
        val avatarPos = Vec3(128f, 128f, 24f)
        val mono = rig.resolveMono(avatarPos)
        val eyes = rig.resolveStereoEyes(avatarPos)

        val monoMap = rig.resolveEyeViewport(
            xPx = 600f,
            yPx = 300f,
            viewWidth = 1200,
            viewHeight = 600,
            stereoEnabled = false,
            monoPose = mono,
            stereoEyes = eyes,
        )
        assertEquals(mono, monoMap.pose)
        assertEquals(0.5f, monoMap.normX, 1e-4f)
        assertEquals(0.5f, monoMap.normY, 1e-4f)
        assertEquals(2.0f, monoMap.aspect, 1e-4f)
        assertEquals(0, monoMap.viewportOffsetX)
        assertEquals(1200, monoMap.viewportWidth)
        assertFalse(monoMap.isRightEye)

        val leftMap = rig.resolveEyeViewport(
            xPx = 300f,
            yPx = 300f,
            viewWidth = 1200,
            viewHeight = 600,
            stereoEnabled = true,
            monoPose = mono,
            stereoEyes = eyes,
        )
        assertEquals(eyes.first, leftMap.pose)
        assertEquals(0.5f, leftMap.normX, 1e-4f)
        assertEquals(0.5f, leftMap.normY, 1e-4f)
        assertEquals(1.0f, leftMap.aspect, 1e-4f)
        assertEquals(0, leftMap.viewportOffsetX)
        assertEquals(600, leftMap.viewportWidth)
        assertFalse(leftMap.isRightEye)

        val rightMap = rig.resolveEyeViewport(
            xPx = 900f,
            yPx = 150f,
            viewWidth = 1200,
            viewHeight = 600,
            stereoEnabled = true,
            monoPose = mono,
            stereoEyes = eyes,
        )
        assertEquals(eyes.second, rightMap.pose)
        assertEquals(0.5f, rightMap.normX, 1e-4f)
        assertEquals(0.25f, rightMap.normY, 1e-4f)
        assertEquals(1.0f, rightMap.aspect, 1e-4f)
        assertEquals(600, rightMap.viewportOffsetX)
        assertEquals(600, rightMap.viewportWidth)
        assertTrue(rightMap.isRightEye)
    }

    @Test
    fun orbit_pitchNudgeRespectsModeBoundsWithoutTouchDrag() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.pitch = 0.2f
        rig.orbit(deltaYaw = 0f, deltaPitch = 0.1f)
        assertEquals(0.1f, rig.pitch, 1e-4f)

        rig.orbit(deltaYaw = 0f, deltaPitch = 5.0f)
        assertEquals(-0.45f, rig.pitch, 1e-4f)

        rig.orbit(deltaYaw = 0f, deltaPitch = -5.0f)
        assertEquals(1.42f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        assertEquals(-1.2f, rig.pitch, 1e-4f)

        rig.orbit(deltaYaw = 0f, deltaPitch = -5.0f)
        assertEquals(-1.42f, rig.pitch, 1e-4f)

        rig.orbit(deltaYaw = 0f, deltaPitch = 5.0f)
        assertEquals(1.42f, rig.pitch, 1e-4f)
    }

    @Test
    fun `prim_lit_blend does not trigger UNLIT_ALPHA_BLEND and checks UNLIT_WHITE_UNTEXTURED`() {
        val coverage = ScreenCoverageMetrics(distanceMeters = 5f, inFront = true, cameraInsideBounds = false, screenFillPercent = 12f)
        val texturedLitBlend = DrawnFaceDiagnostics(
            faceIndex = 0,
            shaderPath = "prim_lit_blend",
            hidden = false,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            alpha = 0.5f,
            fullbright = false,
            glow = 0f,
            repeatU = 1f,
            repeatV = 1f,
            textureId = "22222222-2222-2222-2222-222222222222",
            textureState = "resident",
            isBom = false,
            pbrAlphaMode = "BLEND",
            isInvisibleTexUuid = false,
        )
        val (texturedLabels, _) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_PRIM,
            renderState = "DRAWN",
            scale = Vec3(1f, 1f, 1f),
            boundingRadius = 0.8f,
            coverage = coverage,
            rawSimName = "Glass Window",
            skinningMode = "Static",
            geometryKind = "Mesh",
            meshAnomalySummary = null,
            faces = listOf(texturedLitBlend),
        )
        assertFalse(SceneDiagnosticLabel.UNLIT_ALPHA_BLEND in texturedLabels)
        assertFalse(SceneDiagnosticLabel.UNLIT_WHITE_UNTEXTURED in texturedLabels)

        val untexturedWhiteLitBlend = texturedLitBlend.copy(
            textureId = null,
            textureState = "none",
        )
        val (untexturedLabels, _) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = SceneObjectCategory.WORLD_PRIM,
            renderState = "DRAWN",
            scale = Vec3(1f, 1f, 1f),
            boundingRadius = 0.8f,
            coverage = coverage,
            rawSimName = "Untextured Glass",
            skinningMode = "Static",
            geometryKind = "Mesh",
            meshAnomalySummary = null,
            faces = listOf(untexturedWhiteLitBlend),
        )
        assertFalse(SceneDiagnosticLabel.UNLIT_ALPHA_BLEND in untexturedLabels)
        assertTrue(SceneDiagnosticLabel.UNLIT_WHITE_UNTEXTURED in untexturedLabels)
    }

    @Test
    fun `diagnostic raycast accepts near-camera triangles down to 0_01m and clamps near-zero scale`() {
        val diagTemplate = SceneObjectDiagnostics(
            localId = 301L,
            fullId = "00000000-0000-0000-0000-000000000301",
            displayName = "Near Blocker #301",
            rawSimName = null,
            hoverText = null,
            category = SceneObjectCategory.WORLD_MESH,
            renderState = "DRAWN",
            ownerAvatarId = null,
            ownerName = null,
            attachmentPointName = null,
            worldPos = Vec3(0f, 0.03f, 0f),
            worldRot = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
            boundingRadius = 1f,
            distanceMeters = 0.03f,
            screenFillPercent = 100f,
            inFrustum = true,
            cameraInsideBounds = true,
            geometryKind = "LLMesh",
            assetId = null,
            lod = "HIGH",
            skinningMode = "Static",
            meshAnomalySummary = null,
            labels = emptyList(),
            suspectScore = 100,
            faces = emptyList(),
        )
        val centerQuad = MeshFace(
            faceIndex = 4,
            // Quad at local y = 0 spanning [-0.5..0.5] in X and Z.
            positions = floatArrayOf(
                -0.5f, 0f, -0.5f,
                0.5f, 0f, -0.5f,
                0.5f, 0f, 0.5f,
                -0.5f, 0f, 0.5f,
            ),
            normals = floatArrayOf(
                0f, -1f, 0f,
                0f, -1f, 0f,
                0f, -1f, 0f,
                0f, -1f, 0f,
            ),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )
        val ray = Ray3(origin = Vec3(0f, 0f, 0f), dir = Vec3(0f, 1f, 0f))

        // Triangle at t = 0.03f (closer than WorldPicker's 0.05f, >= diagnostics' 0.01f): must hit as Triangle.
        val nearHits = SceneDiagnosticsAnalyzer.intersectDiagnosticEntities(
            ray = ray,
            entities = listOf(
                RayTestableEntity(
                    diagnostics = diagTemplate,
                    worldCenter = Vec3(0f, 0.03f, 0f),
                    worldRot = Quat.IDENTITY,
                    scale = Vec3(2f, 2f, 2f),
                    boundingHalfExtents = Vec3(1f, 1f, 1f),
                    faces = listOf(centerQuad),
                ),
            ),
        )
        assertEquals(1, nearHits.size)
        assertEquals("Triangle (Inside Bounds)", nearHits[0].hitSource)
        assertEquals(0.03f, nearHits[0].hitDistanceMeters, 1e-4f)
        assertEquals(4, nearHits[0].faceIndex)

        // Triangle at t = 0.005f (< 0.01f): triangle test rejects, falling back to Bounds-Enclosing.
        val tooCloseHits = SceneDiagnosticsAnalyzer.intersectDiagnosticEntities(
            ray = ray,
            entities = listOf(
                RayTestableEntity(
                    diagnostics = diagTemplate.copy(localId = 302L, worldPos = Vec3(0f, 0.005f, 0f)),
                    worldCenter = Vec3(0f, 0.005f, 0f),
                    worldRot = Quat.IDENTITY,
                    scale = Vec3(2f, 2f, 2f),
                    boundingHalfExtents = Vec3(1f, 1f, 1f),
                    faces = listOf(centerQuad),
                ),
            ),
        )
        assertEquals(1, tooCloseHits.size)
        assertEquals("Bounds-Enclosing", tooCloseHits[0].hitSource)

        // Near-zero negative scale on Y clamps to -0.001f cleanly without NaN.
        val offsetQuad = MeshFace(
            faceIndex = 5,
            positions = floatArrayOf(
                -0.5f, 0.5f, -0.5f,
                0.5f, 0.5f, -0.5f,
                0.5f, 0.5f, 0.5f,
                -0.5f, 0.5f, 0.5f,
            ),
            normals = centerQuad.normals,
            uvs = centerQuad.uvs,
            indices = centerQuad.indices,
        )
        val clampedScaleHits = SceneDiagnosticsAnalyzer.intersectDiagnosticEntities(
            ray = ray,
            entities = listOf(
                RayTestableEntity(
                    diagnostics = diagTemplate.copy(localId = 303L, worldPos = Vec3(0f, 1f, 0f), cameraInsideBounds = false),
                    worldCenter = Vec3(0f, 1f, 0f),
                    worldRot = Quat.IDENTITY,
                    scale = Vec3(2f, -0.0001f, 2f),
                    boundingHalfExtents = Vec3(1f, 0.05f, 1f),
                    faces = listOf(offsetQuad),
                ),
            ),
        )
        assertEquals(1, clampedScaleHits.size)
        assertEquals("Triangle", clampedScaleHits[0].hitSource)
        assertEquals(0.9995f, clampedScaleHits[0].hitDistanceMeters, 1e-4f)
        assertEquals(5, clampedScaleHits[0].faceIndex)
    }

    @Test
    fun `toJson emits deterministic versioned schema with frame pacing, phases, draw load, and memory`() {
        val snapshot = SceneDiagnosticsSnapshot(
            timestampMs = 1_735_000_000_000L,
            regionName = "Sandbox Telemetry",
            waterHeight = 20.0f,
            cameraEye = Vec3(128f, 128f, 25f),
            cameraLookAt = Vec3(135f, 128f, 24f),
            cameraMode = "ORBIT",
            fovDegrees = 60.0f,
            drawDistanceMeters = 128.0f,
            drawnCount = 42,
            inSightTotalCount = 48,
            regionObjectCount = 210,
            avatarsCount = 3,
            attachmentsCount = 9,
            particlesCount = 1,
            lightsCount = 4,
            skyEnabled = true,
            cloudsActive = true,
            starsActive = false,
            terrainActive = true,
            waterActive = true,
            filter = RenderDebugFilter(),
            pipelineTelemetry = RenderPipelineTelemetry(
                backendLabel = "Filament (Vulkan)",
                postProcessingEnabled = true,
                toneMapping = "ACES",
                bloomEnabled = true,
                bloomStrength = 0.25f,
                bloomLevels = 5,
                bloomHighlightClamp = 1.5f,
                viewFogEnabled = false,
                viewFogIblColor = false,
                dynamicResolutionEnabled = true,
                maxRenderScalePercent = 100,
                auroraSkyActive = false,
                godRaysActive = false,
                godRaysStrength = 0f,
                refractionPassActive = false,
                shaderVariantsWarmed = 12,
                shaderVariantsScheduled = 12,
            ),
            frameTelemetry = FramePerformanceTelemetry(
                fps = 58,
                targetFps = 60,
                meanFrameMs = 17.2f,
                cpuFrameMs = 6.8f,
                gpuFrameMs = 10.4f,
                p50FrameMs = 16.4f,
                p95FrameMs = 21.8f,
                p99FrameMs = 28.5f,
                jankFrames = 4,
                sampleCount = 120,
                uiToSwapMs = 14.9f,
                source = FramePerformanceTelemetry.SOURCE_FRAME_METRICS,
                syncPhaseMs = 2.1f,
                avatarSkinPhaseMs = 1.4f,
                uiPhaseMs = 0.8f,
                swapPhaseMs = 3.6f,
                drawCalls = 312,
                triangleCount = 148_500,
                textureMemoryMb = 96,
                geometryMemoryMb = 44,
                shadowBufferMemoryMb = 8,
                trackedGpuMemoryMb = 148,
                nativePssMb = 185,
                graphicsPssMb = 142,
                totalPssMb = 420,
            ),
            materialStatuses = emptyList(),
            objects = emptyList(),
        )

        val jsonFirst = SceneDiagnosticsFormatter.toJson(snapshot)
        val jsonSecond = SceneDiagnosticsFormatter.toJson(snapshot)
        assertEquals("JSON export must be deterministic", jsonFirst, jsonSecond)

        val root = Json.parseToJsonElement(jsonFirst).jsonObject
        assertEquals(SceneDiagnosticsFormatter.JSON_SCHEMA_VERSION, root["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals("Sandbox Telemetry", root["regionName"]!!.jsonPrimitive.content)

        val counts = root["counts"]!!.jsonObject
        assertEquals(42, counts["drawn"]!!.jsonPrimitive.int)
        assertEquals(210, counts["regionObjects"]!!.jsonPrimitive.int)

        val pipeline = root["pipeline"]!!.jsonObject
        assertEquals("Filament (Vulkan)", pipeline["backendLabel"]!!.jsonPrimitive.content)

        val ft = root["frameTelemetry"]!!.jsonObject
        assertEquals(58, ft["fps"]!!.jsonPrimitive.int)
        assertEquals(60, ft["targetFps"]!!.jsonPrimitive.int)
        assertEquals(6.8f, ft["cpuFrameMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(10.4f, ft["gpuFrameMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(4, ft["jankFrames"]!!.jsonPrimitive.int)
        assertEquals(120, ft["sampleCount"]!!.jsonPrimitive.int)
        assertEquals(3.33f, ft["jankPercent"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(FramePerformanceTelemetry.SOURCE_FRAME_METRICS, ft["source"]!!.jsonPrimitive.content)

        val percentiles = ft["percentiles"]!!.jsonObject
        assertEquals(16.4f, percentiles["p50Ms"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(21.8f, percentiles["p95Ms"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(28.5f, percentiles["p99Ms"]!!.jsonPrimitive.float, 0.01f)

        val phases = ft["phases"]!!.jsonObject
        assertEquals(2.1f, phases["syncMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(1.4f, phases["avatarSkinMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(0.8f, phases["uiMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(3.6f, phases["swapMs"]!!.jsonPrimitive.float, 0.01f)

        val drawLoad = ft["drawLoad"]!!.jsonObject
        assertEquals(312, drawLoad["drawCalls"]!!.jsonPrimitive.int)
        assertEquals(148_500, drawLoad["triangleCount"]!!.jsonPrimitive.int)
        assertEquals(148.5f, drawLoad["kTris"]!!.jsonPrimitive.float, 0.01f)

        val memory = ft["memory"]!!.jsonObject
        assertEquals(96, memory["textureMb"]!!.jsonPrimitive.int)
        assertEquals(44, memory["geometryMb"]!!.jsonPrimitive.int)
        assertEquals(8, memory["shadowBufferMb"]!!.jsonPrimitive.int)
        assertEquals(148, memory["trackedGpuMb"]!!.jsonPrimitive.int)
        assertEquals(185, memory["nativePssMb"]!!.jsonPrimitive.int)
        assertEquals(142, memory["graphicsPssMb"]!!.jsonPrimitive.int)
        assertEquals(420, memory["totalPssMb"]!!.jsonPrimitive.int)

        val markdown = SceneDiagnosticsFormatter.toMarkdown(snapshot)
        assertTrue(markdown.contains("## Frame Pacing, Phase Splits & Memory Telemetry"))
        assertTrue(markdown.contains("cpu=`6.80 ms`, gpu=`10.40 ms`"))
        assertTrue(markdown.contains("p95=`21.80 ms`"))
        assertTrue(markdown.contains("jank=`4/120` (`3.33%`)"))
        assertTrue(markdown.contains("drawCalls=`312`"))
    }

    @Test
    fun `toJson serializes unmeasured PSS as null and sanitizes secrets without device identifiers`() {
        val snapshot = SceneDiagnosticsSnapshot(
            timestampMs = 1_735_000_000_000L,
            regionName = "Region password=supersecret",
            waterHeight = 20.0f,
            cameraEye = Vec3.ZERO,
            cameraLookAt = Vec3(0f, 1f, 0f),
            cameraMode = "ORBIT",
            fovDegrees = 60.0f,
            drawDistanceMeters = 64.0f,
            drawnCount = 0,
            inSightTotalCount = 0,
            regionObjectCount = 0,
            avatarsCount = 0,
            attachmentsCount = 0,
            particlesCount = 0,
            lightsCount = 0,
            skyEnabled = true,
            cloudsActive = false,
            starsActive = false,
            terrainActive = false,
            waterActive = false,
            filter = RenderDebugFilter(),
            frameTelemetry = FramePerformanceTelemetry(
                cpuFrameMs = Float.NaN,
                gpuFrameMs = Float.POSITIVE_INFINITY,
                jankPercent = Float.NEGATIVE_INFINITY,
                nativePssMb = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
                graphicsPssMb = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
                totalPssMb = FramePerformanceTelemetry.UNMEASURED_PSS_MB,
            ),
            materialStatuses = emptyList(),
            objects = emptyList(),
        )

        val json = SceneDiagnosticsFormatter.toJson(snapshot, prettyPrint = false)
        assertFalse("Secrets must be redacted in JSON export", json.contains("supersecret"))

        val root = Json.parseToJsonElement(json).jsonObject
        assertNull("Device identifiers must not appear at top level", root["deviceModel"])
        assertNull("Build fingerprint must not appear at top level", root["fingerprint"])

        val ft = root["frameTelemetry"]!!.jsonObject
        assertEquals(0f, ft["cpuFrameMs"]!!.jsonPrimitive.float, 1e-4f)
        assertEquals(0f, ft["gpuFrameMs"]!!.jsonPrimitive.float, 1e-4f)
        assertEquals(0f, ft["jankPercent"]!!.jsonPrimitive.float, 1e-4f)

        val mdSanitized = SceneDiagnosticsFormatter.toMarkdown(snapshot)
        assertTrue(mdSanitized.contains("cpu=`0.00 ms`, gpu=`0.00 ms`"))
        assertTrue(mdSanitized.contains("(`0.00%`)"))

        val memory = ft["memory"]!!.jsonObject
        assertEquals(JsonNull, memory["nativePssMb"])
        assertEquals(JsonNull, memory["graphicsPssMb"])
        assertEquals(JsonNull, memory["totalPssMb"])

        val withoutFrameTelemetry = snapshot.copy(frameTelemetry = null)
        val mdWithout = SceneDiagnosticsFormatter.toMarkdown(withoutFrameTelemetry)
        assertFalse(mdWithout.contains("## Frame Pacing, Phase Splits & Memory Telemetry"))
        assertEquals(JsonNull, root["thermalGovernor"])
    }

    @Test
    fun `toJson exports thermalGovernor block with all required fields and sanitizes strings`() {
        val snapshot = SceneDiagnosticsSnapshot(
            timestampMs = 1_735_000_000_000L,
            regionName = "Thermal Region",
            waterHeight = 20.0f,
            cameraEye = Vec3(128f, 128f, 25f),
            cameraLookAt = Vec3(135f, 128f, 24f),
            cameraMode = "ORBIT",
            fovDegrees = 60.0f,
            drawDistanceMeters = 128.0f,
            drawnCount = 12,
            inSightTotalCount = 14,
            regionObjectCount = 40,
            avatarsCount = 1,
            attachmentsCount = 2,
            particlesCount = 0,
            lightsCount = 1,
            skyEnabled = true,
            cloudsActive = false,
            starsActive = false,
            terrainActive = true,
            waterActive = true,
            filter = RenderDebugFilter(),
            thermalGovernor = ThermalGovernorTelemetry(
                budgetTier = "CONSERVE",
                emaFrameTimeMs = 24.5f,
                targetFrameTimeMs = 33.33f,
                thermalPressure = "THROTTLING",
                thermalHeadroom = 0.94f,
                thermalHeadroomTier = "THROTTLED",
                effectiveBatterySaver = true,
                androidGameMode = "BATTERY",
                preferPowerEfficiency = true,
                gpuOverloaded = true,
            ),
            materialStatuses = emptyList(),
            objects = emptyList(),
        )

        val json = SceneDiagnosticsFormatter.toJson(snapshot)
        assertEquals("Thermal JSON export must be deterministic", json, SceneDiagnosticsFormatter.toJson(snapshot))

        val root = Json.parseToJsonElement(json).jsonObject
        val tg = root["thermalGovernor"]!!.jsonObject
        assertEquals("CONSERVE", tg["budgetTier"]!!.jsonPrimitive.content)
        assertEquals(24.5f, tg["emaFrameTimeMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(33.33f, tg["targetFrameTimeMs"]!!.jsonPrimitive.float, 0.01f)
        assertEquals("THROTTLING", tg["thermalPressure"]!!.jsonPrimitive.content)
        assertEquals(0.94f, tg["thermalHeadroom"]!!.jsonPrimitive.float, 0.001f)
        assertEquals("THROTTLED", tg["thermalHeadroomTier"]!!.jsonPrimitive.content)
        assertEquals("true", tg["effectiveBatterySaver"]!!.jsonPrimitive.content)
        assertEquals("BATTERY", tg["androidGameMode"]!!.jsonPrimitive.content)
        assertEquals("true", tg["preferPowerEfficiency"]!!.jsonPrimitive.content)
        assertEquals("true", tg["gpuOverloaded"]!!.jsonPrimitive.content)

        val markdown = SceneDiagnosticsFormatter.toMarkdown(snapshot)
        assertTrue(markdown.contains("## Thermal, Power & Frame Governor Telemetry"))
        assertTrue(markdown.contains("budgetTier=`CONSERVE`"))
        assertTrue(markdown.contains("preferPowerEfficiency=`true`"))

        // Non-finite / negative headroom serializes as null, and secrets in string fields are redacted.
        val sanitizedSnapshot = snapshot.copy(
            thermalGovernor = ThermalGovernorTelemetry(
                budgetTier = "BALANCED password=hiddenvalue",
                emaFrameTimeMs = Float.NaN,
                targetFrameTimeMs = 16.67f,
                thermalPressure = "ELEVATED",
                thermalHeadroom = Float.NaN,
                thermalHeadroomTier = "PRE_THROTTLE",
                effectiveBatterySaver = false,
                androidGameMode = "STANDARD",
                preferPowerEfficiency = true,
                gpuOverloaded = false,
            ),
        )
        val sanitizedJson = SceneDiagnosticsFormatter.toJson(sanitizedSnapshot, prettyPrint = false)
        assertFalse("Secrets in thermalGovernor strings must be redacted", sanitizedJson.contains("hiddenvalue"))
        val sanitizedTg = Json.parseToJsonElement(sanitizedJson).jsonObject["thermalGovernor"]!!.jsonObject
        assertEquals(JsonNull, sanitizedTg["thermalHeadroom"])
        assertEquals(0f, sanitizedTg["emaFrameTimeMs"]!!.jsonPrimitive.float, 0.001f)
    }

    @Test
    fun `toJson and toMarkdown serialize asset streamer network and sim telemetry with null backward compatibility`() {
        val populated = SceneDiagnosticsSnapshot(
            timestampMs = 1_735_000_000_000L,
            regionName = "Telemetry Region",
            waterHeight = 20.0f,
            cameraEye = Vec3.ZERO,
            cameraLookAt = Vec3(0f, 1f, 0f),
            cameraMode = "ORBIT",
            fovDegrees = 60.0f,
            drawDistanceMeters = 64.0f,
            drawnCount = 10,
            inSightTotalCount = 12,
            regionObjectCount = 50,
            avatarsCount = 2,
            attachmentsCount = 1,
            particlesCount = 0,
            lightsCount = 1,
            skyEnabled = true,
            cloudsActive = false,
            starsActive = false,
            terrainActive = true,
            waterActive = true,
            filter = RenderDebugFilter(),
            assetTelemetry = AssetPipelineTelemetry(
                textures = AssetFetcherTelemetry(
                    ramHits = 80,
                    diskHits = 15,
                    misses = 5,
                    httpErrors = 1,
                    activeHttpRequests = 2,
                    pending = 3,
                    decodeCount = 10,
                    decodeAvgMs = 4.5f,
                    decodeMaxMs = 12.0f,
                    decodeLastMs = 3.2f,
                ),
                meshes = AssetFetcherTelemetry(
                    ramHits = 40,
                    diskHits = 8,
                    misses = 2,
                    decodeCount = 5,
                    decodeAvgMs = 2.1f,
                    decodeMaxMs = 6.0f,
                    decodeLastMs = 1.9f,
                ),
                materials = AssetFetcherTelemetry(
                    ramHits = 20,
                    diskHits = 4,
                    misses = 1,
                    decodeCount = 4,
                    decodeAvgMs = 0.8f,
                    decodeMaxMs = 1.5f,
                    decodeLastMs = 0.7f,
                ),
            ),
            streamerStats = TextureStreamerTelemetry(
                queuedCount = 7,
                activeCount = 2,
                readyForGpuCount = 14,
                readyForGpuBytes = 4L * 1024L * 1024L,
                failedStreams = 1,
                asyncStreamsCompleted = 42,
            ),
            networkTelemetry = NetworkTelemetry(
                udpInKbps = 128.4f,
                udpOutKbps = 24.6f,
                packetsSent = 500,
                packetsReceived = 800,
                packetsResent = 4,
                packetsLost = 1,
                packetLossRatio = 0.002f,
                windowPacketLossRatio = 0.01f,
                bytesOut = 50_000,
                bytesIn = 240_000,
                pingRttMs = 48,
                eventQueuePollCount = 12,
                eventQueueLastPollMs = 140,
                eventQueueAvgPollMs = 185.5f,
                eventQueueMaxPollMs = 420,
            ),
            simTelemetry = SimTelemetry(
                timeDilation = 0.99f,
                simFps = 44.8f,
                physicsFps = 45.0f,
                activeAgents = 18,
                activeScripts = 320,
                pingRttMs = 48,
                updatedAtMs = 1_735_000_000_000L,
            ),
            materialStatuses = emptyList(),
            objects = emptyList(),
        )

        val json = SceneDiagnosticsFormatter.toJson(populated, prettyPrint = false)
        val root = Json.parseToJsonElement(json).jsonObject
        val assetJson = root["assetTelemetry"]!!.jsonObject
        assertEquals(80, assetJson["textures"]!!.jsonObject["ramHits"]!!.jsonPrimitive.int)
        assertEquals(4.5f, assetJson["textures"]!!.jsonObject["decodeAvgMs"]!!.jsonPrimitive.float, 0.01f)
        val streamerJson = root["streamerStats"]!!.jsonObject
        assertEquals(7, streamerJson["queuedCount"]!!.jsonPrimitive.int)
        assertEquals(42, streamerJson["asyncStreamsCompleted"]!!.jsonPrimitive.int)
        val netJson = root["networkTelemetry"]!!.jsonObject
        assertEquals(128.4f, netJson["udpInKbps"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(48, netJson["pingRttMs"]!!.jsonPrimitive.int)
        assertEquals(420, netJson["eventQueueMaxPollMs"]!!.jsonPrimitive.int)
        val simJson = root["simTelemetry"]!!.jsonObject
        assertEquals(44.8f, simJson["simFps"]!!.jsonPrimitive.float, 0.01f)
        assertEquals(18, simJson["activeAgents"]!!.jsonPrimitive.int)

        val md = SceneDiagnosticsFormatter.toMarkdown(populated)
        assertTrue(md.contains("Asset Pipeline"))
        assertTrue(md.contains("Texture Streamer"))
        assertTrue(md.contains("Network & Simulator"))

        val nullCompat = populated.copy(
            assetTelemetry = null,
            streamerStats = null,
            networkTelemetry = null,
            simTelemetry = null,
        )
        val nullJson = SceneDiagnosticsFormatter.toJson(nullCompat, prettyPrint = false)
        val nullRoot = Json.parseToJsonElement(nullJson).jsonObject
        assertTrue(nullRoot["assetTelemetry"] == null || nullRoot["assetTelemetry"] == JsonNull)
        assertTrue(nullRoot["streamerStats"] == null || nullRoot["streamerStats"] == JsonNull)
        assertTrue(nullRoot["networkTelemetry"] == null || nullRoot["networkTelemetry"] == JsonNull)
        assertTrue(nullRoot["simTelemetry"] == null || nullRoot["simTelemetry"] == JsonNull)

        val nullMd = SceneDiagnosticsFormatter.toMarkdown(nullCompat)
        assertFalse(nullMd.contains("## Asset Pipeline"))
        assertFalse(nullMd.contains("## Texture Streamer"))
        assertFalse(nullMd.contains("## Network & Simulator"))
    }
}
