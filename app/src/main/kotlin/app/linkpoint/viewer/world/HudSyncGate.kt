package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudExtents
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import java.util.UUID

/**
 * Reusable zero-allocation layout cache and 4x4 matrix scratch buffer for a single HUD slot.
 * Writes directly into [fitMatrixScratch] via [HudLayout.fitMatrix] only when one of the layout
 * inputs changes.
 */
internal class HudSlotLayoutState {
    val fitMatrixScratch = FloatArray(16)
    private var hasCachedLayout = false
    private var cachedExtents: HudExtents? = null
    private var cachedScaleFactor = Float.NaN
    private var cachedOffsetX = Float.NaN
    private var cachedOffsetY = Float.NaN
    private var cachedPaddingH = Float.NaN
    private var cachedPaddingTop = Float.NaN
    private var cachedPaddingBottom = Float.NaN
    private var cachedAttachmentPoint = Int.MIN_VALUE
    private var cachedAspect = Float.NaN
    private var cachedOrderIndex = Int.MIN_VALUE
    private var cachedZStep = Float.NaN
    private var cachedMaxDepth = Float.NaN

    /**
     * Recomputes [fitMatrixScratch] if any layout input changed since the previous call.
     * Returns [fitMatrixScratch] when updated, or `null` when the cached transform is still valid.
     */
    fun updateIfNeeded(
        extents: HudExtents,
        transform: HudLayoutTransform,
        attachmentPoint: Int,
        aspect: Float,
        orderIndex: Int,
        zStep: Float = SharedHudPassCoordinator.HUD_LAYER_Z_STEP,
        maxDepth: Float = SharedHudPassCoordinator.HUD_LAYER_MAX_DEPTH,
    ): FloatArray? {
        if (hasCachedLayout &&
            cachedExtents == extents &&
            cachedScaleFactor == transform.scaleFactor &&
            cachedOffsetX == transform.offsetX &&
            cachedOffsetY == transform.offsetY &&
            cachedPaddingH == transform.paddingH &&
            cachedPaddingTop == transform.paddingTop &&
            cachedPaddingBottom == transform.paddingBottom &&
            cachedAttachmentPoint == attachmentPoint &&
            cachedAspect == aspect &&
            cachedOrderIndex == orderIndex &&
            cachedZStep == zStep &&
            cachedMaxDepth == maxDepth
        ) {
            return null
        }
        val point = AttachmentPoint.of(attachmentPoint)
        val matrix = HudLayout.fitMatrix(
            extents = extents,
            userScale = transform.scaleFactor,
            offsetH = transform.offsetX,
            offsetV = transform.offsetY,
            out = fitMatrixScratch,
            anchorY = point?.anchorY ?: 0f,
            anchorZ = point?.anchorZ ?: 0f,
            aspect = aspect,
            zOffset = orderIndex * zStep,
            maxDepth = maxDepth,
            paddingH = transform.paddingH,
            paddingTop = transform.paddingTop,
            paddingBottom = transform.paddingBottom,
        )
        cachedExtents = extents
        cachedScaleFactor = transform.scaleFactor
        cachedOffsetX = transform.offsetX
        cachedOffsetY = transform.offsetY
        cachedPaddingH = transform.paddingH
        cachedPaddingTop = transform.paddingTop
        cachedPaddingBottom = transform.paddingBottom
        cachedAttachmentPoint = attachmentPoint
        cachedAspect = aspect
        cachedOrderIndex = orderIndex
        cachedZStep = zStep
        cachedMaxDepth = maxDepth
        hasCachedLayout = true
        return matrix
    }

    fun invalidate() {
        hasCachedLayout = false
        cachedExtents = null
    }
}

/**
 * Dirty-flag and version-gated state machine for [HudRenderer.sync].
 *
 * Tracks scene structural version, [MultiHudState.stateRevision], viewport aspect, applied-texture
 * invalidation, and pending HUD asset retries so steady-state frames return in O(1) time with zero
 * heap allocations.
 */
internal class HudSyncGate {
    var lastStructuralVersion: Long = Long.MIN_VALUE
        private set
    var lastHudStateRevision: Long = Long.MIN_VALUE
        private set
    var lastAspect: Float = Float.NaN
        private set
    var texturesDirty: Boolean = false
        private set
    var hasPendingHudAssets: Boolean = false
        private set
    var lastVisibleIds: List<Long> = emptyList()
        private set

    var structuralChanged: Boolean = false
        private set
    var hudStateChanged: Boolean = false
        private set
    var aspectChanged: Boolean = false
        private set
    var texturesInvalidated: Boolean = false
        private set
    var mediaFrameCreatedThisFrame: Boolean = false
        private set
    var allowStreamPollThisFrame: Boolean = false
        private set
    var motionOverflowed: Boolean = false
        private set

    fun markTexturesDirty() {
        texturesDirty = true
    }

    fun recordIdleEmpty(
        structuralVersion: Long,
        hudStateRevision: Long,
        aspect: Float,
    ) {
        lastStructuralVersion = structuralVersion
        lastHudStateRevision = hudStateRevision
        lastAspect = aspect
        texturesDirty = false
        hasPendingHudAssets = false
        lastVisibleIds = emptyList()
    }

    /**
     * Evaluates all dirty triggers for the current frame.
     * Returns `false` when nothing affecting visible HUDs changed and `sync()` can return in O(1).
     */
    fun shouldRunSync(
        structuralVersion: Long,
        hudStateRevision: Long,
        aspect: Float,
        mediaFrameCreated: Boolean,
        allowStreamPoll: Boolean,
        motionOverflow: Boolean,
        anyMotionHit: Boolean,
    ): Boolean {
        val sChanged = structuralVersion != lastStructuralVersion
        val hChanged = hudStateRevision != lastHudStateRevision
        val aChanged = aspect != lastAspect
        val tInvalidated = texturesDirty
        val streamPollDue = hasPendingHudAssets && allowStreamPoll

        structuralChanged = sChanged
        hudStateChanged = hChanged
        aspectChanged = aChanged
        texturesInvalidated = tInvalidated
        mediaFrameCreatedThisFrame = mediaFrameCreated
        allowStreamPollThisFrame = allowStreamPoll
        motionOverflowed = motionOverflow

        return sChanged ||
            hChanged ||
            aChanged ||
            tInvalidated ||
            mediaFrameCreated ||
            streamPollDue ||
            motionOverflow ||
            anyMotionHit
    }

    /** Whether a slot must walk `SceneStore.members()` and recompute its linkset fingerprint. */
    fun shouldInspectSlotStructure(
        slotExisted: Boolean,
        slotIncomplete: Boolean,
        slotHasExtents: Boolean,
        slotMotionDirty: Boolean,
    ): Boolean {
        if (!slotExisted || !slotHasExtents) return true
        if (structuralChanged || motionOverflowed || slotMotionDirty) return true
        if (slotIncomplete && allowStreamPollThisFrame) return true
        return false
    }

    /** Whether a slot must run `refreshTextures()` for its members on this frame. */
    fun shouldRefreshSlotTextures(
        slotRebuilt: Boolean,
        slotHasPendingTextures: Boolean,
    ): Boolean = structuralChanged ||
        texturesInvalidated ||
        mediaFrameCreatedThisFrame ||
        slotRebuilt ||
        (slotHasPendingTextures && allowStreamPollThisFrame)

    fun finishSync(
        structuralVersion: Long,
        hudStateRevision: Long,
        aspect: Float,
        visibleIds: List<Long>,
        anyPendingHudAssets: Boolean,
    ) {
        lastStructuralVersion = structuralVersion
        lastHudStateRevision = hudStateRevision
        lastAspect = aspect
        texturesDirty = false
        hasPendingHudAssets = anyPendingHudAssets
        lastVisibleIds = visibleIds
    }

    companion object {
        /**
         * Returns `true` when any face on a HUD prim still has a desired texture replacement,
         * an active low-res preview mip, a non-null PBR material asset missing from the cache,
         * or an in-flight legacy `RenderMaterials` fetch.
         */
        fun hasPendingTextures(
            desiredBase: Array<UUID?>,
            desiredNormal: Array<UUID?>,
            desiredMr: Array<UUID?>,
            desiredEmissive: Array<UUID?>,
            appliedPreview: BooleanArray,
            appliedPbrPreview: BooleanArray,
            materialIds: List<UUID>,
            isMaterialPresent: (UUID) -> Boolean,
            faceAppearances: List<FaceAppearance?> = emptyList(),
            isLegacyMaterialPending: (UUID) -> Boolean = { false },
        ): Boolean {
            for (i in desiredBase.indices) {
                if (desiredBase[i] != null) return true
            }
            for (i in desiredNormal.indices) {
                if (desiredNormal[i] != null) return true
            }
            for (i in desiredMr.indices) {
                if (desiredMr[i] != null) return true
            }
            for (i in desiredEmissive.indices) {
                if (desiredEmissive[i] != null) return true
            }
            for (i in appliedPreview.indices) {
                if (appliedPreview[i]) return true
            }
            for (i in appliedPbrPreview.indices) {
                if (appliedPbrPreview[i]) return true
            }
            for (i in materialIds.indices) {
                val matId = materialIds[i]
                if (matId != FaceAppearance.NULL_ID && !isMaterialPresent(matId)) return true
            }
            for (i in faceAppearances.indices) {
                val legacyMatId = faceAppearances[i]?.materialId
                if (legacyMatId != null && legacyMatId != FaceAppearance.NULL_ID && isLegacyMaterialPending(legacyMatId)) {
                    return true
                }
            }
            return false
        }
    }
}
