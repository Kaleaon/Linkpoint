package app.linkpoint.core.model

import java.util.UUID

/**
 * Resident name presentation format matching Second Life / Firestorm preferences.
 */
enum class DisplayNameFormat(val key: String) {
    /** Show only the resident's display name (e.g. `Luna ★`). */
    DISPLAY_NAME_ONLY("display_only"),

    /** Show display name with username when customized (e.g. `Luna ★ (luna.resident)`), or display name alone when default. */
    DISPLAY_NAME_WITH_USERNAME("display_and_username"),

    /** Show only the legacy Second Life name (e.g. `Luna Resident`). */
    LEGACY_ONLY("legacy_only"),
    ;

    companion object {
        val DEFAULT: DisplayNameFormat = DISPLAY_NAME_WITH_USERNAME

        fun fromKey(raw: String?): DisplayNameFormat =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) || it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: DEFAULT
    }
}

/**
 * Pure-JVM cached resident identity returned by `GetDisplayNames`, `DisplayNameUpdate`,
 * or seeded from legacy UDP `UUIDNameReply`.
 */
data class AvatarName(
    val agentId: UUID,
    val username: String,
    val displayName: String,
    val legacyFirstName: String,
    val legacyLastName: String,
    val isDisplayNameDefault: Boolean = true,
    /** Epoch millis when the resident may next change their display name (0 if unknown/allowed now). */
    val nextUpdateMs: Long = 0L,
    /** Epoch millis when this cache entry expires and should be re-queried. */
    val expiresAtMs: Long = 0L,
) {
    /** Classic `"First Last"` legacy name (or username if legacy fields are absent). */
    val legacyFullName: String
        get() = listOf(legacyFirstName.trim(), legacyLastName.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .ifBlank { username.trim() }

    /** Canonical dot-separated username (e.g. `luna.resident` or `john.doe`). */
    val canonicalUsername: String
        get() {
            val clean = username.trim()
            if (clean.isNotEmpty()) return clean
            val first = legacyFirstName.trim().lowercase()
            val last = legacyLastName.trim().lowercase()
            return when {
                first.isEmpty() -> ""
                last.isEmpty() -> first
                else -> "$first.$last"
            }
        }

    fun isExpired(nowMs: Long): Boolean = expiresAtMs > 0L && nowMs >= expiresAtMs

    /**
     * Format this resident's name according to [mode], matching Official Viewer / Firestorm conventions:
     * - [DisplayNameFormat.DISPLAY_NAME_ONLY]: custom or default display name (falling back to legacy name).
     * - [DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME]: `"Display Name (username)"` for custom display names,
     *   and `"Display Name"` without redundant parenthetical when [isDisplayNameDefault] is true.
     * - [DisplayNameFormat.LEGACY_ONLY]: `"First Last"` legacy name.
     */
    fun format(mode: DisplayNameFormat): String {
        val cleanDisplay = displayName.trim()
        val legacy = legacyFullName
        val user = canonicalUsername
        return when (mode) {
            DisplayNameFormat.DISPLAY_NAME_ONLY -> cleanDisplay.ifEmpty { legacy }
            DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME -> {
                val base = cleanDisplay.ifEmpty { legacy }
                if (isDisplayNameDefault || user.isEmpty() || base.equals(user, ignoreCase = true)) {
                    base
                } else {
                    "$base ($user)"
                }
            }
            DisplayNameFormat.LEGACY_ONLY -> legacy.ifEmpty { cleanDisplay }
        }
    }

    companion object {
        /** Build a fallback [AvatarName] from a legacy UDP `UUIDNameReply` (`first`, `last`). */
        fun fromLegacy(
            agentId: UUID,
            firstName: String,
            lastName: String,
            expiresAtMs: Long = Long.MAX_VALUE,
        ): AvatarName {
            val cleanFirst = firstName.trim()
            val cleanLast = lastName.trim()
            val full = listOf(cleanFirst, cleanLast).filter { it.isNotEmpty() }.joinToString(" ")
            val user = when {
                cleanFirst.isEmpty() -> ""
                cleanLast.isEmpty() -> cleanFirst.lowercase()
                else -> "${cleanFirst.lowercase()}.${cleanLast.lowercase()}"
            }
            val display = if (cleanLast.equals("Resident", ignoreCase = true) && cleanFirst.isNotEmpty()) {
                cleanFirst
            } else {
                full
            }
            return AvatarName(
                agentId = agentId,
                username = user,
                displayName = display,
                legacyFirstName = cleanFirst,
                legacyLastName = cleanLast,
                isDisplayNameDefault = true,
                nextUpdateMs = 0L,
                expiresAtMs = expiresAtMs,
            )
        }
    }
}

/** Client-side validation outcome for `SetDisplayName`. */
sealed class DisplayNameValidationResult {
    data class Valid(val normalized: String) : DisplayNameValidationResult()
    data class Invalid(val reason: Reason) : DisplayNameValidationResult()

    enum class Reason {
        EMPTY,
        TOO_LONG,
        INVALID_CHARACTERS,
    }
}

/** Pure-JVM client-side validator for Second Life display names (1..31 Unicode code points, no control chars). */
object DisplayNameValidator {
    const val MAX_LENGTH_CODE_POINTS: Int = 31
    const val COOLDOWN_DAYS: Int = 7

    fun validate(raw: String): DisplayNameValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.EMPTY)
        }
        val codePoints = trimmed.codePointCount(0, trimmed.length)
        if (codePoints > MAX_LENGTH_CODE_POINTS) {
            return DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.TOO_LONG)
        }
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            val type = Character.getType(cp)
            if (cp == '\n'.code || cp == '\r'.code || cp == '\t'.code || type == Character.CONTROL.toInt()) {
                return DisplayNameValidationResult.Invalid(DisplayNameValidationResult.Reason.INVALID_CHARACTERS)
            }
            i += Character.charCount(cp)
        }
        return DisplayNameValidationResult.Valid(trimmed)
    }
}

/** Result of submitting an own display name change via `SetDisplayName` + `SetDisplayNameReply`. */
sealed class SetDisplayNameResult {
    data class Accepted(val avatarName: AvatarName) : SetDisplayNameResult()
    data class Cooldown(val nextUpdateMs: Long, val reason: String = "") : SetDisplayNameResult()
    data class Rejected(val reason: String) : SetDisplayNameResult()
    data object CapabilityUnavailable : SetDisplayNameResult()
}
