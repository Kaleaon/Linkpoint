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
        val poseWorkspace: AvatarPoseWorkspace = AvatarPoseWorkspace(),
        var overridesDirty: Boolean = false,
        var wasInFrustum: Boolean = true,
        var wasOwnerJellyDolled: Boolean = false,
    )

    private val states = HashMap<Long, AvatarState>()
    private val animeshStates = HashMap<Long, AnimeshState>()
    private val avatarJointOverrides = HashMap<Long, Map<String, Vec3>>()
    private val animeshJointOverrides = HashMap<Long, Map<String, Vec3>>()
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
        animeshSkins: Map<Long, List<LlMesh.MeshSkin>>,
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
        for ((animeshRootId, skins) in animeshSkins) {
            val overrides = AvatarRig.extractJointPositionOverrides(skins)
            if (overrides.isNotEmpty()) nextAnimesh[animeshRootId] = overrides
        }
        animeshJointOverrides.clear()
        animeshJointOverrides.putAll(nextAnimesh)
        for ((animeshRootId, st) in animeshStates) {
            val overrides = animeshJointOverrides[animeshRootId].orEmpty()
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
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = UNVERSIONED,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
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
        triangleLookup: ((SimObject) -> Int)? = null,
        meshDecodeVersion: Long = UNVERSIONED,
        frustumCuller: FrustumCuller? = null,
        batterySaverEnabled: Boolean = false,
        governorTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        maxSkinDistanceMeters: Float = DEFAULT_MAX_SKIN_DISTANCE_METERS,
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
                )
            }
        }

        if (states.isNotEmpty()) states.keys.retainAll(seen)
        if (animeshStates.isNotEmpty()) animeshStates.keys.retainAll(seenAnimesh)
        if (avatarJointOverrides.isNotEmpty()) avatarJointOverrides.keys.retainAll(seen)
        if (animeshJointOverrides.isNotEmpty()) animeshJointOverrides.keys.retainAll(seenAnimesh)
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
    ) {
        val attachRoot = scene.attachmentRoot(o)
        val ownerAvatar = attachRoot?.let { scene.get(it.parentId) }?.takeIf { it.isAvatar }
        val pos = ownerAvatar?.let { scene.interpolatedWorldTransform(it, nowNanos)?.first }
            ?: scene.interpolatedWorldTransform(o, nowNanos)?.first
            ?: o.position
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
        if (st == null) {
            val player = AnimationPlayer()
            val workspace = AvatarPoseWorkspace()
            val indexedOverrides = IndexedJointPosOverrides.fromMap(overrides)
            val useWorkspaceAnim = !ownerJellyDolled && inFrustum && animFetcher != null && activeAnimSequences.isNotEmpty()
            if (useWorkspaceAnim) {
                AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
                stepAnimationsInto(player, activeAnimSequences, 0f, workspace)
            }
            val pose = AvatarRig.computeAnimeshPoseInto(
                workspace = workspace,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = useWorkspaceAnim,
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
                poseWorkspace = workspace,
                wasInFrustum = inFrustum,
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
            val animChanged = animRevision != st.cachedAnimRevision
            val hasAnims = st.animPlayer.hasTracks() || activeAnimSequences.isNotEmpty()
            val baseCadence = if (hasAnims) ACTIVE_SKIN_INTERVAL_NS else IDLE_SKIN_INTERVAL_NS
            val camDistSq = distanceSquared(pos, cameraPos)
            val cadence = resolveSkinCadenceNs(
                baseCadenceNs = baseCadence,
                isSelf = false,
                isJellyDolled = ownerJellyDolled,
                camDistSq = camDistSq,
                batterySaverEnabled = batterySaverEnabled,
                governorTier = governorTier,
            )
            val shouldRecompute = if (ownerJellyDolled) {
                reenteredFrustum || nowNanos - st.lastSkinNanos >= cadence
            } else {
                reenteredFrustum || unJellyDolled || st.overridesDirty || animChanged || nowNanos - st.lastSkinNanos >= cadence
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
    ) {
        val wt = scene.interpolatedWorldTransform(o, nowNanos) ?: return
        val pos = wt.first
        val appState = scene.avatarAppearance(o.fullId)
        val isSelf = ownAvatarId != null && o.fullId == ownAvatarId
        val maxSkinDistSq = maxSkinDistanceMeters * maxSkinDistanceMeters
        val structuralVer = scene.structuralVersion
        val settingsVer = complexitySettingsCounter.get()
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
            val report = AvatarComplexity.evaluate(
                avatar = o,
                bodyAttachments = attachments,
                triangleLookup = effectiveTriangleLookup,
                maxComplexity = maxAvatarComplexity,
                isSelf = isSelf,
                override = override,
            )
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
            val poser = if (isSelf) selfPoserOverrides else emptyMap()
            val hoverZ = appState?.hoverHeight?.z ?: 0f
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
                collisionPlane = o.collisionPlane,
                avatarWorldPos = pos,
                indexedJointPosOverrides = indexedOverrides,
                useWorkspaceAnim = useWorkspaceAnim,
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
            val arcDirty = structuralVer != existing.cachedArcStructuralVersion ||
                settingsVer != existing.cachedComplexitySettingsVersion ||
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
                    val report = AvatarComplexity.evaluate(
                        avatar = o,
                        bodyAttachments = attachments,
                        triangleLookup = effectiveTriangleLookup,
                        maxComplexity = maxAvatarComplexity,
                        isSelf = isSelf,
                        override = override,
                    )
                    existing.complexity = report
                    existing.jellyDolled = report.isJellyDoll
                    existing.hasMeshAttachments = hasAnyMeshAttachment(attachments)
                    existing.cachedArcStructuralVersion = structuralVer
                    existing.cachedComplexitySettingsVersion = settingsVer
                    existing.cachedMeshDecodeVersion = effectiveMeshDecodeVer
                    existing.cachedIsSelf = isSelf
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

            val shouldRecompute = reenteredFrustum || reenteredSkinRange || unJellyDolled ||
                motionChanged || morphChanged || hoverChanged || scaleChanged || planeChanged ||
                existing.overridesDirty || nowNanos - existing.lastSkinNanos >= cadence

            if (shouldRecompute) {
                existing.overridesDirty = false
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
                val poser = if (isSelf) selfPoserOverrides else emptyMap()
                existing.pose = AvatarRig.computePoseInto(
                    workspace = existing.poseWorkspace,
                    avatarScaleZ = scaleZ,
                    hoverZ = hoverZ,
                    motion = motion,
                    phaseSeconds = existing.phaseSeconds,
                    shapeMorph = existing.shapeMorph,
                    poserOverrides = poser,
                    collisionPlane = o.collisionPlane,
                    avatarWorldPos = pos,
                    indexedJointPosOverrides = existing.indexedJointPosOverrides,
                    useWorkspaceAnim = useWorkspaceAnim,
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

    private companion object {
        val UNIT_SCALE = Vec3(1f, 1f, 1f)
        val EMPTY_BYTES = ByteArray(0)
        val DEFAULT_TRIANGLE_LOOKUP: (SimObject) -> Int = AvatarComplexity::defaultTriangleEstimate
        const val UNVERSIONED = -1L
        const val NO_READY_FILTER_VERSION = -2L
        const val NO_PBR_VERSION = -3L
        const val NO_MESH_TRIANGLE_VERSION = -4L
        const val SELF_ACTIVE_SKIN_INTERVAL_NS = 16_000_000L
        const val SELF_BATTERY_SAVER_SKIN_INTERVAL_NS = 33_000_000L
        const val ACTIVE_SKIN_INTERVAL_NS = 33_000_000L
        const val IDLE_SKIN_INTERVAL_NS = 100_000_000L
        const val JELLYDOLL_SKIN_INTERVAL_NS = 250_000_000L
        const val MID_CADENCE_DISTANCE_SQ = 16f * 16f
        const val FAR_CADENCE_DISTANCE_SQ = 32f * 32f
        const val DEFAULT_MAX_SKIN_DISTANCE_METERS = 96f
    }
}
