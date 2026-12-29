package app.linkpoint.viewer.world.shared

import android.content.Context
import android.graphics.Rect
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.diagnostics.*
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.scene.*
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.WorldSurfaceView
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** Localized TalkBack role and template strings for 3D virtual accessibility targets. */
data class VirtualAccessibilityStrings(
    val residentRole: String = "Resident",
    val interactiveObjectRole: String = "Interactive object",
    val objectRole: String = "Object",
    val residentFallbackTemplate: String = "Resident #%1\$d",
    val objectFallbackTemplate: String = "Object #%1\$d",
    val targetLabelTemplate: String = "%1\$s, %2\$s, %3\$s",
    val distanceMetersTemplate: String = "%1\$s meters",
) {
    companion object {
        val DEFAULT = VirtualAccessibilityStrings()

        fun fromContext(context: Context): VirtualAccessibilityStrings = VirtualAccessibilityStrings(
            residentRole = context.getString(R.string.world_a11y_role_resident),
            interactiveObjectRole = context.getString(R.string.world_a11y_role_interactive_object),
            objectRole = context.getString(R.string.world_a11y_role_object),
            residentFallbackTemplate = context.getString(R.string.world_a11y_resident_fallback),
            objectFallbackTemplate = context.getString(R.string.world_a11y_object_fallback),
            targetLabelTemplate = context.getString(R.string.world_a11y_target_label),
            distanceMetersTemplate = context.getString(R.string.world_a11y_distance_meters),
        )
    }
}

/** Backend-agnostic view of a texture's GPU residency state for scene diagnostics. */
internal fun SharedRenderPoolStats.toTextureStreamerTelemetry(): TextureStreamerTelemetry = TextureStreamerTelemetry(
    queuedCount = streamingQueued,
    activeCount = streamingActive,
    readyForGpuCount = readyForGpuCount,
    readyForGpuBytes = readyForGpuBytes,
    asyncStreamsCompleted = asyncStreamsCompleted,
    asyncPrefetchesCompleted = asyncPrefetchesCompleted,
    failedStreams = failedStreams,
)
data class DiagnosticTextureInfo(
    val isPreviewMip: Boolean,
    val isFullyTransparent: Boolean,
)

/** Backend-agnostic view of one drawn face for scene diagnostics. */
data class DiagnosticFaceSnapshot(
    val faceIndex: Int,
    val appearance: FaceAppearance?,
    val shaderPath: String,
    val hidden: Boolean,
    val alpha: Float,
    val textureId: UUID?,
    val isBom: Boolean,
    val pbrAlphaMode: String? = null,
)

/** Backend-agnostic adapter over a rendered object record (`WorldRenderer.Drawn` or `GlesDrawnObject`). */
data class DiagnosticDrawnRecord(
    val localId: Long,
    val worldCenterPos: Vec3,
    val worldCenterRot: Quat,
    val appliedScale: Vec3,
    val worldHalfExtents: Vec3,
    val attachmentPointName: String?,
    val geometryKind: String,
    val meshAssetId: String?,
    val meshLod: String?,
    val skinningMode: String,
    val faces: List<DiagnosticFaceSnapshot>,
)

/** Pending ray target returned by [SharedSceneDiagnostics.buildDiagnosticRayTargets] before CPU face hydration. */
data class SharedPendingRayTarget(
    val entity: RayTestableEntity,
    val simObject: SimObject?,
    val distanceMeters: Float,
)

/** Pre-filtered nearby world target ready for screen-space OBB projection into a [VirtualWorldNode]. */
data class VirtualAccessibilityTarget(
    val obj: SimObject,
    val worldPos: Vec3,
    val worldRot: Quat,
    val distMeters: Float,
    val label: String,
    val roleDescription: String,
)

/** Pure-JVM screen-space bounds produced by OBB projection before wrapping in Android [Rect]. */
internal data class ProjectedScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerXPx: Float,
    val centerYPx: Float,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
}

/**
 * Unified, backend-agnostic Scene Diagnostics snapshot builder, diagnostic ray-target collector,
 * and TalkBack virtual-node projector shared identically by Filament (`WorldRenderer`) and
 * OpenGL ES (`GlesWorldRenderer`).
 */
object SharedSceneDiagnostics {

    const val DEFAULT_MAX_VIRTUAL_SCENE_NODES: Int = 20
    const val DEFAULT_MAX_A11Y_SCENE_DISTANCE: Float = 64f
    const val MIN_VIRTUAL_TOUCH_TARGET_PX: Int = 48

    /** `FLAGS_SCRIPTED` (0x04) | `FLAGS_HANDLE_TOUCH` (0x80) in ObjectUpdate `UpdateFlags`. */
    const val FLAG_OBJECT_INTERACTIVE: Long = 0x00000084L

    private val OBB_CORNER_SIGNS = floatArrayOf(-1f, 1f)

    fun buildSnapshot(
        session: ViewerSession,
        drawn: Map<Long, DiagnosticDrawnRecord>,
        pose: CameraPose,
        fov: Float,
        cameraModeLabel: String,
        drawDist: Float,
        culler: FrustumCuller?,
        filter: RenderDebugFilter,
        selfLocalId: Long?,
        lodFactor: Float,
        particlesCount: Int,
        lightsCount: Int,
        skyEnabled: Boolean,
        cloudsActive: Boolean,
        starsActive: Boolean,
        terrainActive: Boolean,
        waterActive: Boolean,
        materialStatuses: List<MaterialCompileRecord>,
        waterHiddenLocalIds: Set<Long>,
        isJellyDolled: (Long) -> Boolean,
        peekResidentTexture: (UUID) -> DiagnosticTextureInfo?,
        textureFetcher: TextureFetcher,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        includeMeshIntegrityCheck: Boolean,
        includeAllRegionObjects: Boolean,
        extraFaceBuilder: ((SimObject, DiagnosticDrawnRecord?, Boolean) -> List<DrawnFaceDiagnostics>)? = null,
        pipelineTelemetry: RenderPipelineTelemetry? = null,
        frameTelemetry: FramePerformanceTelemetry? = null,
        materialFetcher: MaterialFetcher? = null,
        sharedPool: SharedRenderResourcePool? = null,
        assetTelemetry: AssetPipelineTelemetry? = null,
        networkTelemetry: NetworkTelemetry? = null,
        streamerStats: TextureStreamerTelemetry? = null,
        simTelemetry: SimTelemetry? = null,
        thermalGovernor: ThermalGovernorTelemetry? = null,
    ): SceneDiagnosticsSnapshot {
        val all = session.scene.snapshot()
        val byId = HashMap<Long, SimObject>(all.size)
        for (o in all) byId[o.localId] = o
        val region = session.region.value
        val fwd = (pose.center - pose.eye).normalized(1e-5f, Vec3(1f, 0f, 0f))
        val maxDistSq = drawDist * drawDist
        val isMouselook = cameraModeLabel.equals("Mouselook", ignoreCase = true)
        val selfHeadRiggedRootIds = if (isMouselook && selfLocalId != null) {
            SharedSceneCuller.headRiggedAttachmentRootIds(
                bodyAttachments = session.scene.bodyAttachmentsOf(selfLocalId),
                scene = session.scene,
                isMouselook = true,
                isHeadRiggedMesh = meshes::peekIsHeadRigged,
            )
        } else {
            emptySet()
        }

        val results = ArrayList<SceneObjectDiagnostics>(drawn.size + 32)
        val seenIds = HashSet<Long>(drawn.size + 32)
        var avatarsCount = 0
        var attachmentsCount = 0

        for ((localId, d) in drawn) {
            val o = byId[localId] ?: continue
            seenIds += localId
            val attachRoot = if (o.isAvatar) null else session.scene.attachmentRoot(o)
            val ownerAv = attachRoot?.let { byId[it.parentId]?.takeIf { av -> av.isAvatar } }
            if (o.isAvatar) avatarsCount++
            if (attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)) attachmentsCount++

            results += buildObjectDiagnostics(
                session = session,
                o = o,
                d = d,
                pose = pose,
                fwd = fwd,
                fov = fov,
                culler = culler,
                selfLocalId = selfLocalId,
                attachRoot = attachRoot,
                ownerAvatar = ownerAv,
                renderState = "DRAWN",
                worldCenter = d.worldCenterPos,
                worldRot = d.worldCenterRot,
                scale = d.appliedScale,
                halfExtents = d.worldHalfExtents,
                lodFactor = lodFactor,
                waterHiddenLocalIds = waterHiddenLocalIds,
                peekResidentTexture = peekResidentTexture,
                textureFetcher = textureFetcher,
                meshes = meshes,
                sculpts = sculpts,
                includeMeshCheck = includeMeshIntegrityCheck,
                includeAllFaces = includeAllRegionObjects,
                extraFaceBuilder = extraFaceBuilder,
            )
        }

        for (o in all) {
            if (o.localId in seenIds) continue
            val attachRoot = if (o.isAvatar) null else session.scene.attachmentRoot(o)
            if (attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint) && !includeAllRegionObjects) continue
            val ownerAv = attachRoot?.let { byId[it.parentId]?.takeIf { av -> av.isAvatar } }
            if (o.isAvatar) avatarsCount++
            if (attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)) attachmentsCount++

            val wt = if (ownerAv != null) session.scene.worldTransform(ownerAv) else session.scene.worldTransform(o)
            val center = wt?.first ?: o.position
            val rot = wt?.second ?: o.rotation
            val scale = Vec3(abs(o.scale.x).coerceAtLeast(0.05f), abs(o.scale.y).coerceAtLeast(0.05f), abs(o.scale.z).coerceAtLeast(0.05f))
            val halfExtents = if (o.isAvatar) Vec3(0.45f, 0.45f, (scale.z * 0.55f).coerceAtLeast(0.85f)) else Vec3(scale.x * 0.5f, scale.y * 0.5f, scale.z * 0.5f)
            val dx = center.x - pose.eye.x
            val dy = center.y - pose.eye.y
            val dz = center.z - pose.eye.z
            val d2 = dx * dx + dy * dy + dz * dz
            val radius = halfExtents.length().coerceAtLeast(0.5f)
            val inFrustum = d2 <= 64f || (culler?.intersectsSphere(center, radius) != false)
            if (!includeAllRegionObjects && d2 > maxDistSq && !inFrustum) continue

            val isMeshObj = o.sculpt?.kind == SculptKind.MESH
            val isSculptObj = o.sculpt?.kind == SculptKind.SCULPT
            val isSelfAv = o.isAvatar && o.localId == selfLocalId
            val isSelfAtt = ownerAv?.localId == selfLocalId
            val isRiggedHeadAtt = isSelfAtt && attachRoot != null && attachRoot.localId in selfHeadRiggedRootIds
            val filterAllows = filter.shouldDrawObject(
                localId = o.localId,
                isAvatar = o.isAvatar,
                isSelfAvatar = isSelfAv,
                isAttachment = attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint),
                isSelfAttachment = isSelfAtt,
                isMesh = isMeshObj,
                isSculpt = isSculptObj,
                isPrim = !o.isAvatar && !isMeshObj && !isSculptObj,
                isMouselook = isMouselook,
                isReflectionProbe = o.isReflectionProbe && o.reflectionProbe?.isMirror != true,
                attachmentPoint = attachRoot?.attachmentPoint ?: 0,
                isRiggedHeadAttachment = isRiggedHeadAtt,
            )
            val renderState = when {
                attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint) -> "HUD_ATTACHMENT"
                o.localId in waterHiddenLocalIds -> "WATER_PRIM"
                o.localId in filter.hiddenLocalIds -> "HIDDEN_BY_DIAG"
                filter.isolatedLocalId != null && filter.isolatedLocalId != o.localId -> "ISOLATED_OTHER"
                !filterAllows -> "FILTERED_LAYER"
                ownerAv != null && isJellyDolled(ownerAv.localId) -> "JELLYDOLL_SKIPPED"
                isMeshObj && meshes.failure(o.sculpt!!.assetId) != null -> "MESH_FAILED"
                isMeshObj && meshes.peek(o.sculpt!!.assetId, MeshLod.selectLodName(sqrt(d2), radius, lodFactor)) == null -> "MESH_PENDING"
                isSculptObj && sculpts.failure(o.sculpt!!.assetId) != null -> "SCULPT_FAILED"
                isSculptObj && sculpts.peek(o.sculpt!!.assetId) == null -> "SCULPT_PENDING"
                o.particles != null -> "PARTICLE_EMITTER"
                !inFrustum -> "FRUSTUM_CULLED"
                d2 > maxDistSq -> "BEYOND_DRAW_DISTANCE"
                else -> "NOT_DRAWN_BUDGET"
            }

            results += buildObjectDiagnostics(
                session = session,
                o = o,
                d = null,
                pose = pose,
                fwd = fwd,
                fov = fov,
                culler = culler,
                selfLocalId = selfLocalId,
                attachRoot = attachRoot,
                ownerAvatar = ownerAv,
                renderState = renderState,
                worldCenter = center,
                worldRot = rot,
                scale = scale,
                halfExtents = halfExtents,
                lodFactor = lodFactor,
                waterHiddenLocalIds = waterHiddenLocalIds,
                peekResidentTexture = peekResidentTexture,
                textureFetcher = textureFetcher,
                meshes = meshes,
                sculpts = sculpts,
                includeMeshCheck = includeMeshIntegrityCheck,
                includeAllFaces = includeAllRegionObjects,
                extraFaceBuilder = extraFaceBuilder,
            )
        }

        results.sortWith(
            compareByDescending<SceneObjectDiagnostics> { it.suspectScore }
                .thenByDescending { it.screenFillPercent }
                .thenBy { it.distanceMeters },
        )

        val missingNameCap = if (includeAllRegionObjects) 500 else 100
        val missingNameRequests = results
            .asSequence()
            .filter { it.rawSimName == null }
            .mapNotNull { diag ->
                val obj = byId[diag.localId] ?: return@mapNotNull null
                if (obj.isAvatar && obj.fullId == null) null else (diag.localId to obj.fullId)
            }
            .distinctBy { it.first }
            .take(missingNameCap)
            .toList()

        val resolvedAssetTelemetry = assetTelemetry ?: AssetPipelineTelemetry(
            textures = textureFetcher.telemetrySnapshot(),
            meshes = meshes.telemetrySnapshot(),
            materials = materialFetcher?.telemetrySnapshot() ?: AssetFetcherTelemetry(),
            texturePreloadPending = textureFetcher.preloadPending,
        )
        val resolvedNetworkTelemetry = networkTelemetry ?: session.networkTelemetrySnapshot()
        val resolvedStreamerStats = streamerStats ?: sharedPool?.stats()?.toTextureStreamerTelemetry()
        val resolvedSimTelemetry = simTelemetry ?: session.simTelemetry.value.takeIf { it.hasLiveSample }

        return SceneDiagnosticsSnapshot(
            timestampMs = System.currentTimeMillis(),
            regionName = region?.name ?: "Unknown Region",
            cameraEye = pose.eye,
            cameraLookAt = pose.center,
            cameraMode = cameraModeLabel,
            fovDegrees = fov,
            drawDistanceMeters = drawDist,
            waterHeight = region?.waterHeight ?: 20f,
            filter = filter,
            drawnCount = drawn.size,
            inSightTotalCount = results.size,
            regionObjectCount = all.size,
            avatarsCount = avatarsCount,
            attachmentsCount = attachmentsCount,
            particlesCount = particlesCount,
            lightsCount = lightsCount,
            skyEnabled = skyEnabled,
            cloudsActive = cloudsActive,
            starsActive = starsActive,
            terrainActive = terrainActive,
            waterActive = waterActive,
            materialStatuses = materialStatuses,
            objects = results,
            missingNameRequests = missingNameRequests,
            pipelineTelemetry = pipelineTelemetry,
            frameTelemetry = frameTelemetry,
            assetTelemetry = resolvedAssetTelemetry,
            networkTelemetry = resolvedNetworkTelemetry,
            streamerStats = resolvedStreamerStats,
            simTelemetry = resolvedSimTelemetry,
            thermalGovernor = thermalGovernor,
        )
    }

    fun buildDiagnosticRayTargets(
        session: ViewerSession,
        drawn: Map<Long, DiagnosticDrawnRecord>,
        pose: CameraPose,
        fov: Float,
        culler: FrustumCuller?,
        selfLocalId: Long?,
        lodFactor: Float,
        waterHiddenLocalIds: Set<Long>,
        peekResidentTexture: (UUID) -> DiagnosticTextureInfo?,
        textureFetcher: TextureFetcher,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        extraFaceBuilder: ((SimObject, DiagnosticDrawnRecord?, Boolean) -> List<DrawnFaceDiagnostics>)? = null,
    ): List<SharedPendingRayTarget> {
        val all = session.scene.snapshot()
        val byId = HashMap<Long, SimObject>(all.size)
        for (o in all) byId[o.localId] = o
        val fwd = (pose.center - pose.eye).normalized(1e-5f, Vec3(1f, 0f, 0f))
        val targets = ArrayList<SharedPendingRayTarget>(drawn.size)
        for ((localId, d) in drawn) {
            val o = byId[localId] ?: continue
            val attachRoot = if (o.isAvatar) null else session.scene.attachmentRoot(o)
            val ownerAv = attachRoot?.let { byId[it.parentId]?.takeIf { av -> av.isAvatar } }
            val diag = buildObjectDiagnostics(
                session = session,
                o = o,
                d = d,
                pose = pose,
                fwd = fwd,
                fov = fov,
                culler = culler,
                selfLocalId = selfLocalId,
                attachRoot = attachRoot,
                ownerAvatar = ownerAv,
                renderState = "DRAWN",
                worldCenter = d.worldCenterPos,
                worldRot = d.worldCenterRot,
                scale = d.appliedScale,
                halfExtents = d.worldHalfExtents,
                lodFactor = lodFactor,
                waterHiddenLocalIds = waterHiddenLocalIds,
                peekResidentTexture = peekResidentTexture,
                textureFetcher = textureFetcher,
                meshes = meshes,
                sculpts = sculpts,
                includeMeshCheck = true,
                includeAllFaces = false,
                extraFaceBuilder = extraFaceBuilder,
            )
            val dist = (d.worldCenterPos - pose.eye).length()
            val canHydrate = !o.isAvatar && d.skinningMode != "GPU" && d.skinningMode != "GLES_GPU" &&
                d.skinningMode != "CPU" && d.skinningMode != "GLES_CPU"
            targets += SharedPendingRayTarget(
                entity = RayTestableEntity(
                    diagnostics = diag,
                    worldCenter = d.worldCenterPos,
                    worldRot = d.worldCenterRot,
                    scale = d.appliedScale,
                    boundingHalfExtents = d.worldHalfExtents,
                    faces = null,
                ),
                simObject = if (canHydrate) o else null,
                distanceMeters = dist,
            )
        }
        return targets
    }

    /**
     * Resolve a [SimObject]'s TalkBack label, role description, and prioritization flag consistently
     * across both Filament and OpenGL ES backends.
     *
     * Returns `(target, isPrioritized)` where `isPrioritized` is true for avatars, interactive
     * (scripted/touchable) prims, named prims, and prims with hover text.
     */
    fun resolveVirtualAccessibilityTarget(
        session: ViewerSession,
        obj: SimObject,
        worldPos: Vec3,
        worldRot: Quat,
        distMeters: Float,
        strings: VirtualAccessibilityStrings = VirtualAccessibilityStrings.DEFAULT,
        locale: Locale = Locale.getDefault(),
    ): Pair<VirtualAccessibilityTarget, Boolean> {
        val knownName = obj.fullId?.let { session.knownName(it) }?.trim()?.takeIf { it.isNotEmpty() }
        val hoverText = obj.text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.take(48)
        val formattedDist = LocaleFormatters.formatDecimal(distMeters, decimals = 1, locale = locale)
        val distanceLabel = LocaleFormatters.format(strings.distanceMetersTemplate, formattedDist, locale = locale)

        if (obj.isAvatar) {
            val avName = knownName
                ?: hoverText
                ?: LocaleFormatters.format(strings.residentFallbackTemplate, obj.localId, locale = locale)
            val target = VirtualAccessibilityTarget(
                obj = obj,
                worldPos = worldPos,
                worldRot = worldRot,
                distMeters = distMeters,
                label = LocaleFormatters.format(
                    strings.targetLabelTemplate,
                    avName,
                    strings.residentRole,
                    distanceLabel,
                    locale = locale,
                ),
                roleDescription = strings.residentRole,
            )
            return target to true
        }

        val propsName = session.objectPropertiesFor(obj.localId, obj.fullId)?.name?.trim()?.takeIf { it.isNotEmpty() }
        val objectName = propsName ?: knownName
        val interactive = (obj.updateFlags and FLAG_OBJECT_INTERACTIVE) != 0L
        val baseName = objectName
            ?: hoverText
            ?: LocaleFormatters.format(strings.objectFallbackTemplate, obj.localId, locale = locale)
        val detail = when {
            objectName != null && hoverText != null && !objectName.equals(hoverText, ignoreCase = true) -> "$objectName: $hoverText"
            else -> baseName
        }
        val roleDesc = if (interactive) strings.interactiveObjectRole else strings.objectRole
        val target = VirtualAccessibilityTarget(
            obj = obj,
            worldPos = worldPos,
            worldRot = worldRot,
            distMeters = distMeters,
            label = LocaleFormatters.format(
                strings.targetLabelTemplate,
                detail,
                roleDesc,
                distanceLabel,
                locale = locale,
            ),
            roleDescription = roleDesc,
        )
        return target to (interactive || objectName != null || hoverText != null)
    }

    /**
     * Project an object's 8 oriented bounding-box (OBB) corners into screen-space pixel bounds
     * within `[minBoundX, maxBoundX]` x `[0, height]`, enforcing at least [MIN_VIRTUAL_TOUCH_TARGET_PX]
     * (48 px, or smaller if the active viewport is smaller) on both axes.
     */
    internal fun projectTargetBounds(
        obj: SimObject,
        worldPos: Vec3,
        worldRot: Quat,
        eye: Vec3,
        fwd: Vec3,
        right: Vec3,
        camUp: Vec3,
        tanHalfFov: Float,
        safeAspect: Float,
        nearPlane: Float,
        farPlane: Float,
        minBoundX: Int,
        maxBoundX: Int,
        height: Int,
        minTargetPx: Int,
    ): ProjectedScreenBounds? {
        val effectiveVpWidth = maxBoundX - minBoundX
        if (effectiveVpWidth <= 0 || height <= 0) return null

        val relCenter = worldPos - eye
        val centerDepth = relCenter.dot(fwd)
        if (centerDepth <= nearPlane || centerDepth > farPlane) return null

        val half = if (obj.isAvatar) {
            val h = obj.scale.z.coerceIn(0.6f, 4.0f)
            Vec3(0.32f, 0.38f, h * 0.5f)
        } else {
            Vec3(
                (obj.scale.x * 0.5f).coerceAtLeast(0.08f),
                (obj.scale.y * 0.5f).coerceAtLeast(0.08f),
                (obj.scale.z * 0.5f).coerceAtLeast(0.08f),
            )
        }

        var minPx = Float.MAX_VALUE
        var maxPx = -Float.MAX_VALUE
        var minPy = Float.MAX_VALUE
        var maxPy = -Float.MAX_VALUE
        var anyInFront = false

        for (sx in OBB_CORNER_SIGNS) {
            for (sy in OBB_CORNER_SIGNS) {
                for (sz in OBB_CORNER_SIGNS) {
                    val worldCorner = worldPos + worldRot.rotate(Vec3(sx * half.x, sy * half.y, sz * half.z))
                    val v = worldCorner - eye
                    val zCam = v.dot(fwd)
                    if (zCam <= nearPlane) continue
                    anyInFront = true
                    val ndcX = v.dot(right) / (zCam * safeAspect * tanHalfFov)
                    val ndcY = v.dot(camUp) / (zCam * tanHalfFov)
                    val px = minBoundX + (ndcX + 1f) * 0.5f * effectiveVpWidth
                    val py = (1f - ndcY) * 0.5f * height
                    if (px < minPx) minPx = px
                    if (px > maxPx) maxPx = px
                    if (py < minPy) minPy = py
                    if (py > maxPy) maxPy = py
                }
            }
        }

        val minBoundXf = minBoundX.toFloat()
        val maxBoundXf = maxBoundX.toFloat()
        if (!anyInFront || maxPx < minBoundXf || minPx > maxBoundXf || maxPy < 0f || minPy > height.toFloat()) {
            return null
        }

        val centerNdcX = relCenter.dot(right) / (centerDepth * safeAspect * tanHalfFov)
        val centerNdcY = relCenter.dot(camUp) / (centerDepth * tanHalfFov)
        if (abs(centerNdcX) > 1.15f || abs(centerNdcY) > 1.15f) return null

        val cx = (minBoundX + (centerNdcX + 1f) * 0.5f * effectiveVpWidth).coerceIn(minBoundXf, maxBoundXf)
        val cy = ((1f - centerNdcY) * 0.5f * height).coerceIn(0f, height.toFloat())
        var left = minPx.roundToInt().coerceIn(minBoundX, maxBoundX - 1)
        var rightPx = maxPx.roundToInt().coerceIn(left + 1, maxBoundX)
        var top = minPy.roundToInt().coerceIn(0, height - 1)
        var bottom = maxPy.roundToInt().coerceIn(top + 1, height)

        if (rightPx - left < minTargetPx) {
            val halfSpan = minTargetPx / 2
            left = (cx.roundToInt() - halfSpan).coerceIn(minBoundX, (maxBoundX - minTargetPx).coerceAtLeast(minBoundX))
            rightPx = (left + minTargetPx).coerceAtMost(maxBoundX)
        }
        if (bottom - top < minTargetPx) {
            val halfSpan = minTargetPx / 2
            top = (cy.roundToInt() - halfSpan).coerceIn(0, (height - minTargetPx).coerceAtLeast(0))
            bottom = (top + minTargetPx).coerceAtMost(height)
        }

        return ProjectedScreenBounds(
            left = left,
            top = top,
            right = rightPx,
            bottom = bottom,
            centerXPx = cx,
            centerYPx = cy,
        )
    }

    /**
     * Project nearby avatars and interactive/root world prims to screen-space TalkBack virtual
     * nodes using 8-corner OBB projection and 48 px minimum touch-target bounds clamping.
     *
     * Callers with a pre-filtered target list (such as `WorldRenderer`'s 1 Hz
     * `nearbyInteractiveTargets`) may pass [preselectedTargets]; otherwise the scene snapshot is
     * filtered, prioritized, and projected using identical rules.
     */
    fun buildVirtualAccessibilityNodes(
        session: ViewerSession,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        selfLocalId: Long?,
        width: Int,
        height: Int,
        maxNodes: Int = DEFAULT_MAX_VIRTUAL_SCENE_NODES,
        viewportOffsetX: Int = 0,
        viewportWidth: Int = width,
        maxDistanceMeters: Float = DEFAULT_MAX_A11Y_SCENE_DISTANCE,
        preselectedTargets: List<VirtualAccessibilityTarget>? = null,
        strings: VirtualAccessibilityStrings = VirtualAccessibilityStrings.DEFAULT,
        locale: Locale = Locale.getDefault(),
    ): List<VirtualWorldNode> {
        val clampedOffsetX = viewportOffsetX.coerceAtLeast(0)
        val vpWidth = viewportWidth.coerceAtMost(width - clampedOffsetX).coerceAtLeast(0)
        if (width <= 0 || height <= 0 || vpWidth <= 0 || maxNodes <= 0) return emptyList()

        val minBoundX = clampedOffsetX.coerceIn(0, width - 1)
        val maxBoundX = (clampedOffsetX + vpWidth).coerceIn(minBoundX + 1, width)
        val effectiveVpWidth = maxBoundX - minBoundX
        val fwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val right = fwd.cross(pose.up).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val camUp = right.cross(fwd).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val tanHalfFov = tan(Math.toRadians((fovDegrees * 0.5).coerceIn(5.0, 85.0))).toFloat()
        val safeAspect = (effectiveVpWidth.toFloat() / height.coerceAtLeast(1)).coerceAtLeast(0.2f)
        val minTargetPx = minOf(MIN_VIRTUAL_TOUCH_TARGET_PX, effectiveVpWidth, height).coerceAtLeast(1)

        val targets = preselectedTargets ?: collectVirtualAccessibilityTargets(
            session = session,
            eye = pose.eye,
            fwd = fwd,
            nearPlane = nearPlane,
            farPlane = farPlane,
            selfLocalId = selfLocalId,
            maxDistanceMeters = maxDistanceMeters,
            strings = strings,
            locale = locale,
        )
        if (targets.isEmpty()) return emptyList()

        val sceneNodes = ArrayList<VirtualWorldNode>(minOf(targets.size, maxNodes))
        for (t in targets) {
            val bounds = projectTargetBounds(
                obj = t.obj,
                worldPos = t.worldPos,
                worldRot = t.worldRot,
                eye = pose.eye,
                fwd = fwd,
                right = right,
                camUp = camUp,
                tanHalfFov = tanHalfFov,
                safeAspect = safeAspect,
                nearPlane = nearPlane,
                farPlane = farPlane,
                minBoundX = minBoundX,
                maxBoundX = maxBoundX,
                height = height,
                minTargetPx = minTargetPx,
            ) ?: continue
            sceneNodes += VirtualWorldNode(
                virtualId = WorldSurfaceView.sceneVirtualId(t.obj.localId),
                boundsInParent = bounds.toAndroidRect(),
                label = t.label,
                roleDescription = t.roleDescription,
                isHudPrim = false,
                localId = t.obj.localId,
                centerXPx = bounds.centerXPx,
                centerYPx = bounds.centerYPx,
                hitPriority = -t.distMeters,
            )
            if (sceneNodes.size >= maxNodes) break
        }
        return sceneNodes
    }

    private fun collectVirtualAccessibilityTargets(
        session: ViewerSession,
        eye: Vec3,
        fwd: Vec3,
        nearPlane: Float,
        farPlane: Float,
        selfLocalId: Long?,
        maxDistanceMeters: Float,
        strings: VirtualAccessibilityStrings = VirtualAccessibilityStrings.DEFAULT,
        locale: Locale = Locale.getDefault(),
    ): List<VirtualAccessibilityTarget> {
        val maxDistSq = maxDistanceMeters * maxDistanceMeters
        data class NearbyCandidate(
            val obj: SimObject,
            val worldPos: Vec3,
            val worldRot: Quat,
            val distSq: Float,
        )

        val candidates = ArrayList<NearbyCandidate>()
        for (o in session.scene.snapshot()) {
            if (o.localId == selfLocalId) continue
            if (!o.isAvatar) {
                if (o.parentId != 0L) continue
                if (session.scene.attachmentRoot(o) != null) continue
            }
            val wt = session.scene.worldTransform(o) ?: continue
            val dx = wt.first.x - eye.x
            val dy = wt.first.y - eye.y
            val dz = wt.first.z - eye.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxDistSq) continue
            val depth = dx * fwd.x + dy * fwd.y + dz * fwd.z
            if (depth <= nearPlane || depth > farPlane) continue
            candidates += NearbyCandidate(o, wt.first, wt.second, distSq)
        }
        candidates.sortBy { it.distSq }

        val prioritized = ArrayList<VirtualAccessibilityTarget>(candidates.size)
        val fallbackPrims = ArrayList<VirtualAccessibilityTarget>()
        for (c in candidates) {
            val (target, isPrioritized) = resolveVirtualAccessibilityTarget(
                session = session,
                obj = c.obj,
                worldPos = c.worldPos,
                worldRot = c.worldRot,
                distMeters = sqrt(c.distSq),
                strings = strings,
                locale = locale,
            )
            if (isPrioritized) {
                prioritized += target
            } else {
                fallbackPrims += target
            }
        }
        if (fallbackPrims.isNotEmpty()) {
            prioritized.addAll(fallbackPrims)
        }
        return prioritized
    }

    private fun buildObjectDiagnostics(
        session: ViewerSession,
        o: SimObject,
        d: DiagnosticDrawnRecord?,
        pose: CameraPose,
        fwd: Vec3,
        fov: Float,
        culler: FrustumCuller?,
        selfLocalId: Long?,
        attachRoot: SimObject?,
        ownerAvatar: SimObject?,
        renderState: String,
        worldCenter: Vec3,
        worldRot: Quat,
        scale: Vec3,
        halfExtents: Vec3,
        lodFactor: Float,
        waterHiddenLocalIds: Set<Long>,
        peekResidentTexture: (UUID) -> DiagnosticTextureInfo?,
        textureFetcher: TextureFetcher,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        includeMeshCheck: Boolean,
        includeAllFaces: Boolean,
        extraFaceBuilder: ((SimObject, DiagnosticDrawnRecord?, Boolean) -> List<DrawnFaceDiagnostics>)?,
    ): SceneObjectDiagnostics {
        val radius = halfExtents.length().coerceAtLeast(0.05f)
        val coverage = SceneDiagnosticsAnalyzer.estimateScreenCoverage(pose.eye, fwd, fov, worldCenter, radius, halfExtents, worldRot)
        val inFrustum = coverage.cameraInsideBounds || (culler?.intersectsSphere(worldCenter, radius.coerceAtLeast(1f)) != false)
        val isSelfAv = o.isAvatar && o.localId == selfLocalId
        val isBodyAtt = attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)
        val isSelfAtt = isBodyAtt && ownerAvatar?.localId == selfLocalId
        val category = when {
            o.isAvatar -> if (isSelfAv) SceneObjectCategory.SELF_AVATAR else SceneObjectCategory.OTHER_AVATAR
            o.localId in waterHiddenLocalIds -> SceneObjectCategory.WATER_PRIM
            attachRoot != null && AttachmentPoint.isHud(attachRoot.attachmentPoint) -> SceneObjectCategory.SELF_ATTACHMENT
            isBodyAtt -> if (isSelfAtt) SceneObjectCategory.SELF_ATTACHMENT else SceneObjectCategory.OTHER_ATTACHMENT
            d == null && o.particles != null && o.sculpt == null -> SceneObjectCategory.PARTICLE_EMITTER
            o.sculpt?.kind == SculptKind.SCULPT -> SceneObjectCategory.WORLD_SCULPT
            o.sculpt?.kind == SculptKind.MESH -> SceneObjectCategory.WORLD_MESH
            else -> SceneObjectCategory.WORLD_PRIM
        }
        val attName = d?.attachmentPointName ?: attachRoot?.let { AttachmentPoint.of(it.attachmentPoint)?.name }
        val geomKind = d?.geometryKind ?: when {
            o.isAvatar -> "AvatarBody"
            o.sculpt?.kind == SculptKind.MESH -> "LLMesh"
            o.sculpt != null -> "Sculpt"
            else -> "Prim"
        }
        val assetStr = d?.meshAssetId ?: o.sculpt?.assetId?.toString()
        val lodStr = d?.meshLod ?: if (o.sculpt?.kind == SculptKind.MESH) {
            MeshLod.selectLodName(coverage.distanceMeters, (0.5f * o.scale.length()).coerceAtLeast(0.05f), lodFactor)
        } else {
            null
        }
        val skinningMode = d?.skinningMode ?: if (o.isAvatar) "AvatarCPU" else "Static"

        val props = session.objectPropertiesFor(o.localId, o.fullId)
        val known = o.fullId?.let { session.knownName(it) }?.trim()?.takeIf { it.isNotEmpty() }
        val rawSimName = props?.name?.trim()?.takeIf { it.isNotEmpty() } ?: known
        val ownerName = ownerAvatar?.fullId?.let { session.knownName(it) }?.trim()?.takeIf { it.isNotEmpty() }
            ?: o.ownerId?.let { session.knownName(it) }?.trim()?.takeIf { it.isNotEmpty() }
        val displayName = SceneDiagnosticsAnalyzer.buildAutoDisplayName(
            localId = o.localId,
            rawSimName = rawSimName,
            hoverText = o.text,
            category = category,
            attachmentPointName = attName,
            ownerName = ownerName,
            geometryKind = geomKind,
            params = o.params,
        )

        var meshAnomalySummary: String? = null
        if (includeMeshCheck && (includeAllFaces || coverage.cameraInsideBounds || coverage.screenFillPercent >= 5f || coverage.distanceMeters <= 25f || isSelfAv || isSelfAtt)) {
            val s = o.sculpt
            if (s != null && s.kind == SculptKind.MESH) {
                meshes.peek(s.assetId, lodStr ?: "high_lod")?.let { decoded ->
                    val report = MeshAssetDiagnostics.analyzeDecodedMesh(s.assetId.toString(), displayName, decoded, o.localId, o.scale, o.textures)
                    if (!report.isHealthy) meshAnomalySummary = report.summaryMessage
                }
            } else if (s != null && s.kind == SculptKind.SCULPT) {
                sculpts.peek(s.assetId)?.let { img ->
                    val face = Sculpt.build(img, s.type)
                    val report = MeshAssetDiagnostics.analyzeAsset(
                        assetId = s.assetId.toString(),
                        name = displayName,
                        sourceKind = MeshAssetSourceKind.SCULPT,
                        lod = "${img.width}x${img.height}",
                        faces = listOf(face),
                        localId = o.localId,
                        objectScale = o.scale,
                        textures = o.textures,
                        sculptType = s.type,
                    )
                    if (!report.isHealthy) meshAnomalySummary = report.summaryMessage
                }
            }
        }

        val facesDiag = if (extraFaceBuilder != null) {
            extraFaceBuilder(o, d, includeAllFaces)
        } else {
            buildDefaultFacesDiag(o, d, peekResidentTexture, textureFetcher)
        }

        val (classifiedLabels, classifiedScore) = SceneDiagnosticsAnalyzer.classifyLabels(
            category = category,
            renderState = renderState,
            scale = scale,
            boundingRadius = radius,
            coverage = coverage,
            rawSimName = rawSimName,
            skinningMode = skinningMode,
            geometryKind = geomKind,
            meshAnomalySummary = meshAnomalySummary,
            faces = facesDiag,
            pcode = o.pcode,
        )
        val finalLabels = if (o.particles != null && SceneDiagnosticLabel.PARTICLE_EMITTER !in classifiedLabels) {
            (classifiedLabels + SceneDiagnosticLabel.PARTICLE_EMITTER)
                .sortedWith(compareByDescending<SceneDiagnosticLabel> { it.isSuspect }.thenByDescending { it.weight })
        } else {
            classifiedLabels
        }
        val finalScore = if (finalLabels.size > classifiedLabels.size) {
            classifiedScore + SceneDiagnosticLabel.PARTICLE_EMITTER.weight
        } else {
            classifiedScore
        }

        return SceneObjectDiagnostics(
            localId = o.localId,
            fullId = o.fullId?.toString(),
            displayName = displayName,
            rawSimName = rawSimName,
            hoverText = o.text,
            category = category,
            renderState = renderState,
            ownerAvatarId = ownerAvatar?.localId ?: o.parentId.takeIf { it != 0L },
            ownerName = ownerName,
            attachmentPointName = attName,
            worldPos = worldCenter,
            worldRot = worldRot,
            scale = scale,
            boundingRadius = radius,
            distanceMeters = coverage.distanceMeters,
            screenFillPercent = coverage.screenFillPercent,
            inFrustum = inFrustum,
            cameraInsideBounds = coverage.cameraInsideBounds,
            geometryKind = geomKind,
            assetId = assetStr,
            lod = lodStr,
            skinningMode = skinningMode,
            meshAnomalySummary = meshAnomalySummary,
            labels = finalLabels,
            suspectScore = finalScore,
            faces = facesDiag,
        )
    }

    private fun buildDefaultFacesDiag(
        o: SimObject,
        d: DiagnosticDrawnRecord?,
        peekResidentTexture: (UUID) -> DiagnosticTextureInfo?,
        textureFetcher: TextureFetcher,
    ): List<DrawnFaceDiagnostics> {
        if (d == null) return emptyList()
        val out = ArrayList<DrawnFaceDiagnostics>(d.faces.size)
        for (f in d.faces) {
            val app = f.appearance ?: o.textures?.face(f.faceIndex)
            val texId = f.textureId ?: (if (app?.hasTexture == true) app.textureId else null)
            val resident = texId?.let(peekResidentTexture)
            val isInv = AvatarTextureSlots.isInvisibleTexture(texId)
            val texState = when {
                texId == null -> "none"
                isInv -> "invisible_uuid"
                resident == null -> if (textureFetcher.failure(texId) != null) "failed" else "pending"
                resident.isPreviewMip -> "preview_mip"
                resident.isFullyTransparent -> "loaded_fully_transparent"
                else -> "resident"
            }
            val rgba = app?.color ?: floatArrayOf(1f, 1f, 1f, 1f)
            out += DrawnFaceDiagnostics(
                faceIndex = f.faceIndex,
                shaderPath = f.shaderPath,
                hidden = f.hidden,
                colorR = rgba.getOrElse(0) { 1f },
                colorG = rgba.getOrElse(1) { 1f },
                colorB = rgba.getOrElse(2) { 1f },
                alpha = f.alpha,
                fullbright = app?.fullbright == true,
                glow = app?.glow ?: 0f,
                repeatU = app?.repeatU ?: 1f,
                repeatV = app?.repeatV ?: 1f,
                textureId = texId?.toString(),
                textureState = texState,
                isBom = f.isBom,
                pbrAlphaMode = f.pbrAlphaMode,
                isInvisibleTexUuid = isInv,
            )
        }
        return out
    }
}
