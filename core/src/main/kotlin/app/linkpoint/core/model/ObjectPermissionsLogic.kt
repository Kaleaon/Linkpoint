package app.linkpoint.core.model

/**
 * Pure JVM Second Life object permission constants and mask sanitization rules,
 * matching `llpermissionsflags.h` and `llpanelpermissions.cpp`.
 */
object ObjectPermissionsLogic {
    // Permission bitmasks (U32)
    const val PERM_TRANSFER: Long = 0x00002000L
    const val PERM_MODIFY: Long = 0x00004000L
    const val PERM_COPY: Long = 0x00008000L
    const val PERM_MOVE: Long = 0x00080000L
    const val PERM_ALL: Long = 0x7FFFFFFFL

    // ObjectPermissions message Field values (U8)
    const val FIELD_BASE: Int = 0x01
    const val FIELD_OWNER: Int = 0x02
    const val FIELD_GROUP: Int = 0x04
    const val FIELD_EVERYONE: Int = 0x08
    const val FIELD_NEXT_OWNER: Int = 0x10

    // Standard Group Share mask in Second Life (Move + Modify + Copy)
    const val GROUP_SHARE_MASK: Long = PERM_MOVE or PERM_MODIFY or PERM_COPY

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
}
