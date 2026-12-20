package app.linkpoint.core

import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.SceneStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks worn attachment points for inventory items using live simulator [SceneStore]
 * objects (`SimObject.attachItemId` + `SimObject.attachmentPoint`) with a fallback map
 * populated by `ViewerSession.attachInventoryItem`.
 *
 * Normalizes attachment point names to lowercase RLVa conventions (e.g. `"neck"`,
 * `"chest"`, `"right hand"`, `"hud center"`) and recognizes labels from both
 * [AttachmentPoint] and [AttachmentPoints].
 */
internal class WornAttachmentTracker {
    private val fallbackPointIds = ConcurrentHashMap<UUID, Int>()

    /** Record a fallback attachment point ID from an outgoing `RezSingleAttachmentFromInv` call. */
    fun recordFallback(
        itemId: UUID,
        attachmentPt: Int,
    ) {
        val pointId = attachmentPt and ATTACHMENT_POINT_MASK
        if (pointId > 0) {
            fallbackPointIds[itemId] = pointId
        }
    }

    /** Return any recorded fallback attachment point ID (`1..55`) for [itemId], or null. */
    fun fallbackPointId(itemId: UUID): Int? = fallbackPointIds[itemId]

    /** Remove any fallback entry for [itemId] after a successful detach. */
    fun removeFallback(itemId: UUID) {
        fallbackPointIds.remove(itemId)
    }

    /** Clear all tracked fallback points (e.g. on disconnect/logout). */
    fun clear() {
        fallbackPointIds.clear()
    }

    /**
     * Resolve the numeric attachment point ID (`1..55`) for [itemId], preferring live
     * simulator state in [scene] (for items worn before or after login) and falling back
     * to [fallbackPointIds].
     */
    fun resolvePointId(
        itemId: UUID,
        scene: SceneStore,
        selfId: UUID?,
    ): Int? {
        val myLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        val obj = scene.findByAttachItemId(itemId, ownerLocalId = myLocalId)
        if (obj != null && obj.attachmentPoint > 0) {
            val parentObj = if (obj.parentId != 0L) scene.get(obj.parentId) else null
            val belongsToOtherAvatar =
                parentObj != null &&
                    parentObj.isAvatar &&
                    myLocalId != null &&
                    parentObj.localId != myLocalId
            if (!belongsToOtherAvatar) {
                return obj.attachmentPoint
            }
        }
        return fallbackPointIds[itemId]
    }

    /**
     * Resolve the canonical lowercase RLVa attachment point name for [itemId]
     * (e.g. `"neck"`, `"chest"`, `"right hand"`, `"hud center"`), or null if unknown.
     */
    fun resolvePointName(
        itemId: UUID,
        scene: SceneStore,
        selfId: UUID?,
    ): String? = resolvePointId(itemId, scene, selfId)?.let(::canonicalNameForPointId)

    /**
     * Return all attachment inventory item IDs currently worn on [pointId] (`1..55`)
     * for our own avatar, combining live [scene] attachment roots with [fallbackPointIds].
     */
    fun itemIdsAtPoint(
        pointId: Int,
        scene: SceneStore,
        selfId: UUID?,
    ): Set<UUID> {
        val normalizedPt = pointId and ATTACHMENT_POINT_MASK
        if (normalizedPt <= 0) return emptySet()
        val out = LinkedHashSet<UUID>()
        val myLocalId = selfId?.let { scene.findByFullId(it)?.localId }
        if (myLocalId != null) {
            for (obj in scene.wornHudCandidates(myLocalId)) {
                if (obj.parentId == myLocalId && obj.attachmentPoint == normalizedPt) {
                    obj.attachItemId?.let { out += it }
                }
            }
            for (obj in scene.bodyAttachmentsOf(myLocalId)) {
                if (obj.parentId == myLocalId && obj.attachmentPoint == normalizedPt) {
                    obj.attachItemId?.let { out += it }
                }
            }
        }
        for ((itemId, fallbackPt) in fallbackPointIds) {
            if (fallbackPt != normalizedPt) continue
            val liveObj = scene.findByAttachItemId(itemId, ownerLocalId = myLocalId)
            val liveOnSelf =
                liveObj != null &&
                    myLocalId != null &&
                    liveObj.parentId == myLocalId &&
                    liveObj.attachmentPoint > 0
            if (liveOnSelf && liveObj.attachmentPoint != normalizedPt) continue
            out += itemId
        }
        return out
    }

    companion object {
        private const val ATTACHMENT_POINT_MASK = 0x7F
        private val WHITESPACE_REGEX = Regex("""\s+""")

        private val canonicalById: Map<Int, String> =
            buildMap {
                for (pt in AttachmentPoint.ALL) {
                    put(pt.id, pt.name.lowercase())
                }
                for ((id, name) in AttachmentPoints.ALL) {
                    if (id > 0) {
                        put(id, name.lowercase())
                    }
                }
            }

        private val aliasesById: Map<Int, Set<String>> =
            buildMap {
                for ((id, canonical) in canonicalById) {
                    val aliases = LinkedHashSet<String>()
                    aliases += canonical
                    AttachmentPoint
                        .of(id)
                        ?.name
                        ?.lowercase()
                        ?.let { aliases += it }
                    put(id, aliases)
                }
            }

        private val idByLabel: Map<String, Int> =
            buildMap {
                for ((id, aliases) in aliasesById) {
                    for (alias in aliases) {
                        put(alias, id)
                    }
                }
            }

        /** Canonical lowercase RLVa name for [pointId] (`1..55`), or null for `0` / unknown. */
        fun canonicalNameForPointId(pointId: Int): String? = if (pointId > 0) canonicalById[pointId] else null

        /** Normalize a caller-supplied attachment point label to canonical lowercase RLVa form. */
        fun normalizePointName(rawName: String): String {
            val cleaned = rawName.trim().lowercase().replace(WHITESPACE_REGEX, " ")
            if (cleaned.isEmpty()) return ""
            val id = idByLabel[cleaned]
            return if (id != null) canonicalById[id] ?: cleaned else cleaned
        }

        /** Resolve a caller-supplied attachment point name or alias to its numeric ID (`1..55`), or null if unknown. */
        fun pointIdForName(rawName: String): Int? {
            val cleaned = rawName.trim().lowercase().replace(WHITESPACE_REGEX, " ")
            return if (cleaned.isEmpty()) null else idByLabel[cleaned]
        }

        /** True if [rawName] matches a known attachment point name or alias (e.g. `"chest"`, `"top right"`). */
        fun isKnownPointName(rawName: String): Boolean = pointIdForName(rawName) != null

        /**
         * All normalized RLVa point names to check against `RlvaEngine.canDetach` so both
         * [AttachmentPoint] (e.g. `"center"`, `"r forearm"`) and [AttachmentPoints]
         * (e.g. `"hud center"`, `"right forearm"`) labels match active restrictions.
         */
        fun rlvaCandidateNames(
            rawOrCanonical: String,
            pointId: Int? = null,
        ): List<String> {
            val cleaned = rawOrCanonical.trim().lowercase().replace(WHITESPACE_REGEX, " ")
            val resolvedId = pointId?.takeIf { it > 0 } ?: idByLabel[cleaned]
            val out = LinkedHashSet<String>()
            if (resolvedId != null) {
                aliasesById[resolvedId]?.let { out.addAll(it) }
            }
            if (cleaned.isNotEmpty()) {
                out += cleaned
            }
            return out.toList()
        }
    }
}
