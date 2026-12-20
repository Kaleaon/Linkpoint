package app.linkpoint.core.model

import java.util.UUID

/**
 * Pure JVM Second Life object permission constants and mask sanitization rules,
 * matching `llpermissionsflags.h` and `llpanelpermissions.cpp`.
 */
object ObjectPermissionsLogic {
    private val ZERO_UUID = UUID(0L, 0L)

    // Permission bitmasks (U32)
    const val PERM_TRANSFER: Long = 0x00002000L
    const val PERM_MODIFY: Long = 0x00004000L
    const val PERM_COPY: Long = 0x00008000L
    const val PERM_MOVE: Long = 0x00080000L
    const val PERM_ALL: Long = 0x7FFFFFFFL

    // Owner lock bitmask (revoked on lock, restored on unlock subject to baseMask)
    const val LOCK_MASK: Long = PERM_MOVE or PERM_MODIFY

    // ObjectPermissions message Field values (U8)
    const val FIELD_BASE: Int = 0x01
    const val FIELD_OWNER: Int = 0x02
    const val FIELD_GROUP: Int = 0x04
    const val FIELD_EVERYONE: Int = 0x08
    const val FIELD_NEXT_OWNER: Int = 0x10

    // Standard Group Share mask in Second Life (Move + Modify + Copy)
    const val GROUP_SHARE_MASK: Long = PERM_MOVE or PERM_MODIFY or PERM_COPY

    /** Eligibility outcome for deeding an in-world object to its assigned group. */
    enum class DeedEligibility {
        ELIGIBLE,
        NO_GROUP_ASSIGNED,
        ALREADY_GROUP_OWNED,
        MISSING_GROUP_DEED_POWER,
        NOT_SHARED_WITH_GROUP,
        NO_TRANSFER_PERMISSION,
    }

    /**
     * Derive whether an object is locked from its [ownerMask].
     * When [ownerMask] is 0 (properties not yet loaded), returns `false`.
     */
    fun isObjectLocked(ownerMask: Long): Boolean = ownerMask != 0L && (ownerMask and PERM_MOVE) == 0L

    /**
     * Compute the target [FIELD_OWNER] permission mask when locking or unlocking an object.
     * Locking clears [PERM_MOVE] and [PERM_MODIFY]; unlocking restores [PERM_MOVE] and
     * restores [PERM_MODIFY] when permitted by [baseMask] (or when [baseMask] is unknown/0).
     */
    fun computeLockOwnerMask(
        ownerMask: Long,
        baseMask: Long,
        locked: Boolean,
    ): Long {
        val current = if (ownerMask == 0L) PERM_ALL else ownerMask
        if (locked) {
            return current and LOCK_MASK.inv()
        }
        val restoreBits = if (baseMask != 0L) {
            PERM_MOVE or (baseMask and PERM_MODIFY)
        } else {
            LOCK_MASK
        }
        return current or restoreBits
    }

    /** True when the object has any standard group-share bit set in [groupMask]. */
    fun isSharedWithGroup(groupMask: Long): Boolean = (groupMask and GROUP_SHARE_MASK) != 0L

    /** True when [inspectInfo] represents a group-owned object (no individual owner, non-null group). */
    fun isGroupOwned(inspectInfo: ObjectInspectInfo?): Boolean {
        if (inspectInfo == null) return false
        val hasGroup = inspectInfo.groupId != null && inspectInfo.groupId != ZERO_UUID
        val hasOwner = inspectInfo.ownerId != null && inspectInfo.ownerId != ZERO_UUID
        return hasGroup && !hasOwner
    }

    /**
     * Evaluate whether the resident can deed the object described by [inspectInfo] to its assigned
     * group using their active [groups] memberships and powers (`GP_OBJECT_DEED`).
     */
    fun evaluateDeedEligibility(
        inspectInfo: ObjectInspectInfo?,
        groups: List<GroupInfo>,
    ): DeedEligibility {
        val groupId = inspectInfo?.groupId?.takeIf { it != ZERO_UUID }
            ?: return DeedEligibility.NO_GROUP_ASSIGNED
        if (isGroupOwned(inspectInfo)) {
            return DeedEligibility.ALREADY_GROUP_OWNED
        }
        val assignedGroup = groups.firstOrNull { it.id == groupId }
        if (assignedGroup == null || !assignedGroup.canDeedObjectsToGroup) {
            return DeedEligibility.MISSING_GROUP_DEED_POWER
        }
        val effectiveOwner = if (inspectInfo.ownerMask == 0L) PERM_ALL else inspectInfo.ownerMask
        if ((effectiveOwner and PERM_TRANSFER) == 0L) {
            return DeedEligibility.NO_TRANSFER_PERMISSION
        }
        if (!isSharedWithGroup(inspectInfo.groupMask)) {
            return DeedEligibility.NOT_SHARED_WITH_GROUP
        }
        return DeedEligibility.ELIGIBLE
    }

    /** Convenience check returning `true` only when [evaluateDeedEligibility] is [DeedEligibility.ELIGIBLE]. */
    fun canDeedObjectToGroup(
        inspectInfo: ObjectInspectInfo?,
        groups: List<GroupInfo>,
    ): Boolean = evaluateDeedEligibility(inspectInfo, groups) == DeedEligibility.ELIGIBLE

    /**
     * Enforce Second Life Next Owner permission rules:
     * 1. Next Owner cannot grant any permission bit missing from [ownerMask].
     * 2. Next Owner must keep either Copy ([PERM_COPY]) or Transfer ([PERM_TRANSFER]) enabled.
     *    If the resident turns off one while the other is off, the complementary bit is enabled
     *    (when allowed by [ownerMask]), matching `LLPanelPermissions::onCommitPerm`.
     */
    fun sanitizeNextOwnerMask(
        ownerMask: Long,
        desiredNextOwnerMask: Long,
        toggledBit: Long? = null,
    ): Long {
        val allowedOwner = if (ownerMask == 0L) PERM_ALL else ownerMask
        var sanitized = desiredNextOwnerMask and allowedOwner

        val hasCopy = (sanitized and PERM_COPY) != 0L
        val hasTransfer = (sanitized and PERM_TRANSFER) != 0L
        if (!hasCopy && !hasTransfer) {
            val ownerCanCopy = (allowedOwner and PERM_COPY) != 0L
            val ownerCanTransfer = (allowedOwner and PERM_TRANSFER) != 0L
            when (toggledBit) {
                PERM_COPY -> {
                    if (ownerCanTransfer) {
                        sanitized = sanitized or PERM_TRANSFER
                    } else if (ownerCanCopy) {
                        sanitized = sanitized or PERM_COPY
                    }
                }

                PERM_TRANSFER -> {
                    if (ownerCanCopy) {
                        sanitized = sanitized or PERM_COPY
                    } else if (ownerCanTransfer) {
                        sanitized = sanitized or PERM_TRANSFER
                    }
                }

                else -> {
                    if (ownerCanTransfer) {
                        sanitized = sanitized or PERM_TRANSFER
                    } else if (ownerCanCopy) {
                        sanitized = sanitized or PERM_COPY
                    }
                }
            }
        }
        return sanitized
    }

    /**
     * Compute a sanitized Group mask (cannot grant bits missing from [ownerMask] for Modify/Copy).
     */
    fun sanitizeGroupMask(ownerMask: Long, shareWithGroup: Boolean): Long {
        if (!shareWithGroup) return 0L
        val allowedOwner = if (ownerMask == 0L) PERM_ALL else ownerMask
        return GROUP_SHARE_MASK and (allowedOwner or PERM_MOVE)
    }

    /**
     * Compute a sanitized Everyone mask (Everyone Copy requires owner Copy).
     */
    fun sanitizeEveryoneMask(
        ownerMask: Long,
        allowCopy: Boolean,
        allowMove: Boolean,
    ): Long {
        val allowedOwner = if (ownerMask == 0L) PERM_ALL else ownerMask
        var mask = 0L
        if (allowCopy && (allowedOwner and PERM_COPY) != 0L) mask = mask or PERM_COPY
        if (allowMove) mask = mask or PERM_MOVE
        return mask
    }

    /**
     * Determines whether the current resident has modify permission for the selected object.
     * When [inspectInfo] is absent or carries no masks yet (`ObjectPropertiesFamily`), returns
     * `true` so edits remain available while the simulator stays authoritative.
     */
    fun canModifyObject(
        inspectInfo: ObjectPropertiesInfo?,
        agentId: UUID?,
        activeGroupId: UUID?,
    ): Boolean {
        if (inspectInfo == null) return true
        val hasAnyMask =
            inspectInfo.ownerMask != 0L ||
                inspectInfo.baseMask != 0L ||
                inspectInfo.groupMask != 0L ||
                inspectInfo.everyoneMask != 0L
        if (!hasAnyMask) return true
        if (inspectInfo.ownerId == null || agentId == null || inspectInfo.ownerId == agentId) {
            return (inspectInfo.ownerMask and PERM_MODIFY) != 0L
        }
        if ((inspectInfo.everyoneMask and PERM_MODIFY) != 0L) {
            return true
        }
        if (inspectInfo.groupId != null &&
            inspectInfo.groupId == activeGroupId &&
            (inspectInfo.groupMask and PERM_MODIFY) != 0L
        ) {
            return true
        }
        return false
    }

    /**
     * Determines whether the current resident can control (run, stop, reset) scripts inside
     * the selected object. In Second Life, script execution control requires modify permission
     * on the containing prim, even for owned no-modify scripts.
     */
    fun canControlTaskScripts(
        inspectInfo: ObjectPropertiesInfo?,
        agentId: UUID?,
        activeGroupId: UUID?,
    ): Boolean = canModifyObject(inspectInfo, agentId, activeGroupId)

    /**
     * Determines whether the current resident can modify a task inventory item's contents
     * (such as editing and saving an LSL script). Requires both modify permission on the
     * containing prim ([canModifyObject]) and matching resident, active group, or everyone
     * [PERM_MODIFY] bits on [item].
     */
    fun canModifyTaskItem(
        inspectInfo: ObjectPropertiesInfo?,
        item: TaskInventoryItem,
        agentId: UUID?,
        activeGroupId: UUID?,
    ): Boolean {
        if (!canModifyObject(inspectInfo, agentId, activeGroupId)) {
            return false
        }
        val effectiveOwnerId = item.ownerId?.takeIf { it != ZERO_UUID }
            ?: inspectInfo?.ownerId?.takeIf { it != ZERO_UUID }
        val effectiveGroupId = item.groupId?.takeIf { it != ZERO_UUID }
            ?: inspectInfo?.groupId?.takeIf { it != ZERO_UUID }
        if (agentId == null) {
            return (item.ownerMask and PERM_MODIFY) != 0L ||
                (item.everyoneMask and PERM_MODIFY) != 0L
        }
        if (effectiveOwnerId == agentId) {
            return (item.ownerMask and PERM_MODIFY) != 0L
        }
        if (effectiveOwnerId == null && effectiveGroupId == null) {
            return (item.ownerMask and PERM_MODIFY) != 0L
        }
        if ((item.everyoneMask and PERM_MODIFY) != 0L) {
            return true
        }
        if (effectiveGroupId != null &&
            effectiveGroupId == activeGroupId &&
            (item.groupMask and PERM_MODIFY) != 0L
        ) {
            return true
        }
        return false
    }

    /** Eligibility outcome for copying a single item from an in-world object's task inventory. */
    enum class TaskItemCopyEligibility {
        ELIGIBLE,
        NOT_OWNER,
        NO_COPY_PERMISSION,
    }

    /**
     * Evaluates whether the current resident may copy [item] out of an in-world object into their
     * personal inventory via `MoveTaskInventory`.
     *
     * Matches [canModifyObject]'s fallback pattern: when [objectProperties] is absent or carries
     * neither owner nor permission masks yet, object-level checks degrade gracefully and rely on
     * item-level checks plus delivery verification as the final source of truth.
     */
    fun evaluateTaskItemCopyEligibility(
        objectProperties: ObjectPropertiesInfo?,
        objectOwnerId: UUID?,
        item: TaskInventoryItem,
        agentId: UUID?,
        activeGroupId: UUID? = null,
    ): TaskItemCopyEligibility {
        if (agentId != null) {
            if (objectProperties != null && isGroupOwned(objectProperties)) {
                val hasAnyMask =
                    objectProperties.ownerMask != 0L ||
                        objectProperties.baseMask != 0L ||
                        objectProperties.groupMask != 0L ||
                        objectProperties.everyoneMask != 0L
                val sameActiveGroup =
                    objectProperties.groupId != null && objectProperties.groupId == activeGroupId
                val groupCanModify = !hasAnyMask || (objectProperties.groupMask and PERM_MODIFY) != 0L
                if (!sameActiveGroup || !groupCanModify) {
                    return TaskItemCopyEligibility.NOT_OWNER
                }
            } else {
                val resolvedObjectOwner =
                    objectProperties?.ownerId?.takeIf { it != ZERO_UUID }
                        ?: objectOwnerId?.takeIf { it != ZERO_UUID }
                if (resolvedObjectOwner != null && resolvedObjectOwner != agentId) {
                    return TaskItemCopyEligibility.NOT_OWNER
                }
            }

            val resolvedItemOwner = item.ownerId?.takeIf { it != ZERO_UUID }
            if (resolvedItemOwner != null && resolvedItemOwner != agentId) {
                return TaskItemCopyEligibility.NOT_OWNER
            }
        }

        if ((item.ownerMask and PERM_COPY) == 0L) {
            return TaskItemCopyEligibility.NO_COPY_PERMISSION
        }

        return TaskItemCopyEligibility.ELIGIBLE
    }
}
