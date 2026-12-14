package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Shared, backend-agnostic avatar and Animesh skeletal pose coordinator used identically by both
 * Linkpoint's Filament renderer (`AvatarRenderer`) and OpenGL ES renderer (`GlesWorldRenderer`).
 *
 * Owns `.anim` keyframe blending, `VisualParams` shape morphing, `alt_inverse_bind_matrix` joint
 * position overrides, BoM classic-slot visibility, Avatar Complexity (ARC) JellyDoll evaluation,
 * Animesh stepping, bone palette flattening, and rigid/rigged attachment world transforms.
 */
class SharedAvatarPoseCoordinator(
    private val animFetcher: AnimFetcher? = null,
) {
    class AvatarState(
        val localId: Long,
        var fullId: UUID?,
        var lastPos: Vec3,
        var speedMps: Float = 0f,
        var phaseSeconds: Float = 0f,
        var motion: AvatarMotionPose = AvatarMotionPose.STAND,
        var pose: AvatarPose,
        var hiddenClassicSlots: Set<Int> = emptySet(),
        var poseRevision: Long = 0L,
        var lastSkinNanos: Long = 0L,
        val animPlayer: AnimationPlayer = AnimationPlayer(),
        var cachedVisualParams: ByteArray? = null,
        var cachedParamsHash: Int = 0,
        var cachedHoverZ: Float = 0f,
        var cachedScaleZ: Float = 0f,
        var shapeMorph: AvatarShapeMorph = AvatarShapeMorph.IDENTITY,
        var complexity: AvatarComplexityReport? = null,
        var jellyDolled: Boolean = false,
        var jointPosOverrides: Map<String, Vec3> = emptyMap(),
        var indexedJointPosOverrides: IndexedJointPosOverrides = IndexedJointPosOverrides.fromMap(jointPosOverrides),
        val poseWorkspace: AvatarPoseWorkspace = AvatarPoseWorkspace(),
        var overridesDirty: Boolean = false,
        var cachedBomStructuralVersion: Long = Long.MIN_VALUE,
        var cachedArcStructuralVersion: Long = Long.MIN_VALUE,
        var cachedComplexitySettingsVersion: Long = Long.MIN_VALUE,
        var cachedMaterialVersion: Long = Long.MIN_VALUE,
        var cachedReadyAttachmentsVersion: Long = Long.MIN_VALUE,
        var cachedIsSelf: Boolean = false,
        var lastCollisionPlane: Vec4? = null,
    )

    class AnimeshState(
        val localId: Long,
        var phaseSeconds: Float = 0f,
        var pose: AvatarPose,
        var poseRevision: Long = 0L,
        var lastSkinNanos: Long = 0L,
        var jointPosOverrides: Map<String, Vec3> = emptyMap(),
        var indexedJointPosOverrides: IndexedJointPosOverrides = IndexedJointPosOverrides.fromMap(jointPosOverrides),
        val poseWorkspace: AvatarPoseWorkspace = AvatarPoseWorkspace(),
        var overridesDirty: Boolean = false,
    )

    private val states = HashMap<Long, AvatarState>()
    private val animeshStates = HashMap<Long, AnimeshState>()
    private val avatarJointOverrides = HashMap<Long, Map<String, Vec3>>()
    private val animeshJointOverrides = HashMap<Long, Map<String, Vec3>>()
    private val seen = HashSet<Long>()
    private val seenAnimesh = HashSet<Long>()

    private val complexitySettingsCounter = AtomicLong(0L)
    val complexitySettingsVersion: Long get() = complexitySettingsCounter.get()

    private val pendingSkeletonReset = AtomicBoolean(false)

    @Volatile private var pendingResetAvatarId: UUID? = null

    @Volatile var maxAvatarComplexity: Int = AvatarComplexity.DEFAULT_MAX_COMPLEXITY
        set(value) {
            if (field != value) {
                field = value
                complexitySettingsCounter.incrementAndGet()
            }
        }

    @Volatile var avatarOverrides: Map<UUID, AvatarRenderOverride> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                complexitySettingsCounter.incrementAndGet()
            }
        }

    /** Live local-avatar bone rotation overrides from the Avatar Poser Studio. */
    @Volatile var selfPoserOverrides: Map<String, Quat> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                for (st in states.values) {
                    st.overridesDirty = true
                }
            }
        }

    /**
     * Synchronize `alt_inverse_bind_matrix` joint position overrides aggregated from currently
     * loaded rigged attachments and Animesh objects. Marks affected states dirty so the next
     * pose step updates affected skeletons immediately.
     */
    fun updateJointOverrides(
        avatarSkins: Map<Long, List<LlMesh.MeshSkin>>,
        animeshSkins: Map<Long, LlMesh.MeshSkin>,
    ) {
        val nextAvatar = HashMap<Long, Map<String, Vec3>>(avatarSkins.size)
        for ((avatarId, skins) in avatarSkins) {
            val overrides = AvatarRig.extractJointPositionOverrides(skins)
            if (overrides.isNotEmpty()) nextAvatar[avatarId] = overrides
        }
        avatarJointOverrides.clear()
        avatarJointOverrides.putAll(nextAvatar)
        for ((avatarId, st) in states) {
            val overrides = avatarJointOverrides[avatarId].orEmpty()
            if (st.jointPosOverrides != overrides) {
                st.jointPosOverrides = overrides
                st.indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrides)
                st.overridesDirty = true
            }
        }

        val nextAnimesh = HashMap<Long, Map<String, Vec3>>(animeshSkins.size)
        for ((objId, skin) in animeshSkins) {
            val overrides = AvatarRig.extractJointPositionOverrides(skin)
            if (overrides.isNotEmpty()) nextAnimesh[objId] = overrides
        }
        animeshJointOverrides.clear()
        animeshJointOverrides.putAll(nextAnimesh)
        for ((objId, st) in animeshStates) {
            val overrides = animeshJointOverrides[objId].orEmpty()
            if (st.jointPosOverrides != overrides) {
                st.jointPosOverrides = overrides
                st.indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrides)
                st.overridesDirty = true
            }
        }
    }

    /**
     * Request a thread-safe skeleton reset and undeform for [ownAvatarId] (or the local self avatar
     * if null). Immediately clears [selfPoserOverrides] and schedules the render-thread reset on
     * the next [updatePoses] pass with zero per-frame matrix allocations.
     */
    fun requestSelfSkeletonReset(ownAvatarId: UUID? = null) {
        selfPoserOverrides = emptyMap()
        pendingResetAvatarId = ownAvatarId
        pendingSkeletonReset.set(true)
    }

    /**
     * Immediately clear local animation tracks, poser overrides, and deformed joint position
     * overrides for [ownAvatarId] (or self/all avatars when null), restoring rest bind transforms
     * in-place inside each entity's [AvatarPoseWorkspace].
     */
    fun resetSkeletonAndUndeform(ownAvatarId: UUID? = null) {
        selfPoserOverrides = emptyMap()
        for ((localId, st) in states) {
            val isTarget = when {
                ownAvatarId != null -> st.fullId == ownAvatarId || st.cachedIsSelf
                else -> st.cachedIsSelf || states.size == 1
            }
            if (!isTarget) continue
            st.animPlayer.clear()
            avatarJointOverrides.remove(localId)
            st.jointPosOverrides = emptyMap()
            st.indexedJointPosOverrides = IndexedJointPosOverrides.EMPTY
            st.motion = AvatarMotionPose.STAND
            st.phaseSeconds = 0f
            st.overridesDirty = true
            val scaleZ = st.cachedScaleZ.takeIf { it.isFinite() && it > 0.2f } ?: AvatarRig.REST_HEIGHT
            st.pose = AvatarRig.resetWorkspaceToBindPose(
                workspace = st.poseWorkspace,
                avatarScaleZ = scaleZ,
                hoverZ = st.cachedHoverZ,
                shapeMorph = st.shapeMorph,
            )
            st.poseRevision++
            st.lastSkinNanos = 0L
        }
    }

    private fun consumePendingSkeletonReset(ownAvatarId: UUID?) {
        if (pendingSkeletonReset.compareAndSet(true, false)) {
            val targetId = pendingResetAvatarId ?: ownAvatarId
            pendingResetAvatarId = null
            resetSkeletonAndUndeform(targetId)
        }
    }

    /** Update skeletal poses, `.anim` clips, shape morphs, ARC JellyDoll state, and BoM visibility from a flat object list. */
    fun updatePoses(
        all: List<SimObject>,
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        ownAvatarId: UUID? = null,
        cameraPos: Vec3? = null,
        readyAttachmentIds: Set<Long>? = null,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = UNVERSIONED,
        materialVersion: Long = UNVERSIONED,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ) {
        consumePendingSkeletonReset(ownAvatarId)
        seen.clear()
        seenAnimesh.clear()
        val bodyAttachments = HashMap<Long, ArrayList<SimObject>>()

        for (o in all) {
            if (o.isAvatar) continue
            val attachRoot = scene.attachmentRoot(o)
            if (attachRoot != null) {
                if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue
                val avatar = scene.get(attachRoot.parentId) ?: continue
                if (!avatar.isAvatar) continue
                bodyAttachments.getOrPut(avatar.localId) { ArrayList() }.add(o)
            } else if (o.isAnimesh && o.sculpt?.kind == SculptKind.MESH) {
                seenAnimesh += o.localId
                processAnimesh(o, dt, nowNanos)
            }
        }

        for (o in all) {
            if (!o.isAvatar) continue
            seen += o.localId
            processAvatar(
                o = o,
                precomputedAttachments = bodyAttachments[o.localId].orEmpty(),
                scene = scene,
                dt = dt,
                nowNanos = nowNanos,
                ownAvatarId = ownAvatarId,
                cameraPos = cameraPos,
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = materialVersion,
                baseColorResolver = baseColorResolver,
            )
        }

        if (states.isNotEmpty()) states.keys.retainAll(seen)
        if (animeshStates.isNotEmpty()) animeshStates.keys.retainAll(seenAnimesh)
        if (avatarJointOverrides.isNotEmpty()) avatarJointOverrides.keys.retainAll(seen)
        if (animeshJointOverrides.isNotEmpty()) animeshJointOverrides.keys.retainAll(seenAnimesh)
    }

    /**
     * Indexed O(avatars + attachments + animesh) pose update using [SceneStore] typed buckets.
     */
    fun updatePoses(
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        ownAvatarId: UUID? = null,
        cameraPos: Vec3? = null,
        readyAttachmentIds: Set<Long>? = null,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = UNVERSIONED,
        materialVersion: Long = UNVERSIONED,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ) {
        consumePendingSkeletonReset(ownAvatarId)
        seen.clear()
        seenAnimesh.clear()

        for (o in scene.animeshObjects()) {
            if (o.sculpt?.kind == SculptKind.MESH) {
                seenAnimesh += o.localId
                processAnimesh(o, dt, nowNanos)
            }
        }

        for (av in scene.avatars()) {
            seen += av.localId
            processAvatar(
                o = av,
                precomputedAttachments = null,
                scene = scene,
                dt = dt,
                nowNanos = nowNanos,
                ownAvatarId = ownAvatarId,
                cameraPos = cameraPos,
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                readyAttachmentsVersion = readyAttachmentsVersion,
                materialVersion = materialVersion,
                baseColorResolver = baseColorResolver,
            )
        }

        if (states.isNotEmpty()) states.keys.retainAll(seen)
        if (animeshStates.isNotEmpty()) animeshStates.keys.retainAll(seenAnimesh)
        if (avatarJointOverrides.isNotEmpty()) avatarJointOverrides.keys.retainAll(seen)
        if (animeshJointOverrides.isNotEmpty()) animeshJointOverrides.keys.retainAll(seenAnimesh)
    }

    private fun processAnimesh(o: SimObject, dt: Float, nowNanos: Long) {
        val st = animeshStates[o.localId]
        val overrides = animeshJointOverrides[o.localId].orEmpty()
        if (st == null) {
            val workspace = AvatarPoseWorkspace()
            val indexedOverrides = IndexedJointPosOverrides.fromMap(overrides)
            val pose = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = o.scale.z.coerceIn(0.5f, 3.0f),
                motion = AvatarMotionPose.STAND,
                indexedJointPosOverrides = indexedOverrides,
            )
            animeshStates[o.localId] = AnimeshState(
                localId = o.localId,
                pose = pose,
                poseRevision = 1L,
                lastSkinNanos = nowNanos,
                jointPosOverrides = overrides,
                indexedJointPosOverrides = indexedOverrides,
                poseWorkspace = workspace,
            )
        } else {
            st.phaseSeconds += dt
            if (st.overridesDirty || nowNanos - st.lastSkinNanos >= IDLE_SKIN_INTERVAL_NS) {
                st.overridesDirty = false
                st.pose = AvatarRig.computePoseInto(
                    workspace = st.poseWorkspace,
                    avatarScaleZ = o.scale.z.coerceIn(0.5f, 3.0f),
                    motion = AvatarMotionPose.STAND,
                    phaseSeconds = st.phaseSeconds,
                    indexedJointPosOverrides = st.indexedJointPosOverrides,
                )
                st.poseRevision++
                st.lastSkinNanos = nowNanos
            }
        }
    }

    private fun processAvatar(
        o: SimObject,
        precomputedAttachments: List<SimObject>?,
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        ownAvatarId: UUID?,
        cameraPos: Vec3?,
        readyAttachmentIds: Set<Long>?,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = UNVERSIONED,
        materialVersion: Long = UNVERSIONED,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ) {
        val wt = scene.interpolatedWorldTransform(o, nowNanos) ?: return
        val pos = wt.first
        val appState = scene.avatarAppearance(o.fullId)
        val isSelf = ownAvatarId != null && o.fullId == ownAvatarId
        val structuralVer = scene.structuralVersion
        val settingsVer = complexitySettingsCounter.get()
        val hasPbr = baseColorResolver != null || pbrResolver != null
        val effectiveReadyVer = if (readyAttachmentIds == null) NO_READY_FILTER_VERSION else readyAttachmentsVersion
        val effectiveMatVer = if (!hasPbr) NO_PBR_VERSION else materialVersion

        val existing = states[o.localId]
        if (existing == null) {
            val attachments = precomputedAttachments ?: scene.bodyAttachmentsOf(o.localId)
            val hidden = AvatarAppearanceResolver.hiddenClassicSlots(
                attachments = attachments,
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                baseColorResolver = baseColorResolver,
                hasPbrOverrides = if (baseColorResolver != null) { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() } else null,
            )
            val override = o.fullId?.let { avatarOverrides[it] } ?: AvatarRenderOverride.AUTO
            val report = AvatarComplexity.evaluate(
                avatar = o,
                bodyAttachments = attachments,
                maxComplexity = maxAvatarComplexity,
                isSelf = isSelf,
                override = override,
            )
            val activeAnimIds = appState?.animations.orEmpty()
            val initialSpeed = if (o.parentId == 0L && o.motionTimestampNanos > 0L) {
                sqrt(o.velocity.x * o.velocity.x + o.velocity.y * o.velocity.y).coerceAtMost(12f)
            } else {
                0f
            }
            val rawMotion = AvatarAnimations.classify(activeAnimIds, initialSpeed)
            val motion = resolveSeatedMotion(o, rawMotion)
            val vpBytes = appState?.visualParams ?: EMPTY_BYTES
            val morph = VisualParams.decode(vpBytes)
            val player = AnimationPlayer()
            val procedural = if (animFetcher != null && activeAnimIds.isNotEmpty()) {
                AvatarRig.proceduralLocalRotations(motion, 0f)
            } else {
                null
            }
            val blended = if (procedural != null) {
                stepAnimations(
                    player,
                    activeAnimIds,
                    0f,
                    baseRotations = procedural,
                )
            } else {
                null
            }
            val overrides = avatarJointOverrides[o.localId].orEmpty()
            val indexedOverrides = IndexedJointPosOverrides.fromMap(overrides)
            val poser = if (isSelf) selfPoserOverrides else emptyMap()
            val hoverZ = appState?.hoverHeight?.z ?: 0f
            val scaleZ = o.scale.z
            val workspace = AvatarPoseWorkspace()
            val pose = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = scaleZ,
                hoverZ = hoverZ,
                motion = motion,
                phaseSeconds = 0f,
                blendedPose = blended,
                shapeMorph = morph,
                poserOverrides = poser,
                collisionPlane = o.collisionPlane,
                avatarWorldPos = pos,
                proceduralRotations = procedural,
                indexedJointPosOverrides = indexedOverrides,
            )
            states[o.localId] = AvatarState(
                localId = o.localId,
                fullId = o.fullId,
                lastPos = pos,
                speedMps = initialSpeed,
                motion = motion,
                pose = pose,
                hiddenClassicSlots = hidden,
                poseRevision = 1L,
                lastSkinNanos = nowNanos,
                animPlayer = player,
                cachedVisualParams = vpBytes,
                cachedParamsHash = vpBytes.contentHashCode(),
                cachedHoverZ = hoverZ,
                cachedScaleZ = scaleZ,
                shapeMorph = morph,
                complexity = report,
                jellyDolled = report.isJellyDoll,
                jointPosOverrides = overrides,
                indexedJointPosOverrides = indexedOverrides,
                poseWorkspace = workspace,
                cachedBomStructuralVersion = structuralVer,
                cachedArcStructuralVersion = structuralVer,
                cachedComplexitySettingsVersion = settingsVer,
                cachedMaterialVersion = effectiveMatVer,
                cachedReadyAttachmentsVersion = effectiveReadyVer,
                cachedIsSelf = isSelf,
                lastCollisionPlane = o.collisionPlane,
            )
        } else {
            val readyDirty = (readyAttachmentIds != null && readyAttachmentsVersion < 0L) ||
                effectiveReadyVer != existing.cachedReadyAttachmentsVersion
            val matDirty = (hasPbr && materialVersion < 0L) ||
                effectiveMatVer != existing.cachedMaterialVersion
            val bomDirty = structuralVer != existing.cachedBomStructuralVersion || readyDirty || matDirty
            val arcDirty = structuralVer != existing.cachedArcStructuralVersion ||
                settingsVer != existing.cachedComplexitySettingsVersion ||
                isSelf != existing.cachedIsSelf ||
                o.fullId != existing.fullId

            if (bomDirty || arcDirty) {
                val attachments = precomputedAttachments ?: scene.bodyAttachmentsOf(o.localId)
                if (bomDirty) {
                    existing.hiddenClassicSlots = AvatarAppearanceResolver.hiddenClassicSlots(
                        attachments = attachments,
                        readyAttachmentIds = readyAttachmentIds,
                        pbrResolver = pbrResolver,
                        baseColorResolver = baseColorResolver,
                        hasPbrOverrides = if (baseColorResolver != null) { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() } else null,
                    )
                    existing.cachedBomStructuralVersion = structuralVer
                    existing.cachedReadyAttachmentsVersion = effectiveReadyVer
                    existing.cachedMaterialVersion = effectiveMatVer
                }
                if (arcDirty) {
                    val override = o.fullId?.let { avatarOverrides[it] } ?: AvatarRenderOverride.AUTO
                    val report = AvatarComplexity.evaluate(
                        avatar = o,
                        bodyAttachments = attachments,
                        maxComplexity = maxAvatarComplexity,
                        isSelf = isSelf,
                        override = override,
                    )
                    existing.complexity = report
                    existing.jellyDolled = report.isJellyDoll
                    existing.cachedArcStructuralVersion = structuralVer
                    existing.cachedComplexitySettingsVersion = settingsVer
                    existing.cachedIsSelf = isSelf
                }
            }

            existing.fullId = o.fullId
            val instantSpeed = if (o.parentId == 0L && o.motionTimestampNanos > 0L) {
                sqrt(o.velocity.x * o.velocity.x + o.velocity.y * o.velocity.y)
            } else {
                val dx = pos.x - existing.lastPos.x
                val dy = pos.y - existing.lastPos.y
                if (dt > 1e-4f) sqrt(dx * dx + dy * dy) / dt else 0f
            }
            existing.speedMps = existing.speedMps * 0.78f + instantSpeed.coerceAtMost(12f) * 0.22f
            existing.lastPos = pos

            val vpBytes = appState?.visualParams ?: EMPTY_BYTES
            var morphChanged = false
            if (vpBytes !== existing.cachedVisualParams) {
                existing.cachedVisualParams = vpBytes
                val vpHash = vpBytes.contentHashCode()
                if (vpHash != existing.cachedParamsHash) {
                    existing.cachedParamsHash = vpHash
                    existing.shapeMorph = VisualParams.decode(vpBytes)
                    morphChanged = true
                }
            }

            val hoverZ = appState?.hoverHeight?.z ?: 0f
            val hoverChanged = abs(hoverZ - existing.cachedHoverZ) > 1e-4f
            if (hoverChanged) {
                existing.cachedHoverZ = hoverZ
            }

            val scaleZ = o.scale.z
            val scaleChanged = abs(scaleZ - existing.cachedScaleZ) > 1e-4f
            if (scaleChanged) {
                existing.cachedScaleZ = scaleZ
            }

            val activeAnimIds = appState?.animations.orEmpty()
            val rawMotion = AvatarAnimations.classify(activeAnimIds, existing.speedMps)
            val motion = resolveSeatedMotion(o, rawMotion)
            val motionChanged = motion != existing.motion
            val planeChanged = o.collisionPlane != existing.lastCollisionPlane
            existing.motion = motion
            existing.lastCollisionPlane = o.collisionPlane
            existing.phaseSeconds += dt

            val camDistSq = if (cameraPos != null) {
                val cx = pos.x - cameraPos.x
                val cy = pos.y - cameraPos.y
                val cz = pos.z - cameraPos.z
                cx * cx + cy * cy + cz * cz
            } else {
                0f
            }
            val hasCustomAnims = existing.animPlayer.trackIds().isNotEmpty() || activeAnimIds.isNotEmpty()
            val isActive = motion != AvatarMotionPose.STAND || hasCustomAnims
            val baseCadence = when {
                isSelf && isActive -> SELF_ACTIVE_SKIN_INTERVAL_NS
                isActive -> ACTIVE_SKIN_INTERVAL_NS
                else -> IDLE_SKIN_INTERVAL_NS
            }
            val cadence = when {
                isSelf -> baseCadence
                camDistSq > 32f * 32f -> baseCadence * 3L
                camDistSq > 16f * 16f -> baseCadence * 2L
                else -> baseCadence
            }

            if (motionChanged || morphChanged || hoverChanged || scaleChanged || planeChanged || existing.overridesDirty || nowNanos - existing.lastSkinNanos >= cadence) {
                existing.overridesDirty = false
                val procedural = if (animFetcher != null && hasCustomAnims) {
                    AvatarRig.proceduralLocalRotations(motion, existing.phaseSeconds)
                } else {
                    null
                }
                val blended = if (procedural != null) {
                    stepAnimations(
                        existing.animPlayer,
                        activeAnimIds,
                        existing.phaseSeconds,
                        baseRotations = procedural,
                    )
                } else {
                    null
                }
                val poser = if (isSelf) selfPoserOverrides else emptyMap()
                existing.pose = AvatarRig.computePoseInto(
                    workspace = existing.poseWorkspace,
                    avatarScaleZ = scaleZ,
                    hoverZ = hoverZ,
                    motion = motion,
                    phaseSeconds = existing.phaseSeconds,
                    blendedPose = blended,
                    shapeMorph = existing.shapeMorph,
                    poserOverrides = poser,
                    collisionPlane = o.collisionPlane,
                    avatarWorldPos = pos,
                    proceduralRotations = procedural,
                    indexedJointPosOverrides = existing.indexedJointPosOverrides,
                )
                existing.poseRevision++
                existing.lastSkinNanos = nowNanos
            }
        }
    }

    private fun stepAnimations(
        player: AnimationPlayer,
        animIds: List<UUID>,
        nowSec: Float,
        baseRotations: Map<String, Quat> = emptyMap(),
    ): BlendedPose? {
        val fetcher = animFetcher ?: return null
        player.syncActive(animIds, nowSec)
        if (player.trackIds().isEmpty()) return null
        val clips = HashMap<UUID, KeyframeAnim>(animIds.size)
        for (id in player.trackIds()) {
            fetcher.request(id)
            fetcher.peek(id)?.let { clips[id] = it }
        }
        if (clips.isEmpty()) return null
        val pose = player.evaluate(nowSec, baseRotations = baseRotations) { clips[it] }
        return if (pose.rotations.isEmpty() && pose.positions.isEmpty() && pose.constraints.isEmpty()) null else pose
    }

    fun stateFor(avatarLocalId: Long): AvatarState? = states[avatarLocalId]
    fun poseFor(avatarLocalId: Long): AvatarPose? = states[avatarLocalId]?.pose

    /**
     * Resolve the parametric vertical eye offset (meters from avatar bounding-box center)
     * identically for both Filament and OpenGL ES renderers.
     */
    fun eyeOffsetZ(avatar: SimObject?, scene: SceneStore, isSeated: Boolean = false): Float {
        val scaleZ = avatar?.scale?.z ?: AvatarRig.REST_HEIGHT
        val hoverZ = avatar?.let { scene.avatarAppearance(it.fullId)?.hoverHeight?.z } ?: 0f
        val motion = avatar?.let { states[it.localId]?.motion }
            ?: if (isSeated) AvatarMotionPose.SIT else AvatarMotionPose.STAND
        return AvatarRig.eyeOffsetZ(avatarScaleZ = scaleZ, hoverZ = hoverZ, motion = motion)
    }
    fun animeshStateFor(objectLocalId: Long): AnimeshState? = animeshStates[objectLocalId]
    fun animeshPoseFor(objectLocalId: Long): AvatarPose? = animeshStates[objectLocalId]?.pose
    fun animeshPoseRevision(objectLocalId: Long): Long = animeshStates[objectLocalId]?.poseRevision ?: -1L
    fun isJellyDolled(avatarLocalId: Long): Boolean = states[avatarLocalId]?.jellyDolled == true
    fun jellyDollCount(): Int = states.values.count { it.jellyDolled }
    fun complexityReportFor(avatarFullId: UUID): AvatarComplexityReport? = states.values.firstOrNull { it.fullId == avatarFullId }?.complexity

    fun isClassicSlotHidden(avatarLocalId: Long, bakedSlot: Int): Boolean {
        val st = states[avatarLocalId] ?: return false
        if (st.jellyDolled) return false
        return st.hiddenClassicSlots.contains(bakedSlot)
    }

    /**
     * Recompute BoM hidden classic body slots against the currently drawn attachments using
     * [SceneStore]'s indexed per-avatar attachment buckets ($O(\text{avatars} + \text{attachments})$).
     */
    fun refreshHiddenClassicSlots(
        scene: SceneStore,
        readyAttachmentIds: Set<Long>,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = UNVERSIONED,
        materialVersion: Long = UNVERSIONED,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ): Set<Long> {
        val changed = HashSet<Long>()
        val structuralVer = scene.structuralVersion
        val hasPbr = baseColorResolver != null || pbrResolver != null
        val effectiveMatVer = if (!hasPbr) NO_PBR_VERSION else materialVersion
        val hasOverrides: ((SimObject) -> Boolean)? = if (baseColorResolver != null) {
            { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() }
        } else {
            null
        }
        for ((avatarLocalId, st) in states) {
            val next = AvatarAppearanceResolver.hiddenClassicSlots(
                attachments = scene.bodyAttachmentsOf(avatarLocalId),
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                baseColorResolver = baseColorResolver,
                hasPbrOverrides = hasOverrides,
            )
            st.cachedBomStructuralVersion = structuralVer
            st.cachedReadyAttachmentsVersion = readyAttachmentsVersion
            st.cachedMaterialVersion = effectiveMatVer
            if (next != st.hiddenClassicSlots) {
                st.hiddenClassicSlots = next
                changed += avatarLocalId
            }
        }
        return changed
    }

    /**
     * Recompute BoM hidden classic body slots against the currently drawn attachments and
     * return the localIds of avatars whose hidden-slot mask changed.
     */
    fun refreshHiddenClassicSlots(
        all: List<SimObject>,
        scene: SceneStore,
        readyAttachmentIds: Set<Long>,
        pbrResolver: ((SimObject, Int) -> ResolvedPbr?)? = null,
        readyAttachmentsVersion: Long = UNVERSIONED,
        materialVersion: Long = UNVERSIONED,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
    ): Set<Long> {
        val bodyAttachments = HashMap<Long, ArrayList<SimObject>>()
        for (o in all) {
            if (o.isAvatar) continue
            val attachRoot = scene.attachmentRoot(o) ?: continue
            if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue
            val avatar = scene.get(attachRoot.parentId) ?: continue
            if (!avatar.isAvatar) continue
            bodyAttachments.getOrPut(avatar.localId) { ArrayList() }.add(o)
        }
        val changed = HashSet<Long>()
        val structuralVer = scene.structuralVersion
        val hasPbr = baseColorResolver != null || pbrResolver != null
        val effectiveMatVer = if (!hasPbr) NO_PBR_VERSION else materialVersion
        val hasOverrides: ((SimObject) -> Boolean)? = if (baseColorResolver != null) {
            { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() }
        } else {
            null
        }
        for ((avatarLocalId, st) in states) {
            val next = AvatarAppearanceResolver.hiddenClassicSlots(
                attachments = bodyAttachments[avatarLocalId].orEmpty(),
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                baseColorResolver = baseColorResolver,
                hasPbrOverrides = hasOverrides,
            )
            st.cachedBomStructuralVersion = structuralVer
            st.cachedReadyAttachmentsVersion = readyAttachmentsVersion
            st.cachedMaterialVersion = effectiveMatVer
            if (next != st.hiddenClassicSlots) {
                st.hiddenClassicSlots = next
                changed += avatarLocalId
            }
        }
        return changed
    }

    /** Flatten the active bone palette into a reusable `FloatArray` (16 floats per joint). */
    fun flattenBonePalette(
        skin: LlMesh.MeshSkin,
        pose: AvatarPose,
        out: FloatArray? = null,
    ): FloatArray = MeshSkinner.paletteInto(skin, pose, out)

    fun attachmentWorldTransform(
        avatar: SimObject,
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        attachRoot: SimObject,
        member: SimObject,
        scene: SceneStore,
        isRigged: Boolean,
    ): Triple<Vec3, Quat, Vec3>? {
        if (isRigged) return Triple(avatarWorldPos, avatarWorldRot, UNIT_SCALE)
        val pose = states[avatar.localId]?.pose ?: AvatarRig.computePose(avatar.scale.z)
        val (bonePos, boneRot) = pose.attachmentTransform(attachRoot.attachmentPoint)
        val (relPos, relRot) = if (member.localId == attachRoot.localId) {
            attachRoot.position to attachRoot.rotation
        } else {
            scene.relativeTransform(member, attachRoot) ?: return null
        }
        val finalLocalPos = bonePos + boneRot.rotate(relPos)
        val finalLocalRot = boneRot * relRot
        val worldPos = avatarWorldPos + avatarWorldRot.rotate(finalLocalPos)
        val worldRot = avatarWorldRot * finalLocalRot
        return Triple(worldPos, worldRot, Vec3(abs(member.scale.x), abs(member.scale.y), abs(member.scale.z)))
    }

    private fun resolveSeatedMotion(avatar: SimObject, raw: AvatarMotionPose): AvatarMotionPose {
        if (avatar.parentId == 0L) return raw
        return when (raw) {
            AvatarMotionPose.STAND, AvatarMotionPose.WALK, AvatarMotionPose.RUN -> AvatarMotionPose.SIT
            else -> raw
        }
    }

    fun clear() {
        states.clear()
        animeshStates.clear()
        avatarJointOverrides.clear()
        animeshJointOverrides.clear()
        seen.clear()
        seenAnimesh.clear()
    }

    private companion object {
        val UNIT_SCALE = Vec3(1f, 1f, 1f)
        val EMPTY_BYTES = ByteArray(0)
        const val UNVERSIONED = -1L
        const val NO_READY_FILTER_VERSION = -2L
        const val NO_PBR_VERSION = -3L
        const val SELF_ACTIVE_SKIN_INTERVAL_NS = 16_000_000L
        const val ACTIVE_SKIN_INTERVAL_NS = 33_000_000L
        const val IDLE_SKIN_INTERVAL_NS = 100_000_000L
    }
}
