package app.linkpoint.viewer

import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import java.util.UUID

internal const val REZ_MATCH_RADIUS_METERS = 6.0f

/**
 * Selects the newly rezzed box owned by [selfId]. Never falls back to objects owned by other
 * residents: requires `ownerId == selfId` and either a case-insensitive name match or proximity
 * within [maxDistanceMeters] of [rezTarget].
 */
internal fun selectRezzedBoxCandidate(
    candidates: List<SimObject>,
    selfId: UUID?,
    boxName: String,
    objectProperties: Map<UUID, ObjectPropertiesInfo>,
    rezTarget: Vec3?,
    maxDistanceMeters: Float = REZ_MATCH_RADIUS_METERS,
): SimObject? {
    if (selfId == null) return null
    val owned = candidates.filter { obj ->
        val propsOwner = obj.fullId?.let { objectProperties[it]?.ownerId }
            ?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
        val effectiveOwner = propsOwner ?: obj.ownerId
        effectiveOwner == selfId
    }
    if (owned.isEmpty()) return null
    owned.firstOrNull { obj ->
        val propsName = obj.fullId?.let { objectProperties[it]?.name }
        propsName != null && propsName.equals(boxName, ignoreCase = true)
    }?.let { return it }
    if (rezTarget != null) {
        val maxDistSq = maxDistanceMeters * maxDistanceMeters
        return owned
            .mapNotNull { obj ->
                val dx = obj.position.x - rezTarget.x
                val dy = obj.position.y - rezTarget.y
                val dz = obj.position.z - rezTarget.z
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq <= maxDistSq) obj to distSq else null
            }
            .minByOrNull { it.second }
            ?.first
    }
    return null
}
