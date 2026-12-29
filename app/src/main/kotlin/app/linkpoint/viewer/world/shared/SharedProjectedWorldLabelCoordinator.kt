package app.linkpoint.viewer.world.shared

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ScriptDebugObjectGroup
import app.linkpoint.core.scene.AvatarPose
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.SceneStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Shared, backend-agnostic coordinator for 2D projected world labels (object hover text and avatar
 * nameplates) composed by both Filament (`WorldRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 *
 * Owns the [projectedWorldLabels] flow, visibility/policy toggles, immediate pruning on flag
 * disable, update throttling, stereo left-eye viewport selection, and stop-time cleanup.
 */
class SharedProjectedWorldLabelCoordinator {
    private val _projectedWorldLabels = MutableStateFlow<List<ProjectedWorldLabel>>(emptyList())
    val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>> = _projectedWorldLabels.asStateFlow()

    private val _projectedScriptErrorBadges = MutableStateFlow<List<ProjectedScriptErrorBadge>>(emptyList())
    val projectedScriptErrorBadges: StateFlow<List<ProjectedScriptErrorBadge>> = _projectedScriptErrorBadges.asStateFlow()

    @Volatile private var lastProjectedLabelsNanos = 0L

    @Volatile var showHoverTextLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    @Volatile var showAvatarNameplateLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    @Volatile var allowAvatarNameplateLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastProjectedLabelsNanos = 0L
                if (!value) {
                    pruneProjectedLabelsImmediate()
                }
            }
        }

    /** Reset throttle state and clear any published projected labels (called when rendering stops). */
    fun reset() {
        lastProjectedLabelsNanos = 0L
        if (_projectedWorldLabels.value.isNotEmpty()) {
            _projectedWorldLabels.value = emptyList()
        }
        if (_projectedScriptErrorBadges.value.isNotEmpty()) {
            _projectedScriptErrorBadges.value = emptyList()
        }
    }

    /**
     * Project and publish nearby world labels from [session], honoring throttle intervals, stereo
     * left-eye viewport half-width, cubemap suppression, and visibility flags.
     */
    fun update(
        session: ViewerSession,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        selfLocalId: Long?,
        viewportWidth: Int,
        viewportHeight: Int,
        nowNanos: Long,
        destroyed: Boolean,
        cubemapPoseOverride: CameraPose?,
        stereoPreviewEnabled: Boolean,
        lastStereoEyes: Pair<CameraPose, CameraPose>?,
        derenderedIds: Set<UUID> = emptySet(),
        hudHoverLabelsProvider: (() -> List<ProjectedWorldLabel>)? = null,
        avatarPoseProvider: (Long) -> AvatarPose? = { null },
        hideSelfAttachments: Boolean = false,
    ) {
        update(
            scene = session.scene,
            selfAvatarId = session.selfId,
            knownNameProvider = { id -> session.knownName(id) },
            pose = pose,
            fovDegrees = fovDegrees,
            nearPlane = nearPlane,
            farPlane = farPlane,
            selfLocalId = selfLocalId,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            nowNanos = nowNanos,
            destroyed = destroyed,
            cubemapPoseOverride = cubemapPoseOverride,
            stereoPreviewEnabled = stereoPreviewEnabled,
            lastStereoEyes = lastStereoEyes,
            derenderedIds = derenderedIds,
            hudHoverLabelsProvider = hudHoverLabelsProvider,
            avatarPoseProvider = avatarPoseProvider,
            hideSelfAttachments = hideSelfAttachments,
            scriptDebugGroups = session.scriptDebugState.value.groups,
        )
    }

    /**
     * Pure [SceneStore] overload of [update] for deterministic JVM testing without a live
     * [ViewerSession].
     */
    fun update(
        scene: SceneStore,
        selfAvatarId: UUID?,
        knownNameProvider: (UUID) -> String?,
        pose: CameraPose,
        fovDegrees: Float,
        nearPlane: Float,
        farPlane: Float,
        selfLocalId: Long?,
        viewportWidth: Int,
        viewportHeight: Int,
        nowNanos: Long,
        destroyed: Boolean,
        cubemapPoseOverride: CameraPose?,
        stereoPreviewEnabled: Boolean,
        lastStereoEyes: Pair<CameraPose, CameraPose>?,
        derenderedIds: Set<UUID> = emptySet(),
        hudHoverLabelsProvider: (() -> List<ProjectedWorldLabel>)? = null,
        avatarPoseProvider: (Long) -> AvatarPose? = { null },
        hideSelfAttachments: Boolean = false,
        scriptDebugGroups: List<ScriptDebugObjectGroup> = emptyList(),
    ) {
        val allowHover = showHoverTextLabels
        val showAvatars = showAvatarNameplateLabels
        val allowAvatarNames = allowAvatarNameplateLabels
        val allowAvatars = showAvatars && allowAvatarNames
        val hasScriptErrors = scriptDebugGroups.isNotEmpty()
        if (destroyed || cubemapPoseOverride != null || viewportWidth <= 0 || viewportHeight <= 0) {
            if (_projectedWorldLabels.value.isNotEmpty()) {
                _projectedWorldLabels.value = emptyList()
            }
            if (_projectedScriptErrorBadges.value.isNotEmpty()) {
                _projectedScriptErrorBadges.value = emptyList()
            }
            return
        }
        if (!allowHover && !allowAvatars) {
            if (_projectedWorldLabels.value.isNotEmpty()) {
                _projectedWorldLabels.value = emptyList()
            }
            if (!hasScriptErrors) {
                if (_projectedScriptErrorBadges.value.isNotEmpty()) {
                    _projectedScriptErrorBadges.value = emptyList()
                }
                return
            }
        }
        if (lastProjectedLabelsNanos != 0L &&
            nowNanos - lastProjectedLabelsNanos < WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        ) {
            return
        }
        lastProjectedLabelsNanos = nowNanos
        val isStereo = stereoPreviewEnabled && viewportWidth >= 2
        val activePose = if (isStereo) lastStereoEyes?.first ?: pose else pose
        val vpWidth = if (isStereo) (viewportWidth / 2).coerceAtLeast(1) else viewportWidth
        if (allowHover || allowAvatars) {
            val worldLabels = WorldLabelProjector.projectLabels(
                scene = scene,
                selfAvatarId = selfAvatarId,
                knownNameProvider = knownNameProvider,
                pose = activePose,
                fovDegrees = fovDegrees,
                nearPlane = nearPlane,
                farPlane = farPlane,
                selfLocalId = selfLocalId,
                width = viewportWidth,
                height = viewportHeight,
                showHoverText = allowHover,
                showAvatarNameplates = showAvatars,
                allowAvatarNames = allowAvatarNames,
                nowNanos = nowNanos,
                derenderedIds = derenderedIds,
                viewportOffsetX = 0,
                viewportWidth = vpWidth,
                avatarPoseProvider = avatarPoseProvider,
                hideSelfAttachments = hideSelfAttachments,
            )
            val hudLabels = if (allowHover && !stereoPreviewEnabled && hudHoverLabelsProvider != null) {
                hudHoverLabelsProvider()
            } else {
                emptyList()
            }
            val next = when {
                hudLabels.isEmpty() -> worldLabels

                worldLabels.isEmpty() -> hudLabels

                else -> ArrayList<ProjectedWorldLabel>(hudLabels.size + worldLabels.size).apply {
                    addAll(hudLabels)
                    addAll(worldLabels)
                }
            }
            if (WorldLabelProjector.labelsChanged(_projectedWorldLabels.value, next)) {
                _projectedWorldLabels.value = next
            }
        }
        val nextBadges = if (hasScriptErrors) {
            WorldLabelProjector.projectScriptErrorBadges(
                scene = scene,
                groups = scriptDebugGroups,
                selfAvatarId = selfAvatarId,
                pose = activePose,
                fovDegrees = fovDegrees,
                nearPlane = nearPlane,
                farPlane = farPlane,
                selfLocalId = selfLocalId,
                width = viewportWidth,
                height = viewportHeight,
                nowNanos = nowNanos,
                derenderedIds = derenderedIds,
                viewportOffsetX = 0,
                viewportWidth = vpWidth,
                avatarPoseProvider = avatarPoseProvider,
                hideSelfAttachments = hideSelfAttachments,
            )
        } else {
            emptyList()
        }
        if (WorldLabelProjector.scriptErrorBadgesChanged(_projectedScriptErrorBadges.value, nextBadges)) {
            _projectedScriptErrorBadges.value = nextBadges
        }
    }

    private fun pruneProjectedLabelsImmediate() {
        val current = _projectedWorldLabels.value
        if (current.isEmpty()) return
        val allowHover = showHoverTextLabels
        val allowAvatars = showAvatarNameplateLabels && allowAvatarNameplateLabels
        val filtered = when {
            !allowHover && !allowAvatars -> emptyList()
            !allowHover -> current.filter { it.kind != ProjectedWorldLabelKind.HOVER_TEXT }
            !allowAvatars -> current.filter { it.kind != ProjectedWorldLabelKind.AVATAR_NAMEPLATE }
            else -> current
        }
        if (filtered.size != current.size) {
            _projectedWorldLabels.value = filtered
        }
    }
}
