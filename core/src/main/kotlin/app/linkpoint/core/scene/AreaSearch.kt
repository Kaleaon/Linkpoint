package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.sqrt

/** Filter criteria for Firestorm-style in-region **Area Search**. */
data class AreaSearchQuery(
    val text: String = "",
    val includeObjects: Boolean = true,
    val includeAvatars: Boolean = true,
    val onlyScripted: Boolean = false,
    val onlyWithHoverText: Boolean = false,
    val onlyLights: Boolean = false,
    val onlyAttachments: Boolean = false,
    val maxDistanceMeters: Float = Float.POSITIVE_INFINITY,
    val sortByDistance: Boolean = true,
)

/** One matched object or avatar in Area Search results. */
data class AreaSearchItem(
    val localId: Long,
    val fullId: UUID?,
    val name: String,
    val hoverText: String?,
    val ownerName: String?,
    val isAvatar: Boolean,
    val isAttachment: Boolean,
    val isScripted: Boolean,
    val isLight: Boolean,
    val worldPos: Vec3,
    val distanceMeters: Float,
)

/** Active 3D in-world beacon target (rendered as a translucent vertical beam in `WorldRenderer`). */
data class WorldBeacon(
    val label: String,
    val position: Vec3,
    val localId: Long? = null,
)

/**
 * Pure-Kotlin Area Search indexer & filter over [SceneStore].
 */
object AreaSearchEngine {
    /** Bit 0x00000004 in ObjectUpdate `UpdateFlags` (`FLAGS_SCRIPTED`). */
    private const val FLAG_SCRIPTED = 0x00000004L

    fun search(
        scene: SceneStore,
        referencePos: Vec3,
        query: AreaSearchQuery,
        nameLookup: (UUID) -> String? = { null },
    ): List<AreaSearchItem> {
        val needle = query.text.trim().lowercase()
        val out = ArrayList<AreaSearchItem>()

        scene.forEachObject { obj ->
            val isAv = obj.isAvatar
            if (isAv && !query.includeAvatars) return@forEachObject
            if (!isAv && !query.includeObjects) return@forEachObject

            val attachRoot = scene.attachmentRoot(obj)
            val isAttachment = attachRoot != null
            if (isAttachment && AttachmentPoint.isHud(attachRoot.attachmentPoint)) return@forEachObject
            if (query.onlyAttachments && !isAttachment) return@forEachObject
            if (!query.onlyAttachments && isAttachment && !isAv) return@forEachObject // Keep top-level world objects clean unless requested
            if (!isAv && obj.parentId != 0L && !isAttachment) return@forEachObject // Group linksets under their root prim

            val wt = scene.worldTransform(obj) ?: return@forEachObject
            val wp = wt.first
            val dx = wp.x - referencePos.x
            val dy = wp.y - referencePos.y
            val dz = wp.z - referencePos.z
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            if (dist > query.maxDistanceMeters) return@forEachObject

            val scripted = (obj.updateFlags and FLAG_SCRIPTED) != 0L
            if (query.onlyScripted && !scripted) return@forEachObject
            if (query.onlyWithHoverText && obj.text.isNullOrBlank()) return@forEachObject
            if (query.onlyLights && !obj.isLight) return@forEachObject

            val resolvedName = obj.fullId?.let(nameLookup)?.takeIf { it.isNotBlank() }
                ?: obj.text?.lineSequence()?.firstOrNull()?.take(48)?.takeIf { it.isNotBlank() }
                ?: if (isAv) "Resident #${obj.localId}" else "Object #${obj.localId}"
            val ownerName = obj.ownerId?.let(nameLookup)

            if (needle.isNotEmpty()) {
                val hay = buildString {
                    append(resolvedName.lowercase())
                    if (!obj.text.isNullOrBlank()) {
                        append(' ')
                        append(obj.text.lowercase())
                    }
                    if (!ownerName.isNullOrBlank()) {
                        append(' ')
                        append(ownerName.lowercase())
                    }
                    obj.fullId?.let {
                        append(' ')
                        append(it.toString().lowercase())
                    }
                }
                if (needle !in hay) return@forEachObject
            }

            out += AreaSearchItem(
                localId = obj.localId,
                fullId = obj.fullId,
                name = resolvedName,
                hoverText = obj.text,
                ownerName = ownerName,
                isAvatar = isAv,
                isAttachment = isAttachment,
                isScripted = scripted,
                isLight = obj.isLight,
                worldPos = wp,
                distanceMeters = dist,
            )
        }

        if (query.sortByDistance) {
            out.sortBy { it.distanceMeters }
        } else {
            out.sortBy { it.name.lowercase() }
        }
        return out
    }
}
