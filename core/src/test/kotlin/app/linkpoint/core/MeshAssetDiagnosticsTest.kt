package app.linkpoint.core

import app.linkpoint.core.diagnostics.MeshAnomalyType
import app.linkpoint.core.diagnostics.MeshAssetDiagnostics
import app.linkpoint.core.diagnostics.MeshAssetSourceKind
import app.linkpoint.core.net.Http
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MeshAssetDiagnosticsTest {

    @Test
    fun healthyPrimCubeAndAvatarBodyPassIntegrityChecks() {
        val cube = PrimVolume.build(PrimParams(), detail = 1)
        val cubeReport = MeshAssetDiagnostics.analyzeAsset(
            assetId = "test-cube",
            name = "Standard Prim Cube",
            sourceKind = MeshAssetSourceKind.PRIM_VOLUME,
            lod = "detail_1",
            faces = cube.faces,
        )
        assertFalse("Standard prim cube should not have reversed normals", cubeReport.hasReversedNormals)
        assertFalse("Standard prim cube should not have negative scaling", cubeReport.hasNegativeScaling)
        assertTrue("Standard prim cube should have 6 faces", cubeReport.faceReports.size == 6)

        val avatarReport = MeshAssetDiagnostics.analyzeAsset(
            assetId = "system-avatar-body",
            name = "System Avatar Body Rig (HEAD / UPPER / LOWER / EYES)",
            sourceKind = MeshAssetSourceKind.AVATAR_BODY,
            lod = "bind_pose",
            faces = AvatarBodyMesh.FACES,
            skin = AvatarBodyMesh.SKIN,
        )
        assertTrue("System avatar body rig should be completely healthy: ${avatarReport.anomalies}", avatarReport.isHealthy)
        assertFalse("System avatar body rig should not have reversed normals", avatarReport.hasReversedNormals)
        assertFalse("System avatar body rig should not have inverted UVs", avatarReport.hasInvertedUvs)
        assertFalse("System avatar body rig should not have negative scaling", avatarReport.hasNegativeScaling)
        assertEquals(4, avatarReport.faceReports.size)
        for (faceReport in avatarReport.faceReports) {
            assertFalse("Face ${faceReport.faceIndex} should not have reversed normals", faceReport.hasReversedNormals)
            assertFalse(
                "Face ${faceReport.faceIndex} should not have inverted UVs (ratio=${faceReport.invertedUvRatio})",
                faceReport.hasInvertedUvs,
            )
        }
        // HEAD and EYES faces should have zero inverted UV triangles.
        assertEquals(0, avatarReport.faceReports[AvatarBodyMesh.FACE_HEAD].invertedUvTriangleCount)
        assertEquals(0, avatarReport.faceReports[AvatarBodyMesh.FACE_EYES].invertedUvTriangleCount)
    }

    @Test
    fun disconnectedEmptySceneScanReportsZeroFlaggedForSystemAvatarBody() {
        val scene = SceneStore()
        val dummyHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val meshFetcher = MeshFetcher(dummyHttp, scope, { null })
        val sculptFetcher = SculptFetcher(dummyHttp, scope, { null })

        val summary = MeshAssetDiagnostics.scanSceneAndLoadedAssets(
            scene = scene,
            meshFetcher = meshFetcher,
            sculptFetcher = sculptFetcher,
            includePrimsAndAvatar = true,
        )

        assertEquals(1, summary.totalAssetsScanned)
        assertEquals(1, summary.healthyCount)
        assertEquals(0, summary.flaggedCount)
        assertEquals(0, summary.reversedNormalsCount)
        assertEquals(0, summary.invertedUvsCount)
        assertEquals(0, summary.negativeScalingCount)
        assertEquals("system-avatar-body", summary.reports.single().assetId)
        assertTrue(summary.reports.single().isHealthy)
    }

    @Test
    fun detectsReversedNormalsAndInwardShells() {
        // A single triangle in XY plane at z = +0.5 with counter-clockwise winding (+Z geometric normal),
        // but stored vertex normals pointing along -Z (opposing the triangle's winding normal).
        val positions = floatArrayOf(
            0f, 0f, 0.5f,
            1f, 0f, 0.5f,
            0f, 1f, 0.5f,
        )
        val reversedNormals = floatArrayOf(
            0f, 0f, -1f,
            0f, 0f, -1f,
            0f, 0f, -1f,
        )
        val uvs = floatArrayOf(
            0f,
            0f,
            1f,
            0f,
            0f,
            1f,
        )
        val indices = intArrayOf(0, 1, 2)
        val badFace = MeshFace(0, positions, reversedNormals, uvs, indices)

        val report = MeshAssetDiagnostics.analyzeAsset(
            assetId = "mesh-rev-normals",
            name = "Flipped Normal Mesh",
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "high_lod",
            faces = listOf(badFace),
        )

        assertTrue(report.hasReversedNormals)
        assertTrue(MeshAnomalyType.REVERSED_NORMALS in report.anomalies)
        assertEquals(1, report.faceReports[0].windingMismatchTriangleCount)
        assertEquals(1.0f, report.faceReports[0].reversedNormalRatio, 1e-4f)
    }

    @Test
    fun detectsInvertedUvCoordinatesAndNegativeTextureEntryRepeats() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        // Inverted UV triangle: (0,0) -> (0,1) -> (1,0) has negative 2D signed cross product (-1)
        val invertedUvs = floatArrayOf(
            0f,
            0f,
            0f,
            1f,
            1f,
            0f,
        )
        val indices = intArrayOf(0, 1, 2)
        val face = MeshFace(0, positions, normals, invertedUvs, indices)

        val negRepeatAppearance = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = -1f,
            repeatV = 1f,
            glow = 0f,
        )
        val texEntry = TextureEntry(negRepeatAppearance, emptyMap())

        val report = MeshAssetDiagnostics.analyzeAsset(
            assetId = "mesh-inv-uv",
            name = "Mirrored UV Mesh",
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "high_lod",
            faces = listOf(face),
            textures = texEntry,
        )

        assertTrue(report.hasInvertedUvs)
        assertTrue(MeshAnomalyType.INVERTED_UV_COORDS in report.anomalies)
        assertTrue(MeshAnomalyType.NEGATIVE_TEXTURE_ENTRY_REPEATS in report.anomalies)
        assertEquals(listOf(0), report.negativeTextureRepeatFaces)
        assertEquals(1, report.faceReports[0].invertedUvTriangleCount)
        assertEquals(1.0f, report.faceReports[0].invertedUvRatio, 1e-4f)
    }

    @Test
    fun detectsNegativeObjectScaleAndNegativeBindMatrixDeterminants() {
        val cube = PrimVolume.build(PrimParams(), detail = 1)
        // Bind-shape matrix with negative X scale (-1, 1, 1) -> determinant = -1
        val negativeBindShape = floatArrayOf(
            -1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        // Joint inverse-bind matrix with negative Z scale (1, 1, -1) -> determinant = -1
        val negativeInvBind = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, -1f, 0f,
            0f, 0f, 0f, 1f,
        )
        val skin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis"),
            bindShape = negativeBindShape,
            inverseBind = listOf(negativeInvBind),
            altInverseBind = null,
            pelvisOffset = null,
        )

        val report = MeshAssetDiagnostics.analyzeAsset(
            assetId = "mesh-neg-scale",
            name = "Mirrored Rigged Mesh",
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "high_lod",
            faces = cube.faces,
            skin = skin,
            objectScale = Vec3(-0.5f, 1.0f, 1.0f),
        )

        assertTrue(report.hasNegativeScaling)
        assertTrue(report.hasNegativeObjectScale)
        assertEquals(-1.0f, report.bindShapeDeterminant ?: 0f, 1e-4f)
        assertEquals(listOf("mPelvis"), report.negativeInverseBindJoints)
        assertTrue(MeshAnomalyType.NEGATIVE_OBJECT_SCALE in report.anomalies)
        assertTrue(MeshAnomalyType.NEGATIVE_BIND_SHAPE_DETERMINANT in report.anomalies)
        assertTrue(MeshAnomalyType.NEGATIVE_INVERSE_BIND_DETERMINANT in report.anomalies)
    }

    @Test
    fun scanSceneAndFormatMarkdownReportIncludesFlaggedSceneObjects() {
        val scene = SceneStore()
        val meshId = UUID.randomUUID()
        scene.putForTest(
            SimObject(
                localId = 42L,
                fullId = UUID.randomUUID(),
                scale = Vec3(-1f, 2f, 1f),
                sculpt = SculptInfo(meshId, 5), // SculptKind.MESH
            ),
        )
        val dummyHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val meshFetcher = MeshFetcher(dummyHttp, scope, { null })
        val sculptFetcher = SculptFetcher(dummyHttp, scope, { null })

        val summary = MeshAssetDiagnostics.scanSceneAndLoadedAssets(
            scene = scene,
            meshFetcher = meshFetcher,
            sculptFetcher = sculptFetcher,
            objectNames = mapOf(42L to "Mirrored Crate"),
            includePrimsAndAvatar = true,
        )

        assertTrue(summary.totalAssetsScanned >= 2)
        assertEquals(1, summary.negativeScalingCount)
        val md = MeshAssetDiagnostics.formatMarkdownReport(summary)
        assertTrue(md.contains("# 3D Asset Metadata & Mesh Integrity Scan"))
        assertTrue(md.contains("Mirrored Crate"))
        assertTrue(md.contains("Negative Object Scale"))
    }

    @Test
    fun mirroredUvOnlyFixtureScansUnflaggedWhileTrackingInformationalCountAndReversedNormalsStillFlag() = runBlocking {
        val positions = floatArrayOf(
            0f, 0f, 0.5f,
            1f, 0f, 0.5f,
            0f, 1f, 0.5f,
        )
        val outwardNormals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        val reversedNormals = floatArrayOf(
            0f, 0f, -1f,
            0f, 0f, -1f,
            0f, 0f, -1f,
        )
        val normalUvs = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
        val mirroredUvs = floatArrayOf(0f, 0f, 0f, 1f, 1f, 0f)
        val indices = intArrayOf(0, 1, 2)

        val mirroredFace = MeshFace(0, positions, outwardNormals, mirroredUvs, indices)
        val reversedFace = MeshFace(0, positions, reversedNormals, normalUvs, indices)

        val mirroredReport = MeshAssetDiagnostics.analyzeAsset(
            assetId = "fixture-mirrored-uv-only",
            name = "Mirrored UV Fixture",
            sourceKind = MeshAssetSourceKind.LLMESH,
            lod = "high_lod",
            faces = listOf(mirroredFace),
        )
        assertTrue("Mirrored-UV-only asset must scan healthy/unflagged", mirroredReport.isHealthy)
        assertTrue("Mirrored-UV-only asset must have no defect anomalies", mirroredReport.defectAnomalies.isEmpty())
        assertTrue("Mirrored-UV-only asset must still report informational hasInvertedUvs", mirroredReport.hasInvertedUvs)
        assertFalse(mirroredReport.hasReversedNormals)
        assertFalse(mirroredReport.hasNegativeScaling)
        assertTrue(mirroredReport.summaryMessage.startsWith("OK"))

        val mirroredId = UUID.randomUUID()
        val reversedId = UUID.randomUUID()
        val decodedById = mapOf(
            mirroredId to LlMesh.Decoded("high_lod", listOf(mirroredFace), hasSkin = false),
            reversedId to LlMesh.Decoded("high_lod", listOf(reversedFace), hasSkin = false),
        )
        val fixtureHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): app.linkpoint.core.net.HttpResponse {
                val id = url.substringAfter("mesh_id=").substringBefore("&")
                return app.linkpoint.core.net.HttpResponse(200, id.encodeToByteArray())
            }
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            override suspend fun put(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val meshFetcher = MeshFetcher(fixtureHttp, scope, { "https://example.invalid/mesh" }).apply {
                meshDecoder = { bytes, _, _ ->
                    decodedById.getValue(UUID.fromString(bytes.decodeToString()))
                }
            }
            val sculptFetcher = SculptFetcher(fixtureHttp, scope, { null })

            // 1. Scene with only mirrored-UV asset + system avatar rig: 0 flagged, 1 informational invertedUv.
            val _ = meshFetcher.request(mirroredId)!!.await().getOrThrow()
            assertTrue(meshFetcher.peek(mirroredId) != null)
            val mirroredOnlyScene = SceneStore()
            mirroredOnlyScene.putForTest(
                SimObject(
                    localId = 101L,
                    fullId = UUID.randomUUID(),
                    scale = Vec3(1f, 1f, 1f),
                    sculpt = SculptInfo(mirroredId, 5),
                ),
            )
            val mirroredOnlySummary = MeshAssetDiagnostics.scanSceneAndLoadedAssets(
                scene = mirroredOnlyScene,
                meshFetcher = meshFetcher,
                sculptFetcher = sculptFetcher,
                objectNames = mapOf(101L to "Mirrored Texture Prop"),
                includePrimsAndAvatar = true,
            )
            assertEquals(2, mirroredOnlySummary.totalAssetsScanned)
            assertEquals(2, mirroredOnlySummary.healthyCount)
            assertEquals(0, mirroredOnlySummary.flaggedCount)
            assertEquals(0, mirroredOnlySummary.reversedNormalsCount)
            assertEquals(1, mirroredOnlySummary.invertedUvsCount)
            assertEquals(0, mirroredOnlySummary.negativeScalingCount)
            val mirroredMd = MeshAssetDiagnostics.formatMarkdownReport(mirroredOnlySummary)
            assertFalse("Mirrored-UV-only scan must not tag assets as FLAGGED", mirroredMd.contains("## [FLAGGED"))

            // 2. Add a reversed-normals asset to the scene: only the reversed-normals asset flags and sorts first.
            val _ = meshFetcher.request(reversedId)!!.await().getOrThrow()
            assertTrue(meshFetcher.peek(reversedId) != null)
            mirroredOnlyScene.putForTest(
                SimObject(
                    localId = 102L,
                    fullId = UUID.randomUUID(),
                    scale = Vec3(1f, 1f, 1f),
                    sculpt = SculptInfo(reversedId, 5),
                ),
            )
            val mixedSummary = MeshAssetDiagnostics.scanSceneAndLoadedAssets(
                scene = mirroredOnlyScene,
                meshFetcher = meshFetcher,
                sculptFetcher = sculptFetcher,
                objectNames = mapOf(101L to "Mirrored Texture Prop", 102L to "Inside-Out Prop"),
                includePrimsAndAvatar = true,
            )
            assertEquals(3, mixedSummary.totalAssetsScanned)
            assertEquals(2, mixedSummary.healthyCount)
            assertEquals(1, mixedSummary.flaggedCount)
            assertEquals(1, mixedSummary.reversedNormalsCount)
            assertEquals(1, mixedSummary.invertedUvsCount)
            assertEquals(0, mixedSummary.negativeScalingCount)
            assertEquals(reversedId.toString(), mixedSummary.reports.first().assetId)
            assertFalse(mixedSummary.reports.first().isHealthy)
        } finally {
            scope.cancel()
        }
    }
}
