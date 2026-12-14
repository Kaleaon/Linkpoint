package app.linkpoint.core.scene

import app.linkpoint.core.model.NearbyAvatar
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Zoom span in region meters for the floating 3D Mini-Map HUD. */
enum class MiniMapZoom(val spanMeters: Float, val label: String) {
    CLOSE_48M(48f, "48m"),
    STANDARD_128M(128f, "128m"),
    REGION_256M(256f, "256m"),
    ;

    fun next(): MiniMapZoom = entries[(ordinal + 1) % entries.size]
}

/** Relative altitude indicator matching Firestorm / Lumiya radar pips (`▲`, `●`, `▼`). */
enum class AltitudeRelation { ABOVE, LEVEL, BELOW }

/** Social relationship classification for avatar pips on the floating Mini-Map. */
enum class MiniMapRelationshipKind { FRIEND, BLOCKED, RESIDENT }

/** One avatar pip projected on the floating Mini-Map. */
data class MiniMapAvatarPip(
    val id: UUID,
    val name: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val altitude: AltitudeRelation,
    val relationship: MiniMapRelationshipKind = MiniMapRelationshipKind.RESIDENT,
)

/**
 * Transform parameters for aligning a 256m×256m North-up region backdrop image (centered at
 * region `(128, 128)`) with [MiniMapNavigation.projectToNormalized] inside a square canvas.
 */
data class MiniMapBackdropTransform(
    val scale: Float,
    val rotationDeg: Float,
    val translationFractionX: Float,
    val translationFractionY: Float,
)

/** Active waypoint beacon for the Compass & Autopilot strip. */
data class WaypointTarget(
    val x: Float,
    val y: Float,
    val z: Float? = null,
    val label: String? = null,
)

/** UI state for the floating 3D Mini-Map HUD overlay. */
data class MiniMapState(
    val visible: Boolean = false,
    val zoom: MiniMapZoom = MiniMapZoom.STANDARD_128M,
    val rotateWithCamera: Boolean = true,
    val activeWaypoint: WaypointTarget? = null,
)

/** Single-step autopilot steering output toward a [WaypointTarget]. */
data class AutopilotStep(
    val arrived: Boolean,
    val distanceMeters: Float,
    val bearingDegFromNorth: Float,
    val cardinal: String,
    val targetYawRad: Float,
    val moveForward: Boolean,
    val wantFly: Boolean,
)

/**
 * Pure-Kotlin coordinate projection, radar altitude classification, and autopilot steering
 * math for the floating 3D Mini-Map HUD and Compass Waypoint Strip.
 */
object MiniMapNavigation {
    const val REGION_SIZE_METERS = 256f

    /**
     * Project a region coordinate ([worldX], [worldY]) onto normalized mini-map coordinates
     * `(u, v)` where `(0.5, 0.5)` is the center (`+u` right / East when North-up, `+v` down / South).
     */
    fun projectToNormalized(
        worldX: Float,
        worldY: Float,
        centerX: Float,
        centerY: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
    ): Pair<Float, Float> {
        val dx = worldX - centerX
        val dy = worldY - centerY
        val halfSpan = zoom.spanMeters * 0.5f

        val rx: Float
        val ry: Float
        if (rotateWithCamera) {
            // SL yaw: 0 = +X (East), +PI/2 = +Y (North). Rotate so camera forward points UP (-v).
            val fX = cos(cameraYawRad)
            val fY = sin(cameraYawRad)
            val rX = fY
            val rY = -fX
            rx = dx * rX + dy * rY
            ry = dx * fX + dy * fY
        } else {
            rx = dx
            ry = dy
        }
        val u = 0.5f + rx / (2f * halfSpan)
        val v = 0.5f - ry / (2f * halfSpan)
        return u to v
    }

    /** Inverse of [projectToNormalized]: converts a tap at `(u, v)` into clamped region `(x, y)`. */
    fun normalizedTapToRegionCoord(
        u: Float,
        v: Float,
        centerX: Float,
        centerY: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
    ): Pair<Float, Float> {
        val halfSpan = zoom.spanMeters * 0.5f
        val rx = (u - 0.5f) * 2f * halfSpan
        val ry = (0.5f - v) * 2f * halfSpan

        val dx: Float
        val dy: Float
        if (rotateWithCamera) {
            val fX = cos(cameraYawRad)
            val fY = sin(cameraYawRad)
            val rX = fY
            val rY = -fX
            dx = rx * rX + ry * fX
            dy = rx * rY + ry * fY
        } else {
            dx = rx
            dy = ry
        }
        return (centerX + dx).coerceIn(1f, REGION_SIZE_METERS - 1f) to
            (centerY + dy).coerceIn(1f, REGION_SIZE_METERS - 1f)
    }

    /**
     * Convert [NearbyAvatar] list to height- and relationship-coded Mini-Map pips (`±2.5m`
     * altitude threshold; blocked takes precedence over friend, matching `RadarScreen`).
     */
    fun buildAvatarPips(
        nearby: List<NearbyAvatar>,
        selfId: UUID?,
        selfZ: Float,
        friendIds: Set<UUID> = emptySet(),
        mutedIds: Set<UUID> = emptySet(),
    ): List<MiniMapAvatarPip> = nearby.mapNotNull { av ->
        if (selfId != null && av.id == selfId) return@mapNotNull null
        val dz = av.z.toFloat() - selfZ
        val alt = when {
            dz > 2.5f -> AltitudeRelation.ABOVE
            dz < -2.5f -> AltitudeRelation.BELOW
            else -> AltitudeRelation.LEVEL
        }
        val relationship = when {
            av.id in mutedIds -> MiniMapRelationshipKind.BLOCKED
            av.id in friendIds -> MiniMapRelationshipKind.FRIEND
            else -> MiniMapRelationshipKind.RESIDENT
        }
        MiniMapAvatarPip(
            id = av.id,
            name = av.name?.takeIf { it.isNotBlank() } ?: "Resident",
            x = av.x.toFloat(),
            y = av.y.toFloat(),
            z = av.z.toFloat(),
            altitude = alt,
            relationship = relationship,
        )
    }

    /**
     * Find the closest visible avatar pip within [hitRadiusPx] of a canvas tap ([tapX], [tapY]),
     * projected with the current center, zoom, and camera rotation.
     */
    fun hitTestPip(
        pips: List<MiniMapAvatarPip>,
        tapX: Float,
        tapY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        centerX: Float,
        centerY: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
        hitRadiusPx: Float,
    ): MiniMapAvatarPip? {
        if (canvasWidth <= 0f || canvasHeight <= 0f || hitRadiusPx <= 0f) return null
        var best: MiniMapAvatarPip? = null
        var bestDist = hitRadiusPx
        for (pip in pips) {
            val (u, v) = projectToNormalized(
                worldX = pip.x,
                worldY = pip.y,
                centerX = centerX,
                centerY = centerY,
                zoom = zoom,
                rotateWithCamera = rotateWithCamera,
                cameraYawRad = cameraYawRad,
            )
            if (u !in 0.04f..0.96f || v !in 0.04f..0.96f) continue
            val dist = hypot(u * canvasWidth - tapX, v * canvasHeight - tapY)
            if (dist <= bestDist) {
                bestDist = dist
                best = pip
            }
        }
        return best
    }

    /**
     * Compute scale, clockwise rotation (degrees), and center-origin translation fractions so a
     * full-region (256m×256m) North-up map tile transforms in lockstep with [projectToNormalized].
     */
    fun computeBackdropTransform(
        centerX: Float,
        centerY: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
    ): MiniMapBackdropTransform {
        val scale = REGION_SIZE_METERS / zoom.spanMeters
        val rotationDeg = if (rotateWithCamera) {
            cameraYawRad * (180f / PI.toFloat()) - 90f
        } else {
            0f
        }
        val (centerU, centerV) = projectToNormalized(
            worldX = REGION_SIZE_METERS * 0.5f,
            worldY = REGION_SIZE_METERS * 0.5f,
            centerX = centerX,
            centerY = centerY,
            zoom = zoom,
            rotateWithCamera = rotateWithCamera,
            cameraYawRad = cameraYawRad,
        )
        return MiniMapBackdropTransform(
            scale = scale,
            rotationDeg = rotationDeg,
            translationFractionX = centerU - 0.5f,
            translationFractionY = centerV - 0.5f,
        )
    }

    /** Compass bearing (0° = N, 90° = E, 180° = S, 270° = W) for a horizontal delta. */
    fun bearingDegreesFromNorth(dx: Float, dy: Float): Float {
        val rad = atan2(dx, dy)
        val deg = rad * (180f / PI.toFloat())
        return ((deg % 360f) + 360f) % 360f
    }

    fun cardinalDirection(bearingDegFromNorth: Float): String {
        val norm = ((bearingDegFromNorth % 360f) + 360f) % 360f
        val idx = (((norm + 22.5f) / 45f).toInt()) % 8
        return when (idx) {
            0 -> "N"
            1 -> "NE"
            2 -> "E"
            3 -> "SE"
            4 -> "S"
            5 -> "SW"
            6 -> "W"
            else -> "NW"
        }
    }

    fun solveAutopilotStep(
        selfPos: Vec3,
        target: WaypointTarget,
        arrivalRadiusMeters: Float = 2.0f,
    ): AutopilotStep {
        val dx = target.x - selfPos.x
        val dy = target.y - selfPos.y
        val horizDist = hypot(dx, dy)
        val dz = if (target.z != null) target.z - selfPos.z else 0f
        val bearing = bearingDegreesFromNorth(dx, dy)
        val cardinal = cardinalDirection(bearing)
        val targetYaw = atan2(dy, dx)
        val arrived = horizDist <= arrivalRadiusMeters && kotlin.math.abs(dz) <= 3.0f
        return AutopilotStep(
            arrived = arrived,
            distanceMeters = horizDist,
            bearingDegFromNorth = bearing,
            cardinal = cardinal,
            targetYawRad = targetYaw,
            moveForward = !arrived,
            wantFly = !arrived && dz > 3.5f,
        )
    }
}
