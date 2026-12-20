package app.linkpoint.core.scene

import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import java.util.UUID

/**
 * Per-face media (MoaP) — the ObjectMedia capability (design §6, Phase 5).
 *
 * There is NO ObjectMedia UDP message at the pinned viewer commit (cf58687):
 * ObjectMedia is an HTTP capability (`LLObjectMediaDataClient`). The simulator
 * announces a new media version in the ObjectUpdate `MediaURL` field — the
 * string `x-mv:<10-digit version>/<update uuid>` — and the viewer pulls the
 * cap, sending `{object_id, media_version}` and receiving
 * `{object_media_data: [LLMediaEntry, ...], media_version}`. One entry per
 * face, in texture-index order; a null entry means that face has no media.
 *
 * A [MediaEntry] mirrors `LLMediaEntry` (`llmediaentry.cpp:36-54` keys). There
 * is NO MediaType field on it (that exists only in parcel media), and the
 * media texture id is NOT server-supplied: `LLMediaEntry::getMediaID`
 * lazily generates a viewer-local random UUID, used as the key for the media
 * texture the plugin writes frames into. The trunk generates that id once per
 * (object, face) and keeps it stable across re-fetches ([mediaTextureIdsFor]).
 */
data class MediaEntry(
    /** The URL the script/UI set (the media's home page). */
    val homeUrl: String = "",
    /** The URL the media has navigated to. */
    val currentUrl: String = "",
    val autoLoop: Boolean = false,
    val autoPlay: Boolean = false,
    val autoScale: Boolean = false,
    val autoZoom: Boolean = false,
    /** LLMediaEntry controls: 0 STANDARD, 1 MINI. */
    val controls: Int = 0,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val altImageEnable: Boolean = false,
    val firstClickInteract: Boolean = false,
    val whitelistEnable: Boolean = false,
    val whitelist: List<String> = emptyList(),
    /**
     * Interact/control permissions as a PERM_* bitmask (`llmediaentry.h:326–336`).
     * Default PERM_ALL (0x07): the viewer's `LLMediaEntry` ctor sets
     * mPermsInteract/mPermsControl to PERM_ALL — a fresh entry allows
     * everyone until the sim says otherwise.
     */
    val permsInteract: Int = ObjectMediaPlayback.PERM_ALL,
    val permsControl: Int = ObjectMediaPlayback.PERM_ALL,
)

/** A parsed media-version string: the `x-mv:` version plus the update id. */
data class MediaVersion(val version: Long, val updateId: UUID)

object ObjectMedia {
    const val VERSION_PREFIX = "x-mv:"
    const val CONTROLS_STANDARD = 0
    const val CONTROLS_MINI = 1
    val NULL_ID: UUID = UUID(0, 0)

    /** Parse `x-mv:<10-digit version>/<update uuid>`; garbage or empty is null. */
    fun parseMediaVersion(raw: String?): MediaVersion? {
        if (raw.isNullOrEmpty() || !raw.startsWith(VERSION_PREFIX)) return null
        val rest = raw.removePrefix(VERSION_PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val version = rest.substring(0, slash).toLongOrNull() ?: return null
        val updateId = runCatching { UUID.fromString(rest.substring(slash + 1)) }.getOrNull() ?: return null
        return MediaVersion(version, updateId)
    }

    /**
     * The viewer's application rule (`LLVOVolume::updateObjectMediaData`):
     * apply a fetched version only when it is strictly newer than the last one
     * fetched. An equal version is a re-delivery, not an update.
     */
    fun isNewerVersion(fetched: MediaVersion?, lastFetched: MediaVersion?): Boolean = fetched != null && (lastFetched == null || fetched.version > lastFetched.version)

    private fun bool(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v == "1" || v.equals("true", ignoreCase = true)
        else -> false
    }

    private fun int(v: Any?): Int = when (v) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: 0
        else -> 0
    }

    /** An int field, defaulting to [default] when the key is absent (the viewer's ctor default, not 0). */
    private fun intOr(v: Any?, default: Int): Int = when (v) {
        null -> default
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }

    private fun str(v: Any?): String = v as? String ?: ""

    /** Parse one LLMediaEntry map from the cap response (keys per llmediaentry.cpp). */
    fun parseEntry(map: Map<String, Any?>): MediaEntry = MediaEntry(
        homeUrl = str(map["home_url"]),
        currentUrl = str(map["current_url"]),
        autoLoop = bool(map["auto_loop"]),
        autoPlay = bool(map["auto_play"]),
        autoScale = bool(map["auto_scale"]),
        autoZoom = bool(map["auto_zoom"]),
        controls = int(map["controls"]),
        widthPx = int(map["width_pixels"]),
        heightPx = int(map["height_pixels"]),
        altImageEnable = bool(map["alt_image_enable"]),
        firstClickInteract = bool(map["first_click_interact"]),
        whitelistEnable = bool(map["whitelist_enable"]),
        whitelist = map["whitelist"].asLlsdList().orEmpty().mapNotNull { it as? String },
        permsInteract = intOr(map["perms_interact"], ObjectMediaPlayback.PERM_ALL),
        permsControl = intOr(map["perms_control"], ObjectMediaPlayback.PERM_ALL),
    )

    /**
     * Parse the ObjectMedia cap response: the `object_media_data` array (one
     * entry per face, null where the face has no media) plus `media_version`.
     * An entry that is not a map is treated as no media for that face.
     */
    fun parseResponse(root: Map<String, Any?>): Pair<List<MediaEntry?>, MediaVersion?> {
        val entries = root["object_media_data"].asLlsdList()?.map { item ->
            item.asLlsdMap()?.let { parseEntry(it) }
        } ?: emptyList()
        return entries to parseMediaVersion(root["media_version"] as? String)
    }

    /**
     * Build the per-face media texture id list for [SimObject.mediaTextureIds].
     * A face with media keeps the id it already had (the viewer's lazily
     * generated id, stable across re-fetches); a face gaining media for the
     * first time gets a fresh random id; a face with no media gets the null id.
     * The ids are viewer-local — no asset fetch ever runs for them.
     */
    fun mediaTextureIdsFor(entries: List<MediaEntry?>, previous: List<UUID>): List<UUID> = entries.mapIndexed { i, entry ->
        if (entry == null) {
            NULL_ID
        } else {
            previous.getOrNull(i)?.takeUnless { it == NULL_ID } ?: UUID.randomUUID()
        }
    }

    /** The RequestGet payload for the ObjectMedia cap: `{object_id, media_version}`. */
    fun requestPayload(objectId: UUID, version: String): Map<String, Any?> = mapOf("object_id" to objectId, "media_version" to version)

    /** Serialize one [MediaEntry] into an LLSD map covering all 15 `LLMediaEntry` fields. */
    fun serializeEntry(entry: MediaEntry): Map<String, Any?> = linkedMapOf(
        "home_url" to entry.homeUrl,
        "current_url" to entry.currentUrl,
        "auto_loop" to entry.autoLoop,
        "auto_play" to entry.autoPlay,
        "auto_scale" to entry.autoScale,
        "auto_zoom" to entry.autoZoom,
        "controls" to entry.controls,
        "width_pixels" to entry.widthPx,
        "height_pixels" to entry.heightPx,
        "alt_image_enable" to entry.altImageEnable,
        "first_click_interact" to entry.firstClickInteract,
        "whitelist_enable" to entry.whitelistEnable,
        "whitelist" to entry.whitelist,
        "perms_interact" to entry.permsInteract,
        "perms_control" to entry.permsControl,
    )

    /**
     * The RequestUpdate payload for the ObjectMedia cap (`llmediadataclient.cpp:887-915`):
     * `{verb: "UPDATE", object_id, object_media_data}` with one entry per face and `null`
     * (encoded as LLSD `<undef />`) for faces without media.
     */
    fun updatePayload(objectId: UUID, entries: List<MediaEntry?>): Map<String, Any?> = linkedMapOf(
        "verb" to "UPDATE",
        "object_id" to objectId,
        "object_media_data" to entries.map { it?.let(::serializeEntry) },
    )
}
