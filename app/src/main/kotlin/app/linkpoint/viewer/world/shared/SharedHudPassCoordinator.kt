package app.linkpoint.viewer.world.shared

import android.graphics.Rect
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FoliageMeshGenerator
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPickPrim
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.MeshLod
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaImplState
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.PlanarUvProjector
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.viewer.ui.SharedMediaLogic
import app.linkpoint.viewer.ui.runConnectedSessionAction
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
    private val touchObject: (localId: Long, faceIndex: Int, position: Vec3, uv: Vec3, st: Vec3, normal: Vec3, binormal: Vec3) -> Unit,
    private val requestMesh: (UUID) -> Unit,
    private val peekMesh: (UUID, String) -> LlMesh.Decoded?,
    private val hasMeshFailure: (UUID) -> Boolean,
    private val requestSculpt: (UUID) -> Boolean,
    private val peekSculpt: (UUID) -> J2kImage?,
    private val hasSculptFailure: (UUID) -> Boolean,
    private val lodFactorProvider: () -> Float,
    private val geometrySignature: (SimObject) -> Int,
    private val mediaImplProvider: (UUID, Int) -> MediaImplState? = { _, _ -> null },
    private val mediaEnabledProvider: () -> Boolean = { true },
    private val focusObjectMedia: (UUID, Int) -> Unit = { _, _ -> },
    private val clearObjectMediaFocus: () -> Unit = {},
    private val onHudMediaPickProvider: () -> ((PickHit) -> Unit)? = { null },
    private val onHudClickActionProvider: () -> ((PickHit, Int) -> Unit)? = { null },
    private val canShowHudProvider: () -> Boolean = { true },
    private val canTouchHudProvider: (UUID?) -> Boolean = { true },
) {
    constructor(
        session: ViewerSession,
        meshes: MeshFetcher,
        sculpts: SculptFetcher,
        lodFactorProvider: () -> Float,
        geometrySignature: (SimObject) -> Int,
        onHudMediaPickProvider: () -> ((PickHit) -> Unit)? = { null },
        onHudClickActionProvider: () -> ((PickHit, Int) -> Unit)? = { null },
        mediaEnabledProvider: () -> Boolean = { true },
    ) : this(
        scene = session.scene,
        knownName = session::knownName,
        touchObject = { localId, faceIndex, position, uv, st, normal, binormal ->
            val _ = runConnectedSessionAction(session) {
                val _ = session.touchObject(localId, faceIndex, position, uv, st, normal, binormal)
            }
        },
        requestMesh = meshes::request,
        peekMesh = { id, lod -> meshes.peek(id, lod) },
        hasMeshFailure = { id -> meshes.failure(id) != null },
        requestSculpt = sculpts::request,
        peekSculpt = sculpts::peek,
        hasSculptFailure = { id -> sculpts.failure(id) != null },
        lodFactorProvider = lodFactorProvider,
        geometrySignature = geometrySignature,
        mediaImplProvider = { fullId, faceIndex -> session.mediaImplFor(fullId, faceIndex) },
        mediaEnabledProvider = mediaEnabledProvider,
        focusObjectMedia = session::focusObjectMedia,
        clearObjectMediaFocus = session::clearObjectMediaFocus,
        onHudMediaPickProvider = onHudMediaPickProvider,
        onHudClickActionProvider = onHudClickActionProvider,
        canShowHudProvider = session.rlva::canShowHud,
        canTouchHudProvider = session.rlva::canTouchHud,
    )

    private fun canTouchHudRoot(hudRootLocalId: Long, fallbackRoot: SimObject? = null): Boolean {
        if (!canShowHudProvider()) return false
        val rootUuid = scene.get(hudRootLocalId)?.fullId ?: fallbackRoot?.fullId
        return canTouchHudProvider(rootUuid)
    }

    @Volatile
    private var a11ySnapshots: Map<Long, HudAccessibilitySnapshot> = emptyMap()

    fun snapshotFor(hudId: Long): HudAccessibilitySnapshot? {
        a11ySnapshots[hudId]?.let { cached ->
            val liveRoot = scene.get(hudId)
            return if (liveRoot != null && liveRoot.attachmentPoint != cached.rootObj.attachmentPoint) {
                cached.copy(rootObj = liveRoot)
            } else {
                cached
            }
        }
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
        if (!canShowHudProvider() || visibleIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return null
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
        if (!canShowHudProvider() || viewWidth <= 0 || viewHeight <= 0) return null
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
        val liveRoot = scene.get(snap.rootObj.localId) ?: snap.rootObj
        val prims = snap.placements.mapNotNull { p ->
            val liveObj = scene.get(p.obj.localId) ?: p.obj
            if (resolveEffectiveHudClickAction(liveObj, scene, fallbackRoot = liveRoot) == ClickAction.IGNORE) {
                return@mapNotNull null
            }
            val faces = cpuFacesFor(liveObj) ?: return@mapNotNull null
            HudPickPrim(liveObj.localId, p, liveObj.scale, faces, appearancesFor(liveObj, faces))
        }
        val hit = HudLayout.pick(origin, dir, prims) ?: return null
        val position = HudLayout.touchPosition(
            point = point,
            touchX = x,
            touchY = y,
            viewportWidth = viewWidth.toFloat(),
            viewportHeight = viewHeight.toFloat(),
            userScale = transform.scaleFactor,
            offsetH = transform.offsetX,
            offsetV = transform.offsetY,
            paddingH = transform.paddingH,
            paddingTop = transform.paddingTop,
            paddingBottom = transform.paddingBottom,
        )
        return HudPickHit(hudRootId, point, hit, position)
    }

    /**
     * A tap on any visible HUD: pick the front-most face under it (HUD-local ray pick,
     * [HudLayout.pick]), route qualifying first-click Shared Media faces to `onHudMediaPick`,
     * or otherwise send the grab/degrab pair with SurfaceInfo.
     */
    fun onTap(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): HudTapOutcome {
        if (!canShowHudProvider()) return HudTapOutcome.MISS
        val hit = pickAt(visibleIds, transformFor, x, y, viewWidth, viewHeight) ?: return HudTapOutcome.MISS
        if (!canTouchHudRoot(hit.hudRootId)) return HudTapOutcome.CONSUMED_NO_OP
        val liveObj = scene.get(hit.pick.localId)
        if (liveObj != null) {
            if (tryDispatchHudMediaPick(
                    obj = liveObj,
                    faceIndex = hit.pick.faceIndex,
                    position = hit.position,
                    localPos = hit.pick.position,
                    uv = hit.pick.uv,
                    st = hit.pick.st,
                    normal = hit.pick.normal,
                    binormal = hit.pick.binormal,
                )
            ) {
                return HudTapOutcome.HANDLED
            }
            clearObjectMediaFocus()
            val fallbackRoot = if (hit.hudRootId != liveObj.localId) {
                scene.get(hit.hudRootId)
            } else {
                null
            }
            val effectiveAction = resolveEffectiveHudClickAction(
                obj = liveObj,
                scene = scene,
                fallbackRoot = fallbackRoot,
            )
            when (classifyHudClickAction(effectiveAction)) {
                HudClickActionDisposition.CONSUME_NO_OP -> return HudTapOutcome.CONSUMED_NO_OP

                HudClickActionDisposition.PASS_THROUGH -> return HudTapOutcome.MISS

                HudClickActionDisposition.ROUTE_CALLBACK -> {
                    return if (
                        tryDispatchHudClickAction(
                            obj = liveObj,
                            clickAction = effectiveAction,
                            faceIndex = hit.pick.faceIndex,
                            position = hit.position,
                            localPos = hit.pick.position,
                            uv = hit.pick.uv,
                            st = hit.pick.st,
                            normal = hit.pick.normal,
                            binormal = hit.pick.binormal,
                        )
                    ) {
                        HudTapOutcome.HANDLED
                    } else {
                        HudTapOutcome.MISS
                    }
                }

                HudClickActionDisposition.TOUCH -> Unit
            }
        } else {
            clearObjectMediaFocus()
        }
        return try {
            touchObject(hit.pick.localId, hit.pick.faceIndex, hit.position, hit.pick.uv, hit.pick.st, hit.pick.normal, hit.pick.binormal)
            HudTapOutcome.HANDLED
        } catch (_: IllegalStateException) {
            HudTapOutcome.MISS
        }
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
        if (!canShowHudProvider() || visibleIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return emptyList()

        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val out = ArrayList<VirtualWorldNode>()
        val cornerOffsets = floatArrayOf(-0.5f, 0.5f)
        val minTargetPx = minOf(36, viewWidth, viewHeight).coerceAtLeast(1)

        for ((orderIndex, hudId) in visibleIds.withIndex()) {
            val snap = snapshotFor(hudId) ?: continue
            if (!canTouchHudRoot(hudId, snap.rootObj)) continue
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

            val liveRoot = scene.get(snap.rootObj.localId) ?: snap.rootObj
            for ((idx, p) in snap.placements.withIndex()) {
                val liveObj = scene.get(p.obj.localId) ?: p.obj
                val effectiveAction = resolveEffectiveHudClickAction(liveObj, scene, fallbackRoot = liveRoot)
                if (effectiveAction == ClickAction.DISABLED || effectiveAction == ClickAction.IGNORE) {
                    continue
                }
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
     * Project visible HUD prim `llSetText` hovertext into 2D screen-space [ProjectedWorldLabel]s
     * using the active HUD projection matrix ([HudLayout.fitMatrix]), ordered front-most HUD first
     * so HUD status text draws cleanly over 3D world labels in `ProjectedWorldLabelOverlay`.
     */
    fun projectedHoverLabels(
        visibleIds: List<Long>,
        transformFor: (Long) -> HudLayoutTransform,
        viewWidth: Int,
        viewHeight: Int,
    ): List<ProjectedWorldLabel> {
        if (!canShowHudProvider() || visibleIds.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return emptyList()

        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val cornerOffsets = floatArrayOf(-0.5f, 0.5f)
        var out: ArrayList<ProjectedWorldLabel>? = null

        for (orderIndex in visibleIds.lastIndex downTo 0) {
            val hudId = visibleIds[orderIndex]
            val snap = snapshotFor(hudId) ?: continue
            var fit: FloatArray? = null

            for (p in snap.placements) {
                val liveObj = scene.get(p.obj.localId) ?: p.obj
                if (!liveObj.hasVisibleHoverText) continue
                if (WaterPrim.isWaterMarker(liveObj.text)) continue
                val sanitizedText = WorldLabelProjector.sanitizeHoverText(liveObj.text) ?: continue

                val matrix = fit ?: run {
                    val point = AttachmentPoint.of(snap.rootObj.attachmentPoint)
                    val transform = transformFor(hudId)
                    HudLayout.fitMatrix(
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
                    ).also { fit = it }
                }

                val s = liveObj.scale
                var minPx = Float.MAX_VALUE
                var maxPx = -Float.MAX_VALUE
                var minPy = Float.MAX_VALUE
                var maxPy = -Float.MAX_VALUE
                for (sx in cornerOffsets) {
                    for (sy in cornerOffsets) {
                        for (sz in cornerOffsets) {
                            val hudPt = p.position + p.rotation.rotate(Vec3(sx * s.x, sy * s.y, sz * s.z))
                            val viewPt = HudLayout.applyMatrix(matrix, hudPt)
                            val px = ((viewPt.x / safeAspect) + 1f) * 0.5f * viewWidth
                            val py = (1f - viewPt.y) * 0.5f * viewHeight
                            if (px < minPx) minPx = px
                            if (px > maxPx) maxPx = px
                            if (py < minPy) minPy = py
                            if (py > maxPy) maxPy = py
                        }
                    }
                }

                if (!minPx.isFinite() || !maxPx.isFinite() || !minPy.isFinite() || !maxPy.isFinite()) continue
                if (maxPx < 0f || minPx > viewWidth.toFloat() || maxPy < 0f || minPy > viewHeight.toFloat()) continue

                val target = out ?: ArrayList<ProjectedWorldLabel>(4).also { out = it }
                target += ProjectedWorldLabel(
                    localId = liveObj.localId,
                    kind = ProjectedWorldLabelKind.HOVER_TEXT,
                    text = sanitizedText,
                    secondaryText = null,
                    textColorArgb = liveObj.textColor,
                    screenX = ((minPx + maxPx) * 0.5f).coerceIn(0f, viewWidth.toFloat()),
                    screenY = minPy.coerceIn(0f, viewHeight.toFloat()),
                    distanceMeters = 0f,
                )
            }
        }
        return out ?: emptyList()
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
        if (!canShowHudProvider() || visibleIds.isEmpty()) return false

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
        val liveRoot = scene.get(snap.rootObj.localId) ?: snap.rootObj
        if (!canTouchHudRoot(snap.rootObj.localId, liveRoot)) return false
        val effectiveAction = resolveEffectiveHudClickAction(
            obj = liveObj,
            scene = scene,
            fallbackRoot = liveRoot,
        )
        val disposition = classifyHudClickAction(effectiveAction)
        val safeAspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val transform = transformFor(snap.rootObj.localId)
        val position = HudLayout.touchPosition(
            point = point,
            touchX = centerX,
            touchY = centerY,
            viewportWidth = viewWidth.coerceAtLeast(1).toFloat(),
            viewportHeight = viewHeight.coerceAtLeast(1).toFloat(),
            userScale = transform.scaleFactor,
            offsetH = transform.offsetX,
            offsetV = transform.offsetY,
            paddingH = transform.paddingH,
            paddingTop = transform.paddingTop,
            paddingBottom = transform.paddingBottom,
        )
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
                if (tryDispatchHudMediaPick(
                        obj = liveObj,
                        faceIndex = hit.faceIndex,
                        position = position,
                        localPos = hit.position,
                        uv = hit.uv,
                        st = hit.st,
                        normal = hit.normal,
                        binormal = hit.binormal,
                    )
                ) {
                    return true
                }
                clearObjectMediaFocus()
                when (disposition) {
                    HudClickActionDisposition.CONSUME_NO_OP,
                    HudClickActionDisposition.PASS_THROUGH,
                    -> return false

                    HudClickActionDisposition.ROUTE_CALLBACK -> {
                        return tryDispatchHudClickAction(
                            obj = liveObj,
                            clickAction = effectiveAction,
                            faceIndex = hit.faceIndex,
                            position = position,
                            localPos = hit.position,
                            uv = hit.uv,
                            st = hit.st,
                            normal = hit.normal,
                            binormal = hit.binormal,
                        )
                    }

                    HudClickActionDisposition.TOUCH -> Unit
                }
                return try {
                    touchObject(hit.localId, hit.faceIndex, position, hit.uv, hit.st, hit.normal, hit.binormal)
                    true
                } catch (_: IllegalStateException) {
                    false
                }
            }
        }

        val defaultSt = Vec3(0.5f, 0.5f, 0f)
        val onMediaPick = onHudMediaPickProvider()
        if (onMediaPick != null && mediaEnabledProvider()) {
            val fallbackMediaFace = resolveFirstClickMediaFaceForFallback(liveObj)
            if (fallbackMediaFace != null) {
                val mediaUv = HudLayout.stCoords(0.5f, 0.5f, liveObj.textures?.face(fallbackMediaFace.faceIndex))
                onMediaPick(
                    buildHudMediaPickHit(
                        obj = liveObj,
                        faceIndex = fallbackMediaFace.faceIndex,
                        position = position,
                        uv = mediaUv,
                        st = defaultSt,
                    ),
                )
                return true
            }
            val fallbackFocusFace = resolveFocusMediaFaceForFallback(liveObj)
            val fullId = liveObj.fullId
            if (fallbackFocusFace != null && fullId != null) {
                focusObjectMedia(fullId, fallbackFocusFace.faceIndex)
                return true
            }
        }
        clearObjectMediaFocus()
        val defaultUv = HudLayout.stCoords(0.5f, 0.5f, liveObj.textures?.face(0))
        when (disposition) {
            HudClickActionDisposition.CONSUME_NO_OP,
            HudClickActionDisposition.PASS_THROUGH,
            -> return false

            HudClickActionDisposition.ROUTE_CALLBACK -> {
                return tryDispatchHudClickAction(
                    obj = liveObj,
                    clickAction = effectiveAction,
                    faceIndex = 0,
                    position = position,
                    localPos = Vec3.ZERO,
                    uv = defaultUv,
                    st = defaultSt,
                    normal = Vec3.ZERO,
                    binormal = Vec3.ZERO,
                )
            }

            HudClickActionDisposition.TOUCH -> Unit
        }
        return try {
            touchObject(localId, 0, position, defaultUv, defaultSt, Vec3.ZERO, Vec3.ZERO)
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun tryDispatchHudClickAction(
        obj: SimObject,
        clickAction: Int,
        faceIndex: Int,
        position: Vec3,
        localPos: Vec3,
        uv: Vec3,
        st: Vec3,
        normal: Vec3,
        binormal: Vec3,
    ): Boolean {
        val onClickAction = onHudClickActionProvider() ?: return false
        onClickAction(
            buildHudMediaPickHit(
                obj = obj,
                faceIndex = faceIndex,
                position = position,
                localPos = localPos,
                uv = uv,
                st = st,
                normal = normal,
                binormal = binormal,
            ),
            clickAction,
        )
        return true
    }

    private fun tryDispatchHudMediaPick(
        obj: SimObject,
        faceIndex: Int,
        position: Vec3,
        localPos: Vec3,
        uv: Vec3,
        st: Vec3,
        normal: Vec3,
        binormal: Vec3,
    ): Boolean {
        val onMediaPick = onHudMediaPickProvider()
        if (onMediaPick == null) {
            clearObjectMediaFocus()
            return false
        }
        val mediaEnabled = mediaEnabledProvider()
        val mediaImpl = obj.fullId?.let { mediaImplProvider(it, faceIndex) }
        return when (
            val decision = SharedMediaLogic.evaluateMediaTap(
                obj = obj,
                pickedFaceIndex = faceIndex,
                mediaImpl = mediaImpl,
                mediaEnabled = mediaEnabled,
            )
        ) {
            is SharedMediaLogic.SharedMediaTapDecision.OpenSheet -> {
                onMediaPick(
                    buildHudMediaPickHit(
                        obj = obj,
                        faceIndex = decision.face.faceIndex,
                        position = position,
                        localPos = localPos,
                        uv = uv,
                        st = st,
                        normal = normal,
                        binormal = binormal,
                    ),
                )
                true
            }

            is SharedMediaLogic.SharedMediaTapDecision.FocusFace -> {
                val fullId = obj.fullId ?: return false
                focusObjectMedia(fullId, decision.faceIndex)
                true
            }

            SharedMediaLogic.SharedMediaTapDecision.Fallthrough -> {
                clearObjectMediaFocus()
                false
            }
        }
    }

    private fun resolveFirstClickMediaFaceForFallback(obj: SimObject): SharedMediaLogic.ResolvedMediaFace? {
        val mediaEnabled = mediaEnabledProvider()
        if (!mediaEnabled) return null
        val face0Impl = obj.fullId?.let { mediaImplProvider(it, 0) }
        SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(
            obj = obj,
            pickedFaceIndex = 0,
            mediaImpl = face0Impl,
            settingAllows = mediaEnabled,
        )?.let { return it }
        return SharedMediaLogic.listMediaFaces(obj).firstNotNullOfOrNull { (faceIdx, _) ->
            val mediaImpl = obj.fullId?.let { mediaImplProvider(it, faceIdx) }
            SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(
                obj = obj,
                pickedFaceIndex = faceIdx,
                mediaImpl = mediaImpl,
                settingAllows = mediaEnabled,
            )
        }
    }

    private fun resolveFocusMediaFaceForFallback(obj: SimObject): SharedMediaLogic.ResolvedMediaFace? {
        val mediaEnabled = mediaEnabledProvider()
        if (!mediaEnabled) return null
        val face0Impl = obj.fullId?.let { mediaImplProvider(it, 0) }
        SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(
            obj = obj,
            pickedFaceIndex = 0,
            mediaImpl = face0Impl,
            settingAllows = mediaEnabled,
        )?.let { return it }
        return SharedMediaLogic.listMediaFaces(obj).firstNotNullOfOrNull { (faceIdx, _) ->
            val mediaImpl = obj.fullId?.let { mediaImplProvider(it, faceIdx) }
            SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(
                obj = obj,
                pickedFaceIndex = faceIdx,
                mediaImpl = mediaImpl,
                settingAllows = mediaEnabled,
            )
        }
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
        if (o.isAvatar) return null
        if (PCode.isFoliage(o.pcode)) return FoliageMeshGenerator.build(o, detailTier = 2)
        if (o.pcode != PCode.PRIM) return null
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
        return PlanarUvProjector.applyIfNeeded(
            PrimVolume.build(o.params).faces,
            o.scale,
            o.textures,
        )
    }

    /** Fingerprint of a HUD linkset including attachment point and each member's backend geometry signature and transform. */
    fun fingerprint(rootObj: SimObject, ms: List<SimObject>): Int {
        var h = rootObj.localId.hashCode()
        h = h * 31 + rootObj.attachmentPoint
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

internal fun buildHudMediaPickHit(
    obj: SimObject,
    faceIndex: Int,
    position: Vec3,
    localPos: Vec3 = Vec3.ZERO,
    uv: Vec3 = Vec3(0.5f, 0.5f, 0f),
    st: Vec3 = Vec3(0.5f, 0.5f, 0f),
    normal: Vec3 = Vec3.ZERO,
    binormal: Vec3 = Vec3.ZERO,
): PickHit = PickHit(
    obj = obj,
    distance = 0f,
    worldPoint = position,
    localPoint = localPos,
    faceIndex = faceIndex,
    uv = uv,
    isAvatar = false,
    fullId = obj.fullId,
    st = st,
    normal = normal,
    binormal = binormal,
)
