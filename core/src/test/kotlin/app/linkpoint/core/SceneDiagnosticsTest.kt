package app.linkpoint.core

import app.linkpoint.core.diagnostics.DrawnFaceDiagnostics
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.diagnostics.RayTestableEntity
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticLabel
import app.linkpoint.core.diagnostics.SceneDiagnosticsAnalyzer
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.diagnostics.SceneObjectCategory
import app.linkpoint.core.diagnostics.SceneObjectDiagnostics
import app.linkpoint.core.diagnostics.ScreenCoverageMetrics
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.StereoConfig
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
