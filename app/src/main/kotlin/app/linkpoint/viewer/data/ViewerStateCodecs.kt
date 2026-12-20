package app.linkpoint.viewer.data

import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.HudStableKey
import app.linkpoint.viewer.world.MultiHudState
import app.linkpoint.viewer.world.PersistedHudEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.UUID

private val viewerStateJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Versioned `kotlinx.serialization.json` codec for Phototools [CameraBookmark] persistence in `SharedPreferences`.
 * Bounded to [MAX_CAMERA_BOOKMARKS] entries; corrupt payloads or individual bad entries fail open.
 */
object CameraBookmarkCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_CAMERA_BOOKMARKS = 50
    const val MAX_NAME_LENGTH = 64
    private const val MAX_COORD = 4096f

    @Serializable
    private data class Vec3Dto(
        val x: Double,
        val y: Double,
        val z: Double,
    )

    @Serializable
    private data class Vec3DecodeDto(
        val x: JsonPrimitive? = null,
        val y: JsonPrimitive? = null,
        val z: JsonPrimitive? = null,
    )

    @Serializable
    private data class CameraBookmarkDto(
        val id: String,
        val name: String,
        val yaw: Double,
        val pitch: Double,
        val distance: Double,
        val fov: Double,
        val mode: String,
        val freeOffset: Vec3Dto,
        val rollDegrees: Double,
        val focusTarget: Vec3Dto? = null,
    )

    @Serializable
    private data class CameraBookmarksEnvelopeDto(
        val v: Int = SCHEMA_VERSION,
        val items: List<CameraBookmarkDto>,
    )

    @Serializable
    private data class CameraBookmarkDecodeDto(
        val id: String = "",
        val name: String = "",
        val yaw: JsonPrimitive? = null,
        val pitch: JsonPrimitive? = null,
        val distance: JsonPrimitive? = null,
        val fov: JsonPrimitive? = null,
        val fovDegrees: JsonPrimitive? = null,
        val mode: String = CameraMode.ORBIT.name,
        val focusTarget: JsonObject? = null,
        val freeOffset: JsonObject? = null,
        val rollDegrees: JsonPrimitive? = null,
    )

    fun sanitizeName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH)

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

    private fun encodeVec3(v: Vec3): Vec3Dto = Vec3Dto(
        x = v.x.toDouble(),
        y = v.y.toDouble(),
        z = v.z.toDouble(),
    )

    private fun decodeVec3(obj: JsonObject?): Vec3? {
        if (obj == null) return null
        val dto = runCatching {
            viewerStateJson.decodeFromJsonElement(Vec3DecodeDto.serializer(), obj)
        }.getOrNull() ?: return null
        val x = dto.x?.doubleOrNull?.toFloat() ?: Float.NaN
        val y = dto.y?.doubleOrNull?.toFloat() ?: Float.NaN
        val z = dto.z?.doubleOrNull?.toFloat() ?: Float.NaN
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        return Vec3(
            x.coerceIn(-MAX_COORD, MAX_COORD),
            y.coerceIn(-MAX_COORD, MAX_COORD),
            z.coerceIn(-MAX_COORD, MAX_COORD),
        )
    }

    fun encode(bookmarks: List<CameraBookmark>): String {
        val items = ArrayList<CameraBookmarkDto>()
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
            items += CameraBookmarkDto(
                id = b.id.trim().ifEmpty { UUID.randomUUID().toString() },
                name = name,
                yaw = b.yaw.toDouble(),
                pitch = b.pitch.toDouble(),
                distance = b.distance.toDouble(),
                fov = CameraRig.clampFovDegrees(b.fovDegrees).toDouble(),
                mode = b.mode.name,
                freeOffset = encodeVec3(b.freeOffset),
                rollDegrees = roll.toDouble(),
                focusTarget = b.focusTarget?.let(::encodeVec3),
            )
        }
        return viewerStateJson.encodeToString(
            CameraBookmarksEnvelopeDto.serializer(),
            CameraBookmarksEnvelopeDto(v = SCHEMA_VERSION, items = items),
        )
    }

    fun decode(raw: String?): List<CameraBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val trimmed = raw.trim()
            val rootElem = viewerStateJson.parseToJsonElement(trimmed)
            val arr = when (rootElem) {
                is JsonArray -> rootElem

                is JsonObject -> {
                    val version = (rootElem["v"] as? JsonPrimitive)?.intOrNull ?: SCHEMA_VERSION
                    if (version > SCHEMA_VERSION) return emptyList()
                    rootElem["items"] as? JsonArray ?: return emptyList()
                }

                else -> return emptyList()
            }
            val out = ArrayList<CameraBookmark>(minOf(arr.size, MAX_CAMERA_BOOKMARKS))
            for (elem in arr) {
                if (elem !is JsonObject) continue
                val dto = runCatching {
                    viewerStateJson.decodeFromJsonElement(CameraBookmarkDecodeDto.serializer(), elem)
                }.getOrNull() ?: continue
                val name = sanitizeName(dto.name)
                if (name.isEmpty()) continue
                val yaw = dto.yaw?.doubleOrNull?.toFloat() ?: Float.NaN
                val pitch = dto.pitch?.doubleOrNull?.toFloat() ?: Float.NaN
                val distance = dto.distance?.doubleOrNull?.toFloat() ?: Float.NaN
                val fov = when {
                    dto.fov != null -> dto.fov.doubleOrNull?.toFloat() ?: 60f
                    dto.fovDegrees != null -> dto.fovDegrees.doubleOrNull?.toFloat() ?: 60f
                    else -> 60f
                }
                if (!yaw.isFinite() || !pitch.isFinite() || !distance.isFinite() || !fov.isFinite()) {
                    continue
                }
                val id = dto.id.trim().ifEmpty { UUID.randomUUID().toString() }
                val mode = CameraMode.entries.firstOrNull { it.name == dto.mode } ?: CameraMode.ORBIT
                val focusTarget = decodeVec3(dto.focusTarget)
                val freeOffset = decodeVec3(dto.freeOffset) ?: Vec3.ZERO
                val rawRoll = dto.rollDegrees?.doubleOrNull?.toFloat() ?: 0f
                val rollDegrees = if (rawRoll.isFinite()) {
                    rawRoll.coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES)
                } else {
                    0f
                }
                val _ = out.removeAll { it.name == name }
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
 * Versioned `kotlinx.serialization.json` codec for per-resident [AvatarRenderOverride] persistence in `SharedPreferences`.
 * Uses an ordered JSON array to preserve exact LRU order (oldest -> newest) bounded to [MAX_AVATAR_OVERRIDES].
 */
object AvatarOverrideCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_AVATAR_OVERRIDES = 500

    @Serializable
    private data class AvatarOverrideEntryDto(
        val id: String = "",
        val override: String = "",
    )

    @Serializable
    private data class AvatarOverridesEnvelopeDto(
        val v: Int = SCHEMA_VERSION,
        val entries: List<AvatarOverrideEntryDto>,
    )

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
            val _ = next.remove(eldest)
        }
        return next
    }

    fun encode(overrides: Map<UUID, AvatarRenderOverride>): String {
        val entries = overrides.entries
            .filter { it.value != AvatarRenderOverride.AUTO }
            .takeLast(MAX_AVATAR_OVERRIDES)
            .map { (id, ov) ->
                AvatarOverrideEntryDto(id = id.toString(), override = ov.name)
            }
        return viewerStateJson.encodeToString(
            AvatarOverridesEnvelopeDto.serializer(),
            AvatarOverridesEnvelopeDto(v = SCHEMA_VERSION, entries = entries),
        )
    }

    fun decode(raw: String?): Map<UUID, AvatarRenderOverride> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = viewerStateJson.parseToJsonElement(raw) as? JsonObject ?: return emptyMap()
            val version = (root["v"] as? JsonPrimitive)?.intOrNull ?: SCHEMA_VERSION
            if (version > SCHEMA_VERSION) return emptyMap()
            val arr = root["entries"] as? JsonArray ?: return emptyMap()
            val out = LinkedHashMap<UUID, AvatarRenderOverride>()
            for (elem in arr) {
                if (elem !is JsonObject) continue
                val dto = runCatching {
                    viewerStateJson.decodeFromJsonElement(AvatarOverrideEntryDto.serializer(), elem)
                }.getOrNull() ?: continue
                val idRaw = dto.id.trim()
                val ovRaw = dto.override.trim()
                if (idRaw.isEmpty() || ovRaw.isEmpty()) continue
                val id = runCatching { UUID.fromString(idRaw) }.getOrNull() ?: continue
                val ov = AvatarRenderOverride.entries.firstOrNull { it.name == ovRaw } ?: continue
                if (ov == AvatarRenderOverride.AUTO) continue
                val _ = out.remove(id)
                out[id] = ov
            }
            while (out.size > MAX_AVATAR_OVERRIDES) {
                val eldest = out.keys.firstOrNull() ?: break
                val _ = out.remove(eldest)
            }
            out
        }.getOrDefault(emptyMap())
    }
}

/**
 * Versioned `kotlinx.serialization.json` codec for [app.linkpoint.viewer.layout.LpLayoutPackSwitcher] namespaced
 * property maps persisted in `SharedPreferences`.
 */
object LayoutPackOverridesCodec {
    const val SCHEMA_VERSION = 1

    @Serializable
    private data class LayoutPackOverridesEnvelopeDto(
        val v: Int = SCHEMA_VERSION,
        val props: Map<String, String>,
    )

    fun encode(overrides: Map<String, String>): String {
        val props = LinkedHashMap<String, String>(overrides.size)
        for ((k, v) in overrides) {
            if (k.isBlank()) continue
            props[k] = v
        }
        return viewerStateJson.encodeToString(
            LayoutPackOverridesEnvelopeDto.serializer(),
            LayoutPackOverridesEnvelopeDto(v = SCHEMA_VERSION, props = props),
        )
    }

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = viewerStateJson.parseToJsonElement(raw) as? JsonObject ?: return emptyMap()
            val version = (root["v"] as? JsonPrimitive)?.intOrNull ?: SCHEMA_VERSION
            if (version > SCHEMA_VERSION) return emptyMap()
            val props = root["props"] as? JsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, String>(props.size)
            for ((key, value) in props) {
                if (key.isBlank() || value is JsonNull) continue
                if (value is JsonPrimitive) {
                    out[key] = value.content
                }
            }
            out
        }.getOrDefault(emptyMap())
    }
}

/**
 * Versioned `kotlinx.serialization.json` codec for per-HUD layout overrides and manual-hide flags in
 * `SharedPreferences`. Uses an ordered JSON array to preserve deterministic LRU order
 * (oldest -> newest) bounded to [MAX_HUD_ENTRIES]. Ephemeral [HudStableKey.Local] keys
 * are skipped; corrupt payloads, unknown future schema versions, and non-finite floats
 * fail open to default HUD transforms.
 */
object MultiHudStateCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_HUD_ENTRIES = MultiHudState.DEFAULT_MAX_PERSISTED_ENTRIES
    private const val KIND_ATTACH_ITEM = "attach_item"
    private const val KIND_OBJECT_UUID = "object_uuid"
    private const val FLOAT_EPSILON = 1e-4f
    private val ZERO_UUID = UUID(0L, 0L)

    @Serializable
    private data class MultiHudEntryDto(
        val kind: String,
        val id: String,
        val scale: Double,
        val offsetX: Double,
        val offsetY: Double,
        val hidden: Boolean,
    )

    @Serializable
    private data class MultiHudEnvelopeDto(
        val v: Int = SCHEMA_VERSION,
        val entries: List<MultiHudEntryDto>,
    )

    @Serializable
    private data class MultiHudEntryDecodeDto(
        val kind: String = "",
        val id: String = "",
        val scale: JsonPrimitive? = null,
        val offsetX: JsonPrimitive? = null,
        val offsetY: JsonPrimitive? = null,
        val hidden: JsonPrimitive? = null,
    )

    private fun sanitizeFloat(raw: Float, defaultValue: Float, min: Float, max: Float): Float = if (raw.isFinite()) raw.coerceIn(min, max) else defaultValue

    private fun isDefaultEntry(scale: Float, offsetX: Float, offsetY: Float, hidden: Boolean): Boolean = !hidden &&
        kotlin.math.abs(scale - 1f) < FLOAT_EPSILON &&
        kotlin.math.abs(offsetX) < FLOAT_EPSILON &&
        kotlin.math.abs(offsetY) < FLOAT_EPSILON

    fun encode(entries: List<PersistedHudEntry>): String {
        val deduplicated = LinkedHashMap<HudStableKey, PersistedHudEntry>()
        for (entry in entries) {
            val key = entry.key
            val uuid = when (key) {
                is HudStableKey.AttachItem -> key.attachItemId
                is HudStableKey.ObjectUuid -> key.fullId
                is HudStableKey.Local -> continue
            }
            if (uuid == ZERO_UUID) continue
            val scale = sanitizeFloat(
                entry.scaleFactor,
                1f,
                MultiHudState.DEFAULT_HUD_SCALE_MIN,
                MultiHudState.DEFAULT_HUD_SCALE_MAX,
            )
            val offsetX = sanitizeFloat(
                entry.offsetX,
                0f,
                -MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                MultiHudState.DEFAULT_HUD_OFFSET_MAX,
            )
            val offsetY = sanitizeFloat(
                entry.offsetY,
                0f,
                -MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                MultiHudState.DEFAULT_HUD_OFFSET_MAX,
            )
            if (isDefaultEntry(scale, offsetX, offsetY, entry.hidden)) {
                val _ = deduplicated.remove(key)
                continue
            }
            val _ = deduplicated.remove(key)
            deduplicated[key] = PersistedHudEntry(
                key = key,
                scaleFactor = scale,
                offsetX = offsetX,
                offsetY = offsetY,
                hidden = entry.hidden,
            )
        }
        val bounded = deduplicated.values.toList().takeLast(MAX_HUD_ENTRIES)
        val dtos = ArrayList<MultiHudEntryDto>(bounded.size)
        for (entry in bounded) {
            val (kind, uuid) = when (val key = entry.key) {
                is HudStableKey.AttachItem -> KIND_ATTACH_ITEM to key.attachItemId
                is HudStableKey.ObjectUuid -> KIND_OBJECT_UUID to key.fullId
                is HudStableKey.Local -> continue
            }
            dtos += MultiHudEntryDto(
                kind = kind,
                id = uuid.toString(),
                scale = entry.scaleFactor.toDouble(),
                offsetX = entry.offsetX.toDouble(),
                offsetY = entry.offsetY.toDouble(),
                hidden = entry.hidden,
            )
        }
        return viewerStateJson.encodeToString(
            MultiHudEnvelopeDto.serializer(),
            MultiHudEnvelopeDto(v = SCHEMA_VERSION, entries = dtos),
        )
    }

    fun decode(raw: String?): List<PersistedHudEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = viewerStateJson.parseToJsonElement(raw) as? JsonObject ?: return emptyList()
            val version = (root["v"] as? JsonPrimitive)?.intOrNull ?: SCHEMA_VERSION
            if (version <= 0 || version > SCHEMA_VERSION) return emptyList()
            val arr = root["entries"] as? JsonArray ?: return emptyList()
            val out = LinkedHashMap<HudStableKey, PersistedHudEntry>()
            for (elem in arr) {
                if (elem !is JsonObject) continue
                val dto = runCatching {
                    viewerStateJson.decodeFromJsonElement(MultiHudEntryDecodeDto.serializer(), elem)
                }.getOrNull() ?: continue
                val kind = dto.kind.trim()
                val idRaw = dto.id.trim()
                if (kind.isEmpty() || idRaw.isEmpty()) continue
                val uuid = runCatching { UUID.fromString(idRaw) }.getOrNull() ?: continue
                if (uuid == ZERO_UUID) continue
                val key = when (kind) {
                    KIND_ATTACH_ITEM -> HudStableKey.AttachItem(uuid)
                    KIND_OBJECT_UUID -> HudStableKey.ObjectUuid(uuid)
                    else -> continue
                }
                val scale = sanitizeFloat(
                    dto.scale?.doubleOrNull?.toFloat() ?: 1f,
                    1f,
                    MultiHudState.DEFAULT_HUD_SCALE_MIN,
                    MultiHudState.DEFAULT_HUD_SCALE_MAX,
                )
                val offsetX = sanitizeFloat(
                    dto.offsetX?.doubleOrNull?.toFloat() ?: 0f,
                    0f,
                    -MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                    MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                )
                val offsetY = sanitizeFloat(
                    dto.offsetY?.doubleOrNull?.toFloat() ?: 0f,
                    0f,
                    -MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                    MultiHudState.DEFAULT_HUD_OFFSET_MAX,
                )
                val hidden = dto.hidden?.booleanOrNull ?: false
                if (isDefaultEntry(scale, offsetX, offsetY, hidden)) {
                    val _ = out.remove(key)
                    continue
                }
                val _ = out.remove(key)
                out[key] = PersistedHudEntry(
                    key = key,
                    scaleFactor = scale,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    hidden = hidden,
                )
            }
            while (out.size > MAX_HUD_ENTRIES) {
                val eldest = out.keys.firstOrNull() ?: break
                val _ = out.remove(eldest)
            }
            out.values.toList()
        }.getOrDefault(emptyList())
    }
}
