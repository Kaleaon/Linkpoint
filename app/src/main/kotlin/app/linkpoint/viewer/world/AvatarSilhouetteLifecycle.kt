package app.linkpoint.viewer.world

/**
 * Pure-Kotlin lifecycle helpers for Filament avatar loading silhouettes and reveal overlays.
 *
 * Enforces two invariants in [WorldRenderer]:
 * 1. Live renderable primitives are always rebound to a replacement `MaterialInstance`
 *    *before* destroying a loading-phase silhouette `MaterialInstance` (preventing native
 *    use-after-free crashes in Filament).
 * 2. Reveal overlays include only visible (non-hidden) system avatar faces, tear themselves
 *    down when all faces are hidden, and rebuild whenever `appliedHidden` changes during
 *    `AvatarLoadPhase.REVEALING`.
 */
internal object AvatarSilhouetteLifecycle {
    const val LOADING_SILHOUETTE_PBR_FP: Int = -3

    enum class OverlaySyncAction {
        DESTROYED_ALL_HIDDEN,
        UPDATED_EXISTING,
        BUILT_NEW,
        REBUILT_FOR_MASK_CHANGE,
    }

    /**
     * Transition an avatar into JellyDoll rendering.
     *
     * Whenever JellyDoll has not yet been applied, or a loading silhouette material/face
     * binding is still present, [bindAllJellyDollFaces] runs first so no live primitive
     * references the silhouette material when [destroySilhouetteResources] frees it.
     */
    inline fun transitionToJellyDoll(
        appliedJellyDoll: Boolean,
        hasLoadingSilhouetteMaterial: Boolean,
        pbrFp: IntArray,
        crossinline bindAllJellyDollFaces: () -> Unit,
        crossinline destroySilhouetteResources: () -> Unit,
    ): Boolean {
        val needsRebind = !appliedJellyDoll ||
            hasLoadingSilhouetteMaterial ||
            pbrFp.any { it == LOADING_SILHOUETTE_PBR_FP }
        if (needsRebind) {
            bindAllJellyDollFaces()
        }
        destroySilhouetteResources()
        return needsRebind
    }

    /**
     * Rebind every face on an avatar renderable before releasing its loading-phase
     * silhouette `MaterialInstance`.
     *
     * Any face previously tagged with [LOADING_SILHOUETTE_PBR_FP] (or every face when a
     * loading silhouette material is still tracked) has its fingerprint invalidated to
     * [Int.MIN_VALUE] so [rebindFace] is guaranteed to bind a dressed, fallback, or hidden
     * material before [destroyLoadingSilhouetteMaterial] executes.
     */
    inline fun rebindFacesBeforeDestroyingLoadingSilhouette(
        faceCount: Int,
        pbrFp: IntArray,
        hasLoadingSilhouetteMaterial: Boolean,
        crossinline rebindFace: (faceIndex: Int) -> Unit,
        crossinline destroyLoadingSilhouetteMaterial: () -> Unit,
    ) {
        for (i in 0 until faceCount) {
            if (pbrFp[i] == LOADING_SILHOUETTE_PBR_FP || hasLoadingSilhouetteMaterial) {
                pbrFp[i] = Int.MIN_VALUE
            }
        }
        for (i in 0 until faceCount) {
            rebindFace(i)
        }
        destroyLoadingSilhouetteMaterial()
    }

    /**
     * Return the ordered face indices in `0 until faceCount` that are currently visible
     * (`!appliedHidden[i]`).
     */
    fun visibleFaceIndices(faceCount: Int, appliedHidden: BooleanArray): IntArray {
        var visibleCount = 0
        for (i in 0 until faceCount) {
            if (i >= appliedHidden.size || !appliedHidden[i]) {
                visibleCount++
            }
        }
        if (visibleCount == 0) return IntArray(0)
        val result = IntArray(visibleCount)
        var out = 0
        for (i in 0 until faceCount) {
            if (i >= appliedHidden.size || !appliedHidden[i]) {
                result[out++] = i
            }
        }
        return result
    }

    /**
     * Synchronize the reveal silhouette overlay against the avatar's current [appliedHidden]
     * face mask.
     */
    inline fun syncRevealOverlay(
        faceCount: Int,
        appliedHidden: BooleanArray,
        hasExistingOverlay: Boolean,
        existingHiddenMask: BooleanArray?,
        crossinline destroyExistingOverlay: () -> Unit,
        crossinline updateExistingOverlay: () -> Unit,
        crossinline buildOverlay: (visibleFaceIndices: IntArray, hiddenMaskSnapshot: BooleanArray) -> Unit,
    ): OverlaySyncAction {
        val visibleIndices = visibleFaceIndices(faceCount, appliedHidden)
        if (visibleIndices.isEmpty()) {
            if (hasExistingOverlay) {
                destroyExistingOverlay()
            }
            return OverlaySyncAction.DESTROYED_ALL_HIDDEN
        }
        val maskMatches = hasExistingOverlay &&
            existingHiddenMask != null &&
            existingHiddenMask.size == faceCount &&
            (0 until faceCount).all { i ->
                existingHiddenMask[i] == (i < appliedHidden.size && appliedHidden[i])
            }
        if (maskMatches) {
            updateExistingOverlay()
            return OverlaySyncAction.UPDATED_EXISTING
        }
        if (hasExistingOverlay) {
            destroyExistingOverlay()
        }
        val snapshot = BooleanArray(faceCount) { i -> i < appliedHidden.size && appliedHidden[i] }
        buildOverlay(visibleIndices, snapshot)
        return if (hasExistingOverlay) {
            OverlaySyncAction.REBUILT_FOR_MASK_CHANGE
        } else {
            OverlaySyncAction.BUILT_NEW
        }
    }

    /**
     * Synchronize an active reveal silhouette overlay's world transform and, when GPU-skinned
     * and the avatar's applied pose revision has changed, its GPU bone palette.
     *
     * Always invokes [copyTransform] so both GPU-skinned and CPU-skinned overlays track the
     * avatar's per-frame world transform. Invokes [uploadBones] only when [isGpuSkinned] is
     * true, [boneCount] is positive, and [overlayPoseRevision] differs from [drawnPoseRevision].
     *
     * @return the pose revision to store on the overlay after syncing (`drawnPoseRevision` when
     *   bones were uploaded, or `overlayPoseRevision` unchanged otherwise).
     */
    inline fun syncOverlayTransformAndBones(
        isGpuSkinned: Boolean,
        boneCount: Int,
        overlayPoseRevision: Long,
        drawnPoseRevision: Long,
        crossinline copyTransform: () -> Unit,
        crossinline uploadBones: () -> Unit,
    ): Long {
        copyTransform()
        if (isGpuSkinned && boneCount > 0 && overlayPoseRevision != drawnPoseRevision) {
            uploadBones()
            return drawnPoseRevision
        }
        return overlayPoseRevision
    }
}
