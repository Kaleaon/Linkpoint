package app.linkpoint.viewer.world.shared

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.*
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
) {
    constructor(
        scene: SceneStore,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        sharedPool: SharedRenderResourcePool,
        lodFactorProvider: () -> Float,
    ) : this(
        scene, sharedPool, lodFactorProvider,
        peekMesh = { id, lod -> if (lod == null) meshes.peek(id) else meshes.peek(id, lod) },
        requestMesh = meshes::request,
        requestSculpt = sculpts::request,
        peekSculpt = sculpts::peek,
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
        if (!isBodyAttach && !o.isAnimesh) return false
        val decoded = peekMesh(s.assetId, null) ?: return false
        return decoded.skin != null && decoded.faces.any { it.isRigged }
    }

    fun pickTransformForObject(o: SimObject): Pair<Vec3, Quat>? {
        val attachRoot = scene.attachmentRoot(o) ?: return scene.worldTransform(o)
        if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) return null
        val ownerAv = scene.get(attachRoot.parentId)?.takeIf { it.isAvatar } ?: return scene.worldTransform(o)
        val (avPos, avRot) = scene.worldTransform(ownerAv) ?: return null
        if (isRiggedMeshObject(o)) return avPos to avRot
        val (bonePos, boneRot) = AvatarRig.computePose(ownerAv.scale.z).attachmentTransform(attachRoot.attachmentPoint)
        val (relPos, relRot) = if (o.localId == attachRoot.localId) {
            attachRoot.position to attachRoot.rotation
        } else {
            scene.relativeTransform(o, attachRoot) ?: return null
        }
        return (avPos + avRot.rotate(bonePos + boneRot.rotate(relPos))) to (avRot * (boneRot * relRot))
    }

    fun cpuFacesForPick(o: SimObject, distance: Float): List<MeshFace>? {
        if (o.isAvatar || o.pcode != PCode.PRIM) return null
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
            val attachRoot = scene.attachmentRoot(o)
            val ownerAv = if (attachRoot != null && !AttachmentPoint.isHud(attachRoot.attachmentPoint)) {
                scene.get(attachRoot.parentId)?.takeIf { it.isAvatar }
            } else null
            if (ownerAv != null || o.isAnimesh) {
                val pose = AvatarRig.computePose(ownerAv?.scale?.z ?: o.scale.z.coerceIn(0.5f, 3f))
                val pal = MeshSkinner.palette(skin, pose)
                return decoded.faces.map { MeshSkinner.skinFace(it, skin, pose, pal) }
            }
        }
        return decoded.faces
    }

    companion object {
        fun meshRadius(o: SimObject): Float = 0.5f * o.scale.length()
    }
}
