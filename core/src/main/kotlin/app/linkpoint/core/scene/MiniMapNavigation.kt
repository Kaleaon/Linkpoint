package app.linkpoint.core.scene

import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.net.GridServerLimits
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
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

/**
 * Five-color session-scoped per-avatar Mark palette matching Firestorm's Mini-Map and Radar
 * Mark actions, synced across both surfaces.
 */
enum class MiniMapMarkColor(val argb: Long) {
    RED(0xFFE5484DL),
    GREEN(0xFF30A46CL),
    BLUE(0xFF2D6BFFL),
    PURPLE(0xFFA855F7L),
    YELLOW(0xFFF5C438L),
}

/** Resolved whisper, local chat (say), and shout distances in region meters. */
data class MiniMapChatRanges(
    val whisperMeters: Float = MiniMapNavigation.DEFAULT_WHISPER_RANGE_METERS,
    val sayMeters: Float = MiniMapNavigation.DEFAULT_SAY_RANGE_METERS,
    val shoutMeters: Float = MiniMapNavigation.DEFAULT_SHOUT_RANGE_METERS,
)

/** One 2D parcel boundary line segment in region meter coordinates (`0f..256f`). */
data class MiniMapParcelSegment(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
)

/** One 4m×4m for-sale or auction parcel cell in region meter coordinates (`0f..256f`). */
data class MiniMapParcelCell(
    val westX: Float,
    val southY: Float,
    val eastX: Float,
    val northY: Float,
    val isAuction: Boolean,
)

/** Precomputed 2D parcel overlay geometry cached per [ParcelOverlayGrid.revision]. */
data class MiniMapParcelGeometry(
    val revision: Long,
    val boundarySegments: List<MiniMapParcelSegment>,
    val forSaleCells: List<MiniMapParcelCell>,
) {
    companion object {
        val EMPTY = MiniMapParcelGeometry(
            revision = 0L,
            boundarySegments = emptyList(),
            forSaleCells = emptyList(),
        )
    }
}

/** Lightweight 2D scene object marker projected on the Mini-Map when Show Objects is enabled. */
data class MiniMapObjectDot(
    val localId: Long,
    val x: Float,
    val y: Float,
)

/** One avatar pip projected on the floating Mini-Map. */
data class MiniMapAvatarPip(
    val id: UUID,
    val name: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val altitude: AltitudeRelation,
    val relationship: MiniMapRelationshipKind = MiniMapRelationshipKind.RESIDENT,
    val customColorArgb: Long? = null,
    val markColor: MiniMapMarkColor? = null,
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
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f,
    val autoCenter: Boolean = true,
    val trackedAvatarId: UUID? = null,
    val showChatRings: Boolean = true,
    val showWhisperRing: Boolean = true,
    val showChatRing: Boolean = true,
    val showShoutRing: Boolean = true,
    val showObjects: Boolean = false,
    val showPropertyLines: Boolean = true,
    val showParcelsForSale: Boolean = false,
) {
    /** True when the Mini-Map viewport has been panned away from the user's avatar. */
    val isPanned: Boolean
        get() = abs(panOffsetX) > 0.25f || abs(panOffsetY) > 0.25f
}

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
    const val DEFAULT_WHISPER_RANGE_METERS = 10f
    const val DEFAULT_SAY_RANGE_METERS = 20f
    const val DEFAULT_SHOUT_RANGE_METERS = 100f
    const val DEFAULT_MAX_OBJECT_DOTS = 512
    const val DEFAULT_STEP_PAN_FRACTION = 0.25f

    /**
     * Resolve whisper, chat (say), and shout distances from simulator [GridServerLimits],
     * falling back to standard Second Life defaults (`10m`, `20m`, `100m`) when absent or invalid.
     */
    fun resolveChatRanges(limits: GridServerLimits?): MiniMapChatRanges = MiniMapChatRanges(
        whisperMeters = limits?.whisperRange?.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_WHISPER_RANGE_METERS,
        sayMeters = limits?.sayRange?.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_SAY_RANGE_METERS,
        shoutMeters = limits?.shoutRange?.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_SHOUT_RANGE_METERS,
    )

    /** Convert a distance in region [meters] into canvas pixels for [canvasSizePx] and [zoom]. */
    fun metersToPixels(
        meters: Float,
        canvasSizePx: Float,
        zoom: MiniMapZoom,
    ): Float {
        if (!meters.isFinite() || meters <= 0f || !canvasSizePx.isFinite() || canvasSizePx <= 0f) {
            return 0f
        }
        return (meters / zoom.spanMeters) * canvasSizePx
    }

    /**
     * Compute the active Mini-Map viewport center in region meters (`0f..256f`) by applying
     * [panOffsetX] and [panOffsetY] to [selfPos] and clamping to region bounds.
     */
    fun viewportCenter(
        selfPos: Vec3,
        panOffsetX: Float,
        panOffsetY: Float,
    ): Pair<Float, Float> {
        val safePanX = if (panOffsetX.isFinite()) panOffsetX else 0f
        val safePanY = if (panOffsetY.isFinite()) panOffsetY else 0f
        return (selfPos.x + safePanX).coerceIn(0f, REGION_SIZE_METERS) to
            (selfPos.y + safePanY).coerceIn(0f, REGION_SIZE_METERS)
    }

    /**
     * Convert a screen drag delta ([dragDeltaPxX], [dragDeltaPxY]) on a canvas of size
     * ([canvasWidthPx], [canvasHeightPx]) into updated region pan offsets relative to [selfPos],
     * accounting for [rotateWithCamera] and [cameraYawRad], and clamping the resulting viewport
     * center to `[0f, REGION_SIZE_METERS]`.
     */
    fun applyDragPan(
        selfPos: Vec3,
        currentPanOffsetX: Float,
        currentPanOffsetY: Float,
        dragDeltaPxX: Float,
        dragDeltaPxY: Float,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
    ): Pair<Float, Float> {
        if (
            !canvasWidthPx.isFinite() || canvasWidthPx <= 0f ||
            !canvasHeightPx.isFinite() || canvasHeightPx <= 0f ||
            !dragDeltaPxX.isFinite() || !dragDeltaPxY.isFinite()
        ) {
            return currentPanOffsetX to currentPanOffsetY
        }
        val rx = (-dragDeltaPxX / canvasWidthPx) * zoom.spanMeters
        val ry = (dragDeltaPxY / canvasHeightPx) * zoom.spanMeters
        return applyPanDeltaMeters(
            selfPos = selfPos,
            currentPanOffsetX = currentPanOffsetX,
            currentPanOffsetY = currentPanOffsetY,
            rx = rx,
            ry = ry,
            rotateWithCamera = rotateWithCamera,
            cameraYawRad = cameraYawRad,
        )
    }

    /**
     * Step the Mini-Map viewport center along screen-right ([stepRight]) and screen-up ([stepUp])
     * unit axes by [stepFraction] of [zoom.spanMeters] (default 25%), matching [applyDragPan]'s
     * camera-yaw rotation and `[0f, REGION_SIZE_METERS]` region bounds clamping.
     */
    fun applyStepPan(
        selfPos: Vec3,
        currentPanOffsetX: Float,
        currentPanOffsetY: Float,
        stepRight: Float,
        stepUp: Float,
        zoom: MiniMapZoom,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
        stepFraction: Float = DEFAULT_STEP_PAN_FRACTION,
    ): Pair<Float, Float> {
        val safePanX = if (currentPanOffsetX.isFinite()) currentPanOffsetX else 0f
        val safePanY = if (currentPanOffsetY.isFinite()) currentPanOffsetY else 0f
        if (
            !stepRight.isFinite() || !stepUp.isFinite() ||
            !stepFraction.isFinite() || stepFraction <= 0f
        ) {
            return safePanX to safePanY
        }
        val stepMeters = zoom.spanMeters * stepFraction
        return applyPanDeltaMeters(
            selfPos = selfPos,
            currentPanOffsetX = safePanX,
            currentPanOffsetY = safePanY,
            rx = stepRight * stepMeters,
            ry = stepUp * stepMeters,
            rotateWithCamera = rotateWithCamera,
            cameraYawRad = cameraYawRad,
        )
    }

    private fun applyPanDeltaMeters(
        selfPos: Vec3,
        currentPanOffsetX: Float,
        currentPanOffsetY: Float,
        rx: Float,
        ry: Float,
        rotateWithCamera: Boolean,
        cameraYawRad: Float,
    ): Pair<Float, Float> {
        val safePanX = if (currentPanOffsetX.isFinite()) currentPanOffsetX else 0f
        val safePanY = if (currentPanOffsetY.isFinite()) currentPanOffsetY else 0f
        if (
            !selfPos.x.isFinite() || !selfPos.y.isFinite() ||
            !rx.isFinite() || !ry.isFinite() ||
            (rotateWithCamera && !cameraYawRad.isFinite())
        ) {
            return safePanX to safePanY
        }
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
        val clampedCenterX = (selfPos.x + safePanX + dx).coerceIn(0f, REGION_SIZE_METERS)
        val clampedCenterY = (selfPos.y + safePanY + dy).coerceIn(0f, REGION_SIZE_METERS)
        return (clampedCenterX - selfPos.x) to (clampedCenterY - selfPos.y)
    }

    /**
     * Precompute 2D parcel boundary line segments and for-sale/auction cells from a 64×64
     * [ParcelOverlayGrid]. Callers should cache the result keyed on [ParcelOverlayGrid.revision].
     */
    fun buildParcelGeometry(grid: ParcelOverlayGrid): MiniMapParcelGeometry {
        if (!grid.hasAnyData) {
            return MiniMapParcelGeometry(
                revision = grid.revision,
                boundarySegments = emptyList(),
                forSaleCells = emptyList(),
            )
        }
        val step = ParcelSelectionBounds.GRID_STEP_METERS
        val segments = ArrayList<MiniMapParcelSegment>()
        val forSale = ArrayList<MiniMapParcelCell>()

        for (cy in 0 until ParcelOverlayGrid.GRID_SIZE) {
            val southY = cy * step
            val northY = southY + step
            var runStartX = -1
            for (cx in 0 until ParcelOverlayGrid.GRID_SIZE) {
                val westX = cx * step
                val eastX = westX + step

                // Merge contiguous horizontal south borders along this row to minimize draw calls.
                if (grid.hasSouthBorder(cx, cy)) {
                    if (runStartX < 0) runStartX = cx
                } else if (runStartX >= 0) {
                    segments.add(
                        MiniMapParcelSegment(
                            x1 = runStartX * step,
                            y1 = southY,
                            x2 = westX,
                            y2 = southY,
                        ),
                    )
                    runStartX = -1
                }

                val ownership = grid.ownershipAt(cx, cy)
                if (ownership == ParcelOverlayFlags.OWNERSHIP_FOR_SALE ||
                    ownership == ParcelOverlayFlags.OWNERSHIP_AUCTION
                ) {
                    forSale.add(
                        MiniMapParcelCell(
                            westX = westX,
                            southY = southY,
                            eastX = eastX,
                            northY = northY,
                            isAuction = ownership == ParcelOverlayFlags.OWNERSHIP_AUCTION,
                        ),
                    )
                }
            }
            if (runStartX >= 0) {
                segments.add(
                    MiniMapParcelSegment(
                        x1 = runStartX * step,
                        y1 = southY,
                        x2 = ParcelOverlayGrid.GRID_SIZE * step,
                        y2 = southY,
                    ),
                )
            }
        }

        // Merge contiguous vertical west borders along each column to minimize draw calls.
        for (cx in 0 until ParcelOverlayGrid.GRID_SIZE) {
            val westX = cx * step
            var runStartY = -1
            for (cy in 0 until ParcelOverlayGrid.GRID_SIZE) {
                if (grid.hasWestBorder(cx, cy)) {
                    if (runStartY < 0) runStartY = cy
                } else if (runStartY >= 0) {
                    segments.add(
                        MiniMapParcelSegment(
                            x1 = westX,
                            y1 = runStartY * step,
                            x2 = westX,
                            y2 = cy * step,
                        ),
                    )
                    runStartY = -1
                }
            }
            if (runStartY >= 0) {
                segments.add(
                    MiniMapParcelSegment(
                        x1 = westX,
                        y1 = runStartY * step,
                        x2 = westX,
                        y2 = ParcelOverlayGrid.GRID_SIZE * step,
                    ),
                )
            }
        }

        return MiniMapParcelGeometry(
            revision = grid.revision,
            boundarySegments = segments,
            forSaleCells = forSale,
        )
    }

    /**
     * Extract lightweight 2D dots for non-avatar, non-HUD root objects from a [SceneStore.snapshot].
     */
    fun extractSceneObjectDots(
        objects: List<SimObject>,
        maxObjects: Int = DEFAULT_MAX_OBJECT_DOTS,
    ): List<MiniMapObjectDot> {
        if (objects.isEmpty() || maxObjects <= 0) return emptyList()
        val out = ArrayList<MiniMapObjectDot>(minOf(objects.size, maxObjects))
        for (obj in objects) {
            if (obj.isAvatar) continue
            if (obj.parentId != 0L) continue
            if (AttachmentPoint.isHud(obj.attachmentPoint)) continue
            val pos = obj.position
            if (!pos.x.isFinite() || !pos.y.isFinite()) continue
            if (pos.x !in 0f..REGION_SIZE_METERS || pos.y !in 0f..REGION_SIZE_METERS) continue
            out.add(MiniMapObjectDot(localId = obj.localId, x = pos.x, y = pos.y))
            if (out.size >= maxObjects) break
        }
        return out
    }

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
     *
     * Color precedence:
     * 1. [MiniMapRelationshipKind.BLOCKED] always yields `null` custom color so blocked cues are
     *    never masked.
     * 2. Session-scoped per-avatar [avatarMarkColors] entry.
     * 3. [ContactSets.resolve] primary set color for the resident.
     * 4. `null` (caller paints the default role color).
     */
    fun buildAvatarPips(
        nearby: List<NearbyAvatar>,
        selfId: UUID?,
        selfZ: Float,
        friendIds: Set<UUID> = emptySet(),
        mutedIds: Set<UUID> = emptySet(),
        contactSetState: ContactSetState = ContactSetState.EMPTY,
        avatarMarkColors: Map<UUID, MiniMapMarkColor> = emptyMap(),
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
        val markColor: MiniMapMarkColor?
        val customColorArgb: Long?
        if (relationship == MiniMapRelationshipKind.BLOCKED) {
            markColor = null
            customColorArgb = null
        } else {
            val mark = avatarMarkColors[av.id]
            if (mark != null) {
                markColor = mark
                customColorArgb = mark.argb
            } else {
                markColor = null
                customColorArgb = ContactSets.resolve(contactSetState, av.id, isBlocked = false).colorArgb
            }
        }
        MiniMapAvatarPip(
            id = av.id,
            name = av.name?.takeIf { it.isNotBlank() } ?: "Resident",
            x = av.x.toFloat(),
            y = av.y.toFloat(),
            z = av.z.toFloat(),
            altitude = alt,
            relationship = relationship,
            customColorArgb = customColorArgb,
            markColor = markColor,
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
