package app.linkpoint.viewer.data

import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Versioned `org.json` codec for Phototools [CameraBookmark] persistence in `SharedPreferences`.
 * Bounded to [MAX_CAMERA_BOOKMARKS] entries; corrupt payloads or individual bad entries fail open.
 */
object CameraBookmarkCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_CAMERA_BOOKMARKS = 50
    const val MAX_NAME_LENGTH = 64
    private const val MAX_COORD = 4096f

    fun sanitizeName(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH)

    fun addOrReplace(
        existing: List<CameraBookmark>,
        bookmark: CameraBookmark,
    ): List<CameraBookmark> {
        val cleanName = sanitizeName(bookmark.name)
        if (cleanName.isEmpty()) return existing.takeLast(MAX_CAMERA_BOOKMARKS)
        val cleanId = bookmark.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalized = bookmark.copy(
            id = cleanId,
            name = cleanName,
            fovDegrees = CameraRig.clampFovDegrees(bookmark.fovDegrees),
            rollDegrees = if (bookmark.rollDegrees.isFinite()) {
                bookmark.rollDegrees.coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES)
            } else {
                0f
            },
        )
        return (existing.filterNot { it.name == cleanName } + normalized)
            .takeLast(MAX_CAMERA_BOOKMARKS)
    }

    private fun encodeVec3(v: Vec3): JSONObject = JSONObject()
        .put("x", v.x.toDouble())
        .put("y", v.y.toDouble())
        .put("z", v.z.toDouble())

    private fun decodeVec3(obj: JSONObject?): Vec3? {
        if (obj == null) return null
        val x = obj.optDouble("x", Double.NaN).toFloat()
        val y = obj.optDouble("y", Double.NaN).toFloat()
        val z = obj.optDouble("z", Double.NaN).toFloat()
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        return Vec3(
            x.coerceIn(-MAX_COORD, MAX_COORD),
            y.coerceIn(-MAX_COORD, MAX_COORD),
            z.coerceIn(-MAX_COORD, MAX_COORD),
        )
    }

    fun encode(bookmarks: List<CameraBookmark>): String {
        val items = JSONArray()
        for (b in bookmarks.takeLast(MAX_CAMERA_BOOKMARKS)) {
            val name = sanitizeName(b.name)
            if (name.isEmpty()) continue
            if (!b.yaw.isFinite() || !b.pitch.isFinite() || !b.distance.isFinite() || !b.fovDegrees.isFinite()) {
                continue
            }
            val roll = if (b.rollDegrees.isFinite()) {
                b.rollDegrees.coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES)
            } else {
                0f
            }
            val obj = JSONObject()
                .put("id", b.id.trim().ifEmpty { UUID.randomUUID().toString() })
                .put("name", name)
                .put("yaw", b.yaw.toDouble())
                .put("pitch", b.pitch.toDouble())
                .put("distance", b.distance.toDouble())
                .put("fov", CameraRig.clampFovDegrees(b.fovDegrees).toDouble())
                .put("mode", b.mode.name)
                .put("freeOffset", encodeVec3(b.freeOffset))
                .put("rollDegrees", roll.toDouble())
            b.focusTarget?.let { obj.put("focusTarget", encodeVec3(it)) }
            items.put(obj)
        }
        return JSONObject()
            .put("v", SCHEMA_VERSION)
            .put("items", items)
            .toString()
    }

    fun decode(raw: String?): List<CameraBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val trimmed = raw.trim()
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                val version = root.optInt("v", SCHEMA_VERSION)
                if (version > SCHEMA_VERSION) return emptyList()
                root.optJSONArray("items") ?: return emptyList()
            }
            val out = ArrayList<CameraBookmark>(minOf(arr.length(), MAX_CAMERA_BOOKMARKS))
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = sanitizeName(obj.optString("name", ""))
                if (name.isEmpty()) continue
                val yaw = obj.optDouble("yaw", Double.NaN).toFloat()
                val pitch = obj.optDouble("pitch", Double.NaN).toFloat()
                val distance = obj.optDouble("distance", Double.NaN).toFloat()
                val fov = when {
                    obj.has("fov") -> obj.optDouble("fov", 60.0).toFloat()
                    obj.has("fovDegrees") -> obj.optDouble("fovDegrees", 60.0).toFloat()
                    else -> 60f
                }
                if (!yaw.isFinite() || !pitch.isFinite() || !distance.isFinite() || !fov.isFinite()) {
                    continue
                }
                val id = obj.optString("id", "").trim().ifEmpty { UUID.randomUUID().toString() }
                val modeName = obj.optString("mode", CameraMode.ORBIT.name)
                val mode = CameraMode.entries.firstOrNull { it.name == modeName } ?: CameraMode.ORBIT
                val focusTarget = decodeVec3(obj.optJSONObject("focusTarget"))
                val freeOffset = decodeVec3(obj.optJSONObject("freeOffset")) ?: Vec3.ZERO
                val rawRoll = obj.optDouble("rollDegrees", 0.0).toFloat()
                val rollDegrees = if (rawRoll.isFinite()) {
                    rawRoll.coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES)
                } else {
                    0f
                }
                out.removeAll { it.name == name }
                out += CameraBookmark(
                    id = id,
                    name = name,
                    yaw = yaw,
                    pitch = pitch,
                    distance = distance,
                    fovDegrees = CameraRig.clampFovDegrees(fov),
                    mode = mode,
                    focusTarget = focusTarget,
                    freeOffset = freeOffset,
                    rollDegrees = rollDegrees,
                )
            }
            out.takeLast(MAX_CAMERA_BOOKMARKS)
        }.getOrDefault(emptyList())
    }
}

/**
 * Versioned `org.json` codec for per-resident [AvatarRenderOverride] persistence in `SharedPreferences`.
 * Uses an ordered JSON array to preserve exact LRU order (oldest -> newest) bounded to [MAX_AVATAR_OVERRIDES].
 */
object AvatarOverrideCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_AVATAR_OVERRIDES = 500

    fun applyLruUpdate(
        current: Map<UUID, AvatarRenderOverride>,
        avatarId: UUID,
        override: AvatarRenderOverride,
    ): Map<UUID, AvatarRenderOverride> {
        val next = LinkedHashMap<UUID, AvatarRenderOverride>(minOf(current.size + 1, MAX_AVATAR_OVERRIDES + 1))
        for ((id, ov) in current) {
            if (id != avatarId && ov != AvatarRenderOverride.AUTO) {
                next[id] = ov
            }
        }
        if (override != AvatarRenderOverride.AUTO) {
            next[avatarId] = override
        }
        while (next.size > MAX_AVATAR_OVERRIDES) {
            val eldest = next.keys.firstOrNull() ?: break
            next.remove(eldest)
        }
        return next
    }

    fun encode(overrides: Map<UUID, AvatarRenderOverride>): String {
        val entries = JSONArray()
        val bounded = overrides.entries
            .filter { it.value != AvatarRenderOverride.AUTO }
            .takeLast(MAX_AVATAR_OVERRIDES)
        for ((id, ov) in bounded) {
            entries.put(
                JSONObject()
                    .put("id", id.toString())
                    .put("override", ov.name),
            )
        }
        return JSONObject()
            .put("v", SCHEMA_VERSION)
            .put("entries", entries)
            .toString()
    }

    fun decode(raw: String?): Map<UUID, AvatarRenderOverride> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val version = root.optInt("v", SCHEMA_VERSION)
            if (version > SCHEMA_VERSION) return emptyMap()
            val arr = root.optJSONArray("entries") ?: return emptyMap()
            val out = LinkedHashMap<UUID, AvatarRenderOverride>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val idRaw = obj.optString("id", "").trim()
                val ovRaw = obj.optString("override", "").trim()
                if (idRaw.isEmpty() || ovRaw.isEmpty()) continue
                val id = runCatching { UUID.fromString(idRaw) }.getOrNull() ?: continue
                val ov = AvatarRenderOverride.entries.firstOrNull { it.name == ovRaw } ?: continue
                if (ov == AvatarRenderOverride.AUTO) continue
                out.remove(id)
                out[id] = ov
            }
            while (out.size > MAX_AVATAR_OVERRIDES) {
                val eldest = out.keys.firstOrNull() ?: break
                out.remove(eldest)
            }
            out
        }.getOrDefault(emptyMap())
    }
}

/**
 * Versioned `org.json` codec for [app.linkpoint.viewer.layout.LpLayoutPackSwitcher] namespaced
 * property maps persisted in `SharedPreferences`.
 */
object LayoutPackOverridesCodec {
    const val SCHEMA_VERSION = 1

    fun encode(overrides: Map<String, String>): String {
        val props = JSONObject()
        for ((k, v) in overrides) {
            if (k.isBlank()) continue
            props.put(k, v)
        }
        return JSONObject()
            .put("v", SCHEMA_VERSION)
            .put("props", props)
            .toString()
    }

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val version = root.optInt("v", SCHEMA_VERSION)
            if (version > SCHEMA_VERSION) return emptyMap()
            val props = root.optJSONObject("props") ?: return emptyMap()
            val out = LinkedHashMap<String, String>(props.length())
            val keys = props.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.isNullOrBlank() || props.isNull(key)) continue
                val value = props.opt(key)
                if (value is String || value is Number || value is Boolean) {
                    out[key] = value.toString()
                }
            }
            out
        }.getOrDefault(emptyMap())
    }
}
