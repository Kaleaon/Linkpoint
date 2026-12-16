package app.linkpoint.viewer.ui

import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

internal enum class RadarAvatarFilter {
    ALL,
    CHAT_RANGE,
    FRIENDS,
    SAME_ALTITUDE,
}

internal enum class RadarAvatarSort {
    DISTANCE,
    NAME,
    ALTITUDE,
    FRIENDS_FIRST,
}

internal enum class RadarObjectFilter {
    ALL,
    CHAT_RANGE,
    SCRIPTED,
    LIGHTS,
    ATTACHMENTS,
}

internal enum class RadarObjectSort {
    DISTANCE,
    NAME,
    ALTITUDE,
}

/**
 * Pure, JVM-testable filtering, sorting, and RLVa gating logic for [RadarScreen].
 */
internal object RadarFilterSortLogic {
    /** Matches the 4 m coarse-location z quantization step in `ViewerSession.applyCoarse`. */
    const val SAME_ALTITUDE_THRESHOLD_METERS = 4

    fun effectiveAvatarSearchQuery(query: String, hideNames: Boolean): String = if (hideNames) "" else query.trim()

    fun effectiveAvatarFilter(filter: RadarAvatarFilter, hideLocation: Boolean): RadarAvatarFilter = if (hideLocation && filter == RadarAvatarFilter.SAME_ALTITUDE) {
        RadarAvatarFilter.ALL
    } else {
        filter
    }

    fun effectiveAvatarSort(
        sort: RadarAvatarSort,
        hideNames: Boolean,
        hideLocation: Boolean,
    ): RadarAvatarSort = when {
        hideNames && sort == RadarAvatarSort.NAME -> RadarAvatarSort.DISTANCE
        hideLocation && sort == RadarAvatarSort.ALTITUDE -> RadarAvatarSort.DISTANCE
        else -> sort
    }

    fun effectiveObjectSort(sort: RadarObjectSort, hideLocation: Boolean): RadarObjectSort = if (hideLocation && sort == RadarObjectSort.ALTITUDE) {
        RadarObjectSort.DISTANCE
    } else {
        sort
    }

    fun avatarDistanceMeters(avatar: NearbyAvatar, selfX: Float, selfY: Float): Float = avatar.distance?.toFloat()
        ?: hypot((avatar.x - selfX).toDouble(), (avatar.y - selfY).toDouble()).toFloat()

    fun isSameAltitude(targetZ: Float, selfZ: Float): Boolean = abs(RadarElevationLogic.computeElevationDeltaMeters(targetZ, selfZ)) <= SAME_ALTITUDE_THRESHOLD_METERS

    fun filterAndSortAvatars(
        avatars: List<NearbyAvatar>,
        query: String,
        filter: RadarAvatarFilter,
        sort: RadarAvatarSort,
        friendIds: Set<UUID>,
        selfX: Float,
        selfY: Float,
        selfZ: Float,
        hideNames: Boolean,
        hideLocation: Boolean,
    ): List<NearbyAvatar> {
        val needle = effectiveAvatarSearchQuery(query, hideNames).lowercase()
        val activeFilter = effectiveAvatarFilter(filter, hideLocation)
        val activeSort = effectiveAvatarSort(sort, hideNames, hideLocation)

        val filtered = avatars.filter { avatar ->
            val matchesQuery = needle.isEmpty() ||
                avatar.name.orEmpty().lowercase().contains(needle)
            if (!matchesQuery) return@filter false

            when (activeFilter) {
                RadarAvatarFilter.ALL -> true

                RadarAvatarFilter.CHAT_RANGE ->
                    avatarDistanceMeters(avatar, selfX, selfY) <= RadarAccessibility.SAY_RANGE_METERS

                RadarAvatarFilter.FRIENDS -> avatar.id in friendIds

                RadarAvatarFilter.SAME_ALTITUDE -> isSameAltitude(avatar.z.toFloat(), selfZ)
            }
        }

        val comparator = when (activeSort) {
            RadarAvatarSort.DISTANCE -> Comparator<NearbyAvatar> { a, b ->
                val distCmp = avatarDistanceMeters(a, selfX, selfY)
                    .compareTo(avatarDistanceMeters(b, selfX, selfY))
                if (distCmp != 0) return@Comparator distCmp
                if (!hideNames) {
                    val nameCmp = compareNullableNames(a.name, b.name)
                    if (nameCmp != 0) return@Comparator nameCmp
                }
                a.id.toString().compareTo(b.id.toString())
            }

            RadarAvatarSort.NAME -> Comparator<NearbyAvatar> { a, b ->
                val nameCmp = compareNullableNames(a.name, b.name)
                if (nameCmp != 0) return@Comparator nameCmp
                val distCmp = avatarDistanceMeters(a, selfX, selfY)
                    .compareTo(avatarDistanceMeters(b, selfX, selfY))
                if (distCmp != 0) return@Comparator distCmp
                a.id.toString().compareTo(b.id.toString())
            }

            RadarAvatarSort.ALTITUDE -> Comparator<NearbyAvatar> { a, b ->
                val deltaA = RadarElevationLogic.computeElevationDeltaMeters(a.z.toFloat(), selfZ)
                val deltaB = RadarElevationLogic.computeElevationDeltaMeters(b.z.toFloat(), selfZ)
                val absCmp = abs(deltaA).compareTo(abs(deltaB))
                if (absCmp != 0) return@Comparator absCmp
                val signedCmp = deltaA.compareTo(deltaB)
                if (signedCmp != 0) return@Comparator signedCmp
                val distCmp = avatarDistanceMeters(a, selfX, selfY)
                    .compareTo(avatarDistanceMeters(b, selfX, selfY))
                if (distCmp != 0) return@Comparator distCmp
                if (!hideNames) {
                    val nameCmp = compareNullableNames(a.name, b.name)
                    if (nameCmp != 0) return@Comparator nameCmp
                }
                a.id.toString().compareTo(b.id.toString())
            }

            RadarAvatarSort.FRIENDS_FIRST -> Comparator<NearbyAvatar> { a, b ->
                val friendA = if (a.id in friendIds) 0 else 1
                val friendB = if (b.id in friendIds) 0 else 1
                val friendCmp = friendA.compareTo(friendB)
                if (friendCmp != 0) return@Comparator friendCmp
                val distCmp = avatarDistanceMeters(a, selfX, selfY)
                    .compareTo(avatarDistanceMeters(b, selfX, selfY))
                if (distCmp != 0) return@Comparator distCmp
                if (!hideNames) {
                    val nameCmp = compareNullableNames(a.name, b.name)
                    if (nameCmp != 0) return@Comparator nameCmp
                }
                a.id.toString().compareTo(b.id.toString())
            }
        }

        return filtered.sortedWith(comparator)
    }

    fun buildObjectAreaSearchQuery(
        query: String,
        filter: RadarObjectFilter,
        sort: RadarObjectSort,
        hideLocation: Boolean,
    ): AreaSearchQuery {
        val activeSort = effectiveObjectSort(sort, hideLocation)
        return AreaSearchQuery(
            text = query.trim(),
            includeObjects = true,
            includeAvatars = false,
            onlyScripted = filter == RadarObjectFilter.SCRIPTED,
            onlyLights = filter == RadarObjectFilter.LIGHTS,
            onlyAttachments = filter == RadarObjectFilter.ATTACHMENTS,
            maxDistanceMeters = if (filter == RadarObjectFilter.CHAT_RANGE) {
                RadarAccessibility.SAY_RANGE_METERS
            } else {
                Float.POSITIVE_INFINITY
            },
            sortByDistance = activeSort != RadarObjectSort.NAME,
        )
    }

    fun sortObjectsForRadar(
        items: List<AreaSearchItem>,
        sort: RadarObjectSort,
        selfZ: Float,
        hideLocation: Boolean,
    ): List<AreaSearchItem> {
        val activeSort = effectiveObjectSort(sort, hideLocation)
        val comparator = when (activeSort) {
            RadarObjectSort.DISTANCE -> Comparator<AreaSearchItem> { a, b ->
                val distCmp = a.distanceMeters.compareTo(b.distanceMeters)
                if (distCmp != 0) return@Comparator distCmp
                val nameCmp = compareNullableNames(a.name, b.name)
                if (nameCmp != 0) return@Comparator nameCmp
                a.localId.compareTo(b.localId)
            }

            RadarObjectSort.NAME -> Comparator<AreaSearchItem> { a, b ->
                val nameCmp = compareNullableNames(a.name, b.name)
                if (nameCmp != 0) return@Comparator nameCmp
                val distCmp = a.distanceMeters.compareTo(b.distanceMeters)
                if (distCmp != 0) return@Comparator distCmp
                a.localId.compareTo(b.localId)
            }

            RadarObjectSort.ALTITUDE -> Comparator<AreaSearchItem> { a, b ->
                val deltaA = RadarElevationLogic.computeElevationDeltaMeters(a.worldPos.z, selfZ)
                val deltaB = RadarElevationLogic.computeElevationDeltaMeters(b.worldPos.z, selfZ)
                val absCmp = abs(deltaA).compareTo(abs(deltaB))
                if (absCmp != 0) return@Comparator absCmp
                val signedCmp = deltaA.compareTo(deltaB)
                if (signedCmp != 0) return@Comparator signedCmp
                val distCmp = a.distanceMeters.compareTo(b.distanceMeters)
                if (distCmp != 0) return@Comparator distCmp
                a.localId.compareTo(b.localId)
            }
        }
        return items.sortedWith(comparator)
    }

    private fun compareNullableNames(a: String?, b: String?): Int {
        val normA = a?.trim().orEmpty()
        val normB = b?.trim().orEmpty()
        val blankA = normA.isEmpty()
        val blankB = normB.isEmpty()
        if (blankA != blankB) return if (blankA) 1 else -1
        return normA.lowercase().compareTo(normB.lowercase())
    }
}
