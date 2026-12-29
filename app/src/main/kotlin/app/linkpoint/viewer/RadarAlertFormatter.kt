package app.linkpoint.viewer

import android.content.Context
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.RadarPresenceTransition
import app.linkpoint.core.model.RadarPresenceZone
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Localized string templates for [RadarAlertFormatter] so pure JVM unit tests remain deterministic
 * while Android resolves all strings via [LocalizedContextProvider].
 */
data class RadarAlertStrings(
    val title: String = "Radar Presence",
    val anonymousResident: String = "Someone",
    val unknownResident: String = "A resident",
    val enteredChatRangeWithDistance: (name: String, meters: Int) -> String = { name, m -> "$name entered chat range (${m}m)" },
    val enteredChatRange: (name: String) -> String = { name -> "$name entered chat range" },
    val leftChatRangeWithDistance: (name: String, meters: Int) -> String = { name, m -> "$name left chat range (${m}m)" },
    val leftChatRange: (name: String) -> String = { name -> "$name left chat range" },
    val enteredDrawDistanceWithDistance: (name: String, meters: Int) -> String = { name, m -> "$name entered draw distance (${m}m)" },
    val enteredDrawDistance: (name: String) -> String = { name -> "$name entered draw distance" },
    val leftDrawDistanceWithDistance: (name: String, meters: Int) -> String = { name, m -> "$name left draw distance (${m}m)" },
    val leftDrawDistance: (name: String) -> String = { name -> "$name left draw distance" },
    val enteredRegion: (name: String) -> String = { name -> "$name entered the region" },
    val leftRegion: (name: String) -> String = { name -> "$name left the region" },
) {
    companion object {
        fun fromContext(context: Context): RadarAlertStrings {
            val localized = LocalizedContextProvider.wrap(context)
            return RadarAlertStrings(
                title = localized.getString(R.string.radar_alert_notice_title),
                anonymousResident = localized.getString(R.string.radar_alert_anonymous_resident),
                unknownResident = localized.getString(R.string.radar_alert_unknown_resident),
                enteredChatRangeWithDistance = { name, m ->
                    localized.getString(R.string.radar_alert_entered_chat_range_dist, name, m)
                },
                enteredChatRange = { name ->
                    localized.getString(R.string.radar_alert_entered_chat_range, name)
                },
                leftChatRangeWithDistance = { name, m ->
                    localized.getString(R.string.radar_alert_left_chat_range_dist, name, m)
                },
                leftChatRange = { name ->
                    localized.getString(R.string.radar_alert_left_chat_range, name)
                },
                enteredDrawDistanceWithDistance = { name, m ->
                    localized.getString(R.string.radar_alert_entered_draw_distance_dist, name, m)
                },
                enteredDrawDistance = { name ->
                    localized.getString(R.string.radar_alert_entered_draw_distance, name)
                },
                leftDrawDistanceWithDistance = { name, m ->
                    localized.getString(R.string.radar_alert_left_draw_distance_dist, name, m)
                },
                leftDrawDistance = { name ->
                    localized.getString(R.string.radar_alert_left_draw_distance, name)
                },
                enteredRegion = { name ->
                    localized.getString(R.string.radar_alert_entered_region, name)
                },
                leftRegion = { name ->
                    localized.getString(R.string.radar_alert_left_region, name)
                },
            )
        }
    }
}

/**
 * Pure-Kotlin helper that filters and formats [RadarPresenceEvent] alerts while enforcing zone
 * toggles, mute lists, and RLVa `canShowNames()` / `canShowLocation()` privacy restrictions.
 */
object RadarAlertFormatter {

    fun isZoneEnabled(
        zone: RadarPresenceZone,
        chatRangeEnabled: Boolean,
        drawDistanceEnabled: Boolean,
        regionEnabled: Boolean,
    ): Boolean = when (zone) {
        RadarPresenceZone.CHAT_RANGE -> chatRangeEnabled
        RadarPresenceZone.DRAW_DISTANCE -> drawDistanceEnabled
        RadarPresenceZone.REGION -> regionEnabled
    }

    fun shouldSuppress(
        event: RadarPresenceEvent,
        mutedIds: Set<UUID>,
        chatRangeEnabled: Boolean,
        drawDistanceEnabled: Boolean,
        regionEnabled: Boolean,
    ): Boolean {
        if (event.avatarId in mutedIds) return true
        return !isZoneEnabled(
            zone = event.zone,
            chatRangeEnabled = chatRangeEnabled,
            drawDistanceEnabled = drawDistanceEnabled,
            regionEnabled = regionEnabled,
        )
    }

    fun formatMessage(
        event: RadarPresenceEvent,
        canShowNames: Boolean,
        canShowLocation: Boolean,
        strings: RadarAlertStrings = RadarAlertStrings(),
    ): String {
        val displayLabel = if (!canShowNames) {
            strings.anonymousResident
        } else {
            event.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: strings.unknownResident
        }
        val roundedMeters = if (canShowLocation) {
            event.distanceMeters?.takeIf { it.isFinite() && it >= 0.0 }?.roundToInt()
        } else {
            null
        }
        return when (event.zone) {
            RadarPresenceZone.CHAT_RANGE -> when (event.transition) {
                RadarPresenceTransition.ENTER -> if (roundedMeters != null) {
                    strings.enteredChatRangeWithDistance(displayLabel, roundedMeters)
                } else {
                    strings.enteredChatRange(displayLabel)
                }

                RadarPresenceTransition.LEAVE -> if (roundedMeters != null) {
                    strings.leftChatRangeWithDistance(displayLabel, roundedMeters)
                } else {
                    strings.leftChatRange(displayLabel)
                }
            }

            RadarPresenceZone.DRAW_DISTANCE -> when (event.transition) {
                RadarPresenceTransition.ENTER -> if (roundedMeters != null) {
                    strings.enteredDrawDistanceWithDistance(displayLabel, roundedMeters)
                } else {
                    strings.enteredDrawDistance(displayLabel)
                }

                RadarPresenceTransition.LEAVE -> if (roundedMeters != null) {
                    strings.leftDrawDistanceWithDistance(displayLabel, roundedMeters)
                } else {
                    strings.leftDrawDistance(displayLabel)
                }
            }

            RadarPresenceZone.REGION -> when (event.transition) {
                RadarPresenceTransition.ENTER -> strings.enteredRegion(displayLabel)
                RadarPresenceTransition.LEAVE -> strings.leftRegion(displayLabel)
            }
        }
    }
}
