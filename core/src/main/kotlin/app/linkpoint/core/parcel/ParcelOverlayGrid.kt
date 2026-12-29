package app.linkpoint.core.parcel

import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.scene.Vec3
import java.util.UUID

/**
 * Second Life `ParcelOverlay` (Low 196) per-cell bitflags (`llparcel.h`).
 *
 * Each byte in the 64x64 region grid describes a 4m x 4m land cell:
 * - Low 3 bits (`0x07`): ownership category (`0x00`..`0x05`).
 * - Bit 6 (`0x40`): parcel boundary along the cell's WEST edge.
 * - Bit 7 (`0x80`): parcel boundary along the cell's SOUTH edge.
 */
object ParcelOverlayFlags {
    const val OWNERSHIP_MASK = 0x07
    const val OWNER_PUBLIC = 0x00
    const val OWNER_OTHER = 0x01
    const val OWNER_GROUP = 0x02
    const val OWNER_SELF = 0x03
    const val OWNER_FOR_SALE = 0x04
    const val OWNER_AUCTION = 0x05

    const val FLAG_HIDDEN_AVS = 0x08
    const val FLAG_SOUND_LOCAL = 0x10
    const val FLAG_WEST_LINE = 0x40
    const val FLAG_SOUTH_LINE = 0x80

    fun ownershipCode(cellByte: Byte): Int = cellByte.toInt() and OWNERSHIP_MASK

    fun hasWestLine(cellByte: Byte): Boolean = (cellByte.toInt() and FLAG_WEST_LINE) != 0

    fun hasSouthLine(cellByte: Byte): Boolean = (cellByte.toInt() and FLAG_SOUTH_LINE) != 0
}

/**
 * Display mode for 3D parcel ban-line fences, matching Firestorm and the official Second Life Viewer.
 */
enum class BanLineMode(val key: String) {
    HIDE("hide"),
    ON_COLLISION("collision"),
    ON_PROXIMITY("proximity"),
    ;

    companion object {
        fun byKey(raw: String?): BanLineMode = entries.firstOrNull { it.key == raw } ?: HIDE
    }
}

/**
 * Ban-line classification for a restricted parcel cell:
 * - [NONE]: no ban fence for the current user.
 * - [NO_ENTRY_YELLOW]: restricted parcel without a purchasable pass (yellow fence).
 * - [PAY_TO_ENTER_GREEN]: restricted parcel with a pass list / pass price (green fence).
 */
enum class BanLineKind(val code: Byte) {
    NONE(0),
    NO_ENTRY_YELLOW(1),
    PAY_TO_ENTER_GREEN(2),
    ;

    companion object {
        fun fromCode(code: Byte): BanLineKind = when (code) {
            NO_ENTRY_YELLOW.code -> NO_ENTRY_YELLOW
            PAY_TO_ENTER_GREEN.code -> PAY_TO_ENTER_GREEN
            else -> NONE
        }

        /**
         * Classify whether a parcel described by `ParcelProperties` should display yellow no-entry
         * or green pay-to-enter ban lines for [selfId].
         */
        fun classify(
            parcelFlags: Long,
            passPrice: Int,
            ownerId: UUID?,
            selfId: UUID?,
        ): BanLineKind {
            if (ownerId != null && selfId != null && ownerId == selfId) return NONE
            val restricted = (
                parcelFlags and (
                    ParcelFlags.USE_ACCESS_LIST or
                        ParcelFlags.USE_ACCESS_GROUP or
                        ParcelFlags.USE_BAN_LIST
                    )
                ) != 0L
            if (!restricted) return NONE
            val payToEnter = (parcelFlags and ParcelFlags.USE_PASS_LIST) != 0L && passPrice > 0
            return if (payToEnter) PAY_TO_ENTER_GREEN else NO_ENTRY_YELLOW
        }
    }
}

/**
 * Immutable snapshot of the 64x64 parcel overlay grid and restricted-parcel ban classifications.
 */
class ParcelOverlaySnapshot(
    val cells: ByteArray,
    val banCells: ByteArray,
    val version: Int,
    val receivedChunkMask: Int,
) {
    val hasData: Boolean
        get() = receivedChunkMask != 0 || banCells.any { it != BanLineKind.NONE.code }

    val hasAnyRestrictedCells: Boolean
        get() = banCells.any { it != BanLineKind.NONE.code }

    fun cellAt(cx: Int, cy: Int): Byte {
        if (cx !in 0 until ParcelOverlayGrid.GRID_SIZE || cy !in 0 until ParcelOverlayGrid.GRID_SIZE) return 0
        return cells[cy * ParcelOverlayGrid.GRID_SIZE + cx]
    }

    fun banKindAt(cx: Int, cy: Int): BanLineKind {
        if (cx !in 0 until ParcelOverlayGrid.GRID_SIZE || cy !in 0 until ParcelOverlayGrid.GRID_SIZE) {
            return BanLineKind.NONE
        }
        return BanLineKind.fromCode(banCells[cy * ParcelOverlayGrid.GRID_SIZE + cx])
    }

    companion object {
        val EMPTY = ParcelOverlaySnapshot(
            cells = ByteArray(ParcelOverlayGrid.TOTAL_CELLS),
            banCells = ByteArray(ParcelOverlayGrid.TOTAL_CELLS),
            version = 0,
            receivedChunkMask = 0,
        )
    }
}

/**
 * Versioned 64x64 region parcel overlay state (4m x 4m cells) assembled from four `ParcelOverlay`
 * UDP chunks plus restricted parcel footprints from `ParcelProperties` events.
 */
class ParcelOverlayGrid {
    private val cells = ByteArray(TOTAL_CELLS)
    private val banCells = ByteArray(TOTAL_CELLS)
    private val restrictedParcels = LinkedHashMap<Int, RestrictedParcelFootprint>()
    private var receivedChunkMask = 0

    @Volatile
    var version: Int = 0
        private set

    @Volatile
    var hasAnyRestrictedCells: Boolean = false
        private set

    private class RestrictedParcelFootprint(
        val kind: BanLineKind,
        val cellIndices: IntArray,
    )

    val isComplete: Boolean
        @Synchronized get() = (receivedChunkMask and ALL_CHUNKS_MASK) == ALL_CHUNKS_MASK

    /**
     * Apply one `ParcelOverlay` chunk (`sequenceId` in `0..3`, up to 1024 bytes per chunk).
     * Out-of-range sequence IDs or oversized/truncated varregion payloads are clamped safely.
     */
    @Synchronized
    fun applyChunk(sequenceId: Int, data: ByteArray): Int {
        if (sequenceId !in 0 until CHUNK_COUNT || data.isEmpty()) return version
        val offset = sequenceId * CHUNK_SIZE
        val maxWritable = (TOTAL_CELLS - offset).coerceAtMost(CHUNK_SIZE)
        val count = data.size.coerceAtMost(maxWritable)
        if (count <= 0) return version
        data.copyInto(cells, destinationOffset = offset, startIndex = 0, endIndex = count)
        receivedChunkMask = receivedChunkMask or (1 shl sequenceId)
        version++
        return version
    }

    /**
     * Record or clear a parcel's restricted footprint from a `ParcelProperties` event.
     * Supports the 512-byte 64x64 `Bitmap` bitmask, falling back to `AABBMin`/`AABBMax` or
     * [fallbackPosition] when the simulator omits `Bitmap`.
     */
    @Synchronized
    fun updateRestrictedParcel(
        localId: Int,
        banLineKind: BanLineKind,
        bitmap: ByteArray? = null,
        aabbMin: Vec3? = null,
        aabbMax: Vec3? = null,
        fallbackPosition: Vec3? = null,
    ): Int {
        if (localId < 0) return version
        if (banLineKind == BanLineKind.NONE) {
            if (restrictedParcels.remove(localId) != null) {
                rebuildBanCellsLocked()
                version++
            }
            return version
        }

        val indices = extractCellIndices(bitmap, aabbMin, aabbMax, fallbackPosition)
        if (indices.isEmpty()) {
            if (restrictedParcels.remove(localId) != null) {
                rebuildBanCellsLocked()
                version++
            }
            return version
        }
        restrictedParcels[localId] = RestrictedParcelFootprint(banLineKind, indices)
        rebuildBanCellsLocked()
        version++
        return version
    }

    @Synchronized
    fun clear(): Int {
        cells.fill(0)
        banCells.fill(BanLineKind.NONE.code)
        restrictedParcels.clear()
        hasAnyRestrictedCells = false
        receivedChunkMask = 0
        version++
        return version
    }

    @Synchronized
    fun cellAt(cx: Int, cy: Int): Byte {
        if (cx !in 0 until GRID_SIZE || cy !in 0 until GRID_SIZE) return 0
        return cells[cy * GRID_SIZE + cx]
    }

    @Synchronized
    fun banKindAt(cx: Int, cy: Int): BanLineKind {
        if (cx !in 0 until GRID_SIZE || cy !in 0 until GRID_SIZE) return BanLineKind.NONE
        return BanLineKind.fromCode(banCells[cy * GRID_SIZE + cx])
    }

    @Synchronized
    fun snapshot(): ParcelOverlaySnapshot = ParcelOverlaySnapshot(
        cells = cells.copyOf(),
        banCells = banCells.copyOf(),
        version = version,
        receivedChunkMask = receivedChunkMask,
    )

    private fun rebuildBanCellsLocked() {
        banCells.fill(BanLineKind.NONE.code)
        var anyRestricted = false
        for (footprint in restrictedParcels.values) {
            val code = footprint.kind.code
            for (idx in footprint.cellIndices) {
                if (idx in 0 until TOTAL_CELLS) {
                    banCells[idx] = code
                    if (code != BanLineKind.NONE.code) anyRestricted = true
                }
            }
        }
        hasAnyRestrictedCells = anyRestricted
    }

    private fun extractCellIndices(
        bitmap: ByteArray?,
        aabbMin: Vec3?,
        aabbMax: Vec3?,
        fallbackPosition: Vec3?,
    ): IntArray {
        if (bitmap != null && bitmap.isNotEmpty()) {
            val maxBits = minOf(bitmap.size * 8, TOTAL_CELLS)
            val list = IntArray(maxBits)
            var count = 0
            for (bit in 0 until maxBits) {
                val byteVal = bitmap[bit ushr 3].toInt() and 0xFF
                if ((byteVal and (1 shl (bit and 7))) != 0) {
                    list[count++] = bit
                }
            }
            if (count > 0) return list.copyOf(count)
        }

        if (aabbMin != null && aabbMax != null) {
            val minCx = (aabbMin.x / CELL_METERS).toInt().coerceIn(0, GRID_SIZE - 1)
            val maxCx = ((aabbMax.x - 0.01f) / CELL_METERS).toInt().coerceIn(minCx, GRID_SIZE - 1)
            val minCy = (aabbMin.y / CELL_METERS).toInt().coerceIn(0, GRID_SIZE - 1)
            val maxCy = ((aabbMax.y - 0.01f) / CELL_METERS).toInt().coerceIn(minCy, GRID_SIZE - 1)
            val list = IntArray((maxCx - minCx + 1) * (maxCy - minCy + 1))
            var count = 0
            for (cy in minCy..maxCy) {
                for (cx in minCx..maxCx) {
                    list[count++] = cy * GRID_SIZE + cx
                }
            }
            if (count > 0) return list.copyOf(count)
        }

        if (fallbackPosition != null) {
            val cx = (fallbackPosition.x / CELL_METERS).toInt().coerceIn(0, GRID_SIZE - 1)
            val cy = (fallbackPosition.y / CELL_METERS).toInt().coerceIn(0, GRID_SIZE - 1)
            return intArrayOf(cy * GRID_SIZE + cx)
        }

        return IntArray(0)
    }

    companion object {
        const val GRID_SIZE = 64
        const val CELL_METERS = 4f
        const val TOTAL_CELLS = GRID_SIZE * GRID_SIZE
        const val CHUNK_COUNT = 4
        const val CHUNK_SIZE = TOTAL_CELLS / CHUNK_COUNT
        private const val ALL_CHUNKS_MASK = (1 shl CHUNK_COUNT) - 1
    }
}
