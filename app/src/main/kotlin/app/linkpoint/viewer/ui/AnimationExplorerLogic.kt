package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.SceneStore
import java.util.UUID

/**
 * Filter tabs for the docked Animation Explorer panel.
 */
enum class AnimationExplorerTab {
    ACTIVE,
    RECENT,
}

/**
 * Resolved UI row model for one active or recent animation on the self avatar.
 */
data class AnimationExplorerRow(
    val key: String,
    val animationId: UUID,
    val sequenceId: Int,
    val sourceObjectId: UUID?,
    val sourceName: String,
    val hasKnownSource: Boolean,
    val ownerName: String?,
    val isOwnedBySelf: Boolean,
    val isSourceAvatar: Boolean,
    val priority: Int?,
    val active: Boolean,
    val startedAtMs: Long,
    val isPreviewing: Boolean,
    val isBlacklisted: Boolean,
    val canRevokeOrBlacklist: Boolean,
)

/**
 * Pure-Kotlin projection, ownership detection, priority lookup, and filtering helpers for the
 * docked Animation Explorer panel.
 */
object AnimationExplorerLogic {

    /**
     * Build display rows from [SceneStore.RecentAnimationEntry] history, resolving human-readable
     * source object names, owner/avatar names, ownership by [selfId], and decoded animation
     * [app.linkpoint.core.scene.KeyframeAnim.basePriority] when available.
     */
    fun buildRows(
        entries: List<SceneStore.RecentAnimationEntry>,
        selfId: UUID,
        scene: SceneStore,
        objectProperties: Map<UUID, ObjectPropertiesInfo>,
        objectOwners: Map<UUID, UUID>,
        avatarNames: Map<UUID, AvatarName>,
        activePreviewAnimId: UUID?,
        blacklistedIds: Set<UUID>,
        priorityLookup: (UUID) -> Int?,
        unknownSourceLabel: String,
    ): List<AnimationExplorerRow> {
        val selfLocalId = if (selfId != Messages.NULL_UUID) scene.findByFullId(selfId)?.localId else null
        return entries.map { entry ->
            val sourceId = entry.sourceObjectId?.takeIf { it != Messages.NULL_UUID }
            val sceneObj = sourceId?.let { scene.findByFullId(it) }
            val props = sourceId?.let { objectProperties[it] }
            val isSourceAvatar = (sourceId != null && sourceId == selfId) ||
                (sceneObj?.isAvatar == true) ||
                (sourceId != null && sourceId in avatarNames && props == null && sceneObj == null)

            val resolvedSourceName = when {
                sourceId == null -> unknownSourceLabel
                !props?.name.isNullOrBlank() -> props.name.trim()
                isSourceAvatar -> avatarNames[sourceId]?.preferredName() ?: unknownSourceLabel
                else -> avatarNames[sourceId]?.preferredName() ?: unknownSourceLabel
            }
            val hasKnownSource = sourceId != null && resolvedSourceName != unknownSourceLabel

            val resolvedOwnerId = when {
                sourceId == null -> null

                isSourceAvatar -> sourceId

                else -> props?.ownerId?.takeIf { it != Messages.NULL_UUID }
                    ?: sceneObj?.ownerId?.takeIf { it != Messages.NULL_UUID }
                    ?: objectOwners[sourceId]?.takeIf { it != Messages.NULL_UUID }
            }
            val isWornBySelf = selfLocalId != null && sceneObj != null && sceneObj.parentId == selfLocalId
            val isOwnedBySelf = selfId != Messages.NULL_UUID && (
                sourceId == selfId ||
                    resolvedOwnerId == selfId ||
                    isWornBySelf
                )
            val ownerName = when {
                resolvedOwnerId == null || resolvedOwnerId == selfId -> null
                isSourceAvatar -> null
                else -> avatarNames[resolvedOwnerId]?.preferredName()
            }

            val canRevokeOrBlacklist = sourceId != null && sourceId != selfId
            val isBlacklisted = sourceId != null && sourceId in blacklistedIds

            AnimationExplorerRow(
                key = "${entry.animationId}_${entry.sequenceId}_${entry.startedAtMs}",
                animationId = entry.animationId,
                sequenceId = entry.sequenceId,
                sourceObjectId = sourceId,
                sourceName = resolvedSourceName,
                hasKnownSource = hasKnownSource,
                ownerName = ownerName,
                isOwnedBySelf = isOwnedBySelf,
                isSourceAvatar = isSourceAvatar,
                priority = priorityLookup(entry.animationId),
                active = entry.active,
                startedAtMs = entry.startedAtMs,
                isPreviewing = activePreviewAnimId == entry.animationId,
                isBlacklisted = isBlacklisted,
                canRevokeOrBlacklist = canRevokeOrBlacklist,
            )
        }
    }

    /** Filter [rows] by selected [tab] and [hideOwned] toggle. */
    fun filterRows(
        rows: List<AnimationExplorerRow>,
        tab: AnimationExplorerTab,
        hideOwned: Boolean,
    ): List<AnimationExplorerRow> = rows.filter { row ->
        val matchesTab = when (tab) {
            AnimationExplorerTab.ACTIVE -> row.active
            AnimationExplorerTab.RECENT -> true
        }
        val matchesOwnership = !hideOwned || !row.isOwnedBySelf
        matchesTab && matchesOwnership
    }

    /** Format a compact relative age label such as `"Just now"`, `"2m ago"`, `"1h ago"`, or `"—"`. */
    fun formatRelativeAge(startedAtMs: Long, nowMs: Long): String {
        if (startedAtMs <= 0L) return "—"
        val deltaSec = ((nowMs - startedAtMs) / 1_000L).coerceAtLeast(0L)
        return when {
            deltaSec < 60L -> "Just now"
            deltaSec < 3_600L -> "${deltaSec / 60L}m ago"
            deltaSec < 86_400L -> "${deltaSec / 3_600L}h ago"
            else -> "${deltaSec / 86_400L}d ago"
        }
    }

    private fun AvatarName.preferredName(): String? = displayName.trim().takeIf { it.isNotEmpty() }
        ?: legacyFullName.trim().takeIf { it.isNotEmpty() }
        ?: canonicalUsername.trim().takeIf { it.isNotEmpty() }
}
