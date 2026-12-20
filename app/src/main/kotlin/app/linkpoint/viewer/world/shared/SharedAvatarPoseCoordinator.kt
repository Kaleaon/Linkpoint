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
        var pelvisOffsetZ: Float = 0f,
        val poseWorkspace: AvatarPoseWorkspace = AvatarPoseWorkspace(),
        var overridesDirty: Boolean = false,
        var cachedBomStructuralVersion: Long = Long.MIN_VALUE,
        var cachedArcStructuralVersion: Long = Long.MIN_VALUE,
        var cachedComplexitySettingsVersion: Long = Long.MIN_VALUE,
        var cachedEffectiveMaxAvatarComplexity: Int = Int.MIN_VALUE,
        var cachedPoserOverridesVersion: Long = Long.MIN_VALUE,
        var cachedSelfLiveFaceVersion: Long = Long.MIN_VALUE,
        var cachedVoiceLipSyncVersion: Long = Long.MIN_VALUE,
        var hadVoiceLipSyncOverride: Boolean = false,
        var cachedMaterialVersion: Long = Long.MIN_VALUE,
        var cachedReadyAttachmentsVersion: Long = Long.MIN_VALUE,
        var cachedMeshDecodeVersion: Long = Long.MIN_VALUE,
        var hasMeshAttachments: Boolean = false,
        var wasInFrustum: Boolean = true,
        var wasBeyondSkinDistance: Boolean = false,
        var cachedIsSelf: Boolean = false,
        var lastCollisionPlane: Vec4? = null,
    )

    class AnimeshState(
        val localId: Long,
        var phaseSeconds: Float = 0f,
        var pose: AvatarPose,
        var poseRevision: Long = 0L,
        var lastSkinNanos: Long = 0L,
        val animPlayer: AnimationPlayer = AnimationPlayer(),
        var cachedAnimRevision: Long = -1L,
        var jointPosOverrides: Map<String, Vec3> = emptyMap(),
        var indexedJointPosOverrides: IndexedJointPosOverrides = IndexedJointPosOverrides.fromMap(jointPosOverrides),
        var pelvisOffsetZ: Float = 0f,
        val poseWorkspace: AvatarPoseWorkspace = AvatarPoseWorkspace(),
        var overridesDirty: Boolean = false,
        var wasInFrustum: Boolean = true,
        var wasBeyondSkinDistance: Boolean = false,
        var wasOwnerJellyDolled: Boolean = false,
    )

    private val states = HashMap<Long, AvatarState>()
    private val animeshStates = HashMap<Long, AnimeshState>()
    private val avatarJointOverrides = HashMap<Long, Map<String, Vec3>>()
    private val animeshJointOverrides = HashMap<Long, Map<String, Vec3>>()
    private val avatarPelvisOffsets = HashMap<Long, Float>()
    private val animeshPelvisOffsets = HashMap<Long, Float>()
    private val seen = HashSet<Long>()
    private val seenAnimesh = HashSet<Long>()
    private val resolveAnim: (UUID) -> KeyframeAnim? = { id ->
        val fetcher = animFetcher
        if (fetcher != null) {
            val cached = fetcher.peek(id)
            if (cached != null) {
                cached
            } else {
                val _ = fetcher.request(id)
                null
            }
        } else {
            null
        }
    }

    private val complexitySettingsCounter = AtomicLong(0L)
    val complexitySettingsVersion: Long get() = complexitySettingsCounter.get()

    private val selfPoserOverridesCounter = AtomicLong(0L)
    val selfPoserOverridesVersion: Long get() = selfPoserOverridesCounter.get()

    private val selfLiveFaceOverridesCounter = AtomicLong(0L)
    val selfLiveFaceOverridesVersion: Long get() = selfLiveFaceOverridesCounter.get()

    private val voiceLipSyncOverridesCounter = AtomicLong(0L)
    val voiceLipSyncOverridesVersion: Long get() = voiceLipSyncOverridesCounter.get()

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
                val _ = complexitySettingsCounter.incrementAndGet()
            }
        }

    /** Optional unified GriefGuard anomaly detector for crasher ARC & attachment-burst quarantine. */
    @Volatile var griefGuard: GriefGuardCoordinator? = null
        set(value) {
            if (field !== value) {
                field = value
                val _ = complexitySettingsCounter.incrementAndGet()
            }
        }

    /** Strictly in-memory Grief Panic Shield override forcing non-self avatars to JellyDoll impostors. */
    @Volatile var forceJellyDollNonSelf: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                val _ = complexitySettingsCounter.incrementAndGet()
            }
        }

    /**
     * Optional listener invoked whenever the local resident's evaluated [AvatarComplexityReport]
     * changes (initial creation, structural/mesh-decode/settings updates, or removal/clear).
     */
    @Volatile var onSelfComplexityUpdated: ((AvatarComplexityReport?) -> Unit)? = null

    private var lastPublishedSelfComplexity: AvatarComplexityReport? = null

    private fun publishSelfComplexity(report: AvatarComplexityReport?) {
        if (lastPublishedSelfComplexity != report) {
            lastPublishedSelfComplexity = report
            onSelfComplexityUpdated?.invoke(report)
        }
    }

    private fun clearSelfComplexityIfAbsent() {
        if (lastPublishedSelfComplexity == null) return
        if (states.values.none { it.cachedIsSelf }) {
            publishSelfComplexity(null)
        }
    }

    /** Live local-avatar bone rotation overrides from the Avatar Poser Studio. */
    @Volatile var selfPoserOverrides: Map<String, Quat> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                selfPoserOverridesCounter.incrementAndGet()
            }
        }

    /** Live local-avatar bone position offsets (meters) from the Avatar Poser Studio. */
    @Volatile var selfPoserPositionOverrides: Map<String, Vec3> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                selfPoserOverridesCounter.incrementAndGet()
            }
        }

    /**
     * Ephemeral live camera facial overrides for the local avatar (mHead + 31 Bento mFace* joints).
     * Kept strictly separate from [selfPoserOverrides] so Poser Studio state and undo history are
     * never mutated by live camera puppeteering.
     */
    @Volatile var selfLiveFaceOverrides: LiveFacialOverride = LiveFacialOverride.EMPTY
        set(value) {
            if (field != value) {
                field = value
                selfLiveFaceOverridesCounter.incrementAndGet()
            }
        }

    /**
     * Ephemeral per-avatar voice lip-sync overrides keyed by resident UUID. Applied to visible,
     * in-range, non-JellyDolled avatars; overridden on the self avatar by [selfLiveFaceOverrides]
     * and per-bone Poser Studio edits.
     */
    @Volatile var voiceLipSyncOverrides: Map<UUID, LiveFacialOverride> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                voiceLipSyncOverridesCounter.incrementAndGet()
            }
        }

    /**
     * Synchronize `alt_inverse_bind_matrix` joint position overrides and `pelvis_offset` shifts
     * aggregated from currently loaded rigged attachments and Animesh objects. Marks affected
     * states dirty so the next pose step updates affected skeletons immediately.
     */
    fun updateJointOverrides(
        avatarSkins: Map<Long, List<LlMesh.MeshSkin>>,
        animeshSkins: Map<Long, List<LlMesh.MeshSkin>>,
    ) {
        val nextAvatar = HashMap<Long, Map<String, Vec3>>(avatarSkins.size)
        val nextAvatarPelvis = HashMap<Long, Float>(avatarSkins.size)
        for ((avatarId, skins) in avatarSkins) {
            val overrides = AvatarRig.extractJointPositionOverrides(skins)
            if (overrides.isNotEmpty()) nextAvatar[avatarId] = overrides
            val pelvisOffset = AvatarRig.extractPelvisOffset(skins)
            if (pelvisOffset != 0f) nextAvatarPelvis[avatarId] = pelvisOffset
        }
        avatarJointOverrides.clear()
        avatarJointOverrides.putAll(nextAvatar)
        avatarPelvisOffsets.clear()
        avatarPelvisOffsets.putAll(nextAvatarPelvis)
        for ((avatarId, st) in states) {
            val overrides = avatarJointOverrides[avatarId].orEmpty()
            if (st.jointPosOverrides != overrides) {
                st.jointPosOverrides = overrides
                st.indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrides)
                st.overridesDirty = true
            }
            val pelvisOffset = avatarPelvisOffsets[avatarId] ?: 0f
            if (abs(st.pelvisOffsetZ - pelvisOffset) > 1e-4f) {
                st.pelvisOffsetZ = pelvisOffset
                st.overridesDirty = true
            }
        }

        val nextAnimesh = HashMap<Long, Map<String, Vec3>>(animeshSkins.size)
        val nextAnimeshPelvis = HashMap<Long, Float>(animeshSkins.size)
        for ((animeshRootId, skins) in animeshSkins) {
            val overrides = AvatarRig.extractJointPositionOverrides(skins)
            if (overrides.isNotEmpty()) nextAnimesh[animeshRootId] = overrides
            val pelvisOffset = AvatarRig.extractPelvisOffset(skins)
            if (pelvisOffset != 0f) nextAnimeshPelvis[animeshRootId] = pelvisOffset
        }
        animeshJointOverrides.clear()
        animeshJointOverrides.putAll(nextAnimesh)
        animeshPelvisOffsets.clear()
        animeshPelvisOffsets.putAll(nextAnimeshPelvis)
        for ((animeshRootId, st) in animeshStates) {
            val overrides = animeshJointOverrides[animeshRootId].orEmpty()
            if (st.jointPosOverrides != overrides) {
                st.jointPosOverrides = overrides
                st.indexedJointPosOverrides = IndexedJointPosOverrides.fromMap(overrides)
                st.overridesDirty = true
            }
            val pelvisOffset = animeshPelvisOffsets[animeshRootId] ?: 0f
            if (abs(st.pelvisOffsetZ - pelvisOffset) > 1e-4f) {
                st.pelvisOffsetZ = pelvisOffset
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
        selfPoserPositionOverrides = emptyMap()
        selfLiveFaceOverrides = LiveFacialOverride.EMPTY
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
        selfPoserPositionOverrides = emptyMap()
        selfLiveFaceOverrides = LiveFacialOverride.EMPTY
        for ((localId, st) in states) {
            val isTarget = when {
                ownAvatarId != null -> st.fullId == ownAvatarId || st.cachedIsSelf
                else -> st.cachedIsSelf || states.size == 1
            }
            if (!isTarget) continue
            st.animPlayer.clear()
            avatarJointOverrides.remove(localId)
            avatarPelvisOffsets.remove(localId)
            st.jointPosOverrides = emptyMap()
            st.indexedJointPosOverrides = IndexedJointPosOverrides.EMPTY
            st.pelvisOffsetZ = 0f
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
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = UNVERSIONED,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
        nameLookup: ((SimObject) -> String?)? = null,
        effectiveMaxAvatarComplexity: Int = maxAvatarComplexity,
    ) {
        consumePendingSkeletonReset(ownAvatarId)
        seen.clear()
        seenAnimesh.clear()
        val bodyAttachments = HashMap<Long, ArrayList<SimObject>>()
        val animeshRoots = ArrayList<SimObject>()

        for (o in all) {
            if (o.isAvatar) continue
            val attachRoot = scene.attachmentRoot(o)
            if (attachRoot != null) {
                if (AttachmentPoint.isHud(attachRoot.attachmentPoint)) continue
                val avatar = scene.get(attachRoot.parentId) ?: continue
                if (!avatar.isAvatar) continue
                bodyAttachments.getOrPut(avatar.localId) { ArrayList() }.add(o)
            }
            if (scene.isIndexedAnimeshRoot(o.localId)) {
                animeshRoots.add(o)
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
                triangleLookup = triangleLookup,
                meshDecodeVersion = meshDecodeVersion,
                frustumCuller = frustumCuller,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
                maxSkinDistanceMeters = maxSkinDistanceMeters,
                nameLookup = nameLookup,
                effectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity,
            )
        }

        for (o in animeshRoots) {
            seenAnimesh += o.localId
            processAnimesh(
                o = o,
                scene = scene,
                dt = dt,
                nowNanos = nowNanos,
                cameraPos = cameraPos,
                frustumCuller = frustumCuller,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
                maxSkinDistanceMeters = maxSkinDistanceMeters,
            )
        }

        if (states.isNotEmpty()) states.keys.retainAll(seen)
        if (animeshStates.isNotEmpty()) animeshStates.keys.retainAll(seenAnimesh)
        if (avatarJointOverrides.isNotEmpty()) avatarJointOverrides.keys.retainAll(seen)
        if (animeshJointOverrides.isNotEmpty()) animeshJointOverrides.keys.retainAll(seenAnimesh)
        if (avatarPelvisOffsets.isNotEmpty()) avatarPelvisOffsets.keys.retainAll(seen)
        if (animeshPelvisOffsets.isNotEmpty()) animeshPelvisOffsets.keys.retainAll(seenAnimesh)
        clearSelfComplexityIfAbsent()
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
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = UNVERSIONED,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
        nameLookup: ((SimObject) -> String?)? = null,
        effectiveMaxAvatarComplexity: Int = maxAvatarComplexity,
    ) {
        consumePendingSkeletonReset(ownAvatarId)
        seen.clear()
        seenAnimesh.clear()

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
                triangleLookup = triangleLookup,
                meshDecodeVersion = meshDecodeVersion,
                frustumCuller = frustumCuller,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
                maxSkinDistanceMeters = maxSkinDistanceMeters,
                nameLookup = nameLookup,
                effectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity,
            )
        }

        for (o in scene.animeshObjects()) {
            if (scene.animeshRoot(o)?.localId == o.localId) {
                seenAnimesh += o.localId
                processAnimesh(
                    o = o,
                    scene = scene,
                    dt = dt,
                    nowNanos = nowNanos,
                    cameraPos = cameraPos,
                    frustumCuller = frustumCuller,
                    batterySaverEnabled = batterySaverEnabled,
                    governorTier = governorTier,
                    maxSkinDistanceMeters = maxSkinDistanceMeters,
                )
            }
        }

        if (states.isNotEmpty()) states.keys.retainAll(seen)
        if (animeshStates.isNotEmpty()) animeshStates.keys.retainAll(seenAnimesh)
        if (avatarJointOverrides.isNotEmpty()) avatarJointOverrides.keys.retainAll(seen)
        if (animeshJointOverrides.isNotEmpty()) animeshJointOverrides.keys.retainAll(seenAnimesh)
        if (avatarPelvisOffsets.isNotEmpty()) avatarPelvisOffsets.keys.retainAll(seen)
        if (animeshPelvisOffsets.isNotEmpty()) animeshPelvisOffsets.keys.retainAll(seenAnimesh)
        clearSelfComplexityIfAbsent()
    }

    private fun processAnimesh(
        o: SimObject,
        scene: SceneStore,
        dt: Float,
        nowNanos: Long,
        cameraPos: Vec3?,
        frustumCuller: FrustumCuller?,
        batterySaverEnabled: Boolean,
        governorTier: AdaptiveFrameGovernor.BudgetTier,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
    ) {
        val attachRoot = scene.attachmentRoot(o)
        val ownerAvatar = attachRoot?.let { scene.get(it.parentId) }?.takeIf { it.isAvatar }
        val pos = ownerAvatar?.let { scene.interpolatedWorldTransform(it, nowNanos)?.first }
            ?: scene.interpolatedWorldTransform(o, nowNanos)?.first
            ?: o.position
        val maxSkinDistSq = maxSkinDistanceMeters * maxSkinDistanceMeters
        val camDistSq = distanceSquared(pos, cameraPos)
        val beyondSkinDistance = cameraPos != null && camDistSq > maxSkinDistSq
        val inFrustum = if (frustumCuller != null) {
            val radius = (maxOf(o.scale.x, o.scale.y, o.scale.z) * 0.87f).coerceAtLeast(1.5f)
            frustumCuller.intersectsSphere(pos.x, pos.y, pos.z, radius)
        } else {
            true
        }
        val ownerJellyDolled = ownerAvatar != null && states[ownerAvatar.localId]?.jellyDolled == true
        val objAnim = scene.objectAnimation(o.fullId)
        val activeAnimSequences = objAnim?.animationSequences.orEmpty()
        val animRevision = objAnim?.revision ?: -1L
        val st = animeshStates[o.localId]
        val overrides = animeshJointOverrides[o.localId].orEmpty()
        val pelvisOffsetZ = animeshPelvisOffsets[o.localId] ?: 0f
        if (st == null) {
            val player = AnimationPlayer()
            val workspace = AvatarPoseWorkspace()
            val indexedOverrides = IndexedJointPosOverrides.fromMap(overrides)
            val useWorkspaceAnim = !ownerJellyDolled && inFrustum && !beyondSkinDistance &&
                animFetcher != null && activeAnimSequences.isNotEmpty()
            if (useWorkspaceAnim) {
                AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
                stepAnimationsInto(player, activeAnimSequences, 0f, workspace)
            }
            val pose = AvatarRig.computeAnimeshPoseInto(
                workspace = workspace,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = useWorkspaceAnim,
                pelvisOffsetZ = pelvisOffsetZ,
            )
            animeshStates[o.localId] = AnimeshState(
                localId = o.localId,
                pose = pose,
                poseRevision = 1L,
                lastSkinNanos = nowNanos,
                animPlayer = player,
                cachedAnimRevision = animRevision,
                jointPosOverrides = overrides,
                indexedJointPosOverrides = indexedOverrides,
                pelvisOffsetZ = pelvisOffsetZ,
                poseWorkspace = workspace,
                wasInFrustum = inFrustum,
                wasBeyondSkinDistance = beyondSkinDistance,
                wasOwnerJellyDolled = ownerJellyDolled,
            )
        } else {
            st.phaseSeconds += dt
            val unJellyDolled = st.wasOwnerJellyDolled && !ownerJellyDolled
            st.wasOwnerJellyDolled = ownerJellyDolled
            if (!inFrustum) {
                st.wasInFrustum = false
                return
            }
            val reenteredFrustum = !st.wasInFrustum
            st.wasInFrustum = true
            if (beyondSkinDistance) {
                st.wasBeyondSkinDistance = true
                return
            }
            val reenteredSkinRange = st.wasBeyondSkinDistance
            st.wasBeyondSkinDistance = false
            val animChanged = animRevision != st.cachedAnimRevision
            val hasAnims = st.animPlayer.hasTracks() || activeAnimSequences.isNotEmpty()
            val baseCadence = if (hasAnims) ACTIVE_SKIN_INTERVAL_NS else IDLE_SKIN_INTERVAL_NS
            val cadence = resolveSkinCadenceNs(
                baseCadenceNs = baseCadence,
                isSelf = false,
                isJellyDolled = ownerJellyDolled,
                camDistSq = camDistSq,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
            )
            val shouldRecompute = if (ownerJellyDolled) {
                reenteredFrustum || reenteredSkinRange || nowNanos - st.lastSkinNanos >= cadence
            } else {
                reenteredFrustum || reenteredSkinRange || unJellyDolled ||
                    st.overridesDirty || animChanged || nowNanos - st.lastSkinNanos >= cadence
            }
            if (shouldRecompute) {
                st.overridesDirty = false
                st.cachedAnimRevision = animRevision
                val useWorkspaceAnim = !ownerJellyDolled && animFetcher != null && hasAnims
                if (useWorkspaceAnim) {
                    AvatarRig.resetWorkspaceLocalRotationsToIdentity(st.poseWorkspace)
                    stepAnimationsInto(
                        st.animPlayer,
                        activeAnimSequences,
                        st.phaseSeconds,
                        st.poseWorkspace,
                    )
                }
                st.pose = AvatarRig.computeAnimeshPoseInto(
                    workspace = st.poseWorkspace,
                    indexedJointPosOverrides = st.indexedJointPosOverrides,
                    useWorkspaceAnim = useWorkspaceAnim,
                    pelvisOffsetZ = st.pelvisOffsetZ,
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
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = UNVERSIONED,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
        nameLookup: ((SimObject) -> String?)? = null,
        effectiveMaxAvatarComplexity: Int = maxAvatarComplexity,
    ) {
        val wt = scene.interpolatedWorldTransform(o, nowNanos) ?: return
        val pos = wt.first
        val appState = scene.avatarAppearance(o.fullId)
        val isSelf = ownAvatarId != null && o.fullId == ownAvatarId
        val maxSkinDistSq = maxSkinDistanceMeters * maxSkinDistanceMeters
        val structuralVer = scene.structuralVersion
        val settingsVer = complexitySettingsCounter.get()
        val poserOverridesVer = if (isSelf) selfPoserOverridesCounter.get() else Long.MIN_VALUE
        val selfLiveFaceVer = if (isSelf) selfLiveFaceOverridesCounter.get() else Long.MIN_VALUE
        val voiceLipSyncVer = voiceLipSyncOverridesCounter.get()
        val voiceOverrideForAvatar = o.fullId?.let { voiceLipSyncOverrides[it] }?.takeUnless { it.isEmpty }
        val hasPbr = baseColorResolver != null || pbrResolver != null
        val effectiveReadyVer = if (readyAttachmentIds == null) NO_READY_FILTER_VERSION else readyAttachmentsVersion
        val effectiveMatVer = if (!hasPbr) NO_PBR_VERSION else materialVersion
        val effectiveMeshDecodeVer = if (triangleLookup == null) NO_MESH_TRIANGLE_VERSION else meshDecodeVersion
        val effectiveTriangleLookup = triangleLookup ?: DEFAULT_TRIANGLE_LOOKUP
        val inFrustum = if (isSelf || frustumCuller == null) {
            true
        } else {
            val avatarRadius = (o.scale.z.coerceIn(0.8f, 4.0f) * 1.25f).coerceAtLeast(1.8f)
            frustumCuller.intersectsSphere(pos.x, pos.y, pos.z, avatarRadius)
        }

        val existing = states[o.localId]
        if (existing == null) {
            val attachments = precomputedAttachments ?: scene.bodyAttachmentsOf(o.localId)
            val hasMeshAttachments = hasAnyMeshAttachment(attachments)
            val hidden = AvatarAppearanceResolver.hiddenClassicSlots(
                attachments = attachments,
                readyAttachmentIds = readyAttachmentIds,
                pbrResolver = pbrResolver,
                baseColorResolver = baseColorResolver,
                hasPbrOverrides = if (baseColorResolver != null) { obj -> !scene.overridesFor(obj.localId).isNullOrEmpty() } else null,
            )
            val override = o.fullId?.let { avatarOverrides[it] } ?: AvatarRenderOverride.AUTO
            val guard = griefGuard
            val alreadyQuarantined = !isSelf && o.fullId != null && guard?.isAvatarQuarantined(o.fullId) == true
            val evaluatedReport = AvatarComplexity.evaluate(
                avatar = o,
                bodyAttachments = attachments,
                triangleLookup = effectiveTriangleLookup,
                maxComplexity = effectiveMaxAvatarComplexity,
                isSelf = isSelf,
                override = override,
                nameLookup = nameLookup,
                forceJellyDoll = !isSelf && (forceJellyDollNonSelf || alreadyQuarantined),
                wasJellyDolled = false,
            )
            val quarantineIncident = if (!isSelf && o.fullId != null && guard != null) {
                guard.recordAvatarComplexity(
                    avatarId = o.fullId!!,
                    report = evaluatedReport,
                    avatarName = nameLookup?.invoke(o),
                    position = pos,
                    isSelf = false,
                )
            } else {
                null
            }
            val report = if (quarantineIncident != null && !evaluatedReport.isJellyDoll) {
                evaluatedReport.copy(isJellyDoll = true)
            } else {
                evaluatedReport
            }
            if (isSelf) {
                publishSelfComplexity(report)
            }
            val activeAnimIds = appState?.animations.orEmpty()
            val activeAnimSequences = appState?.animationSequences.orEmpty()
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
            val allowCustomAnims = !report.isJellyDoll && inFrustum
            val overrides = avatarJointOverrides[o.localId].orEmpty()
            val indexedOverrides = IndexedJointPosOverrides.fromMap(overrides)
            val pelvisOffsetZ = avatarPelvisOffsets[o.localId] ?: 0f
            val (poser, poserPos) = resolveEffectiveBoneOverrides(isSelf, voiceOverrideForAvatar)
            val hoverZ = VisualParams.effectiveHoverHeightZ(appState?.hoverHeight?.z ?: 0f, morph.shapeHoverZ)
            val scaleZ = o.scale.z
            val workspace = AvatarPoseWorkspace()
            val useWorkspaceAnim = allowCustomAnims && animFetcher != null &&
                (activeAnimIds.isNotEmpty() || activeAnimSequences.isNotEmpty())
            if (useWorkspaceAnim) {
                AvatarRig.writeProceduralLocalRotationsInto(workspace, motion, 0f)
                stepAnimationsInto(player, activeAnimSequences, 0f, workspace)
            }
            val pose = AvatarRig.computePoseInto(
                workspace = workspace,
                avatarScaleZ = scaleZ,
                hoverZ = hoverZ,
                motion = motion,
                phaseSeconds = 0f,
                shapeMorph = morph,
                poserOverrides = poser,
                poserPositionOverrides = poserPos,
                collisionPlane = o.collisionPlane,
                avatarWorldPos = pos,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = useWorkspaceAnim,
                pelvisOffsetZ = pelvisOffsetZ,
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
                pelvisOffsetZ = pelvisOffsetZ,
                poseWorkspace = workspace,
                cachedBomStructuralVersion = structuralVer,
                cachedArcStructuralVersion = structuralVer,
                cachedComplexitySettingsVersion = settingsVer,
                cachedEffectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity,
                cachedPoserOverridesVersion = poserOverridesVer,
                cachedSelfLiveFaceVersion = selfLiveFaceVer,
                cachedVoiceLipSyncVersion = voiceLipSyncVer,
                hadVoiceLipSyncOverride = voiceOverrideForAvatar != null,
                cachedMaterialVersion = effectiveMatVer,
                cachedReadyAttachmentsVersion = effectiveReadyVer,
                cachedMeshDecodeVersion = effectiveMeshDecodeVer,
                hasMeshAttachments = hasMeshAttachments,
                wasInFrustum = inFrustum,
                wasBeyondSkinDistance = !isSelf && cameraPos != null && distanceSquared(pos, cameraPos) > maxSkinDistSq,
                cachedIsSelf = isSelf,
                lastCollisionPlane = o.collisionPlane,
            )
        } else {
            val wasJellyDolled = existing.jellyDolled
            val readyDirty = (readyAttachmentIds != null && readyAttachmentsVersion < 0L) ||
                effectiveReadyVer != existing.cachedReadyAttachmentsVersion
            val matDirty = (hasPbr && materialVersion < 0L) ||
                effectiveMatVer != existing.cachedMaterialVersion
            val meshDecodeDirty = existing.hasMeshAttachments && (
                (triangleLookup != null && meshDecodeVersion < 0L) ||
                    effectiveMeshDecodeVer != existing.cachedMeshDecodeVersion
                )
            val bomDirty = structuralVer != existing.cachedBomStructuralVersion || readyDirty || matDirty
            val effectiveMaxArcChanged = effectiveMaxAvatarComplexity != existing.cachedEffectiveMaxAvatarComplexity
            val arcDirty = structuralVer != existing.cachedArcStructuralVersion ||
                settingsVer != existing.cachedComplexitySettingsVersion ||
                effectiveMaxArcChanged ||
                isSelf != existing.cachedIsSelf ||
                o.fullId != existing.fullId ||
                meshDecodeDirty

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
                    val guard = griefGuard
                    val alreadyQuarantined = !isSelf && o.fullId != null && guard?.isAvatarQuarantined(o.fullId) == true
                    val evaluatedReport = AvatarComplexity.evaluate(
                        avatar = o,
                        bodyAttachments = attachments,
                        triangleLookup = effectiveTriangleLookup,
                        maxComplexity = effectiveMaxAvatarComplexity,
                        isSelf = isSelf,
                        override = override,
                        nameLookup = nameLookup,
                        forceJellyDoll = !isSelf && (forceJellyDollNonSelf || alreadyQuarantined),
                        wasJellyDolled = wasJellyDolled,
                    )
                    val quarantineIncident = if (!isSelf && o.fullId != null && guard != null) {
                        guard.recordAvatarComplexity(
                            avatarId = o.fullId!!,
                            report = evaluatedReport,
                            avatarName = nameLookup?.invoke(o),
                            position = pos,
                            isSelf = false,
                        )
                    } else {
                        null
                    }
                    val report = if (quarantineIncident != null && !evaluatedReport.isJellyDoll) {
                        evaluatedReport.copy(isJellyDoll = true)
                    } else {
                        evaluatedReport
                    }
                    existing.complexity = report
                    existing.jellyDolled = report.isJellyDoll
                    existing.hasMeshAttachments = hasAnyMeshAttachment(attachments)
                    existing.cachedArcStructuralVersion = structuralVer
                    existing.cachedComplexitySettingsVersion = settingsVer
                    existing.cachedEffectiveMaxAvatarComplexity = effectiveMaxAvatarComplexity
                    existing.cachedMeshDecodeVersion = effectiveMeshDecodeVer
                    existing.cachedIsSelf = isSelf
                    if (isSelf) {
                        publishSelfComplexity(report)
                    }
                }
            }
            val unJellyDolled = wasJellyDolled && !existing.jellyDolled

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

            val hoverZ = VisualParams.effectiveHoverHeightZ(
                appState?.hoverHeight?.z ?: 0f,
                existing.shapeMorph.shapeHoverZ,
            )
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
            val activeAnimSequences = appState?.animationSequences.orEmpty()
            val rawMotion = AvatarAnimations.classify(activeAnimIds, existing.speedMps)
            val motion = resolveSeatedMotion(o, rawMotion)
            val motionChanged = motion != existing.motion
            val planeChanged = o.collisionPlane != existing.lastCollisionPlane
            existing.motion = motion
            existing.lastCollisionPlane = o.collisionPlane
            existing.phaseSeconds += dt

            if (!isSelf && !inFrustum) {
                existing.wasInFrustum = false
                return
            }
            val reenteredFrustum = !existing.wasInFrustum
            existing.wasInFrustum = true

            val isJelly = existing.jellyDolled && !isSelf
            if (isJelly) {
                return
            }

            val camDistSq = distanceSquared(pos, cameraPos)
            if (!isSelf && cameraPos != null && camDistSq > maxSkinDistSq) {
                existing.wasBeyondSkinDistance = true
                return
            }
            val reenteredSkinRange = existing.wasBeyondSkinDistance
            existing.wasBeyondSkinDistance = false

            val hasCustomAnims = existing.animPlayer.hasTracks() ||
                activeAnimIds.isNotEmpty() ||
                activeAnimSequences.isNotEmpty()
            val isActive = motion != AvatarMotionPose.STAND || hasCustomAnims
            val baseCadence = when {
                isSelf && isActive && batterySaverEnabled -> SELF_BATTERY_SAVER_SKIN_INTERVAL_NS
                isSelf && isActive -> SELF_ACTIVE_SKIN_INTERVAL_NS
                isActive -> ACTIVE_SKIN_INTERVAL_NS
                else -> IDLE_SKIN_INTERVAL_NS
            }
            val cadence = resolveSkinCadenceNs(
                baseCadenceNs = baseCadence,
                isSelf = isSelf,
                isJellyDolled = false,
                camDistSq = camDistSq,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
            )

            val poserOverridesDirty = isSelf && poserOverridesVer != existing.cachedPoserOverridesVersion
            val selfLiveFaceDirty = isSelf && selfLiveFaceVer != existing.cachedSelfLiveFaceVersion
            val voiceLipSyncDirty = voiceLipSyncVer != existing.cachedVoiceLipSyncVersion &&
                (voiceOverrideForAvatar != null || existing.hadVoiceLipSyncOverride)
            val shouldRecompute = reenteredFrustum || reenteredSkinRange || unJellyDolled ||
                motionChanged || morphChanged || hoverChanged || scaleChanged || planeChanged ||
                existing.overridesDirty || poserOverridesDirty || selfLiveFaceDirty || voiceLipSyncDirty ||
                nowNanos - existing.lastSkinNanos >= cadence

            if (shouldRecompute) {
                existing.overridesDirty = false
                if (isSelf) {
                    existing.cachedPoserOverridesVersion = poserOverridesVer
                    existing.cachedSelfLiveFaceVersion = selfLiveFaceVer
                }
                existing.cachedVoiceLipSyncVersion = voiceLipSyncVer
                existing.hadVoiceLipSyncOverride = voiceOverrideForAvatar != null
                val useWorkspaceAnim = animFetcher != null && hasCustomAnims
                if (useWorkspaceAnim) {
                    AvatarRig.writeProceduralLocalRotationsInto(
                        existing.poseWorkspace,
                        motion,
                        existing.phaseSeconds,
                    )
                    stepAnimationsInto(
                        existing.animPlayer,
                        activeAnimSequences,
                        existing.phaseSeconds,
                        existing.poseWorkspace,
                    )
                }
                val (poser, poserPos) = resolveEffectiveBoneOverrides(isSelf, voiceOverrideForAvatar)
                existing.pose = AvatarRig.computePoseInto(
                    workspace = existing.poseWorkspace,
                    avatarScaleZ = scaleZ,
                    hoverZ = hoverZ,
                    motion = motion,
                    phaseSeconds = existing.phaseSeconds,
                    shapeMorph = existing.shapeMorph,
                    poserOverrides = poser,
                    poserPositionOverrides = poserPos,
                    collisionPlane = o.collisionPlane,
                    avatarWorldPos = pos,
                    indexedJointPosOverrides = existing.indexedJointPosOverrides,
                    useWorkspaceAnim = useWorkspaceAnim,
                    pelvisOffsetZ = existing.pelvisOffsetZ,
                )
                existing.poseRevision++
                existing.lastSkinNanos = nowNanos
            }
        }
    }

    private fun stepAnimationsInto(
        player: AnimationPlayer,
        animSequences: List<Pair<UUID, Int>>,
        nowSec: Float,
        workspace: AvatarPoseWorkspace,
    ) {
        if (animFetcher == null) return
        player.syncActiveSequenced(animSequences, nowSec)
        if (!player.hasTracks()) return
        val _ = player.evaluateInto(nowSec, workspace, resolveAnim)
    }

    fun stateFor(avatarLocalId: Long): AvatarState? = states[avatarLocalId]
    fun poseFor(avatarLocalId: Long): AvatarPose? = states[avatarLocalId]?.pose

    /**
     * Resolve the parametric vertical eye offset (meters from avatar bounding-box center)
     * identically for both Filament and OpenGL ES renderers.
     */
    fun eyeOffsetZ(avatar: SimObject?, scene: SceneStore, isSeated: Boolean = false): Float {
        val scaleZ = avatar?.scale?.z ?: AvatarRig.REST_HEIGHT
        val state = avatar?.let { states[it.localId] }
        val appearance = avatar?.let { scene.avatarAppearance(it.fullId) }
        val vpBytes = appearance?.visualParams ?: EMPTY_BYTES
        val shapeMorph = if (avatar == null) {
            null
        } else if (
            state != null &&
            (
                vpBytes === state.cachedVisualParams ||
                    (vpBytes.contentHashCode() == state.cachedParamsHash && vpBytes.contentEquals(state.cachedVisualParams))
                )
        ) {
            state.shapeMorph
        } else if (vpBytes.isNotEmpty()) {
            VisualParams.decode(vpBytes)
        } else {
            null
        }
        val indexedJointPosOverrides = if (state != null) {
            state.indexedJointPosOverrides
        } else {
            avatar?.let { avatarJointOverrides[it.localId] }
                ?.takeIf { it.isNotEmpty() }
                ?.let { IndexedJointPosOverrides.fromMap(it) }
        }
        val hoverZ = VisualParams.effectiveHoverHeightZ(
            appearance?.hoverHeight?.z ?: 0f,
            shapeMorph?.shapeHoverZ ?: 0f,
        )
        val motion = state?.motion
            ?: if (isSeated) AvatarMotionPose.SIT else AvatarMotionPose.STAND
        val pelvisOffsetZ = state?.pelvisOffsetZ
            ?: avatar?.let { avatarPelvisOffsets[it.localId] }
            ?: 0f
        return AvatarRig.eyeOffsetZ(
            avatarScaleZ = scaleZ,
            hoverZ = hoverZ,
            motion = motion,
            pelvisOffsetZ = pelvisOffsetZ,
            shapeMorph = shapeMorph,
            indexedJointPosOverrides = indexedJointPosOverrides,
        )
    }
    fun animeshStateFor(objectLocalId: Long): AnimeshState? = animeshStates[objectLocalId]
    fun animeshPoseFor(objectLocalId: Long): AvatarPose? = animeshStates[objectLocalId]?.pose
    fun animeshPoseRevision(objectLocalId: Long): Long = animeshStates[objectLocalId]?.poseRevision ?: -1L
    fun isJellyDolled(avatarLocalId: Long): Boolean = states[avatarLocalId]?.jellyDolled == true
    fun jellyDollCount(): Int = states.values.count { it.jellyDolled }
    fun complexityReportFor(avatarFullId: UUID): AvatarComplexityReport? = states.values.firstOrNull { it.fullId == avatarFullId }?.complexity
    fun selfComplexityReport(): AvatarComplexityReport? = states.values.firstOrNull { it.cachedIsSelf }?.complexity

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

    /**
     * Evaluate posed local-space union bounds `[cx, cy, cz, hx, hy, hz]` into [outCenterHalfExtents]
     * (length >= [MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE]) from precomputed [jointBounds] and a
     * flattened bone palette [flatPalette], in O(activeJoints) time with zero heap allocations.
     */
    fun evaluatePosedBounds(
        jointBounds: MeshSkinner.JointBounds,
        flatPalette: FloatArray,
        outCenterHalfExtents: FloatArray,
        margin: Float = MeshSkinner.DEFAULT_POSED_BOUNDS_MARGIN,
    ): Boolean = MeshSkinner.evaluatePosedBounds(
        jointBounds = jointBounds,
        flatPalette = flatPalette,
        outCenterHalfExtents = outCenterHalfExtents,
        margin = margin,
    )

    /** Reusable scratch output for [attachmentWorldTransformInto] to avoid per-call allocations. */
    class AttachmentWorldTransformScratch {
        var px: Float = 0f
        var py: Float = 0f
        var pz: Float = 0f
        var qx: Float = 0f
        var qy: Float = 0f
        var qz: Float = 0f
        var qw: Float = 1f
        var sx: Float = 1f
        var sy: Float = 1f
        var sz: Float = 1f
        internal val boneScratch = FloatArray(7)
    }

    /**
     * Reusable per-frame cache storing each owner avatar's [SimObject], interpolated world
     * transform, and active [AvatarState.poseRevision] so avatars with many worn attachments
     * only interpolate their owner transform once per frame.
     */
    class OwnerTransformCache {
        class Entry {
            var frameStamp: Long = -1L
            var valid: Boolean = false
            var avatar: SimObject? = null
            var worldPos: Vec3 = Vec3.ZERO
            var worldRot: Quat = Quat.IDENTITY
            var poseRevision: Long = -1L
        }

        private val entries = HashMap<Long, Entry>()
        private var frameStamp: Long = 0L

        fun beginFrame() {
            frameStamp++
            if (entries.size > MAX_CACHED_OWNERS) {
                entries.clear()
            }
        }

        fun clear() {
            entries.clear()
            frameStamp = 0L
        }

        fun resolve(
            ownerLocalId: Long,
            scene: SceneStore,
            coordinator: SharedAvatarPoseCoordinator,
            nowNanos: Long,
        ): Entry? {
            val existing = entries[ownerLocalId]
            if (existing != null && existing.frameStamp == frameStamp) {
                return if (existing.valid) existing else null
            }
            val entry = existing ?: Entry().also { entries[ownerLocalId] = it }
            entry.frameStamp = frameStamp
            val owner = scene.get(ownerLocalId)?.takeIf { it.isAvatar }
            if (owner == null) {
                entry.valid = false
                entry.avatar = null
                return null
            }
            val wt = scene.interpolatedWorldTransform(owner, nowNanos)
            if (wt == null) {
                entry.valid = false
                entry.avatar = null
                return null
            }
            entry.valid = true
            entry.avatar = owner
            entry.worldPos = wt.first
            entry.worldRot = wt.second
            entry.poseRevision = coordinator.stateFor(ownerLocalId)?.poseRevision ?: -1L
            return entry
        }

        private companion object {
            const val MAX_CACHED_OWNERS = 256
        }
    }

    fun attachmentWorldTransform(
        avatar: SimObject,
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        attachRoot: SimObject,
        member: SimObject,
        scene: SceneStore,
        isRigged: Boolean,
        isAnimesh: Boolean = false,
    ): Triple<Vec3, Quat, Vec3>? {
        if (isRigged && !isAnimesh) return Triple(avatarWorldPos, avatarWorldRot, UNIT_SCALE)
        val pose = states[avatar.localId]?.pose ?: AvatarRig.computePose(avatar.scale.z)
        val (bonePos, boneRot) = pose.attachmentTransform(attachRoot.attachmentPoint)
        val (relPos, relRot) = if (isAnimesh || member.localId == attachRoot.localId) {
            attachRoot.position to attachRoot.rotation
        } else {
            scene.relativeTransform(member, attachRoot) ?: return null
        }
        val finalLocalPos = bonePos + boneRot.rotate(relPos)
        val finalLocalRot = boneRot * relRot
        val worldPos = avatarWorldPos + avatarWorldRot.rotate(finalLocalPos)
        val worldRot = avatarWorldRot * finalLocalRot
        val scale = if (isAnimesh) {
            UNIT_SCALE
        } else {
            Vec3(abs(member.scale.x), abs(member.scale.y), abs(member.scale.z))
        }
        return Triple(worldPos, worldRot, scale)
    }

    /**
     * Allocation-free variant of [attachmentWorldTransform] writing the result into [out].
     * Returns `false` without mutating [out]'s output fields if [member]'s linkset parent chain
     * does not reach [attachRoot] within 8 hops.
     */
    fun attachmentWorldTransformInto(
        avatar: SimObject,
        avatarWorldPos: Vec3,
        avatarWorldRot: Quat,
        attachRoot: SimObject,
        member: SimObject,
        scene: SceneStore,
        isRigged: Boolean,
        out: AttachmentWorldTransformScratch,
        isAnimesh: Boolean = false,
    ): Boolean {
        if (isRigged && !isAnimesh) {
            out.px = avatarWorldPos.x
            out.py = avatarWorldPos.y
            out.pz = avatarWorldPos.z
            out.qx = avatarWorldRot.x
            out.qy = avatarWorldRot.y
            out.qz = avatarWorldRot.z
            out.qw = avatarWorldRot.w
            out.sx = 1f
            out.sy = 1f
            out.sz = 1f
            return true
        }
        val pose = states[avatar.localId]?.pose ?: AvatarRig.computePose(avatar.scale.z)
        val bone = out.boneScratch
        pose.attachmentTransformInto(attachRoot.attachmentPoint, bone)
        val bonePx = bone[0]
        val bonePy = bone[1]
        val bonePz = bone[2]
        val boneQx = bone[3]
        val boneQy = bone[4]
        val boneQz = bone[5]
        val boneQw = bone[6]

        var relPx: Float
        var relPy: Float
        var relPz: Float
        var relQx: Float
        var relQy: Float
        var relQz: Float
        var relQw: Float
        if (isAnimesh || member.localId == attachRoot.localId) {
            relPx = attachRoot.position.x
            relPy = attachRoot.position.y
            relPz = attachRoot.position.z
            relQx = attachRoot.rotation.x
            relQy = attachRoot.rotation.y
            relQz = attachRoot.rotation.z
            relQw = attachRoot.rotation.w
        } else {
            relPx = member.position.x
            relPy = member.position.y
            relPz = member.position.z
            relQx = member.rotation.x
            relQy = member.rotation.y
            relQz = member.rotation.z
            relQw = member.rotation.w
            var cur = member
            var depth = 0
            while (cur.localId != attachRoot.localId) {
                val p = scene.get(cur.parentId) ?: return false
                val pqx = p.rotation.x
                val pqy = p.rotation.y
                val pqz = p.rotation.z
                val pqw = p.rotation.w
                val tx = 2f * (pqy * relPz - pqz * relPy)
                val ty = 2f * (pqz * relPx - pqx * relPz)
                val tz = 2f * (pqx * relPy - pqy * relPx)
                val nextPx = p.position.x + relPx + pqw * tx + (pqy * tz - pqz * ty)
                val nextPy = p.position.y + relPy + pqw * ty + (pqz * tx - pqx * tz)
                val nextPz = p.position.z + relPz + pqw * tz + (pqx * ty - pqy * tx)
                val nextQx = pqw * relQx + pqx * relQw + pqy * relQz - pqz * relQy
                val nextQy = pqw * relQy - pqx * relQz + pqy * relQw + pqz * relQx
                val nextQz = pqw * relQz + pqx * relQy - pqy * relQx + pqz * relQw
                val nextQw = pqw * relQw - pqx * relQx - pqy * relQy - pqz * relQz
                relPx = nextPx
                relPy = nextPy
                relPz = nextPz
                relQx = nextQx
                relQy = nextQy
                relQz = nextQz
                relQw = nextQw
                cur = p
                if (++depth > 8) return false
            }
        }

        val btx = 2f * (boneQy * relPz - boneQz * relPy)
        val bty = 2f * (boneQz * relPx - boneQx * relPz)
        val btz = 2f * (boneQx * relPy - boneQy * relPx)
        val localPx = bonePx + relPx + boneQw * btx + (boneQy * btz - boneQz * bty)
        val localPy = bonePy + relPy + boneQw * bty + (boneQz * btx - boneQx * btz)
        val localPz = bonePz + relPz + boneQw * btz + (boneQx * bty - boneQy * btx)

        val localQx = boneQw * relQx + boneQx * relQw + boneQy * relQz - boneQz * relQy
        val localQy = boneQw * relQy - boneQx * relQz + boneQy * relQw + boneQz * relQx
        val localQz = boneQw * relQz + boneQx * relQy - boneQy * relQx + boneQz * relQw
        val localQw = boneQw * relQw - boneQx * relQx - boneQy * relQy - boneQz * relQz

        val aqx = avatarWorldRot.x
        val aqy = avatarWorldRot.y
        val aqz = avatarWorldRot.z
        val aqw = avatarWorldRot.w
        val atx = 2f * (aqy * localPz - aqz * localPy)
        val aty = 2f * (aqz * localPx - aqx * localPz)
        val atz = 2f * (aqx * localPy - aqy * localPx)
        out.px = avatarWorldPos.x + localPx + aqw * atx + (aqy * atz - aqz * aty)
        out.py = avatarWorldPos.y + localPy + aqw * aty + (aqz * atx - aqx * atz)
        out.pz = avatarWorldPos.z + localPz + aqw * atz + (aqx * aty - aqy * atx)

        out.qx = aqw * localQx + aqx * localQw + aqy * localQz - aqz * localQy
        out.qy = aqw * localQy - aqx * localQz + aqy * localQw + aqz * localQx
        out.qz = aqw * localQz + aqx * localQy - aqy * localQx + aqz * localQw
        out.qw = aqw * localQw - aqx * localQx - aqy * localQy - aqz * localQz

        if (isAnimesh) {
            out.sx = 1f
            out.sy = 1f
            out.sz = 1f
        } else {
            out.sx = abs(member.scale.x)
            out.sy = abs(member.scale.y)
            out.sz = abs(member.scale.z)
        }
        return true
    }

    private fun resolveSeatedMotion(avatar: SimObject, raw: AvatarMotionPose): AvatarMotionPose {
        if (avatar.parentId == 0L) return raw
        return when (raw) {
            AvatarMotionPose.STAND, AvatarMotionPose.WALK, AvatarMotionPose.RUN -> AvatarMotionPose.SIT
            else -> raw
        }
    }

    /**
     * Resolve effective bone rotation and position overrides with strict precedence:
     * 1. Active Poser Studio edits ([selfPoserOverrides] / [selfPoserPositionOverrides]) win per bone.
     * 2. Live camera facial tracking ([selfLiveFaceOverrides]) takes priority over voice lip-sync on self.
     * 3. Voice lip-sync ([voiceOverride]) drives self when camera tracking is idle/paused, and drives
     *    nearby visible in-range speakers directly.
     */
    private fun resolveEffectiveBoneOverrides(
        isSelf: Boolean,
        voiceOverride: LiveFacialOverride?,
    ): Pair<Map<String, Quat>, Map<String, Vec3>> {
        if (!isSelf) {
            return if (voiceOverride == null || voiceOverride.isEmpty) {
                EMPTY_ROT_OVERRIDES to EMPTY_POS_OVERRIDES
            } else {
                voiceOverride.rotations to voiceOverride.positions
            }
        }
        val liveFace = selfLiveFaceOverrides
        val activeLiveLayer = if (!liveFace.isEmpty) liveFace else (voiceOverride ?: LiveFacialOverride.EMPTY)
        val poserRot = selfPoserOverrides
        val poserPos = selfPoserPositionOverrides
        if (activeLiveLayer.isEmpty) {
            return poserRot to poserPos
        }
        if (poserRot.isEmpty() && poserPos.isEmpty()) {
            return activeLiveLayer.rotations to activeLiveLayer.positions
        }
        val mergedRot = if (activeLiveLayer.rotations.isEmpty()) {
            poserRot
        } else if (poserRot.isEmpty()) {
            activeLiveLayer.rotations
        } else {
            HashMap<String, Quat>(activeLiveLayer.rotations.size + poserRot.size).apply {
                putAll(activeLiveLayer.rotations)
                putAll(poserRot)
            }
        }
        val mergedPos = if (activeLiveLayer.positions.isEmpty()) {
            poserPos
        } else if (poserPos.isEmpty()) {
            activeLiveLayer.positions
        } else {
            HashMap<String, Vec3>(activeLiveLayer.positions.size + poserPos.size).apply {
                putAll(activeLiveLayer.positions)
                putAll(poserPos)
            }
        }
        return mergedRot to mergedPos
    }

    fun clear() {
        states.clear()
        animeshStates.clear()
        avatarJointOverrides.clear()
        animeshJointOverrides.clear()
        avatarPelvisOffsets.clear()
        animeshPelvisOffsets.clear()
        seen.clear()
        seenAnimesh.clear()
        selfLiveFaceOverrides = LiveFacialOverride.EMPTY
        voiceLipSyncOverrides = emptyMap()
        publishSelfComplexity(null)
    }

    private fun hasAnyMeshAttachment(attachments: List<SimObject>): Boolean {
        for (i in attachments.indices) {
            if (attachments[i].sculpt?.kind == SculptKind.MESH) return true
        }
        return false
    }

    private fun distanceSquared(pos: Vec3, cameraPos: Vec3?): Float {
        if (cameraPos == null) return 0f
        val cx = pos.x - cameraPos.x
        val cy = pos.y - cameraPos.y
        val cz = pos.z - cameraPos.z
        return cx * cx + cy * cy + cz * cz
    }

    private fun resolveSkinCadenceNs(
        baseCadenceNs: Long,
        isSelf: Boolean,
        isJellyDolled: Boolean,
        camDistSq: Float,
        batterySaverEnabled: Boolean,
        governorTier: AdaptiveFrameGovernor.BudgetTier,
    ): Long {
        if (isSelf) return baseCadenceNs
        val tierMultiplier = nonSelfCadenceMultiplier(batterySaverEnabled, governorTier)
        return when {
            isJellyDolled -> JELLYDOLL_SKIN_INTERVAL_NS * tierMultiplier
            camDistSq > FAR_CADENCE_DISTANCE_SQ -> baseCadenceNs * 3L * tierMultiplier
            camDistSq > MID_CADENCE_DISTANCE_SQ -> baseCadenceNs * 2L * tierMultiplier
            else -> baseCadenceNs * tierMultiplier
        }
    }

    private fun nonSelfCadenceMultiplier(
        batterySaverEnabled: Boolean,
        governorTier: AdaptiveFrameGovernor.BudgetTier,
    ): Long = when {
        batterySaverEnabled || governorTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE -> 3L
        governorTier == AdaptiveFrameGovernor.BudgetTier.BALANCED -> 2L
        else -> 1L
    }

    companion object {
        private val EMPTY_ROT_OVERRIDES: Map<String, Quat> = emptyMap()
        private val EMPTY_POS_OVERRIDES: Map<String, Vec3> = emptyMap()

        /** Invalid sentinel for cached attachment transform signatures on drawn objects. */
        const val INVALID_ATTACHMENT_TRANSFORM_SIGNATURE: Long = Long.MIN_VALUE

        private const val FNV_OFFSET_BASIS = -3750763034362895579L
        private const val FNV_PRIME = 1099511628211L

        private fun mixInt(h: Long, v: Int): Long = (h xor (v.toLong() and 0xffffffffL)) * FNV_PRIME

        private fun mixLong(h: Long, v: Long): Long = (h xor v) * FNV_PRIME

        private fun mixFloat(h: Long, v: Float): Long = mixInt(h, if (v == 0f) 0 else v.toBits())

        private fun mixVec3(h: Long, v: Vec3): Long = mixFloat(mixFloat(mixFloat(h, v.x), v.y), v.z)

        private fun mixQuat(h: Long, q: Quat): Long = mixFloat(mixFloat(mixFloat(mixFloat(h, q.x), q.y), q.z), q.w)

        /**
         * Compute a 64-bit input signature for [attachmentWorldTransformInto] covering the owner
         * avatar's interpolated world transform, [ownerPoseRevision], [attachRoot.attachmentPoint],
         * attachment local transform, and (for linkset child prims) all ancestor transforms up to
         * [attachRoot]. Returns [INVALID_ATTACHMENT_TRANSFORM_SIGNATURE] when a child prim's parent
         * chain is broken or exceeds 8 hops.
         */
        fun attachmentTransformSignature(
            avatar: SimObject,
            avatarWorldPos: Vec3,
            avatarWorldRot: Quat,
            ownerPoseRevision: Long,
            attachRoot: SimObject,
            member: SimObject,
            scene: SceneStore,
            isRigged: Boolean,
            isAnimesh: Boolean = false,
        ): Long {
            var h = FNV_OFFSET_BASIS
            h = mixInt(h, (if (isRigged) 1 else 0) or (if (isAnimesh) 2 else 0))
            h = mixVec3(h, avatarWorldPos)
            h = mixQuat(h, avatarWorldRot)
            if (isRigged && !isAnimesh) {
                h = h xor (h ushr 33)
                return if (h == INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                    INVALID_ATTACHMENT_TRANSFORM_SIGNATURE + 1L
                } else {
                    h
                }
            }
            h = mixLong(h, ownerPoseRevision)
            if (ownerPoseRevision < 0L) {
                h = mixFloat(h, avatar.scale.z)
            }
            h = mixLong(h, attachRoot.localId)
            h = mixInt(h, attachRoot.attachmentPoint)
            if (isAnimesh || member.localId == attachRoot.localId) {
                h = mixVec3(h, attachRoot.position)
                h = mixQuat(h, attachRoot.rotation)
            } else {
                var cur = member
                var depth = 0
                while (true) {
                    h = mixLong(h, cur.localId)
                    h = mixVec3(h, cur.position)
                    h = mixQuat(h, cur.rotation)
                    if (cur.localId == attachRoot.localId) break
                    val p = scene.get(cur.parentId) ?: return INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
                    cur = p
                    if (++depth > 8) return INVALID_ATTACHMENT_TRANSFORM_SIGNATURE
                }
            }
            if (!isAnimesh) {
                h = mixVec3(h, member.scale)
            }
            h = h xor (h ushr 33)
            return if (h == INVALID_ATTACHMENT_TRANSFORM_SIGNATURE) {
                INVALID_ATTACHMENT_TRANSFORM_SIGNATURE + 1L
            } else {
                h
            }
        }

        private val UNIT_SCALE = Vec3(1f, 1f, 1f)
        private val EMPTY_BYTES = ByteArray(0)
        private val DEFAULT_TRIANGLE_LOOKUP: (SimObject) -> Int = AvatarComplexity::defaultTriangleEstimate
        private const val UNVERSIONED = -1L
        private const val NO_READY_FILTER_VERSION = -2L
        private const val NO_PBR_VERSION = -3L
        private const val NO_MESH_TRIANGLE_VERSION = -4L
        private const val SELF_ACTIVE_SKIN_INTERVAL_NS = 16_000_000L
        private const val SELF_BATTERY_SAVER_SKIN_INTERVAL_NS = 33_000_000L
        private const val ACTIVE_SKIN_INTERVAL_NS = 33_000_000L
        private const val IDLE_SKIN_INTERVAL_NS = 100_000_000L
        private const val JELLYDOLL_SKIN_INTERVAL_NS = 250_000_000L
        private const val MID_CADENCE_DISTANCE_SQ = 16f * 16f
        private const val FAR_CADENCE_DISTANCE_SQ = 32f * 32f
        private const val DEFAULT_MAX_SKIN_DISTANCE_METERS = 96f
    }
}
