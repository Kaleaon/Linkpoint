package app.linkpoint.viewer.world

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureAnimParams
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.View
import com.google.android.filament.Viewport
import java.util.UUID

/** A worn HUD the user can display: one entry of Lumiya's selectHUDtoDisplay list. */
data class HudOption(
    val localId: Long,
    val pointId: Int,
    /** The object's name when the session knows it, else a point-based label. */
    val label: String,
    val pointName: String,
    val attachItemId: UUID? = null,
    val fullId: UUID? = null,
    /** Optional linkset width in SL HUD meters (1.0 m = full viewport height at 100% scale). */
    val widthMeters: Float? = null,
    /** Optional linkset height in SL HUD meters (1.0 m = full viewport height at 100% scale). */
    val heightMeters: Float? = null,
)

/**
 * The HUD presentation, Lumiya's DrawableHUD + WorldViewRenderer HUD pass
 * modernized to Filament: the displayed HUD's linkset is built into its OWN
 * Scene and drawn through its own View AFTER the world view in the same
 * frame. The view is TRANSLUCENT, so it composites over the world without
 * clearing colour — the modern equivalent of Lumiya's depth-only clear —
 * and its camera is the orthographic projection Lumiya used
 * (x ∈ [-aspect, aspect], y ∈ [-1, 1]). Member entities hang under one root
 * entity whose transform is [HudLayout.fitMatrix]: the SL→screen axis map,
 * the y/z-only fit scale and the centre translation, so what is on screen
 * is exactly Lumiya's layout. Faces route through the unlit material path,
 * as Lumiya draws HUD prims with its flat prim program.
 *
 * NOT YET RUN ON A DEVICE — like the rest of `world/`, this is
 * compile-verified only (see the repo AGENTS.md rule).
 */
class HudRenderer(
    private val engine: Engine,
    private val session: ViewerSession,
    meshes: MeshFetcher,
    sculpts: SculptFetcher,
    private val host: WorldRenderer,
    private val mediaEnabledProvider: () -> Boolean = { host.sharedMediaEnabled },
    private val translucentBlendSupported: Boolean = true,
) {
    private class HudSlot(
        val hudId: Long,
        val rootEntity: Int,
        val members: HashMap<Long, WorldRenderer.Drawn> = HashMap(),
        val texAnimMemberIds: ArrayList<Long> = ArrayList(),
        var placements: List<HudPrimPlacement> = emptyList(),
        var extents: HudExtents? = null,
        var fingerprint: Int = 0,
        var incomplete: Boolean = false,
        var hasPendingTextures: Boolean = false,
        var motionDirty: Boolean = false,
        val layoutState: HudSlotLayoutState = HudSlotLayoutState(),
    )

    private val passCoordinator = SharedHudPassCoordinator(
        session = session,
        meshes = meshes,
        sculpts = sculpts,
        lodFactorProvider = { host.lodFactor },
        geometrySignature = { host.signature(it) },
        onHudMediaPickProvider = { host.onHudMediaPick },
        onHudClickActionProvider = { host.onHudClickAction },
        mediaEnabledProvider = mediaEnabledProvider,
    )
    private val syncGate = HudSyncGate()
    private val hudScene: Scene = engine.createScene()
    private val hudView: View = engine.createView()
    private val hudCameraEntity = EntityManager.get().create()
    private val hudCamera: Camera = engine.createCamera(hudCameraEntity)
    private val slots = LinkedHashMap<Long, HudSlot>()
    private val texAnimUvScratch = FloatArray(TextureAnimParams.UV_SCRATCH_SIZE)
    private var aspect = 1f

    val hasPendingHudAssets: Boolean get() = syncGate.hasPendingHudAssets

    @Volatile private var destroyed = false

    private val tm get() = engine.transformManager
    private val batchScope get() = host.batchScope
    private val hudAddBatch = EntityBatchBuffer()

    init {
        hudView.scene = hudScene
        hudView.camera = hudCamera
        hudView.isPostProcessingEnabled = false // HUD faces bind uOutputLinear = 0.0 for direct sRGB output without FXAA blur
        hudView.isScreenSpaceRefractionEnabled = false
        // TRANSLUCENT composites over the world pass via Filament's final blit,
        // whose blitLow program aborts on software OpenGL ES renderers (Publish
        // #646). There the HUD view stays OPAQUE and draws directly into the
        // swapchain: clear options apply once per frame, so the world pass
        // already drawn this frame is not cleared away.
        hudView.blendMode = if (translucentBlendSupported) {
            View.BlendMode.TRANSLUCENT
        } else {
            View.BlendMode.OPAQUE
        }
        hudCamera.lookAt(0.0, 0.0, 2.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    }

    fun setViewport(width: Int, height: Int) {
        if (destroyed) return
        hudView.viewport = Viewport(0, 0, width, height)
        aspect = (width.toFloat() / height.coerceAtLeast(1)).coerceAtLeast(0.1f)
        hudCamera.setProjection(Camera.Projection.ORTHO, -aspect.toDouble(), aspect.toDouble(), -1.0, 1.0, 0.1, 10.0)
    }

    /** Record all live [GpuFace] buffers currently referenced by displayed HUD prims. */
    fun collectActiveFaces(out: MutableSet<GpuFace>) {
        if (destroyed) return
        for (slot in slots.values) {
            for (d in slot.members.values) {
                out.addAll(d.faces)
            }
        }
    }

    /** Record all texture UUIDs currently bound to displayed HUD prim faces. */
    fun collectActiveTextures(out: MutableSet<java.util.UUID>) {
        if (destroyed) return
        for (slot in slots.values) {
            for (d in slot.members.values) {
                for (id in d.applied) if (id != null) out += id
                for (id in d.appliedNormal) if (id != null) out += id
                for (id in d.appliedMr) if (id != null) out += id
                for (id in d.appliedEmissive) if (id != null) out += id
            }
        }
    }

    /** Record all live [MaterialInstance] native handles held by displayed HUD prims. */
    fun collectActiveMaterialInstances(out: MutableSet<Long>, rm: RenderableManager) {
        if (destroyed) return
        for (slot in slots.values) {
            for (d in slot.members.values) {
                val ri = rm.getInstance(d.entity)
                if (ri == 0) continue
                val primCount = rm.getPrimitiveCount(ri)
                for (i in 0 until primCount) {
                    val handle = safeMaterialNativeObject(rm.getMaterialInstanceAt(ri, i))
                    if (handle != 0L) out.add(handle)
                }
            }
        }
    }

    /** Reconcile all visible HUD linksets with the session state. Called every frame from the render thread. */
    fun sync(
        structuralVersion: Long,
        motionBatch: SceneStore.MotionDirtyBatch,
        mediaFrameCreated: Boolean,
        allowStreamPoll: Boolean,
    ) {
        if (destroyed) return
        val visibleIds = host.effectiveVisibleHudIds
        val hudStateRevision = host.hudStateRevision
        if (visibleIds.isEmpty()) {
            if (slots.isNotEmpty()) clearAllSlots()
            syncGate.recordIdleEmpty(structuralVersion, hudStateRevision, aspect)
            return
        }

        val motionOverflow = motionBatch.overflowed
        var anyMotionHit = false
        if (!motionOverflow && motionBatch.localIds.isNotEmpty() && slots.isNotEmpty()) {
            val dirtyIds = motionBatch.localIds
            for (i in dirtyIds.indices) {
                val dirtyId = dirtyIds[i]
                for (slot in slots.values) {
                    if (!slot.motionDirty && (slot.hudId == dirtyId || slot.members.containsKey(dirtyId))) {
                        slot.motionDirty = true
                        anyMotionHit = true
                    }
                }
            }
        }

        val visibleIdsChanged = visibleIds != syncGate.lastVisibleIds
        val shouldSync = syncGate.shouldRunSync(
            structuralVersion = structuralVersion,
            hudStateRevision = hudStateRevision,
            aspect = aspect,
            mediaFrameCreated = mediaFrameCreated,
            allowStreamPoll = allowStreamPoll,
            motionOverflow = motionOverflow,
            anyMotionHit = anyMotionHit,
        )
        if (!shouldSync && !visibleIdsChanged) {
            return
        }

        var snapshotsDirty = visibleIdsChanged
        if (syncGate.hudStateChanged || syncGate.structuralChanged || visibleIdsChanged) {
            val visibleSet = visibleIds.toHashSet()
            val iter = slots.entries.iterator()
            while (iter.hasNext()) {
                val (id, slot) = iter.next()
                if (id !in visibleSet || session.scene.get(id) == null) {
                    destroySlot(slot)
                    iter.remove()
                    snapshotsDirty = true
                }
            }
        }

        var anyPendingHudAssets = false
        batchScope.withLocalTransformTransaction {
            for ((orderIndex, id) in visibleIds.withIndex()) {
                val rootObj = session.scene.get(id) ?: continue
                val existing = slots[id]
                val slotExisted = existing != null
                val slot = existing ?: run {
                    val entity = EntityManager.get().create()
                    tm.create(entity)
                    hudScene.addEntity(entity)
                    snapshotsDirty = true
                    HudSlot(id, entity).also { slots[id] = it }
                }
                val slotMotionDirty = slot.motionDirty
                slot.motionDirty = false

                var slotRebuilt = false
                if (syncGate.shouldInspectSlotStructure(
                        slotExisted = slotExisted,
                        slotIncomplete = slot.incomplete,
                        slotHasExtents = slot.extents != null,
                        slotMotionDirty = slotMotionDirty,
                    )
                ) {
                    val ms = session.scene.members(rootObj)
                    val fp = passCoordinator.fingerprint(rootObj, ms)
                    if (fp != slot.fingerprint || slot.incomplete || slot.extents == null) {
                        rebuildSlot(slot, rootObj, ms, fp)
                        slotRebuilt = true
                        snapshotsDirty = true
                    }
                }

                val ext = slot.extents ?: continue
                val updatedMatrix = slot.layoutState.updateIfNeeded(
                    extents = ext,
                    transform = host.hudTransformFor(id),
                    attachmentPoint = rootObj.attachmentPoint,
                    aspect = aspect,
                    orderIndex = orderIndex,
                    maxDepth = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
                )
                if (updatedMatrix != null) {
                    tm.setTransform(tm.getInstance(slot.rootEntity), updatedMatrix)
                }

                if (syncGate.shouldRefreshSlotTextures(slotRebuilt, slot.hasPendingTextures)) {
                    var slotPendingTextures = false
                    for ((localId, d) in slot.members) {
                        val memberObj = session.scene.get(localId) ?: continue
                        host.refreshTextures(d, memberObj, hud = true)
                        if (!slotPendingTextures && HudSyncGate.hasPendingTextures(
                                desiredBase = d.desiredBase,
                                desiredNormal = d.desiredNormal,
                                desiredMr = d.desiredMr,
                                desiredEmissive = d.desiredEmissive,
                                appliedPreview = d.appliedPreview,
                                appliedPbrPreview = d.appliedPbrPreview,
                                materialIds = memberObj.materialIds,
                                isMaterialPresent = host::isMaterialResolved,
                                faceAppearances = d.apps,
                                isLegacyMaterialPending = host::isLegacyMaterialPending,
                            )
                        ) {
                            slotPendingTextures = true
                        }
                    }
                    slot.hasPendingTextures = slotPendingTextures
                }

                if (slot.incomplete || slot.hasPendingTextures) {
                    anyPendingHudAssets = true
                }
            }
        }

        if (snapshotsDirty) {
            passCoordinator.publishSnapshots(visibleIds) { id ->
                slots[id]?.let { it.placements to it.extents }
            }
            host.notifyHudVirtualNodesChanged()
        }

        syncGate.finishSync(
            structuralVersion = structuralVersion,
            hudStateRevision = hudStateRevision,
            aspect = aspect,
            visibleIds = visibleIds,
            anyPendingHudAssets = anyPendingHudAssets,
        )
    }

    /** Clear cached applied-texture slots referencing [textureId] so HUD prims re-fetch evicted textures. */
    fun invalidateAppliedTexture(textureId: java.util.UUID) {
        var cleared = false
        for (slot in slots.values) {
            for (d in slot.members.values) {
                for (i in d.applied.indices) {
                    if (d.applied[i] == textureId) {
                        d.applied[i] = null
                        cleared = true
                    }
                    if (d.appliedNormal[i] == textureId) {
                        d.appliedNormal[i] = null
                        cleared = true
                    }
                    if (d.appliedMr[i] == textureId) {
                        d.appliedMr[i] = null
                        cleared = true
                    }
                    if (d.appliedEmissive[i] == textureId) {
                        d.appliedEmissive[i] = null
                        cleared = true
                    }
                }
            }
        }
        if (cleared) {
            syncGate.markTexturesDirty()
        }
    }

    /** Step live `llSetTextureAnim` UV transforms on animated HUD prim faces. */
    fun stepTextureAnims(elapsedSeconds: Float, rm: RenderableManager) {
        if (destroyed || slots.isEmpty() || !session.rlva.canShowHud()) return
        for (slot in slots.values) {
            val animIds = slot.texAnimMemberIds
            if (animIds.isEmpty()) continue
            val _ = FilamentTextureAnimStepper.step(
                texAnimDrawnIds = animIds,
                drawn = slot.members,
                scene = session.scene,
                elapsedSeconds = elapsedSeconds,
                frustumCuller = null,
                uvScratch = texAnimUvScratch,
                defaultAppearance = DEFAULT_APPEARANCE,
                faceCountOf = { it.faces.size },
                faceIndexOf = { d, faceSlot -> d.faces[faceSlot].faceIndex },
                appearanceOf = { d, faceSlot -> d.apps.getOrNull(faceSlot) },
                worldCenterPosOf = { it.worldCenterPos },
                worldHalfExtentsOf = { it.worldHalfExtents },
                ensureAppliedUvCacheOf = { it.ensureAppliedTexAnimUv() },
                applyFaceUv = { d, faceSlot, repeatU, repeatV, offsetU, offsetV, rotation ->
                    val inst = rm.getInstance(d.entity)
                    if (inst == 0) {
                        false
                    } else {
                        val mi = rm.getMaterialInstanceAt(inst, faceSlot)
                        runCatching {
                            mi.setParameter("uUvXform", repeatU, repeatV, offsetU, offsetV)
                            mi.setParameter("uRotation", rotation)
                        }.isSuccess
                    }
                },
            )
        }
    }

    /** Draw all visible HUDs over the world, inside the host's beginFrame/endFrame. */
    fun render(renderer: Renderer) {
        if (destroyed || slots.isEmpty() || !session.rlva.canShowHud()) return
        if (slots.values.none { it.members.isNotEmpty() }) return
        renderer.render(hudView)
    }

    /**
     * Hit-test all visible HUDs from front-most to back-most at pixel ([x], [y]), returning
     * the first [HudPickHit] with [AttachmentPoint]-anchored ray picking and
     * `viewportHeight`-normalized [HudLayout.touchPosition].
     */
    fun pickAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int): HudPickHit? {
        if (destroyed) return null
        return passCoordinator.pickAt(host.effectiveVisibleHudIds, host::hudTransformFor, x, y, viewWidth, viewHeight)
    }

    /** Hit-test a single visible HUD [hudRootId] at pixel ([x], [y]) for sustained drag-grab updates. */
    fun pickHud(hudRootId: Long, x: Float, y: Float, viewWidth: Int, viewHeight: Int): HudPickHit? {
        if (destroyed) return null
        return passCoordinator.pickHud(hudRootId, host.hudTransformFor(hudRootId), x, y, viewWidth, viewHeight)
    }

    /**
     * A tap on any visible HUD: pick the front-most face under it (HUD-local ray pick,
     * [HudLayout.pick]) and send the grab/degrab pair with SurfaceInfo.
     */
    fun onTap(x: Float, y: Float, viewWidth: Int, viewHeight: Int): app.linkpoint.viewer.world.shared.HudTapOutcome {
        if (destroyed) return app.linkpoint.viewer.world.shared.HudTapOutcome.MISS
        return passCoordinator.onTap(host.effectiveVisibleHudIds, host::hudTransformFor, x, y, viewWidth, viewHeight)
    }

    /**
     * Project all visible worn HUD linkset prim bounds into 2D screen [VirtualWorldNode]s for
     * TalkBack / Switch Access exploration, labeled from `SimObject` name, hoverText, and link number.
     */
    fun virtualNodes(viewWidth: Int, viewHeight: Int): List<VirtualWorldNode> {
        if (destroyed) return emptyList()
        return passCoordinator.virtualNodes(host.effectiveVisibleHudIds, host::hudTransformFor, viewWidth, viewHeight)
    }

    /** Project visible worn HUD prim `llSetText` hovertext into 2D screen-space labels. */
    fun projectedHoverLabels(viewWidth: Int, viewHeight: Int): List<ProjectedWorldLabel> {
        if (destroyed) return emptyList()
        return passCoordinator.projectedHoverLabels(host.effectiveVisibleHudIds, host::hudTransformFor, viewWidth, viewHeight)
    }

    /**
     * Trigger a HUD touch on [localId] from an accessibility `ACTION_CLICK`, preferring exact
     * ray-picked face/UV/ST coordinates at `(centerX, centerY)` and falling back to center UV
     * if mesh geometry is still streaming or hollow at center.
     */
    fun activateVirtualPrim(localId: Long, centerX: Float, centerY: Float, viewWidth: Int, viewHeight: Int): Boolean {
        if (destroyed) return false
        return passCoordinator.activateVirtualPrim(
            visibleIds = host.effectiveVisibleHudIds,
            transformFor = host::hudTransformFor,
            localId = localId,
            centerX = centerX,
            centerY = centerY,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
        )
    }

    fun destroy() {
        if (destroyed) return
        clearAllSlots()
        destroyed = true
        engine.destroyView(hudView)
        engine.destroyScene(hudScene)
        engine.destroyCameraComponent(hudCameraEntity)
        EntityManager.get().destroy(hudCameraEntity)
    }

    // ---- internals -------------------------------------------------------------------------

    private fun rebuildSlot(slot: HudSlot, rootObj: SimObject, ms: List<SimObject>, fp: Int) {
        clearSlotMembers(slot)
        slot.placements = ms.mapNotNull { o ->
            session.scene.relativeTransform(o, rootObj)?.let { (p, r) -> HudPrimPlacement(o, p, r) }
        }
        slot.extents = HudLayout.extents(slot.placements)
        slot.incomplete = false
        hudAddBatch.clear()
        try {
            batchScope.withLocalTransformTransaction {
                for (p in slot.placements) {
                    val faces = host.facesFor(p.obj, 0f) // distance 0: the closest (highest) mesh LOD
                    if (faces == null) {
                        if (!passCoordinator.isPermanentAssetFailure(p.obj)) slot.incomplete = true
                        continue
                    }
                    val d = host.buildDrawn(
                        p.obj,
                        host.signature(p.obj),
                        faces,
                        hudScene,
                        hud = true,
                        pendingSceneAdditions = hudAddBatch,
                    ) ?: continue
                    slot.members[p.obj.localId] = d
                    if (p.obj.textureAnim?.isEnabled == true) {
                        slot.texAnimMemberIds.add(p.obj.localId)
                    }
                    val m = Geometry.transform(
                        p.position.x, p.position.y, p.position.z,
                        p.rotation.x, p.rotation.y, p.rotation.z, p.rotation.w,
                        kotlin.math.abs(p.obj.scale.x), kotlin.math.abs(p.obj.scale.y), kotlin.math.abs(p.obj.scale.z),
                    )
                    val inst = tm.getInstance(d.entity)
                    tm.setTransform(inst, m)
                    tm.setParent(inst, tm.getInstance(slot.rootEntity))
                }
            }
        } finally {
            hudAddBatch.flush { entities -> hudScene.addEntities(entities) }
        }
        slot.fingerprint = fp
    }

    private fun clearSlotMembers(slot: HudSlot) {
        for (d in slot.members.values) host.destroyDrawn(d)
        slot.members.clear()
        slot.texAnimMemberIds.clear()
        slot.placements = emptyList()
        slot.extents = null
        slot.incomplete = false
        slot.hasPendingTextures = false
        slot.motionDirty = false
        slot.layoutState.invalidate()
    }

    private fun destroySlot(slot: HudSlot) {
        clearSlotMembers(slot)
        hudScene.remove(slot.rootEntity)
        engine.destroyEntity(slot.rootEntity)
        EntityManager.get().destroy(slot.rootEntity)
    }

    internal fun clearAllSlots() {
        val hadSlots = slots.isNotEmpty()
        for (slot in slots.values) destroySlot(slot)
        slots.clear()
        passCoordinator.clearSnapshots()
        if (hadSlots) host.notifyHudVirtualNodesChanged()
    }

    private companion object {
        val DEFAULT_APPEARANCE = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
    }
}
