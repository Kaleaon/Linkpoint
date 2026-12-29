package app.linkpoint.core.model

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Bitflags for each cell byte in a Second Life / OpenSim `ParcelOverlay` (High 24) 64x64 grid
 * (`llparcel.h`). Each cell covers a 4m x 4m square in a 256m x 256m region.
 */
object ParcelOverlayFlags {
    /** Low nibble mask for parcel ownership/status color code. */
    const val COLOR_MASK: Int = 0x0F

    /** Unowned / public land (`PARCEL_PUBLIC`). */
    const val OWNERSHIP_PUBLIC: Int = 0x00

    /** Owned by another resident (`PARCEL_OWNED`). */
    const val OWNERSHIP_OWNED: Int = 0x01

    /** Owned by a group (`PARCEL_GROUP`). */
    const val OWNERSHIP_GROUP: Int = 0x02

    /** Owned by the current resident (`PARCEL_SELF`). */
    const val OWNERSHIP_SELF: Int = 0x03

    /** Listed for sale (`PARCEL_FOR_SALE`). */
    const val OWNERSHIP_FOR_SALE: Int = 0x04

    /** Listed for auction (`PARCEL_AUCTION`). */
    const val OWNERSHIP_AUCTION: Int = 0x05

    /** Parcel border along the western edge of this 4m cell (`PARCEL_WEST_LINE`). */
    const val WEST_LINE: Int = 0x20

    /** Parcel border along the southern edge of this 4m cell (`PARCEL_SOUTH_LINE`). */
    const val SOUTH_LINE: Int = 0x40

    /** Avatars on this parcel are hidden from outside (`PARCEL_HIDDENAVS`). */
    const val HIDDEN_AVS: Int = 0x80
}

/**
 * A 4m-aligned rectangle within a 256m x 256m region (`0f..256f`, `west < east`, `south < north`)
 * used for `ParcelPropertiesRequest`, `ParcelDivide`, and `ParcelJoin`.
 */
data class ParcelSelectionBounds(
    val west: Float,
    val south: Float,
    val east: Float,
    val north: Float,
) {
    val widthMeters: Float get() = east - west
    val heightMeters: Float get() = north - south
    val areaSqm: Int get() = (widthMeters * heightMeters).roundToInt().coerceAtLeast(0)

    fun isValid(): Boolean = west.isFinite() &&
        south.isFinite() &&
        east.isFinite() &&
        north.isFinite() &&
        west in 0f..REGION_SIZE_METERS &&
        south in 0f..REGION_SIZE_METERS &&
        east in 0f..REGION_SIZE_METERS &&
        north in 0f..REGION_SIZE_METERS &&
        west < east &&
        south < north &&
        isAlignedToGrid(west) &&
        isAlignedToGrid(south) &&
        isAlignedToGrid(east) &&
        isAlignedToGrid(north)

    companion object {
        const val GRID_STEP_METERS: Float = 4f
        const val REGION_SIZE_METERS: Float = 256f
        const val GRID_CELLS_PER_AXIS: Int = 64

        fun isAlignedToGrid(meters: Float): Boolean {
            if (!meters.isFinite()) return false
            val steps = meters / GRID_STEP_METERS
            return kotlin.math.abs(steps - steps.roundToInt()) < 1e-4f
        }

        /** Snap [meters] to the nearest 4m grid boundary clamped to `[0f, 256f]`. */
        fun snapCoordinate(meters: Float): Float {
            if (!meters.isFinite()) return 0f
            val clamped = meters.coerceIn(0f, REGION_SIZE_METERS)
            val steps = (clamped / GRID_STEP_METERS).roundToInt().coerceIn(0, GRID_CELLS_PER_AXIS)
            return steps * GRID_STEP_METERS
        }

        /**
         * Validate and normalize raw region bounds into a 4m-aligned [ParcelSelectionBounds].
         * Rejects non-finite, out-of-range (`< 0f` or `> 256f`), inverted (`west >= east` or
         * `south >= north`), or degenerate bounds by returning `null`.
         */
        fun normalizeOrNull(
            west: Float,
            south: Float,
            east: Float,
            north: Float,
        ): ParcelSelectionBounds? {
            if (!west.isFinite() || !south.isFinite() || !east.isFinite() || !north.isFinite()) {
                return null
            }
            if (west < 0f || south < 0f || east > REGION_SIZE_METERS || north > REGION_SIZE_METERS) {
                return null
            }
            if (west >= east || south >= north) {
                return null
            }
            val snappedWest = snapCoordinate(west)
            val snappedSouth = snapCoordinate(south)
            val snappedEast = snapCoordinate(east)
            val snappedNorth = snapCoordinate(north)
            if (snappedWest >= snappedEast || snappedSouth >= snappedNorth) {
                return null
            }
            return ParcelSelectionBounds(
                west = snappedWest,
                south = snappedSouth,
                east = snappedEast,
                north = snappedNorth,
            )
        }

        /**
         * Convert two arbitrary drag endpoints in region coordinates (`0f..256f`) into a valid
         * 4m-snapped rectangle covering at least one 4m x 4m cell.
         */
        fun fromDragPoints(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
        ): ParcelSelectionBounds {
            val minX = minOf(startX, endX).coerceIn(0f, REGION_SIZE_METERS)
            val maxX = maxOf(startX, endX).coerceIn(0f, REGION_SIZE_METERS)
            val minY = minOf(startY, endY).coerceIn(0f, REGION_SIZE_METERS)
            val maxY = maxOf(startY, endY).coerceIn(0f, REGION_SIZE_METERS)

            var westCell = floor(minX / GRID_STEP_METERS).toInt().coerceIn(0, GRID_CELLS_PER_AXIS - 1)
            var eastCell = ceil(maxX / GRID_STEP_METERS).toInt().coerceIn(1, GRID_CELLS_PER_AXIS)
            if (eastCell <= westCell) {
                eastCell = (westCell + 1).coerceAtMost(GRID_CELLS_PER_AXIS)
                westCell = (eastCell - 1).coerceAtLeast(0)
            }

            var southCell = floor(minY / GRID_STEP_METERS).toInt().coerceIn(0, GRID_CELLS_PER_AXIS - 1)
            var northCell = ceil(maxY / GRID_STEP_METERS).toInt().coerceIn(1, GRID_CELLS_PER_AXIS)
            if (northCell <= southCell) {
                northCell = (southCell + 1).coerceAtMost(GRID_CELLS_PER_AXIS)
                southCell = (northCell - 1).coerceAtLeast(0)
            }

            return ParcelSelectionBounds(
                west = westCell * GRID_STEP_METERS,
                south = southCell * GRID_STEP_METERS,
                east = eastCell * GRID_STEP_METERS,
                north = northCell * GRID_STEP_METERS,
            )
        }
    }
}

/**
 * Assembled 64x64 (4096-cell) region parcel overlay built from 4 inbound `ParcelOverlay` (High 24)
 * quadrants (`SequenceID` 0..3, 1024 bytes each, 16 rows x 64 columns per quadrant, south-to-north).
 */
class ParcelOverlayGrid(
    val cells: ByteArray,
    val receivedQuadrantsMask: Int,
    val revision: Long,
) {
    val isComplete: Boolean
        get() = (receivedQuadrantsMask and ALL_QUADRANTS_MASK) == ALL_QUADRANTS_MASK

    val hasAnyData: Boolean
        get() = receivedQuadrantsMask != 0

    /** Raw unsigned cell byte (`0..255`) at 4m grid coordinate `(gridX, gridY)` in `0..63`. */
    fun cellAt(gridX: Int, gridY: Int): Int {
        if (gridX !in 0 until GRID_SIZE || gridY !in 0 until GRID_SIZE) return 0
        val idx = gridY * GRID_SIZE + gridX
        if (idx >= cells.size) return 0
        return cells[idx].toInt() and 0xFF
    }

    /** Ownership color code (`ParcelOverlayFlags.OWNERSHIP_*`) at `(gridX, gridY)`. */
    fun ownershipAt(gridX: Int, gridY: Int): Int = cellAt(gridX, gridY) and ParcelOverlayFlags.COLOR_MASK

    /** True when the cell at `(gridX, gridY)` has a western parcel boundary line. */
    fun hasWestBorder(gridX: Int, gridY: Int): Boolean = (cellAt(gridX, gridY) and ParcelOverlayFlags.WEST_LINE) != 0

    /** True when the cell at `(gridX, gridY)` has a southern parcel boundary line. */
    fun hasSouthBorder(gridX: Int, gridY: Int): Boolean = (cellAt(gridX, gridY) and ParcelOverlayFlags.SOUTH_LINE) != 0

    /**
     * Return a new [ParcelOverlayGrid] with quadrant [sequenceId] (`0..3`) populated from [data].
     * Invalid sequence IDs or empty payloads return `this` unchanged.
     */
    fun withQuadrant(
        sequenceId: Int,
        data: ByteArray,
    ): ParcelOverlayGrid {
        if (sequenceId !in 0 until QUADRANT_COUNT || data.isEmpty()) return this
        val nextCells = if (cells.size == TOTAL_CELLS) {
            cells.copyOf()
        } else {
            ByteArray(TOTAL_CELLS).also { dst ->
                cells.copyInto(dst, endIndex = minOf(cells.size, TOTAL_CELLS))
            }
        }
        val copyLen = minOf(data.size, QUADRANT_SIZE)
        data.copyInto(
            destination = nextCells,
            destinationOffset = sequenceId * QUADRANT_SIZE,
            startIndex = 0,
            endIndex = copyLen,
        )
        return ParcelOverlayGrid(
            cells = nextCells,
            receivedQuadrantsMask = receivedQuadrantsMask or (1 shl sequenceId),
            revision = revision + 1L,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParcelOverlayGrid) return false
        return receivedQuadrantsMask == other.receivedQuadrantsMask &&
            revision == other.revision &&
            cells.contentEquals(other.cells)
    }

    override fun hashCode(): Int {
        var result = cells.contentHashCode()
        result = 31 * result + receivedQuadrantsMask
        result = 31 * result + revision.hashCode()
        return result
    }

    companion object {
        const val GRID_SIZE: Int = 64
        const val QUADRANT_COUNT: Int = 4
        const val QUADRANT_SIZE: Int = 1024
        const val TOTAL_CELLS: Int = GRID_SIZE * GRID_SIZE
        const val ALL_QUADRANTS_MASK: Int = 0x0F

        val EMPTY: ParcelOverlayGrid = ParcelOverlayGrid(
            cells = ByteArray(TOTAL_CELLS),
            receivedQuadrantsMask = 0,
            revision = 0L,
        )
    }
}

/** Result of submitting a `ParcelDivide` or `ParcelJoin` request via `ViewerSession`. */
sealed class ParcelBoundaryOpResult {
    data class Sent(val bounds: ParcelSelectionBounds) : ParcelBoundaryOpResult()

    data object Disconnected : ParcelBoundaryOpResult()

    data object InvalidBounds : ParcelBoundaryOpResult()

    data object NotAuthorized : ParcelBoundaryOpResult()
}
