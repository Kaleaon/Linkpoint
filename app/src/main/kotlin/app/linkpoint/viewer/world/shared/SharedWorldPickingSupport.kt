package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.*
import app.linkpoint.core.terrain.Heightmap
import java.util.UUID

/** Shared ray-picking geometry, rigged-mesh detection, attachment transform, and mesh LOD radius helpers. */
class SharedWorldPickingSupport(
    private val scene: SceneStore,
    private val sharedPool: SharedRenderResourcePool,
    private val lodFactorProvider: () -> Float,
    private val peekMesh: (UUID, String?) -> LlMesh.Decoded?,
    private val requestMesh: (UUID) -> Unit,
    private val requestSculpt: (UUID) -> Boolean,
    private val peekSculpt: (UUID) -> J2kImage?,
    sculptFaceCacheMaxEntries: Int = 64,
    private val animeshPoseProvider: (Long) -> AvatarPose? = { null },
    private val avatarPoseProvider: (Long) -> AvatarPose? = { null },
    private val heightmapProvider: () -> Heightmap? = { null },
) {
    constructor(
        scene: SceneStore,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        sharedPool: SharedRenderResourcePool,
        lodFactorProvider: () -> Float,
        animeshPoseProvider: (Long) -> AvatarPose? = { null },
        avatarPoseProvider: (Long) -> AvatarPose? = { null },
        heightmapProvider: () -> Heightmap? = { null },
    ) : this(
        scene,
        sharedPool,
        lodFactorProvider,
        peekMesh = { id, lod -> if (lod == null) meshes.peek(id) else meshes.peek(id, lod) },
        requestMesh = meshes::request,
        requestSculpt = sculpts::request,
        peekSculpt = sculpts::peek,
        animeshPoseProvider = animeshPoseProvider,
        avatarPoseProvider = avatarPoseProvider,
        heightmapProvider = heightmapProvider,
    )

    private val sculptFaceCache = object : LinkedHashMap<String, List<MeshFace>>(sculptFaceCacheMaxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MeshFace>>?) = size > sculptFaceCacheMaxEntries
    }

    fun clearSculptFaceCache() = synchronized(sculptFaceCache) { sculptFaceCache.clear() }

    fun isRiggedMeshObject(o: SimObject): Boolean {
        if (o.isAvatar || o.pcode != PCode.PRIM) return false
        val s = o.sculpt ?: return false
        if (s.kind != SculptKind.MESH) return false
        val attachRoot = scene.attachmentRoot(o)
        val isBodyAttach = attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)
        val isAnimesh = scene.animeshRoot(o) != null
        if (!isBodyAttach && !isAnimesh) return false
        val decoded = peekMesh(s.assetId, null) ?: return false
        return decoded.skin != null && decoded.faces.any { it.isRigged }
    }

    fun pickTransformForObject(o: SimObject): Pair<Vec3, Quat>? {
        val animeshRoot = scene.animeshRoot(o)
        val attachRoot = scene.attachmentRoot(o)
        if (attachRoot == null) {
            if (animeshRoot != null && isRiggedMeshObject(o)) {
                return scene.worldTransform(animeshRoot)
            }
            return scene.worldTransform(o)
        }
        if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) return null
        val ownerAv = scene.get(attachRoot.parentId)?.takeIf { it.isAvatar } ?: return scene.worldTransform(o)
        val (avPos, avRot) = scene.worldTransform(ownerAv) ?: return null
        val isRigged = isRiggedMeshObject(o)
        if (isRigged && animeshRoot == null) return avPos to avRot
        val ownerPose = avatarPoseProvider(ownerAv.localId) ?: AvatarRig.computePose(ownerAv.scale.z)
        val (bonePos, boneRot) = ownerPose.attachmentTransform(attachRoot.attachmentPoint)
        val (relPos, relRot) = if ((animeshRoot != null && isRigged) || o.localId == attachRoot.localId) {
            attachRoot.position to attachRoot.rotation
        } else {
            scene.relativeTransform(o, attachRoot) ?: return null
        }
        return (avPos + avRot.rotate(bonePos + boneRot.rotate(relPos))) to (avRot * (boneRot * relRot))
    }

    /**
     * Compute posed local half-extents for a rigged Animesh or non-HUD rigged avatar attachment
     * from its active [AvatarPose] joint extents plus a limb margin, or `null` when no active
     * pose is available yet (allowing [WorldPicker] to use its scale-aware fallback envelope).
     */
    fun riggedHalfExtentsForObject(o: SimObject): Vec3? {
        if (!isRiggedMeshObject(o)) return null
        val animeshRoot = scene.animeshRoot(o)
        if (animeshRoot != null) {
            val pose = animeshPoseProvider(animeshRoot.localId) ?: return null
            return pose.jointHalfExtents(RIGGED_PICK_LIMB_MARGIN_METERS)
        }
        val attachRoot = scene.attachmentRoot(o) ?: return null
        if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) return null
        val ownerAv = scene.get(attachRoot.parentId)?.takeIf { it.isAvatar } ?: return null
        val pose = avatarPoseProvider(ownerAv.localId) ?: return null
        return pose.jointHalfExtents(RIGGED_PICK_LIMB_MARGIN_METERS)
    }

    fun cpuFacesForPick(o: SimObject, distance: Float): List<MeshFace>? {
        if (o.isAvatar) return null
        if (PCode.isFoliage(o.pcode)) {
            val detailTier = MeshLod.selectDetail(distance, meshRadius(o), lodFactorProvider())
            val species = FoliageMeshGenerator.normalizedSpeciesId(o.pcode, o.treeSpecies)
            val heightmap = heightmapProvider()
            val terrainKey = FoliageMeshGenerator.terrainConformanceKey(o, heightmap)
            val key = SharedGeometryKey.Foliage(o.pcode, species, detailTier, mirrorMask = 0, terrainKey = terrainKey)
            sharedPool.getGeometry(key)?.faces?.let { return it }
            val built = FoliageMeshGenerator.build(o, detailTier = detailTier, heightmap = heightmap)
            if (built.isEmpty()) return null
            val _ = sharedPool.putGeometry(key, built)
            return built
        }
        if (o.pcode != PCode.PRIM) return null
        val s = o.sculpt ?: return WorldPicker.primFaces(o.params)
        if (s.kind != SculptKind.MESH) {
            val key = "${s.assetId}:${s.type}"
            synchronized(sculptFaceCache) { sculptFaceCache[key]?.let { return it } }
            sharedPool.getGeometry(SharedGeometryKey.Sculpt(s.assetId, s.type, 0))?.faces?.let { cached ->
                synchronized(sculptFaceCache) { sculptFaceCache[key] = cached }
                return cached
            }
            if (!requestSculpt(s.assetId)) return null
            val image = peekSculpt(s.assetId) ?: return null
            val built = listOf(Sculpt.build(image, s.type))
            sharedPool.putGeometry(SharedGeometryKey.Sculpt(s.assetId, s.type, 0), built)
            synchronized(sculptFaceCache) { sculptFaceCache[key] = built }
            return built
        }
        val lod = MeshLod.selectLodName(distance, meshRadius(o), lodFactorProvider())
        requestMesh(s.assetId)
        val decoded = peekMesh(s.assetId, lod) ?: return null
        val skin = decoded.skin
        if (skin != null && decoded.faces.any { it.isRigged }) {
            val animeshRoot = scene.animeshRoot(o)
            val attachRoot = scene.attachmentRoot(o)
            val ownerAv = if (attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)) {
                scene.get(attachRoot.parentId)?.takeIf { it.isAvatar }
            } else {
                null
            }
            if (animeshRoot != null) {
                val pose = animeshPoseProvider(animeshRoot.localId) ?: AvatarRig.computeAnimeshPose()
                val pal = MeshSkinner.palette(skin, pose)
                return decoded.faces.map { MeshSkinner.skinFace(it, skin, pose, pal) }
            }
            if (ownerAv != null) {
                val pose = avatarPoseProvider(ownerAv.localId) ?: AvatarRig.computePose(ownerAv.scale.z)
                val pal = MeshSkinner.palette(skin, pose)
                return decoded.faces.map { MeshSkinner.skinFace(it, skin, pose, pal) }
            }
        }
        return decoded.faces
    }

    companion object {
        const val RIGGED_PICK_LIMB_MARGIN_METERS: Float = 0.6f

        fun meshRadius(o: SimObject): Float = 0.5f * o.scale.length()
    }
}
