package app.linkpoint.core

import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.scene.SceneStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Live diagnostic counts for the self avatar displayed in the Avatar Health sheet.
 */
data class AvatarHealthSnapshot(
    val activeAnimationCount: Int = 0,
    val animatingObjectCount: Int = 0,
    val capturedControlCount: Int = 0,
    val grantedScriptObjectCount: Int = 0,
)

/**
 * Typed outcome for an Avatar Health recovery action, preserving structured counts for
 * locale-aware plural formatting in the UI layer without Android dependencies in `:core`.
 */
sealed interface AvatarHealthOutcome {
    data object Offline : AvatarHealthOutcome

    data object OfflineLocalSkeletonReset : AvatarHealthOutcome

    data object NoAnimationSelected : AvatarHealthOutcome

    data class StoppedActiveAnimations(
        val count: Int,
    ) : AvatarHealthOutcome

    data class StoppedAnimationsAndRevokedObjects(
        val stoppedAnimations: Int,
        val revokedObjects: Int,
    ) : AvatarHealthOutcome

    data object StoppedSingleAnimation : AvatarHealthOutcome

    data class StoppedSingleAnimationAndRevokedSource(
        val revokedSource: Boolean,
    ) : AvatarHealthOutcome

    data class RefreshedAttachments(
        val count: Int,
    ) : AvatarHealthOutcome

    data object RequestedAppearanceUpdate : AvatarHealthOutcome

    data object FullAvatarResetComplete : AvatarHealthOutcome
}

/**
 * Structured outcome of an Avatar Health recovery action.
 */
data class AvatarHealthActionResult(
    val success: Boolean,
    val offline: Boolean = false,
    val stoppedAnimations: Int = 0,
    val revokedObjects: Int = 0,
    val releasedControls: Boolean = false,
    val refreshedAttachments: Int = 0,
    val rebakedAppearance: Boolean = false,
    val outcome: AvatarHealthOutcome,
)

/**
 * Coordinates Firestorm / Official Second Life Viewer–parity Avatar Health recovery workflows:
 * - Stop Avatar Animations (`AgentAnimation` stop for all active animations)
 * - Stop Animations & Revoke Permissions (`AgentAnimation` + `RevokePermissions` + `ForceScriptControlRelease`)
 * - Refresh Attachments (`RequestMultipleObjects` for all worn attachments on self avatar)
 * - Force Appearance Update (`rebakeAvatarTextures`)
 * - Full Avatar Reset (runs all recovery steps in sequence)
 *
 * Never crashes when disconnected or when `AnimationSourceList` is empty.
 */
class AvatarHealthCoordinator(
    private val scene: SceneStore,
    private val isConnected: () -> Boolean,
    private val agentIdProvider: () -> UUID,
    private val sessionIdProvider: () -> UUID,
    private val scriptControlsProvider: () -> ScriptControlState,
    private val sendPacket: (Outgoing) -> Unit,
    private val sendAnimations: (List<Pair<UUID, Boolean>>) -> Unit,
    private val releaseScriptControls: () -> Unit,
    private val rebakeAvatarTextures: () -> Unit,
    private val syncWornAttachments: () -> Unit,
    private val logSystem: (String) -> Unit,
    private val followCamObjectIdsProvider: () -> Set<UUID> = { emptySet() },
    private val clearFollowCam: () -> Unit = {},
) {
    private val grantedScriptObjectIds = ConcurrentHashMap.newKeySet<UUID>()

    /** Record an object UUID that was granted LSL runtime permissions during this session. */
    fun recordGrantedScriptObject(taskId: UUID) {
        if (taskId != Messages.NULL_UUID) {
            grantedScriptObjectIds.add(taskId)
        }
    }

    /** Clear tracked session-granted script object UUIDs (called on disconnect/logout). */
    fun clearSessionState() {
        grantedScriptObjectIds.clear()
    }

    /** Current live diagnostic counts for the self avatar. */
    fun snapshot(): AvatarHealthSnapshot {
        val selfId = agentIdProvider()
        val appState = if (selfId != Messages.NULL_UUID) scene.avatarAppearance(selfId) else null
        val animCount = appState?.animations?.size ?: 0
        val sourceCount = appState?.animationSources?.size ?: 0
        val capturedBits = scriptControlsProvider().capturedMask.countOneBits()
        return AvatarHealthSnapshot(
            activeAnimationCount = animCount,
            animatingObjectCount = sourceCount,
            capturedControlCount = capturedBits,
            grantedScriptObjectCount = grantedScriptObjectIds.size,
        )
    }

    /** Stop all currently playing animations on the self avatar via `AgentAnimation`. */
    fun stopAvatarAnimations(): AvatarHealthActionResult {
        if (!isConnected()) {
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        val selfId = agentIdProvider()
        val activeAnims = scene.avatarAppearance(selfId)?.animations.orEmpty().distinct()
        if (activeAnims.isNotEmpty()) {
            sendAnimations(activeAnims.map { it to false })
        }
        logSystem("[Avatar Health] Stopped active animations (count=${activeAnims.size})")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = activeAnims.size,
            outcome = AvatarHealthOutcome.StoppedActiveAnimations(activeAnims.size),
        )
    }

    /**
     * Stop all active animations, send `RevokePermissions` for every active animation source
     * and session-granted script object, and release all script-captured controls.
     */
    fun stopAnimationsAndRevokePermissions(
        permissionsMask: Int = ScriptPermissionPrompt.ALL_REVOCABLE_PERMISSIONS,
    ): AvatarHealthActionResult {
        if (!isConnected()) {
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        val selfId = agentIdProvider()
        val sessionId = sessionIdProvider()
        val appState = scene.avatarAppearance(selfId)
        val activeAnims = appState?.animations.orEmpty().distinct()
        if (activeAnims.isNotEmpty()) {
            sendAnimations(activeAnims.map { it to false })
        }

        val targetObjects = LinkedHashSet<UUID>()
        appState?.animationSources?.forEach { id ->
            if (id != Messages.NULL_UUID) targetObjects.add(id)
        }
        grantedScriptObjectIds.forEach { id ->
            if (id != Messages.NULL_UUID) targetObjects.add(id)
        }
        followCamObjectIdsProvider().forEach { id ->
            if (id != Messages.NULL_UUID) targetObjects.add(id)
        }
        for (objectId in targetObjects) {
            sendPacket(Messages.revokePermissions(selfId, sessionId, objectId, permissionsMask))
        }
        grantedScriptObjectIds.clear()
        releaseScriptControls()
        if ((permissionsMask and ScriptPermissionPrompt.PERM_CONTROL_CAMERA) != 0) {
            clearFollowCam()
        }

        logSystem("[Avatar Health] Stopped animations (count=${activeAnims.size}) and revoked objects (count=${targetObjects.size})")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = activeAnims.size,
            revokedObjects = targetObjects.size,
            releasedControls = true,
            outcome = AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects(
                stoppedAnimations = activeAnims.size,
                revokedObjects = targetObjects.size,
            ),
        )
    }

    /**
     * Stop a single animation on the self avatar via `AgentAnimation` without affecting
     * unrelated active animations, script permissions, or client-side AO state.
     */
    fun stopSingleAnimation(animationId: UUID): AvatarHealthActionResult {
        if (!isConnected()) {
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        if (animationId == Messages.NULL_UUID) {
            return AvatarHealthActionResult(
                success = false,
                outcome = AvatarHealthOutcome.NoAnimationSelected,
            )
        }
        val selfId = agentIdProvider()
        sendAnimations(listOf(animationId to false))
        if (selfId != Messages.NULL_UUID) {
            scene.markAvatarAnimationStopped(selfId, animationId)
        }
        logSystem("[Animation Explorer] Stopped 1 animation on your avatar ($animationId)")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = 1,
            outcome = AvatarHealthOutcome.StoppedSingleAnimation,
        )
    }

    /**
     * Stop a single animation via `AgentAnimation` and send `RevokePermissions` only for its paired
     * [sourceObjectId] (when known and non-zero), leaving unrelated animations and permissions intact.
     */
    fun stopAndRevokeAnimationSource(
        animationId: UUID,
        sourceObjectId: UUID?,
        permissionsMask: Int = ScriptPermissionPrompt.ALL_REVOCABLE_PERMISSIONS,
    ): AvatarHealthActionResult {
        if (!isConnected()) {
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        if (animationId == Messages.NULL_UUID) {
            return AvatarHealthActionResult(
                success = false,
                outcome = AvatarHealthOutcome.NoAnimationSelected,
            )
        }
        val selfId = agentIdProvider()
        val sessionId = sessionIdProvider()
        sendAnimations(listOf(animationId to false))
        if (selfId != Messages.NULL_UUID) {
            scene.markAvatarAnimationStopped(selfId, animationId)
        }
        val validSource = sourceObjectId?.takeIf { it != Messages.NULL_UUID }
        val revokedCount = if (validSource != null) {
            sendPacket(Messages.revokePermissions(selfId, sessionId, validSource, permissionsMask))
            val _ = grantedScriptObjectIds.remove(validSource)
            1
        } else {
            0
        }
        logSystem("[Animation Explorer] Stopped animation ($animationId), revokedSource=${revokedCount == 1}")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = 1,
            revokedObjects = revokedCount,
            outcome = AvatarHealthOutcome.StoppedSingleAnimationAndRevokedSource(revokedSource = revokedCount == 1),
        )
    }

    /**
     * Request fresh full object updates (`RequestMultipleObjects`) for all worn attachments
     * parented to the self avatar and resync worn attachment tracking.
     */
    fun refreshAttachments(): AvatarHealthActionResult {
        if (!isConnected()) {
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        val selfId = agentIdProvider()
        val sessionId = sessionIdProvider()
        val selfObj = scene.findByFullId(selfId)
        val attachmentLocalIds = if (selfObj != null) {
            scene.snapshot()
                .asSequence()
                .filter { it.parentId == selfObj.localId }
                .map { it.localId }
                .distinct()
                .toList()
        } else {
            emptyList()
        }
        for (chunk in attachmentLocalIds.chunked(255)) {
            sendPacket(Messages.requestMultipleObjects(selfId, sessionId, chunk))
        }
        syncWornAttachments()
        logSystem("[Avatar Health] Requested attachment resync (count=${attachmentLocalIds.size})")
        return AvatarHealthActionResult(
            success = true,
            refreshedAttachments = attachmentLocalIds.size,
            outcome = AvatarHealthOutcome.RefreshedAttachments(attachmentLocalIds.size),
        )
    }

    /** Trigger a full Bakes on Mesh and classic wearable appearance rebake. */
    fun forceAppearanceUpdate(): AvatarHealthActionResult {
        if (!isConnected()) {
            rebakeAvatarTextures()
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.Offline,
            )
        }
        rebakeAvatarTextures()
        return AvatarHealthActionResult(
            success = true,
            rebakedAppearance = true,
            outcome = AvatarHealthOutcome.RequestedAppearanceUpdate,
        )
    }

    /**
     * Run full one-tap emergency recovery in sequence:
     * 1. Stop animations, revoke script permissions, and release captured controls
     * 2. Reset local skeleton & undeform via [onResetSkeleton]
     * 3. Refresh worn attachments
     * 4. Force appearance update (`rebakeAvatarTextures`)
     */
    fun fullAvatarReset(onResetSkeleton: () -> Unit = {}): AvatarHealthActionResult {
        if (!isConnected()) {
            onResetSkeleton()
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                outcome = AvatarHealthOutcome.OfflineLocalSkeletonReset,
            )
        }
        val revokeRes = stopAnimationsAndRevokePermissions()
        onResetSkeleton()
        val attachRes = refreshAttachments()
        val bakeRes = forceAppearanceUpdate()
        logSystem("[Avatar Health] Full avatar reset complete")
        return AvatarHealthActionResult(
            success = revokeRes.success && attachRes.success && bakeRes.success,
            stoppedAnimations = revokeRes.stoppedAnimations,
            revokedObjects = revokeRes.revokedObjects,
            releasedControls = revokeRes.releasedControls,
            refreshedAttachments = attachRes.refreshedAttachments,
            rebakedAppearance = bakeRes.rebakedAppearance,
            outcome = AvatarHealthOutcome.FullAvatarResetComplete,
        )
    }
}
