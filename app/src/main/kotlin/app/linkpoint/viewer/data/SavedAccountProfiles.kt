package app.linkpoint.viewer.data

import androidx.annotation.StringRes
import app.linkpoint.viewer.R
import java.util.Locale

/** Movement control style selectable right on the World HUD or inside Quick-Prefs. */
enum class MovementControlStyle(val label: String, val shortLabel: String, @param:StringRes val labelRes: Int, @param:StringRes val shortLabelRes: Int) {
    DPAD("D-Pad", "D-Pad", labelRes = R.string.enum_movement_control_style_dpad, shortLabelRes = R.string.enum_movement_control_style_dpad_short_label),
    JOYSTICK("Touch Joystick", "Joystick", labelRes = R.string.enum_movement_control_style_joystick, shortLabelRes = R.string.enum_movement_control_style_joystick_short_label),
    ;

    companion object {
        fun fromKey(raw: String?): MovementControlStyle = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DPAD
    }
}

/** Horizontal axis behavior for the on-screen virtual touch joystick. */
enum class JoystickHorizontalMode(val label: String, @param:StringRes val labelRes: Int) {
    TURN("Turn Left / Right", labelRes = R.string.enum_joystick_horizontal_mode_turn),
    STRAFE("Strafe Left / Right", labelRes = R.string.enum_joystick_horizontal_mode_strafe),
    ;

    companion object {
        fun fromKey(raw: String?): JoystickHorizontalMode = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: TURN
    }
}

/** Bottom-corner placement for the on-screen World movement pad and opposing Cam/Fly cluster. */
enum class ThumbstickPlacement(val label: String, val shortLabel: String, @param:StringRes val labelRes: Int, @param:StringRes val shortLabelRes: Int) {
    LEFT("Left", "Left", labelRes = R.string.enum_thumbstick_placement_left, shortLabelRes = R.string.enum_thumbstick_placement_left_short_label),
    RIGHT("Right", "Right", labelRes = R.string.enum_thumbstick_placement_right, shortLabelRes = R.string.enum_thumbstick_placement_right_short_label),
    AUTO_HIDE("Auto-Hide", "Auto", labelRes = R.string.enum_thumbstick_placement_auto_hide, shortLabelRes = R.string.enum_thumbstick_placement_auto_hide_short_label),
    ;

    companion object {
        fun fromKey(raw: String?): ThumbstickPlacement = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LEFT
    }
}

/** Action performed when double-tapping land or non-avatar surfaces in the 3D viewport. */
enum class DoubleTapLandAction(val label: String, val shortLabel: String, @param:StringRes val labelRes: Int, @param:StringRes val shortLabelRes: Int) {
    NONE("None", "None", labelRes = R.string.enum_double_tap_land_action_none, shortLabelRes = R.string.enum_double_tap_land_action_none_short_label),
    AUTO_PILOT_WALK("Auto-pilot Walk", "Walk", labelRes = R.string.enum_double_tap_land_action_auto_pilot_walk, shortLabelRes = R.string.enum_double_tap_land_action_auto_pilot_walk_short_label),
    LOCAL_TELEPORT("Local Teleport", "Teleport", labelRes = R.string.enum_double_tap_land_action_local_teleport, shortLabelRes = R.string.enum_double_tap_land_action_local_teleport_short_label),
    ;

    val isEnabled: Boolean get() = this != NONE

    companion object {
        val DEFAULT: DoubleTapLandAction = LOCAL_TELEPORT

        fun fromKey(raw: String?): DoubleTapLandAction = entries.firstOrNull {
            it.name.equals(raw?.trim(), ignoreCase = true)
        } ?: DEFAULT
    }
}

/**
 * Saved resident account profile for Linkpoint's one-tap Alt Switcher.
 * Passwords and MFA hashes are NEVER stored here — they stay strictly inside Keystore-backed [SecretStore].
 */
data class SavedAccountProfile(
    val gridKey: String,
    val gridLabel: String,
    val residentName: String,
    val startLocation: String = "last",
    val lastLoginMs: Long = 0L,
) {
    fun normalizedIdentity(): String = "${gridKey.trim().lowercase(Locale.US)}|${residentName.trim().lowercase(Locale.US)}"
}

/** Dependency-free wire codec for persisting [SavedAccountProfile] lists in SharedPreferences. */
object SavedAccountCodec {
    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(profiles: List<SavedAccountProfile>): String = profiles.joinToString("\n") { p ->
        "${esc(p.gridKey)}|${esc(p.gridLabel)}|${esc(p.residentName)}|${esc(p.startLocation)}|${p.lastLoginMs}"
    }

    fun decode(raw: String?): List<SavedAccountProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<SavedAccountProfile>()
        val seen = HashSet<String>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 5) continue
            val gridKey = unesc(parts[0]).trim()
            val gridLabel = unesc(parts[1]).trim()
            val name = unesc(parts[2]).trim()
            val start = unesc(parts[3]).trim().ifBlank { "last" }
            val lastMs = parts[4].toLongOrNull() ?: 0L
            if (gridKey.isBlank() || name.isBlank()) continue
            val profile = SavedAccountProfile(gridKey, gridLabel.ifBlank { gridKey }, name, start, lastMs)
            if (seen.add(profile.normalizedIdentity())) {
                out += profile
            }
        }
        return out.sortedByDescending { it.lastLoginMs }
    }
}

/** Dependency-free wire codec for persisting recent [TeleportHistoryEntry] items per grid. */
object RecentTeleportCodec {
    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(entries: List<app.linkpoint.core.model.TeleportHistoryEntry>): String = entries.take(app.linkpoint.core.model.TeleportHistoryFilter.DEFAULT_MAX_RECENT)
        .joinToString("\n") { e ->
            "${esc(e.regionName)}|${e.regionHandle}|${e.x}|${e.y}|${e.z}|${e.timestampMs}"
        }

    fun decode(raw: String?): List<app.linkpoint.core.model.TeleportHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed = ArrayList<app.linkpoint.core.model.TeleportHistoryEntry>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 6) continue
            val region = unesc(parts[0]).trim()
            val handle = parts[1].toLongOrNull() ?: continue
            val x = parts[2].toFloatOrNull() ?: continue
            val y = parts[3].toFloatOrNull() ?: continue
            val z = parts[4].toFloatOrNull() ?: continue
            val ts = parts[5].toLongOrNull() ?: 0L
            if (region.isBlank()) continue
            parsed += app.linkpoint.core.model.TeleportHistoryEntry(
                regionName = region,
                regionHandle = handle,
                x = x,
                y = y,
                z = z,
                timestampMs = ts,
            )
        }
        return app.linkpoint.core.model.TeleportHistoryFilter.mergeRecent(parsed, emptyList())
    }
}

/**
 * Cached favorite landmark resolved during an active grid session for quick selection on LoginScreen.
 */
data class CachedFavoriteLandmark(
    val name: String,
    val regionName: String,
    val x: Int,
    val y: Int,
    val z: Int,
) {
    /** Login `start` parameter format validated through [app.linkpoint.core.login.LoginClient.normalizeStart]. */
    fun toStartLocationUri(): String = app.linkpoint.core.login.LoginClient.normalizeStart("uri:$regionName&$x&$y&$z")

    fun coordinatesLabel(): String = "$regionName ($x, $y, $z)"
}

/** Dependency-free wire codec for persisting per-account [CachedFavoriteLandmark] lists in SharedPreferences. */
object CachedFavoriteLandmarkCodec {
    const val MAX_CACHED_FAVORITES = 64

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("|", "\\p").replace("\r", "").replace("\n", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(landmarks: List<CachedFavoriteLandmark>): String = landmarks
        .asSequence()
        .mapNotNull(::sanitize)
        .distinctBy { dedupKey(it) }
        .take(MAX_CACHED_FAVORITES)
        .joinToString("\n") { lm ->
            "${esc(lm.name)}|${esc(lm.regionName)}|${lm.x}|${lm.y}|${lm.z}"
        }

    fun decode(raw: String?): List<CachedFavoriteLandmark> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<CachedFavoriteLandmark>()
        val seen = HashSet<String>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 5) continue
            val name = unesc(parts[0]).trim()
            val region = unesc(parts[1]).trim()
            val x = parts[2].toIntOrNull() ?: continue
            val y = parts[3].toIntOrNull() ?: continue
            val z = parts[4].toIntOrNull() ?: continue
            val sanitized = sanitize(CachedFavoriteLandmark(name, region, x, y, z)) ?: continue
            if (seen.add(dedupKey(sanitized))) {
                out += sanitized
                if (out.size >= MAX_CACHED_FAVORITES) break
            }
        }
        return out
    }

    private fun sanitize(entry: CachedFavoriteLandmark): CachedFavoriteLandmark? {
        val name = entry.name.trim()
        val region = entry.regionName.trim()
        if (name.isEmpty() || region.isEmpty()) return null
        val x = entry.x.coerceIn(app.linkpoint.core.tools.SlurlParser.MIN_XY, app.linkpoint.core.tools.SlurlParser.MAX_XY)
        val y = entry.y.coerceIn(app.linkpoint.core.tools.SlurlParser.MIN_XY, app.linkpoint.core.tools.SlurlParser.MAX_XY)
        val z = entry.z.coerceIn(app.linkpoint.core.tools.SlurlParser.MIN_Z, app.linkpoint.core.tools.SlurlParser.MAX_Z)
        val candidate = CachedFavoriteLandmark(name = name, regionName = region, x = x, y = y, z = z)
        if (runCatching { candidate.toStartLocationUri() }.isFailure) return null
        return candidate
    }

    private fun dedupKey(entry: CachedFavoriteLandmark): String = "${entry.name.lowercase(Locale.US)}|${entry.regionName.lowercase(Locale.US)}|${entry.x}|${entry.y}|${entry.z}"
}
