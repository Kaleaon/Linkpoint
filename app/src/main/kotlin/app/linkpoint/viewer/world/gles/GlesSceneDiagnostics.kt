package app.linkpoint.viewer.world.gles

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.scene.*
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.shared.DiagnosticDrawnRecord
import app.linkpoint.viewer.world.shared.DiagnosticFaceSnapshot
import app.linkpoint.viewer.world.shared.DiagnosticTextureInfo
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import app.linkpoint.viewer.world.shared.SharedPendingRayTarget
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedSceneDiagnostics
import java.util.UUID

/** Rendered object record maintained by [GlesWorldRenderer] for draw-list emission and diagnostics. */
internal class GlesDrawnObject(
    val localId: Long,
    val signature: Int,
    val faces: List<GlesMeshBuffer>,
    val apps: List<FaceAppearance?>,
    val ownsFaces: Boolean = false,
    val isRiggedAttachment: Boolean = false,
    val isAnimesh: Boolean = false,
    val animeshRootLocalId: Long? = null,
    val ownerAvatarLocalId: Long? = null,
    val riggedSkin: LlMesh.MeshSkin? = null,
    val jointBounds: MeshSkinner.JointBounds? = null,
    val cpuSkinningFaces: List<MeshFace?>? = null,
    val baseFlexMesh: List<MeshFace>? = null,
    val isGpuSkinned: Boolean = false,
    val boneCount: Int = 0,
    val faceActiveJoints: List<IntArray?>? = null,
    val faceBoneCounts: IntArray? = null,
    val isSelfAvatar: Boolean = false,
    val isBodyAttachment: Boolean = false,
    val isSelfAttachment: Boolean = false,
    val attachmentPointName: String? = null,
    val meshAssetId: String? = null,
    val meshLod: String? = null,
    val geometryKind: String = "Prim",
    var localHalfExtents: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
) {
    val tx = FloatArray(16)
    var worldCenterPos: Vec3 = Vec3.ZERO
    var worldCenterRot: Quat = Quat.IDENTITY
    var appliedScale: Vec3 = Vec3(1f, 1f, 1f)
    var worldHalfExtents: Vec3 = localHalfExtents
    var appliedPoseRevision: Long = -1L
    var appliedAttachmentTransformSignature: Long = SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
    var appliedJellyDoll: Boolean = false
    var boneScratch: FloatArray? = null
    var faceBoneScratch: Array<FloatArray?>? = null
    val appliedShaderPath = Array(faces.size) { "gles_lit" }
    val appliedHidden = BooleanArray(faces.size)
    val appliedIsBom = BooleanArray(faces.size)
    val appliedFaceAlpha = FloatArray(faces.size) { 1f }
    val appliedTextureIds = arrayOfNulls<UUID>(faces.size)
    val appliedNormalIds = arrayOfNulls<UUID>(faces.size)
    val appliedMrIds = arrayOfNulls<UUID>(faces.size)
    val appliedEmissiveIds = arrayOfNulls<UUID>(faces.size)
    val appliedPbrAlphaMode = arrayOfNulls<String>(faces.size)
    var hasTransparentFace: Boolean = false

    fun destroy() {
        if (ownsFaces) {
            for (f in faces) f.destroy()
        }
    }
}

/**
 * Thin OpenGL ES adapter over [SharedSceneDiagnostics], guaranteeing 100% parity with Filament's
 * full-scene diagnostics, tap-to-inspect ray targets, and TalkBack virtual nodes.
 */
internal object GlesSceneDiagnostics {

    private fun toDiagnosticRecords(drawn: Map<Long, GlesDrawnObject>): Map<Long, DiagnosticDrawnRecord> {
        val out = HashMap<Long, DiagnosticDrawnRecord>(drawn.size)
        for ((localId, d) in drawn.entries) {
            val skinningMode = when {
                d.appliedJellyDoll -> "JellyDoll"
                d.geometryKind == "AvatarBody" && d.isGpuSkinned -> "AvatarGPU"
                d.isGpuSkinned -> "GLES_GPU"
                d.isRiggedAttachment || (d.isAnimesh && d.riggedSkin != null) -> "GLES_CPU"
                d.geometryKind == "AvatarBody" -> "AvatarCPU"
                else -> "Static"
            }
            val faces = ArrayList<DiagnosticFaceSnapshot>(d.faces.size)
            for (i in d.faces.indices) {
                val f = d.faces[i]
                faces += DiagnosticFaceSnapshot(
                    faceIndex = f.faceIndex,
                    appearance = d.apps.getOrNull(i),
                    shaderPath = d.appliedShaderPath.getOrElse(i) { "gles_lit" },
                    hidden = d.appliedHidden.getOrElse(i) { false },
                    alpha = d.appliedFaceAlpha.getOrElse(i) { 1f },
                    textureId = d.appliedTextureIds.getOrNull(i),
                    isBom = d.appliedIsBom.getOrElse(i) { false },
                    pbrAlphaMode = d.appliedPbrAlphaMode.getOrNull(i),
                )
            }
            out[localId] = DiagnosticDrawnRecord(
                localId = localId,
                worldCenterPos = d.worldCenterPos,
                worldCenterRot = d.worldCenterRot,
                appliedScale = d.appliedScale,
                worldHalfExtents = d.worldHalfExtents,
                attachmentPointName = d.attachmentPointName,
                geometryKind = d.geometryKind,
                meshAssetId = d.meshAssetId,
                meshLod = d.meshLod,
                skinningMode = skinningMode,
                faces = faces,
            )
        }
        return out
    }

    fun buildDiagnosticRayTargets(
        session: ViewerSession,
        drawn: Map<Long, GlesDrawnObject>,
        pose: CameraPose,
        fov: Float,
        culler: FrustumCuller?,
        selfLocalId: Long?,
        lodFactor: Float,
        textures: GlesTextureCache,
        textureFetcher: TextureFetcher,
        waterHiddenLocalIds: Set<Long>,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
    ): List<SharedPendingRayTarget> = SharedSceneDiagnostics.buildDiagnosticRayTargets(
        session = session,
        drawn = toDiagnosticRecords(drawn),
        pose = pose,
        fov = fov,
        culler = culler,
        selfLocalId = selfLocalId,
        lodFactor = lodFactor,
        waterHiddenLocalIds = waterHiddenLocalIds,
        peekResidentTexture = { id ->
            textures.peekResident(id)?.let { DiagnosticTextureInfo(it.isPreviewMip, it.isFullyTransparent) }
        },
        textureFetcher = textureFetcher,
        meshes = meshes,
        sculpts = sculpts,
    )

    fun captureSnapshot(
        session: ViewerSession,
        drawn: Map<Long, GlesDrawnObject>,
        avatarTracker: SharedAvatarPoseCoordinator,
        pose: CameraPose,
        cameraModeLabel: String,
        fov: Float,
        drawDist: Float,
        filter: RenderDebugFilter,
        culler: FrustumCuller?,
        selfLocalId: Long?,
        lodFactor: Float,
        textures: GlesTextureCache,
        textureFetcher: TextureFetcher,
        waterHiddenLocalIds: Set<Long>,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        particlesCount: Int,
        lightsCount: Int,
        skyEnabled: Boolean,
        cloudsActive: Boolean,
        starsActive: Boolean,
        terrainActive: Boolean,
        waterActive: Boolean,
        materialStatuses: List<MaterialCompileRecord>,
        includeMeshIntegrityCheck: Boolean,
        includeAllRegionObjects: Boolean,
        pipelineTelemetry: app.linkpoint.core.diagnostics.RenderPipelineTelemetry? = null,
        frameTelemetry: app.linkpoint.core.diagnostics.FramePerformanceTelemetry? = null,
        materialFetcher: MaterialFetcher? = null,
        sharedPool: SharedRenderResourcePool? = null,
        thermalGovernor: app.linkpoint.core.diagnostics.ThermalGovernorTelemetry? = null,
    ): SceneDiagnosticsSnapshot = SharedSceneDiagnostics.buildSnapshot(
        session = session,
        drawn = toDiagnosticRecords(drawn),
        pose = pose,
        fov = fov,
        cameraModeLabel = cameraModeLabel,
        drawDist = drawDist,
        culler = culler,
        filter = filter,
        selfLocalId = selfLocalId,
        lodFactor = lodFactor,
        particlesCount = particlesCount,
        lightsCount = lightsCount,
        skyEnabled = skyEnabled,
        cloudsActive = cloudsActive,
        starsActive = starsActive,
        terrainActive = terrainActive,
        waterActive = waterActive,
        materialStatuses = materialStatuses,
        waterHiddenLocalIds = waterHiddenLocalIds,
        isJellyDolled = avatarTracker::isJellyDolled,
        peekResidentTexture = { id ->
            textures.peekResident(id)?.let { DiagnosticTextureInfo(it.isPreviewMip, it.isFullyTransparent) }
        },
        textureFetcher = textureFetcher,
        meshes = meshes,
        sculpts = sculpts,
        includeMeshIntegrityCheck = includeMeshIntegrityCheck,
        includeAllRegionObjects = includeAllRegionObjects,
        pipelineTelemetry = pipelineTelemetry,
        frameTelemetry = frameTelemetry,
        materialFetcher = materialFetcher,
        sharedPool = sharedPool,
        thermalGovernor = thermalGovernor,
    )

    fun projectVirtualWorldNodes(
        session: ViewerSession,
        pose: CameraPose,
        fovDegrees: Float,
        selfLocalId: Long?,
        width: Int,
        height: Int,
        maxNodes: Int = SharedSceneDiagnostics.DEFAULT_MAX_VIRTUAL_SCENE_NODES,
        viewportOffsetX: Int = 0,
        viewportWidth: Int = width,
        nearPlane: Float = 0.1f,
        farPlane: Float = 1000f,
        maxDistanceMeters: Float = SharedSceneDiagnostics.DEFAULT_MAX_A11Y_SCENE_DISTANCE,
        strings: app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings =
            app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings.DEFAULT,
    ): List<VirtualWorldNode> = SharedSceneDiagnostics.buildVirtualAccessibilityNodes(
        session = session,
        pose = pose,
        fovDegrees = fovDegrees,
        nearPlane = nearPlane,
        farPlane = farPlane,
        selfLocalId = selfLocalId,
        width = width,
        height = height,
        maxNodes = maxNodes,
        viewportOffsetX = viewportOffsetX,
        viewportWidth = viewportWidth,
        maxDistanceMeters = maxDistanceMeters,
        strings = strings,
    )
}
