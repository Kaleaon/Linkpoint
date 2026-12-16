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
    val message: String,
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
        val capturedBits = java.lang.Long.bitCount(scriptControlsProvider().capturedMask)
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
                message = OFFLINE_MESSAGE,
            )
        }
        val selfId = agentIdProvider()
        val activeAnims = scene.avatarAppearance(selfId)?.animations.orEmpty().distinct()
        if (activeAnims.isNotEmpty()) {
            sendAnimations(activeAnims.map { it to false })
        }
        val msg = if (activeAnims.isEmpty()) {
            "No active animations to stop"
        } else if (activeAnims.size == 1) {
            "Stopped 1 active animation on your avatar"
        } else {
            "Stopped ${activeAnims.size} active animations on your avatar"
        }
        logSystem("[Avatar Health] $msg")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = activeAnims.size,
            message = msg,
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
                message = OFFLINE_MESSAGE,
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

        val animLabel = if (activeAnims.size == 1) "1 animation" else "${activeAnims.size} animations"
        val objLabel = if (targetObjects.size == 1) "1 object" else "${targetObjects.size} objects"
        val msg = "Stopped $animLabel and revoked $objLabel"
        logSystem("[Avatar Health] $msg")
        return AvatarHealthActionResult(
            success = true,
            stoppedAnimations = activeAnims.size,
            revokedObjects = targetObjects.size,
            releasedControls = true,
            message = msg,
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
                message = OFFLINE_MESSAGE,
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
        val msg = if (attachmentLocalIds.isEmpty()) {
            "Requested attachment resync with the region"
        } else if (attachmentLocalIds.size == 1) {
            "Resynced 1 worn attachment with the region"
        } else {
            "Resynced ${attachmentLocalIds.size} worn attachments with the region"
        }
        logSystem("[Avatar Health] $msg")
        return AvatarHealthActionResult(
            success = true,
            refreshedAttachments = attachmentLocalIds.size,
            message = msg,
        )
    }

    /** Trigger a full Bakes on Mesh and classic wearable appearance rebake. */
    fun forceAppearanceUpdate(): AvatarHealthActionResult {
        if (!isConnected()) {
            rebakeAvatarTextures()
            return AvatarHealthActionResult(
                success = false,
                offline = true,
                message = OFFLINE_MESSAGE,
            )
        }
        rebakeAvatarTextures()
        val msg = "Requested Bakes on Mesh and wearable appearance update"
        return AvatarHealthActionResult(
            success = true,
            rebakedAppearance = true,
            message = msg,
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
                message = "Offline — reset local skeleton; connect to revoke scripts or rebake",
            )
        }
        val revokeRes = stopAnimationsAndRevokePermissions()
        onResetSkeleton()
        val attachRes = refreshAttachments()
        val bakeRes = forceAppearanceUpdate()
        val msg = "Full avatar reset complete — animations stopped, permissions revoked, skeleton reset, and rebake requested"
        logSystem("[Avatar Health] $msg")
        return AvatarHealthActionResult(
            success = revokeRes.success && attachRes.success && bakeRes.success,
            stoppedAnimations = revokeRes.stoppedAnimations,
            revokedObjects = revokeRes.revokedObjects,
            releasedControls = revokeRes.releasedControls,
            refreshedAttachments = attachRes.refreshedAttachments,
            rebakedAppearance = bakeRes.rebakedAppearance,
            message = msg,
        )
    }

    companion object {
        const val OFFLINE_MESSAGE = "Not connected to a grid — connect before revoking scripts or rebaking."
    }
}
