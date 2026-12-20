package app.linkpoint.core.diagnostics

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

enum class MeshAssetSourceKind(val label: String) {
    LLMESH("LLMesh Asset"),
    SCULPT("Sculpt Map"),
    PRIM_VOLUME("Procedural Prim"),
    AVATAR_BODY("Avatar Body Rig"),
}

enum class MeshAnomalyType(
    val label: String,
    val isInformational: Boolean = false,
) {
    REVERSED_NORMALS("Reversed Normals / Winding"),
    DEGENERATE_NORMALS("Zero or Non-Finite Normals"),
    INVERTED_UV_COORDS("Inverted UV Winding (Mirrored UVs)", isInformational = true),
    OUT_OF_RANGE_UVS("Non-Finite or Extreme UV Coordinates"),
    NEGATIVE_OBJECT_SCALE("Negative Object Scale"),
    NEGATIVE_BIND_SHAPE_DETERMINANT("Negative Bind-Shape Matrix Scale"),
    NEGATIVE_INVERSE_BIND_DETERMINANT("Negative Joint Inverse-Bind Scale"),
    NEGATIVE_TEXTURE_ENTRY_REPEATS("Inverted TextureEntry UV Repeats", isInformational = true),
}

data class MeshFaceMetadataReport(
    val faceIndex: Int,
    val vertexCount: Int,
    val triangleCount: Int,
    val degenerateTriangleCount: Int,
    val boundsMin: FloatArray,
    val boundsMax: FloatArray,
    val uvMin: FloatArray,
    val uvMax: FloatArray,
    /** Triangles where stored vertex normals oppose the right-handed geometric face normal (dot < -0.15). */
    val windingMismatchTriangleCount: Int,
    /** Triangles whose normals point inward toward the face centroid rather than outward. */
    val inwardCentroidTriangleCount: Int,
    /** Effective reversed-normal ratio in 0..1 across valid triangles. */
    val reversedNormalRatio: Float,
    val zeroOrNaNNormalCount: Int,
    /** Triangles where 2D UV signed area ((u1-u0)*(v2-v0) - (v1-v0)*(u2-u0)) is negative. */
    val invertedUvTriangleCount: Int,
    val zeroAreaUvTriangleCount: Int,
    /** Fraction of UV-mapped triangles with negative 2D UV winding area (0..1). */
    val invertedUvRatio: Float,
    val nonFiniteOrExtremeUvCount: Int,
) {
    val hasReversedNormals: Boolean
        get() = reversedNormalRatio > 0.25f

    val hasInvertedUvs: Boolean
        get() = invertedUvRatio > 0.50f
}

data class MeshAssetDiagnosticReport(
    val assetId: String,
    val name: String,
    val sourceKind: MeshAssetSourceKind,
    val lod: String,
    val localId: Long? = null,
    val objectScale: Vec3 = Vec3(1f, 1f, 1f),
    val hasNegativeObjectScale: Boolean = false,
    val bindShapeDeterminant: Float? = null,
    val negativeInverseBindJoints: List<String> = emptyList(),
    val unknownRigJoints: List<String> = emptyList(),
    val sculptMirrored: Boolean = false,
    val sculptInverted: Boolean = false,
    val negativeTextureRepeatFaces: List<Int> = emptyList(),
    val totalVertices: Int,
    val totalTriangles: Int,
    val faceReports: List<MeshFaceMetadataReport>,
    val anomalies: List<MeshAnomalyType>,
    val summaryMessage: String,
) {
    val defectAnomalies: List<MeshAnomalyType>
        get() = anomalies.filterNot { it.isInformational }

    val isHealthy: Boolean get() = anomalies.none { !it.isInformational }

    val hasReversedNormals: Boolean
        get() = MeshAnomalyType.REVERSED_NORMALS in anomalies || MeshAnomalyType.DEGENERATE_NORMALS in anomalies

    val hasInvertedUvs: Boolean
        get() = MeshAnomalyType.INVERTED_UV_COORDS in anomalies ||
            MeshAnomalyType.OUT_OF_RANGE_UVS in anomalies ||
            MeshAnomalyType.NEGATIVE_TEXTURE_ENTRY_REPEATS in anomalies

    val hasNegativeScaling: Boolean
        get() = MeshAnomalyType.NEGATIVE_OBJECT_SCALE in anomalies ||
            MeshAnomalyType.NEGATIVE_BIND_SHAPE_DETERMINANT in anomalies ||
            MeshAnomalyType.NEGATIVE_INVERSE_BIND_DETERMINANT in anomalies
}

data class SceneMeshScanSummary(
    val timestampMs: Long = System.currentTimeMillis(),
    val totalAssetsScanned: Int,
    val healthyCount: Int,
    val flaggedCount: Int,
    val reversedNormalsCount: Int,
    val invertedUvsCount: Int,
    val negativeScalingCount: Int,
    val reports: List<MeshAssetDiagnosticReport>,
)

/**
 * Diagnostic scanner for 3D mesh assets (LLMesh, sculpt maps, procedural prims, and avatar body rigs).
 *
 * Inspects per-face and per-asset metadata for:
 * 1. **Reversed normals / winding mismatches**: compares stored vertex normals against right-handed
 *    geometric triangle normals `(P1 - P0) x (P2 - P0)` as well as radial outward direction from the
 *    mesh centroid (detecting both normal-vs-winding disagreement and double-flipped inward shells).
 * 2. **Inverted UV coordinates**: computes the 2D UV signed Jacobian area per triangle
 *    `(u1 - u0)*(v2 - v0) - (v1 - v0)*(u2 - u0)` to detect mirrored/upside-down UV islands, non-finite
 *    or extreme UV coordinates, and negative `TextureEntry` UV repeat scales.
 * 3. **Negative scaling issues**: inspects in-world `SimObject.scale` components, rigged mesh 4x4
 *    `bindShape` 3x3 determinant (`det < 0` flips handedness), and per-joint `inverseBind` determinants.
 */
object MeshAssetDiagnostics {

    /**
     * Upper-left 3x3 determinant of a 16-float column-major 4x4 matrix.
     * A negative value means the transform contains an odd number of negative scale axes (reflection / inside-out flip).
     */
    fun determinant3x3FromMat4(m: FloatArray): Float {
        if (m.size < 11) return 1f
        val m00 = m[0]
        val m01 = m[4]
        val m02 = m[8]
        val m10 = m[1]
        val m11 = m[5]
        val m12 = m[9]
        val m20 = m[2]
        val m21 = m[6]
        val m22 = m[10]
        return m00 * (m11 * m22 - m12 * m21) -
            m01 * (m10 * m22 - m12 * m20) +
            m02 * (m10 * m21 - m11 * m20)
    }

    /** Analyze a single [MeshFace] for normal orientation, winding consistency, and UV coordinate integrity. */
    fun analyzeFace(
        face: MeshFace,
        meshCentroid: FloatArray? = null,
    ): MeshFaceMetadataReport {
        val vCount = face.vertexCount
        val pos = face.positions
        val nrm = face.normals
        val uvs = face.uvs
        val idx = face.indices

        val bMin = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        val bMax = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
        val uMin = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        val uMax = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)

        var zeroOrNaNNormals = 0
        var nonFiniteOrExtremeUvs = 0
        var cx = 0f
        var cy = 0f
        var cz = 0f

        for (v in 0 until vCount) {
            val px = pos[v * 3]
            val py = pos[v * 3 + 1]
            val pz = pos[v * 3 + 2]
            if (px.isFinite() && py.isFinite() && pz.isFinite()) {
                if (px < bMin[0]) bMin[0] = px
                if (py < bMin[1]) bMin[1] = py
                if (pz < bMin[2]) bMin[2] = pz
                if (px > bMax[0]) bMax[0] = px
                if (py > bMax[1]) bMax[1] = py
                if (pz > bMax[2]) bMax[2] = pz
                cx += px
                cy += py
                cz += pz
            }

            if (v * 3 + 2 < nrm.size) {
                val nx = nrm[v * 3]
                val ny = nrm[v * 3 + 1]
                val nz = nrm[v * 3 + 2]
                if (!nx.isFinite() || !ny.isFinite() || !nz.isFinite()) {
                    zeroOrNaNNormals++
                } else {
                    val lenSq = nx * nx + ny * ny + nz * nz
                    if (lenSq < 1e-6f) zeroOrNaNNormals++
                }
            } else {
                zeroOrNaNNormals++
            }

            if (v * 2 + 1 < uvs.size) {
                val u = uvs[v * 2]
                val w = uvs[v * 2 + 1]
                if (!u.isFinite() || !w.isFinite() || abs(u) > 100f || abs(w) > 100f) {
                    nonFiniteOrExtremeUvs++
                } else {
                    if (u < uMin[0]) uMin[0] = u
                    if (w < uMin[1]) uMin[1] = w
                    if (u > uMax[0]) uMax[0] = u
                    if (w > uMax[1]) uMax[1] = w
                }
            }
        }

        if (vCount == 0) {
            for (k in 0..2) {
                bMin[k] = 0f
                bMax[k] = 0f
            }
            for (k in 0..1) {
                uMin[k] = 0f
                uMax[k] = 0f
            }
        } else {
            cx /= vCount.toFloat()
            cy /= vCount.toFloat()
            cz /= vCount.toFloat()
        }
        val refCx = meshCentroid?.getOrNull(0) ?: cx
        val refCy = meshCentroid?.getOrNull(1) ?: cy
        val refCz = meshCentroid?.getOrNull(2) ?: cz

        val triCount = idx.size / 3
        var degenerateTris = 0
        var windingMismatchTris = 0
        var inwardCentroidTris = 0
        var radialCheckedTris = 0
        var invertedUvTris = 0
        var zeroAreaUvTris = 0

        var t = 0
        while (t + 2 < idx.size) {
            val i0 = idx[t]
            val i1 = idx[t + 1]
            val i2 = idx[t + 2]
            t += 3
            if (i0 !in 0 until vCount || i1 !in 0 until vCount || i2 !in 0 until vCount) {
                degenerateTris++
                continue
            }
            val ax = pos[i0 * 3]
            val ay = pos[i0 * 3 + 1]
            val az = pos[i0 * 3 + 2]
            val bx = pos[i1 * 3]
            val by = pos[i1 * 3 + 1]
            val bz = pos[i1 * 3 + 2]
            val dx = pos[i2 * 3]
            val dy = pos[i2 * 3 + 1]
            val dz = pos[i2 * 3 + 2]

            val abx = bx - ax
            val aby = by - ay
            val abz = bz - az
            val acx = dx - ax
            val acy = dy - ay
            val acz = dz - az
            val gnx = aby * acz - abz * acy
            val gny = abz * acx - abx * acz
            val gnz = abx * acy - aby * acx
            val gLen = sqrt(gnx * gnx + gny * gny + gnz * gnz)
            if (gLen <= 1e-10f || !gLen.isFinite()) {
                degenerateTris++
            } else {
                val ngX = gnx / gLen
                val ngY = gny / gLen
                val ngZ = gnz / gLen
                if (i0 * 3 + 2 < nrm.size && i1 * 3 + 2 < nrm.size && i2 * 3 + 2 < nrm.size) {
                    val snx = nrm[i0 * 3] + nrm[i1 * 3] + nrm[i2 * 3]
                    val sny = nrm[i0 * 3 + 1] + nrm[i1 * 3 + 1] + nrm[i2 * 3 + 1]
                    val snz = nrm[i0 * 3 + 2] + nrm[i1 * 3 + 2] + nrm[i2 * 3 + 2]
                    val sLen = sqrt(snx * snx + sny * sny + snz * snz)
                    if (sLen > 1e-6f) {
                        val nsX = snx / sLen
                        val nsY = sny / sLen
                        val nsZ = snz / sLen
                        val windingDot = nsX * ngX + nsY * ngY + nsZ * ngZ
                        if (windingDot < -0.15f) {
                            windingMismatchTris++
                        }
                        val tcx = (ax + bx + dx) / 3f - refCx
                        val tcy = (ay + by + dy) / 3f - refCy
                        val tcz = (az + bz + dz) / 3f - refCz
                        val rLen = sqrt(tcx * tcx + tcy * tcy + tcz * tcz)
                        if (rLen > 1e-4f) {
                            radialCheckedTris++
                            val radialDot = (tcx * nsX + tcy * nsY + tcz * nsZ) / rLen
                            if (radialDot < -0.15f) {
                                inwardCentroidTris++
                            }
                        }
                    }
                }
            }

            if (i0 * 2 + 1 < uvs.size && i1 * 2 + 1 < uvs.size && i2 * 2 + 1 < uvs.size) {
                val u0 = uvs[i0 * 2]
                val v0 = uvs[i0 * 2 + 1]
                val u1 = uvs[i1 * 2]
                val v1 = uvs[i1 * 2 + 1]
                val u2 = uvs[i2 * 2]
                val v2 = uvs[i2 * 2 + 1]
                val uvCross = (u1 - u0) * (v2 - v0) - (v1 - v0) * (u2 - u0)
                if (abs(uvCross) <= 1e-8f || !uvCross.isFinite()) {
                    zeroAreaUvTris++
                } else if (uvCross < 0f) {
                    invertedUvTris++
                }
            }
        }

        val validTris = (triCount - degenerateTris).coerceAtLeast(1)
        val windingMismatchRatio = windingMismatchTris.toFloat() / validTris.toFloat()
        val inwardRatio = if (radialCheckedTris > 0) inwardCentroidTris.toFloat() / radialCheckedTris.toFloat() else 0f
        // Flag reversed normals if stored normals oppose triangle winding OR if the majority (>75%) of
        // triangles point inward toward the centroid (when both winding and normals were flipped together).
        val effectiveReversedNormalRatio = if (inwardRatio > 0.75f) {
            maxOf(windingMismatchRatio, inwardRatio)
        } else {
            windingMismatchRatio
        }

        val validUvTris = (triCount - zeroAreaUvTris).coerceAtLeast(1)
        val invertedUvRatio = if (triCount > zeroAreaUvTris) {
            invertedUvTris.toFloat() / validUvTris.toFloat()
        } else {
            0f
        }

        if (!uMin[0].isFinite()) {
            uMin[0] = 0f
            uMin[1] = 0f
            uMax[0] = 0f
            uMax[1] = 0f
        }

        return MeshFaceMetadataReport(
            faceIndex = face.faceIndex,
            vertexCount = vCount,
            triangleCount = triCount,
            degenerateTriangleCount = degenerateTris,
            boundsMin = bMin,
            boundsMax = bMax,
            uvMin = uMin,
            uvMax = uMax,
            windingMismatchTriangleCount = windingMismatchTris,
            inwardCentroidTriangleCount = inwardCentroidTris,
            reversedNormalRatio = effectiveReversedNormalRatio,
            zeroOrNaNNormalCount = zeroOrNaNNormals,
            invertedUvTriangleCount = invertedUvTris,
            zeroAreaUvTriangleCount = zeroAreaUvTris,
            invertedUvRatio = invertedUvRatio,
            nonFiniteOrExtremeUvCount = nonFiniteOrExtremeUvs,
        )
    }

    /** Analyze a decoded LLMesh asset along with optional in-world object scale and [TextureEntry]. */
    fun analyzeDecodedMesh(
        assetId: String,
        name: String,
        decoded: LlMesh.Decoded,
        localId: Long? = null,
        objectScale: Vec3 = Vec3(1f, 1f, 1f),
        textures: TextureEntry? = null,
    ): MeshAssetDiagnosticReport = analyzeAsset(
        assetId = assetId,
        name = name,
        sourceKind = MeshAssetSourceKind.LLMESH,
        lod = decoded.lod,
        faces = decoded.faces,
        skin = decoded.skin,
        localId = localId,
        objectScale = objectScale,
        textures = textures,
    )

    /** Analyze any multi-face 3D asset (LLMesh, Sculpt, PrimVolume, or AvatarBodyMesh). */
    fun analyzeAsset(
        assetId: String,
        name: String,
        sourceKind: MeshAssetSourceKind,
        lod: String,
        faces: List<MeshFace>,
        skin: LlMesh.MeshSkin? = null,
        localId: Long? = null,
        objectScale: Vec3 = Vec3(1f, 1f, 1f),
        textures: TextureEntry? = null,
        sculptType: Int = 0,
    ): MeshAssetDiagnosticReport {
        // Compute global mesh centroid across all faces for outward-normal validation.
        var sumX = 0f
        var sumY = 0f
        var sumZ = 0f
        var totalVerts = 0
        for (f in faces) {
            val n = f.vertexCount
            for (v in 0 until n) {
                val px = f.positions[v * 3]
                val py = f.positions[v * 3 + 1]
                val pz = f.positions[v * 3 + 2]
                if (px.isFinite() && py.isFinite() && pz.isFinite()) {
                    sumX += px
                    sumY += py
                    sumZ += pz
                    totalVerts++
                }
            }
        }
        val centroid = if (totalVerts > 0) {
            floatArrayOf(sumX / totalVerts, sumY / totalVerts, sumZ / totalVerts)
        } else {
            null
        }

        val faceReports = faces.map { analyzeFace(it, centroid) }
        val totalTriangles = faceReports.sumOf { it.triangleCount }

        val hasNegativeScale = objectScale.x <= 0f || objectScale.y <= 0f || objectScale.z <= 0f
        val bindDet = skin?.let { determinant3x3FromMat4(it.bindShape) }
        val negInvBindJoints = ArrayList<String>()
        if (skin != null) {
            for (i in skin.jointNames.indices) {
                val m = skin.inverseBind.getOrNull(i) ?: continue
                if (determinant3x3FromMat4(m) < -1e-6f) {
                    negInvBindJoints += skin.jointNames[i]
                }
            }
        }

        val negTexFaces = ArrayList<Int>()
        if (textures != null) {
            for (f in faces) {
                val app = textures.face(f.faceIndex)
                if (app.repeatU < 0f || app.repeatV < 0f) {
                    negTexFaces += f.faceIndex
                }
            }
        }

        val anomalies = ArrayList<MeshAnomalyType>()
        if (faceReports.any { it.hasReversedNormals }) {
            anomalies += MeshAnomalyType.REVERSED_NORMALS
        }
        if (faceReports.any { it.zeroOrNaNNormalCount > 0 }) {
            anomalies += MeshAnomalyType.DEGENERATE_NORMALS
        }
        if (faceReports.any { it.hasInvertedUvs }) {
            anomalies += MeshAnomalyType.INVERTED_UV_COORDS
        }
        if (faceReports.any { it.nonFiniteOrExtremeUvCount > 0 }) {
            anomalies += MeshAnomalyType.OUT_OF_RANGE_UVS
        }
        if (hasNegativeScale) {
            anomalies += MeshAnomalyType.NEGATIVE_OBJECT_SCALE
        }
        if (bindDet != null && bindDet < -1e-6f) {
            anomalies += MeshAnomalyType.NEGATIVE_BIND_SHAPE_DETERMINANT
        }
        if (negInvBindJoints.isNotEmpty()) {
            anomalies += MeshAnomalyType.NEGATIVE_INVERSE_BIND_DETERMINANT
        }
        if (negTexFaces.isNotEmpty()) {
            anomalies += MeshAnomalyType.NEGATIVE_TEXTURE_ENTRY_REPEATS
        }

        val defectAnomalies = anomalies.filterNot { it.isInformational }
        val infoAnomalies = anomalies.filter { it.isInformational }
        val summary = when {
            defectAnomalies.isNotEmpty() -> anomalies.joinToString(" · ") { it.label }

            infoAnomalies.isNotEmpty() ->
                "OK (${infoAnomalies.joinToString(" · ") { it.label }}) · ${faces.size} face(s), $totalVerts verts, $totalTriangles tris"

            else ->
                "OK · ${faces.size} face(s), $totalVerts verts, $totalTriangles tris — normals outward, UVs consistent, positive scale"
        }

        return MeshAssetDiagnosticReport(
            assetId = assetId,
            name = name,
            sourceKind = sourceKind,
            lod = lod,
            localId = localId,
            objectScale = objectScale,
            hasNegativeObjectScale = hasNegativeScale,
            bindShapeDeterminant = bindDet,
            negativeInverseBindJoints = negInvBindJoints,
            unknownRigJoints = skin?.unknownJoints.orEmpty(),
            sculptMirrored = (sculptType and 0x80) != 0,
            sculptInverted = (sculptType and 0x40) != 0,
            negativeTextureRepeatFaces = negTexFaces,
            totalVertices = totalVerts,
            totalTriangles = totalTriangles,
            faceReports = faceReports,
            anomalies = anomalies,
            summaryMessage = summary,
        )
    }

    /**
     * Scans all currently loaded 3D meshes in [meshFetcher], sculpt maps in [sculptFetcher],
     * in-world objects in [scene], and (when [includePrimsAndAvatar] is true) procedural prims
     * and the built-in system avatar body rig.
     */
    fun scanSceneAndLoadedAssets(
        scene: SceneStore,
        meshFetcher: MeshFetcher,
        sculptFetcher: SculptFetcher,
        objectNames: Map<Long, String> = emptyMap(),
        includePrimsAndAvatar: Boolean = true,
    ): SceneMeshScanSummary {
        val reports = ArrayList<MeshAssetDiagnosticReport>()
        val loadedMeshes: Map<UUID, LlMesh.Decoded> = meshFetcher.loadedMeshes()
        val loadedSculpts: Map<UUID, J2kImage> = sculptFetcher.loadedSculpts()
        val sceneObjects: List<SimObject> = scene.snapshot()

        val seenMeshIds = HashSet<UUID>()
        val seenSculptIds = HashSet<UUID>()

        // 1. Scan all in-world scene objects (meshes, sculpts, and optionally procedural prims).
        for (obj in sceneObjects) {
            if (obj.pcode != PCode.PRIM) continue
            val objName = objectNames[obj.localId]?.takeIf { it.isNotBlank() }
                ?: obj.text?.takeIf { it.isNotBlank() }
                ?: "Object #${obj.localId}"
            val sculpt = obj.sculpt
            when {
                sculpt != null && sculpt.kind == SculptKind.MESH -> {
                    seenMeshIds += sculpt.assetId
                    val decoded = loadedMeshes[sculpt.assetId] ?: meshFetcher.peek(sculpt.assetId)
                    if (decoded != null) {
                        reports += analyzeAsset(
                            assetId = sculpt.assetId.toString(),
                            name = "$objName (localId ${obj.localId})",
                            sourceKind = MeshAssetSourceKind.LLMESH,
                            lod = decoded.lod,
                            faces = decoded.faces,
                            skin = decoded.skin,
                            localId = obj.localId,
                            objectScale = obj.scale,
                            textures = obj.textures,
                        )
                    } else if (obj.scale.x <= 0f || obj.scale.y <= 0f || obj.scale.z <= 0f) {
                        // Even if mesh bytes haven't arrived yet, report negative object scaling!
                        reports += analyzeAsset(
                            assetId = sculpt.assetId.toString(),
                            name = "$objName (pending mesh · localId ${obj.localId})",
                            sourceKind = MeshAssetSourceKind.LLMESH,
                            lod = "pending",
                            faces = emptyList(),
                            localId = obj.localId,
                            objectScale = obj.scale,
                            textures = obj.textures,
                        )
                    }
                }

                sculpt != null && sculpt.kind == SculptKind.SCULPT -> {
                    seenSculptIds += sculpt.assetId
                    val img = loadedSculpts[sculpt.assetId] ?: sculptFetcher.peek(sculpt.assetId)
                    if (img != null) {
                        val face = Sculpt.build(img, sculpt.type)
                        reports += analyzeAsset(
                            assetId = sculpt.assetId.toString(),
                            name = "$objName (Sculpt type 0x${sculpt.type.toString(16)})",
                            sourceKind = MeshAssetSourceKind.SCULPT,
                            lod = "${img.width}x${img.height}",
                            faces = listOf(face),
                            localId = obj.localId,
                            objectScale = obj.scale,
                            textures = obj.textures,
                            sculptType = sculpt.type,
                        )
                    }
                }

                includePrimsAndAvatar -> {
                    val primMesh = PrimVolume.build(obj.params, detail = 1)
                    reports += analyzeAsset(
                        assetId = "prim-${obj.localId}",
                        name = "$objName (Prim curve 0x${obj.params.pathCurve.toString(16)}/${obj.params.profileCurve})",
                        sourceKind = MeshAssetSourceKind.PRIM_VOLUME,
                        lod = "detail_1",
                        faces = primMesh.faces,
                        localId = obj.localId,
                        objectScale = obj.scale,
                        textures = obj.textures,
                    )
                }
            }
        }

        // 2. Scan any loaded LLMesh assets in cache that were not currently bound to a scene object.
        for ((meshId, decoded) in loadedMeshes) {
            if (meshId in seenMeshIds) continue
            reports += analyzeDecodedMesh(
                assetId = meshId.toString(),
                name = "Cached LLMesh ${meshId.toString().take(8)}",
                decoded = decoded,
            )
        }

        // 3. Scan any loaded Sculpt maps in cache that were not currently bound to a scene object.
        for ((sculptId, img) in loadedSculpts) {
            if (sculptId in seenSculptIds) continue
            val face = Sculpt.build(img, sculptType = 1)
            reports += analyzeAsset(
                assetId = sculptId.toString(),
                name = "Cached Sculpt ${sculptId.toString().take(8)}",
                sourceKind = MeshAssetSourceKind.SCULPT,
                lod = "${img.width}x${img.height}",
                faces = listOf(face),
                sculptType = 1,
            )
        }

        // 4. Include the built-in system avatar body rig & reference procedural prims when requested.
        if (includePrimsAndAvatar) {
            reports += analyzeAsset(
                assetId = "system-avatar-body",
                name = "System Avatar Body Rig (HEAD / UPPER / LOWER / EYES)",
                sourceKind = MeshAssetSourceKind.AVATAR_BODY,
                lod = "bind_pose",
                faces = AvatarBodyMesh.FACES,
                skin = AvatarBodyMesh.SKIN,
            )
        }

        // Sort flagged assets (actual defects) first, then informational-only assets, so defects appear at the top.
        val sorted = reports.sortedWith(
            compareByDescending<MeshAssetDiagnosticReport> { it.defectAnomalies.size }
                .thenByDescending { it.anomalies.size }
                .thenBy { it.sourceKind.ordinal }
                .thenBy { it.name },
        )

        val flagged = sorted.count { !it.isHealthy }
        return SceneMeshScanSummary(
            totalAssetsScanned = sorted.size,
            healthyCount = sorted.size - flagged,
            flaggedCount = flagged,
            reversedNormalsCount = sorted.count { it.hasReversedNormals },
            invertedUvsCount = sorted.count { it.hasInvertedUvs },
            negativeScalingCount = sorted.count { it.hasNegativeScaling },
            reports = sorted,
        )
    }

    private fun fmtFloat(v: Float): String = String.format(Locale.US, "%.3f", v)

    /** Formats a full Markdown diagnostic report for clipboard copy or GitHub issue submission. */
    fun formatMarkdownReport(summary: SceneMeshScanSummary): String = buildString {
        appendLine("# 3D Asset Metadata & Mesh Integrity Scan")
        appendLine()
        appendLine("- **Timestamp:** `${Instant.ofEpochMilli(summary.timestampMs)}`")
        appendLine("- **Total 3D Assets Scanned:** ${summary.totalAssetsScanned} (${summary.healthyCount} healthy, ${summary.flaggedCount} flagged)")
        appendLine("- **Reversed Normals / Winding Issues:** ${summary.reversedNormalsCount}")
        appendLine("- **Inverted UV Coordinates (Informational):** ${summary.invertedUvsCount}")
        appendLine("- **Negative Scaling / Bind-Matrix Issues:** ${summary.negativeScalingCount}")
        appendLine()
        for (r in summary.reports.take(40)) {
            val statusTag = when {
                !r.isHealthy -> "FLAGGED (${r.defectAnomalies.joinToString { it.label }})"
                r.anomalies.isNotEmpty() -> "OK (${r.anomalies.joinToString { it.label }})"
                else -> "OK"
            }
            appendLine("## [$statusTag] ${r.name}")
            appendLine("- **Asset ID:** `${r.assetId}` · **Type:** ${r.sourceKind.label} · **LOD:** `${r.lod}`")
            appendLine(
                "- **Geometry:** ${r.faceReports.size} face(s), ${r.totalVertices} vertices, ${r.totalTriangles} triangles · " +
                    "**Scale:** `(${fmtFloat(r.objectScale.x)}, ${fmtFloat(r.objectScale.y)}, ${fmtFloat(r.objectScale.z)})`",
            )
            r.bindShapeDeterminant?.let { det ->
                appendLine("- **Rig Bind-Shape 3x3 Determinant:** `${fmtFloat(det)}` ${if (det < 0f) "(NEGATIVE SCALE / HANDEDNESS FLIP)" else "(positive)"}")
            }
            if (r.negativeInverseBindJoints.isNotEmpty()) {
                appendLine("- **Negative Inverse-Bind Joints:** `${r.negativeInverseBindJoints.joinToString()}`")
            }
            if (r.negativeTextureRepeatFaces.isNotEmpty()) {
                appendLine("- **Negative TextureEntry UV Repeat Faces:** `${r.negativeTextureRepeatFaces.joinToString()}`")
            }
            for (f in r.faceReports) {
                appendLine(
                    "  - **Face ${f.faceIndex}:** ${f.vertexCount}v / ${f.triangleCount}t " +
                        "(degen=${f.degenerateTriangleCount}) · " +
                        "AABB `[${fmtFloat(f.boundsMin[0])},${fmtFloat(f.boundsMin[1])},${fmtFloat(f.boundsMin[2])}]..[${fmtFloat(f.boundsMax[0])},${fmtFloat(f.boundsMax[1])},${fmtFloat(f.boundsMax[2])}]` · " +
                        "UV `[${fmtFloat(f.uvMin[0])},${fmtFloat(f.uvMin[1])}]..[${fmtFloat(f.uvMax[0])},${fmtFloat(f.uvMax[1])}]` · " +
                        "revNormals=${String.format(Locale.US, "%.1f%%", f.reversedNormalRatio * 100f)} " +
                        "(mismatch=${f.windingMismatchTriangleCount}, inward=${f.inwardCentroidTriangleCount}) · " +
                        "invUVs=${String.format(Locale.US, "%.1f%%", f.invertedUvRatio * 100f)} (${f.invertedUvTriangleCount} tris)",
                )
            }
            appendLine()
        }
    }
}
