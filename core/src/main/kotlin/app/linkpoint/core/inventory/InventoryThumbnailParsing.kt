package app.linkpoint.core.inventory

import app.linkpoint.core.llsd.Llsd
import java.util.UUID

/**
 * Parses an AISv3 / LLSD inventory `thumbnail` value into a non-nil [UUID], or `null` when absent,
 * empty, malformed, or equal to [Llsd.NIL_UUID].
 *
 * Official Second Life Viewer (`indra/llinventory/llinventory.cpp`) encodes thumbnails as a map
 * `{"asset_id": <uuid>}` (or an empty map `{}` when cleared). Direct UUID/string values are also
 * tolerated for interoperability.
 */
fun parseLlsdThumbnailId(raw: Any?): UUID? {
    val candidate = when (raw) {
        is Map<*, *> -> raw["asset_id"]
        else -> raw
    } ?: return null
    val parsed = when (candidate) {
        is UUID -> candidate

        is String -> candidate.trim().takeIf { it.isNotEmpty() }?.let {
            runCatching { UUID.fromString(it) }.getOrNull()
        }

        else -> null
    } ?: return null
    return parsed.takeUnless { it == Llsd.NIL_UUID }
}
