package app.linkpoint.core

import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.RadarPresenceTransition
import app.linkpoint.core.model.RadarPresenceZone
import java.util.UUID

/**
 * Pure-Kotlin radar presence transition tracker.
 *
 * Diffs live `CoarseLocationUpdate` snapshots across three zones:
 * - [RadarPresenceZone.CHAT_RANGE]: 20m Say range with [CHAT_EXIT_HYSTERESIS_METERS] exit hysteresis.
 * - [RadarPresenceZone.DRAW_DISTANCE]: active draw distance with [DRAW_DISTANCE_EXIT_HYSTERESIS_METERS] exit hysteresis.
 * - [RadarPresenceZone.REGION]: region presence with [DEPARTURE_GRACE_PACKETS] consecutive missing-packet grace period.
 *
 * The first snapshot after construction or [reset] silently seeds the initial nearby set with zero
 * arrival events so login, reconnect, teleport, and region crossings never flood residents.
 */
class RadarPresenceTracker {

    private data class TrackedAvatar(
        var displayName: String?,
        var lastDistanceMeters: Double?,
        var inChatRange: Boolean,
        var inDrawDistance: Boolean,
        var missingPackets: Int = 0,
    )

    private val lock = Any()
    private val tracked = LinkedHashMap<UUID, TrackedAvatar>()
    private var seeded: Boolean = false

    /**
     * Clears all tracked presence state so the next [update] call silently re-seeds the nearby set.
     * Call on login, reconnect, disconnect, teleport, or region crossing.
     */
    fun reset() {
        synchronized(lock) {
            tracked.clear()
            seeded = false
        }
    }

    /**
     * Returns true when at least one UUID in [ids] is currently tracked.
     */
    fun hasAnyTracked(ids: Set<UUID>): Boolean = synchronized(lock) {
        if (tracked.isEmpty() || ids.isEmpty()) return@synchronized false
        if (ids.size <= tracked.size) {
            for (id in ids) {
                if (id in tracked) return@synchronized true
            }
        } else {
            for (id in tracked.keys) {
                if (id in ids) return@synchronized true
            }
        }
        false
    }

    /**
     * Updates cached display names for currently tracked avatars without emitting transition events
     * or altering departure grace counters.
     */
    fun updateKnownNames(nameLookup: (UUID) -> String?) {
        synchronized(lock) {
            for ((id, state) in tracked) {
                val resolved = nameLookup(id)?.takeIf { it.isNotBlank() }
                if (resolved != null) {
                    state.displayName = resolved
                }
            }
        }
    }

    /**
     * Processes a live coarse-location snapshot and returns any zone enter/leave transitions.
     *
     * Must ONLY be called for live `Incoming.CoarseLocations` packets — never for name-cache or
     * display-name-format replays.
     */
    fun update(
        nearby: List<NearbyAvatar>,
        drawDistanceMeters: Double,
        timestampMs: Long,
    ): List<RadarPresenceEvent> = synchronized(lock) {
        val effectiveDrawDistance = drawDistanceMeters.takeIf { it.isFinite() && it > 0.0 }
        if (!seeded) {
            for (av in nearby) {
                val dist = av.distance?.takeIf { it.isFinite() }
                tracked[av.id] = TrackedAvatar(
                    displayName = av.name?.takeIf { it.isNotBlank() },
                    lastDistanceMeters = dist,
                    inChatRange = dist != null && dist <= SAY_RANGE_METERS,
                    inDrawDistance = effectiveDrawDistance != null && dist != null && dist <= effectiveDrawDistance,
                )
            }
            seeded = true
            return emptyList()
        }

        val events = ArrayList<RadarPresenceEvent>()
        val presentIds = HashSet<UUID>(nearby.size)

        for (av in nearby) {
            val _ = presentIds.add(av.id)
            val dist = av.distance?.takeIf { it.isFinite() }
            val resolvedName = av.name?.takeIf { it.isNotBlank() }
            val existing = tracked[av.id]
            if (existing == null) {
                val inChat = dist != null && dist <= SAY_RANGE_METERS
                val inDraw = effectiveDrawDistance != null && dist != null && dist <= effectiveDrawDistance
                tracked[av.id] = TrackedAvatar(
                    displayName = resolvedName,
                    lastDistanceMeters = dist,
                    inChatRange = inChat,
                    inDrawDistance = inDraw,
                )
                events += RadarPresenceEvent(
                    avatarId = av.id,
                    displayName = resolvedName,
                    zone = RadarPresenceZone.REGION,
                    transition = RadarPresenceTransition.ENTER,
                    distanceMeters = dist,
                    timestampMs = timestampMs,
                )
                if (inDraw) {
                    events += RadarPresenceEvent(
                        avatarId = av.id,
                        displayName = resolvedName,
                        zone = RadarPresenceZone.DRAW_DISTANCE,
                        transition = RadarPresenceTransition.ENTER,
                        distanceMeters = dist,
                        timestampMs = timestampMs,
                    )
                }
                if (inChat) {
                    events += RadarPresenceEvent(
                        avatarId = av.id,
                        displayName = resolvedName,
                        zone = RadarPresenceZone.CHAT_RANGE,
                        transition = RadarPresenceTransition.ENTER,
                        distanceMeters = dist,
                        timestampMs = timestampMs,
                    )
                }
            } else {
                existing.missingPackets = 0
                if (resolvedName != null) {
                    existing.displayName = resolvedName
                }
                if (dist != null) {
                    existing.lastDistanceMeters = dist
                }

                if (effectiveDrawDistance != null && dist != null) {
                    if (!existing.inDrawDistance && dist <= effectiveDrawDistance) {
                        existing.inDrawDistance = true
                        events += RadarPresenceEvent(
                            avatarId = av.id,
                            displayName = existing.displayName,
                            zone = RadarPresenceZone.DRAW_DISTANCE,
                            transition = RadarPresenceTransition.ENTER,
                            distanceMeters = dist,
                            timestampMs = timestampMs,
                        )
                    } else if (existing.inDrawDistance && dist > effectiveDrawDistance + DRAW_DISTANCE_EXIT_HYSTERESIS_METERS) {
                        existing.inDrawDistance = false
                        events += RadarPresenceEvent(
                            avatarId = av.id,
                            displayName = existing.displayName,
                            zone = RadarPresenceZone.DRAW_DISTANCE,
                            transition = RadarPresenceTransition.LEAVE,
                            distanceMeters = dist,
                            timestampMs = timestampMs,
                        )
                    }
                }

                if (dist != null) {
                    if (!existing.inChatRange && dist <= SAY_RANGE_METERS) {
                        existing.inChatRange = true
                        events += RadarPresenceEvent(
                            avatarId = av.id,
                            displayName = existing.displayName,
                            zone = RadarPresenceZone.CHAT_RANGE,
                            transition = RadarPresenceTransition.ENTER,
                            distanceMeters = dist,
                            timestampMs = timestampMs,
                        )
                    } else if (existing.inChatRange && dist > SAY_RANGE_METERS + CHAT_EXIT_HYSTERESIS_METERS) {
                        existing.inChatRange = false
                        events += RadarPresenceEvent(
                            avatarId = av.id,
                            displayName = existing.displayName,
                            zone = RadarPresenceZone.CHAT_RANGE,
                            transition = RadarPresenceTransition.LEAVE,
                            distanceMeters = dist,
                            timestampMs = timestampMs,
                        )
                    }
                }
            }
        }

        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            val (id, state) = iterator.next()
            if (id in presentIds) continue
            state.missingPackets += 1
            if (state.missingPackets >= DEPARTURE_GRACE_PACKETS) {
                if (state.inChatRange) {
                    events += RadarPresenceEvent(
                        avatarId = id,
                        displayName = state.displayName,
                        zone = RadarPresenceZone.CHAT_RANGE,
                        transition = RadarPresenceTransition.LEAVE,
                        distanceMeters = state.lastDistanceMeters,
                        timestampMs = timestampMs,
                    )
                }
                if (state.inDrawDistance) {
                    events += RadarPresenceEvent(
                        avatarId = id,
                        displayName = state.displayName,
                        zone = RadarPresenceZone.DRAW_DISTANCE,
                        transition = RadarPresenceTransition.LEAVE,
                        distanceMeters = state.lastDistanceMeters,
                        timestampMs = timestampMs,
                    )
                }
                events += RadarPresenceEvent(
                    avatarId = id,
                    displayName = state.displayName,
                    zone = RadarPresenceZone.REGION,
                    transition = RadarPresenceTransition.LEAVE,
                    distanceMeters = state.lastDistanceMeters,
                    timestampMs = timestampMs,
                )
                iterator.remove()
            }
        }

        events
    }

    companion object {
        const val SAY_RANGE_METERS = 20.0
        const val CHAT_EXIT_HYSTERESIS_METERS = 3.0
        const val DRAW_DISTANCE_EXIT_HYSTERESIS_METERS = 4.0
        const val DEPARTURE_GRACE_PACKETS = 2
    }
}
