package app.linkpoint.viewer.world.shared

import android.graphics.Rect
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPickPrim
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.HudLayoutTransform
import app.linkpoint.viewer.world.HudPickHit
import app.linkpoint.viewer.world.VirtualWorldNode
import app.linkpoint.viewer.world.WorldSurfaceView
import java.util.UUID
import kotlin.math.roundToInt

/** Snapshot of a visible HUD root, its linkset placements, and computed extents for picking and TalkBack. */
data class HudAccessibilitySnapshot(
    val rootObj: SimObject,
    val placements: List<HudPrimPlacement>,
    val extents: HudExtents,
)

/**
 * Shared backend-agnostic HUD pass coordinator used by both Filament (`HudRenderer`) and
 * OpenGL ES (`GlesHudPass`). Owns snapshot caching, ray picking, TalkBack virtual node projection
 * and activation, sparse per-face appearance mapping, dynamic mesh LOD selection, CPU geometry
 * lookup, permanent asset failure detection, and linkset fingerprinting.
 */
class SharedHudPassCoordinator(
    private val scene: SceneStore,
    private val knownName: (UUID) -> String?,
    private val touchObject: (localId: Long, faceIndex: Int, position: Vec3, uv: Vec3, st: Vec3) -> Unit,
    private val requestMesh: (UUID) -> Unit,
    private val peekMesh: (UUID, String) -> LlMesh.Decoded?,
    private val hasMeshFailure: (UUID) -> Boolean,
    private val requestSculpt: (UUID) -> Boolean,
    private val peekSculpt: (UUID) -> J2kImage?,
    private val hasSculptFailure: (UUID) -> Boolean,
    private val lodFactorProvider: () -> Float,
    private val geometrySignature: (SimObject) -> Int,
) {
    constructor(
        session: ViewerSession,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        lodFactorProvider: () -> Float,
        geometrySignature: (SimObject) -> Int,
    ) : this(
        scene = session.scene,
        knownName = session::knownName,
        touchObject = { localId, faceIndex, position, uv, st ->
            session.touchObject(localId, faceIndex, position, uv, st)
        },
        requestMesh = meshes::request,
        peekMesh = { id, lod -> meshes.peek(id, lod) },
        hasMeshFailure = { id -> meshes.failure(id) != null },
        requestSculpt = sculpts::request,
        peekSculpt = sculpts::peek,
        hasSculptFailure = { id -> sculpts.failure(id) != null },
        lodFactorProvider = lodFactorProvider,
        geometrySignature = geometrySignature,
    )

    @Volatile
    private var a11ySnapshots: Map<Long, HudAccessibilitySnapshot> = emptyMap()

    fun snapshotFor(hudId: Long): HudAccessibilitySnapshot? {
        a11ySnapshots[hudId]?.let { return it }
        val root = scene.get(hudId) ?: return null
        val ms = scene.members(root)
        val pls = ms.mapNotNull { o ->
            scene.relativeTransform(o, root)?.let { (p, r) -> HudPrimPlacement(o, p, r) }
        }
        val ext = HudLayout.extents(pls) ?: return null
        return HudAccessibilitySnapshot(root, pls, ext)
    }

    fun publishSnapshots(
        visibleIds: List<Long>,
        slotFor: (Long) -> Pair<List<HudPrimPlacement>, HudExtents?>?,
    ) {
        val next = LinkedHashMap<Long, HudAccessibilitySnapshot>(visibleIds.size)
        for (id in visibleIds) {
            val (placements, ext) = slotFor(id) ?: continue
            val root = scene.get(id) ?: continue
            if (ext == null) continue
            next[id] = HudAccessibilitySnapshot(root, placements, ext)
        }
        a11ySnapshots = next
    }

    fun clearSnapshots() {
        a11ySnapshots = emptyMap()
    }

    /**
     * Hit-test all visible HUDs from front-most to back-most at pixel ([x], [y]), returning
     * the first [HudPickHit] with [AttachmentPoint]-anchored ray picking and
     * `viewportHeight`-normalized [HudLayout.touchPosition].
     */
    fun pickAt(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): HudPickHit? {
        if (visibleIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return null
        for (id in visibleIds.asReversed()) {
            val hit = pickHud(id, transformFor(id), x, y, viewWidth, viewHeight)
            if (hit != null) return hit
        }
        return null
    }

    /** Hit-test a single visible HUD [hudRootId] at pixel ([x], [y]) for sustained drag-grab updates. */
    fun pickHud(
        hudRootId: Long,
        transform: HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): HudPickHit? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val snap = snapshotFor(hudRootId) ?: return null
        val point = AttachmentPoint.of(snap.rootObj.attachmentPoint) ?: return null
        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val ndcX = 2f * x / viewWidth.coerceAtLeast(1) - 1f
        val ndcY = 1f - 2f * y / viewHeight.coerceAtLeast(1)
        val (origin, dir) = HudLayout.pickRay(
            ndcX = ndcX,
            ndcY = ndcY,
            aspect = safeAspect,
            extents = snap.extents,
            userScale = transform.scaleFactor,
            offsetH = transform.offsetX,
            offsetV = transform.offsetY,
            anchorY = point.anchorY,
            anchorZ = point.anchorZ,
            paddingH = transform.paddingH,
            paddingTop = transform.paddingTop,
            paddingBottom = transform.paddingBottom,
        )
        val prims = snap.placements.mapNotNull { p ->
            val liveObj = scene.get(p.obj.localId) ?: p.obj
            val faces = cpuFacesFor(liveObj) ?: return@mapNotNull null
            HudPickPrim(liveObj.localId, p, liveObj.scale, faces, appearancesFor(liveObj, faces))
        }
        val hit = HudLayout.pick(origin, dir, prims) ?: return null
        val position = HudLayout.touchPosition(point, x, y, viewWidth.toFloat(), viewHeight.toFloat())
        return HudPickHit(hudRootId, point, hit, position)
    }

    /**
     * A tap on any visible HUD: pick the front-most face under it (HUD-local ray pick,
     * [HudLayout.pick]) and send the grab/degrab pair with SurfaceInfo.
     */
    fun onTap(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean {
        val hit = pickAt(visibleIds, transformFor, x, y, viewWidth, viewHeight) ?: return false
        touchObject(hit.pick.localId, hit.pick.faceIndex, hit.position, hit.pick.uv, hit.pick.st)
        return true
    }

    /**
     * Project all visible worn HUD linkset prim bounds into 2D screen [VirtualWorldNode]s for
     * TalkBack / Switch Access exploration, labeled from `SimObject` name, hoverText, and link number.
     */
    fun virtualNodes(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        viewWidth: Int,
        viewHeight: Int,
    ): List<VirtualWorldNode> {
        if (visibleIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return emptyList()

        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val out = ArrayList<VirtualWorldNode>()
        val cornerOffsets = floatArrayOf(-0.5f, 0.5f)
        val minTargetPx = minOf(36, viewWidth, viewHeight).coerceAtLeast(1)

        for ((orderIndex, hudId) in visibleIds.withIndex()) {
            val snap = snapshotFor(hudId) ?: continue
            val point = AttachmentPoint.of(snap.rootObj.attachmentPoint)
            val transform = transformFor(hudId)
            val fit = HudLayout.fitMatrix(
                extents = snap.extents,
                userScale = transform.scaleFactor,
                offsetH = transform.offsetX,
                offsetV = transform.offsetY,
                anchorY = point?.anchorY ?: 0f,
                anchorZ = point?.anchorZ ?: 0f,
                aspect = safeAspect,
                zOffset = orderIndex * HUD_LAYER_Z_STEP,
                maxDepth = HUD_LAYER_MAX_DEPTH,
                paddingH = transform.paddingH,
                paddingTop = transform.paddingTop,
                paddingBottom = transform.paddingBottom,
            )
            val rootLabel = snap.rootObj.fullId?.let(knownName)?.trim()?.takeIf { it.isNotEmpty() }
                ?: point?.let { "HUD ${it.name}" }
                ?: "HUD"

            for ((idx, p) in snap.placements.withIndex()) {
                val liveObj = scene.get(p.obj.localId) ?: p.obj
                val s = liveObj.scale
                var minPx = Float.MAX_VALUE
                var maxPx = -Float.MAX_VALUE
                var minPy = Float.MAX_VALUE
                var maxPy = -Float.MAX_VALUE
                var frontViewZ = -Float.MAX_VALUE

                for (sx in cornerOffsets) {
                    for (sy in cornerOffsets) {
                        for (sz in cornerOffsets) {
                            val hudPt = p.position + p.rotation.rotate(Vec3(sx * s.x, sy * s.y, sz * s.z))
                            val viewPt = HudLayout.applyMatrix(fit, hudPt)
                            val px = ((viewPt.x / safeAspect) + 1f) * 0.5f * viewWidth
                            val py = (1f - viewPt.y) * 0.5f * viewHeight
                            if (px < minPx) minPx = px
                            if (px > maxPx) maxPx = px
                            if (py < minPy) minPy = py
                            if (py > maxPy) maxPy = py
                            if (viewPt.z > frontViewZ) frontViewZ = viewPt.z
                        }
                    }
                }

                if (maxPx < 0f || minPx > viewWidth.toFloat() || maxPy < 0f || minPy > viewHeight.toFloat()) {
                    continue
                }

                val cx = ((minPx + maxPx) * 0.5f).coerceIn(0f, viewWidth.toFloat())
                val cy = ((minPy + maxPy) * 0.5f).coerceIn(0f, viewHeight.toFloat())
                var left = minPx.roundToInt().coerceIn(0, viewWidth - 1)
                var right = maxPx.roundToInt().coerceIn(left + 1, viewWidth)
                var top = minPy.roundToInt().coerceIn(0, viewHeight - 1)
                var bottom = maxPy.roundToInt().coerceIn(top + 1, viewHeight)

                if (right - left < minTargetPx) {
                    val half = minTargetPx / 2
                    left = (cx.roundToInt() - half).coerceIn(0, (viewWidth - minTargetPx).coerceAtLeast(0))
                    right = (left + minTargetPx).coerceAtMost(viewWidth)
                }
                if (bottom - top < minTargetPx) {
                    val half = minTargetPx / 2
                    top = (cy.roundToInt() - half).coerceIn(0, (viewHeight - minTargetPx).coerceAtLeast(0))
                    bottom = (top + minTargetPx).coerceAtMost(viewHeight)
                }

                val linkNumber = idx + 1
                val knownNameStr = liveObj.fullId?.let(knownName)?.trim()?.takeIf { it.isNotEmpty() }
                val hoverText = liveObj.text
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.firstOrNull { it.isNotEmpty() }
                    ?.take(64)

                val label = buildString {
                    when {
                        knownNameStr != null && hoverText != null && !knownNameStr.equals(hoverText, ignoreCase = true) -> {
                            append(knownNameStr).append(": ").append(hoverText)
                        }

                        hoverText != null -> append(hoverText)

                        knownNameStr != null -> append(knownNameStr)

                        else -> append(rootLabel).append(" Button")
                    }
                    if (snap.placements.size > 1) {
                        append(" (").append(rootLabel).append(", Link ").append(linkNumber).append(')')
                    } else if (knownNameStr == null && hoverText == null) {
                        append(" (Link 1)")
                    } else {
                        append(" (HUD)")
                    }
                }

                val priority = orderIndex * 20f + (if (idx > 0) 10f else 0f) + frontViewZ
                out += VirtualWorldNode(
                    virtualId = WorldSurfaceView.hudVirtualId(liveObj.localId),
                    boundsInParent = Rect(left, top, right, bottom),
                    label = label,
                    roleDescription = "HUD button",
                    isHudPrim = true,
                    localId = liveObj.localId,
                    centerXPx = cx,
                    centerYPx = cy,
                    hitPriority = priority,
                )
            }
        }

        out.sortWith(compareBy({ it.boundsInParent.top / 24 }, { it.boundsInParent.left }, { -it.hitPriority }))
        return out
    }

    /**
     * Trigger a HUD touch on [localId] from an accessibility `ACTION_CLICK`, preferring exact
     * ray-picked face/UV/ST coordinates at `(centerX, centerY)` and falling back to center UV
     * if mesh geometry is still streaming or hollow at center.
     */
    fun activateVirtualPrim(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        localId: Long,
        centerX: Float,
        centerY: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean {
        if (visibleIds.isEmpty()) return false

        var ownerSnap: HudAccessibilitySnapshot? = null
        var targetPlacement: HudPrimPlacement? = null
        for (hudId in visibleIds.asReversed()) {
            val snap = snapshotFor(hudId) ?: continue
            val match = snap.placements.firstOrNull { it.obj.localId == localId }
            if (match != null) {
                ownerSnap = snap
                targetPlacement = match
                break
            }
        }
        val snap = ownerSnap ?: return false
        val placement = targetPlacement ?: return false
        val point = AttachmentPoint.of(snap.rootObj.attachmentPoint) ?: return false
        val liveObj = scene.get(localId) ?: placement.obj
        val position = HudLayout.touchPosition(
            point,
            centerX,
            centerY,
            viewWidth.coerceAtLeast(1).toFloat(),
            viewHeight.coerceAtLeast(1).toFloat(),
        )
        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val transform = transformFor(snap.rootObj.localId)
        val faces = cpuFacesFor(liveObj)
        if (faces != null) {
            val ndcX = 2f * centerX / viewWidth.coerceAtLeast(1) - 1f
            val ndcY = 1f - 2f * centerY / viewHeight.coerceAtLeast(1)
            val (origin, dir) = HudLayout.pickRay(
                ndcX = ndcX,
                ndcY = ndcY,
                aspect = safeAspect,
                extents = snap.extents,
                userScale = transform.scaleFactor,
                offsetH = transform.offsetX,
                offsetV = transform.offsetY,
                anchorY = point.anchorY,
                anchorZ = point.anchorZ,
                paddingH = transform.paddingH,
                paddingTop = transform.paddingTop,
                paddingBottom = transform.paddingBottom,
            )
            val pickPrim = HudPickPrim(localId, placement, liveObj.scale, faces, appearancesFor(liveObj, faces))
            val hit = HudLayout.pick(origin, dir, listOf(pickPrim))
            if (hit != null) {
                touchObject(hit.localId, hit.faceIndex, position, hit.uv, hit.st)
                return true
            }
        }

        val defaultUv = Vec3(0.5f, 0.5f, 0f)
        val defaultSt = HudLayout.stCoords(0.5f, 0.5f, liveObj.textures?.face(0))
        touchObject(localId, 0, position, defaultUv, defaultSt)
        return true
    }

    /** Per-face appearances indexed sparsely by [MeshFace.faceIndex] (required by [HudLayout.pick]). */
    fun appearancesFor(o: SimObject, faces: List<MeshFace>): List<FaceAppearance?> {
        if (faces.isEmpty()) return emptyList()
        val maxIdx = faces.maxOf { it.faceIndex }.coerceAtLeast(0)
        val apps = arrayOfNulls<FaceAppearance>(maxIdx + 1)
        for (f in faces) {
            if (f.faceIndex in apps.indices) {
                apps[f.faceIndex] = o.textures?.face(f.faceIndex)
            }
        }
        return apps.toList()
    }

    /** Dynamic mesh LOD selection at distance 0 for HUD prims. */
    fun selectMeshLodName(o: SimObject): String = MeshLod.selectLodName(0f, SharedWorldPickingSupport.meshRadius(o), lodFactorProvider())

    /** CPU geometry lookup for HUD picking and GLES upload fallback. */
    fun cpuFacesFor(o: SimObject): List<MeshFace>? {
        if (o.isAvatar || o.pcode != PCode.PRIM) return null
        val s = o.sculpt
        if (s != null) {
            if (s.kind != SculptKind.MESH) {
                if (!requestSculpt(s.assetId)) return null
                val image = peekSculpt(s.assetId) ?: return null
                return listOf(Sculpt.build(image, s.type))
            }
            requestMesh(s.assetId)
            return peekMesh(s.assetId, selectMeshLodName(o))?.faces
        }
        return PrimVolume.build(o.params).faces
    }

    /** Fingerprint of a HUD linkset including each member's backend geometry signature and transform. */
    fun fingerprint(rootObj: SimObject, ms: List<SimObject>): Int {
        var h = rootObj.localId.hashCode()
        for (o in ms) {
            h = h * 31 + o.localId.hashCode()
            h = h * 31 + geometrySignature(o)
            h = h * 31 + o.position.hashCode()
            h = h * 31 + o.rotation.hashCode()
            h = h * 31 + o.scale.hashCode()
        }
        return h
    }

    /** True when [o] references a mesh or sculpt asset whose fetch has permanently failed. */
    fun isPermanentAssetFailure(o: SimObject): Boolean {
        val s = o.sculpt ?: return false
        return if (s.kind == SculptKind.MESH) hasMeshFailure(s.assetId) else hasSculptFailure(s.assetId)
    }

    companion object {
        const val HUD_LAYER_Z_STEP = HudLayout.LAYER_Z_STEP
        const val HUD_LAYER_MAX_DEPTH = HudLayout.LAYER_Z_SLAB
    }
}
