package app.linkpoint.core.model

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import java.util.UUID
import kotlin.math.floor

enum class ChatKind { LOCAL, IM, OBJECT_IM, SYSTEM }

/** One line of conversation. Everything here came from the grid or the resident; nothing is invented. */
data class ChatEntry(
    val id: Long,
    val kind: ChatKind,
    val fromId: UUID?,
    val fromName: String,
    val text: String,
    /** Local chat: 0 whisper, 1 say, 2 shout. */
    val chatType: Int = 1,
    /** IM conversation key (the IM session id); null for local chat. */
    val sessionId: UUID? = null,
    val outgoing: Boolean = false,
    val timestampMs: Long,
    /** Resolved conversation peer name (recipient on outgoing IMs, sender on incoming IMs). */
    val peerName: String? = null,
    /** True when hydrated from persisted local chat logs rather than received live in this session. */
    val isHistorical: Boolean = false,
)

/** Session-scoped unread chat counts derived from per-channel message ID read cursors. */
data class ChatUnreadState(
    val localCount: Int = 0,
    val imCounts: Map<UUID, Int> = emptyMap(),
    val groupCounts: Map<UUID, Int> = emptyMap(),
    val conferenceCounts: Map<UUID, Int> = emptyMap(),
) {
    val imTotal: Int get() = imCounts.values.sum()
    val conferenceTotal: Int get() = conferenceCounts.values.sum()
    val messagesTotal: Int get() = imTotal + conferenceTotal
    val groupTotal: Int get() = groupCounts.values.sum()
    val totalCount: Int get() = localCount + imTotal + conferenceTotal + groupTotal
}

data class Friend(
    val id: UUID,
    val name: String?,
    val online: Boolean?,
    val rightsGiven: Int,
    val rightsHas: Int,
)

/** Standard Second Life / OpenSimulator friend permission bitmask (`GrantUserRights` / `ChangeUserRights`). */
object FriendRights {
    const val ONLINE = 1
    const val MAP = 2
    const val MODIFY = 4
}

/** Live map tracking state for a friend queried via `FindAgent` (Low 256). */
data class TrackedFriendLocation(
    val friendId: UUID,
    val friendName: String?,
    val status: Status,
    val globalX: Double = 0.0,
    val globalY: Double = 0.0,
    val gridX: Int = 0,
    val gridY: Int = 0,
    val localX: Float = 128f,
    val localY: Float = 128f,
    val regionHandle: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    enum class Status {
        SEARCHING,
        LOCATED,
        UNAVAILABLE,
    }

    companion object {
        /**
         * Translate a `FindAgent` reply's global meters ([globalX], [globalY]) into region grid
         * coordinates, local offsets, and 64-bit region handle. When the simulator returns
         * `(0.0, 0.0)` (friend offline or map rights revoked) or non-finite/negative coordinates,
         * returns [Status.UNAVAILABLE] so callers never center the map on grid origin `(0, 0)`.
         */
        fun fromFindAgentReply(
            friendId: UUID,
            friendName: String?,
            globalX: Double,
            globalY: Double,
            updatedAtMs: Long = System.currentTimeMillis(),
        ): TrackedFriendLocation {
            if (
                !globalX.isFinite() ||
                !globalY.isFinite() ||
                globalX < 0.0 ||
                globalY < 0.0 ||
                (globalX == 0.0 && globalY == 0.0)
            ) {
                return TrackedFriendLocation(
                    friendId = friendId,
                    friendName = friendName,
                    status = Status.UNAVAILABLE,
                    updatedAtMs = updatedAtMs,
                )
            }
            val gridX = floor(globalX / 256.0).toInt().coerceAtLeast(0)
            val gridY = floor(globalY / 256.0).toInt().coerceAtLeast(0)
            val localX = MapTiles.globalToLocal(globalX)
            val localY = MapTiles.globalToLocal(globalY)
            return TrackedFriendLocation(
                friendId = friendId,
                friendName = friendName,
                status = Status.LOCATED,
                globalX = globalX,
                globalY = globalY,
                gridX = gridX,
                gridY = gridY,
                localX = localX,
                localY = localY,
                regionHandle = MapTiles.regionHandle(gridX, gridY),
                updatedAtMs = updatedAtMs,
            )
        }
    }
}

/** A nearby avatar from the simulator's coarse location list. Positions are region metres; z is quantised to 4 m. */
data class NearbyAvatar(
    val id: UUID,
    val name: String?,
    val x: Int,
    val y: Int,
    val z: Int,
    val distance: Double?,
)

data class RegionInfo(
    val name: String?,
    val access: Int?,
    val handle: Long,
    /** Region water level in metres, from the region handshake. */
    val waterHeight: Float? = null,
    val terrain: TerrainInfo? = null,
    /** Region owner UUID from RegionHandshake `SimOwner`, when provided. */
    val simOwner: UUID? = null,
    /** Whether the local agent is an estate manager in this region (`RegionHandshake.IsEstateManager`). */
    val isEstateManager: Boolean = false,
    /** Region UUID from `RegionHandshake.RegionInfo2.RegionID`, when provided. */
    val regionId: UUID? = null,
) {
    /** Region grid coordinates (region index, not metres) from the region handle. */
    val gridX: Int get() = ((handle ushr 32) / 256).toInt()
    val gridY: Int get() = ((handle and 0xFFFFFFFFL) / 256).toInt()
}

/** Terrain texturing parameters from the region handshake. */
class TerrainInfo(
    val detailTextureIds: List<UUID>,
    val startHeights: FloatArray,
    val heightRanges: FloatArray,
)

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, LOGGING_OUT }

sealed class ViewerNotice {
    data class Teleport(
        val text: String,
    ) : ViewerNotice()

    data class Disconnected(
        val reason: String,
        val kicked: Boolean = false,
    ) : ViewerNotice()

    data class Error(
        val text: String,
        val expectedUserError: Boolean = false,
        val reasonCode: String? = null,
    ) : ViewerNotice()
}

data class InventoryFolder(
    val id: UUID,
    val parentId: UUID?,
    val name: String,
    val typeDefault: Int,
    val version: Int,
    val descendents: Int = -1,
) {
    /** System root and default-typed folders (`typeDefault != -1`) except user outfits (`FT_OUTFIT = 47`) cannot be renamed, moved, or deleted. */
    val isProtectedDefault: Boolean get() = typeDefault != -1 && typeDefault != 47
}

/** Standard Second Life inventory permission bitmasks (`llpermissionsflags.h`). */
object InventoryPermissions {
    const val PERM_TRANSFER = 0x00002000L
    const val PERM_MODIFY = 0x00004000L
    const val PERM_COPY = 0x00008000L
    const val PERM_MOVE = 0x00080000L
    const val PERM_ALL = 0x7FFFFFFFL
    const val PERM_CMT = PERM_COPY or PERM_MODIFY or PERM_TRANSFER
}

/** Standard Second Life `LLSaleInfo::EForSale` values. */
object InventorySaleType {
    const val NOT_FOR_SALE = 0
    const val ORIGINAL = 1
    const val COPY = 2
    const val CONTENTS = 3
}

/** Mutable fields sent when updating an inventory item's properties via AISv3 `PATCH /item/{itemId}` or UDP `UpdateInventoryItem`. */
data class InventoryItemPropertiesUpdate(
    val name: String? = null,
    val description: String? = null,
    val nextOwnerMask: Long? = null,
    val groupMask: Long? = null,
    val everyoneMask: Long? = null,
    val saleType: Int? = null,
    val salePrice: Int? = null,
    val groupId: UUID? = null,
    val groupOwned: Boolean? = null,
)

/** Progress snapshot for the throttled background inventory folder crawler. */
data class InventoryCrawlProgress(
    val isCrawling: Boolean = false,
    val loadedFolders: Int = 0,
    val totalFolders: Int = 0,
    val indexedItems: Int = 0,
)

data class InventoryItem(
    val id: UUID,
    val parentId: UUID,
    val name: String,
    /** Asset type: 0 texture, 1 sound, 3 landmark, 5 clothing, 6 object, 7 notecard, 10 script, 13 body part, 20 animation, 21 gesture, 24 link, 25 link_folder, 49 mesh. */
    val assetType: Int,
    val invType: Int,
    val description: String,
    val assetId: UUID?,
    val flags: Int = 0,
    val creatorId: UUID = UUID(0L, 0L),
    val ownerId: UUID = UUID(0L, 0L),
    val lastOwnerId: UUID = UUID(0L, 0L),
    val groupId: UUID = UUID(0L, 0L),
    val groupOwned: Boolean = false,
    val baseMask: Long = 0x7FFFFFFFL,
    val ownerMask: Long = 0x7FFFFFFFL,
    val groupMask: Long = 0L,
    val everyoneMask: Long = 0L,
    val nextOwnerMask: Long = 0x7FFFFFFFL,
    val saleType: Int = 0,
    val salePrice: Int = 0,
    val creationDate: Int = 0,
    val crc32: Long = 0L,
) {
    /** True when this entry is an inventory link (`AT_LINK = 24` or `AT_LINK_FOLDER = 25`). */
    val isLink: Boolean get() = assetType == 24 || assetType == 25

    /** True when the owner permission mask grants transfer (`PERM_TRANSFER = 0x2000L`). */
    val canTransfer: Boolean get() = (ownerMask and PERM_TRANSFER) != 0L

    val canOwnerCopy: Boolean get() = (ownerMask and InventoryPermissions.PERM_COPY) != 0L
    val canOwnerModify: Boolean get() = (ownerMask and InventoryPermissions.PERM_MODIFY) != 0L
    val canOwnerTransfer: Boolean get() = (ownerMask and InventoryPermissions.PERM_TRANSFER) != 0L

    /** True when the current owner has modify permission (`PERM_MODIFY = 0x4000`) on this item. */
    val canModify: Boolean get() = (ownerMask and PERM_MODIFY) != 0L

    /** True when the owner permission mask grants copy (`PERM_COPY = 0x8000L`). */
    val canCopy: Boolean get() = (ownerMask and PERM_COPY) != 0L

    val canBaseCopy: Boolean get() = (baseMask and InventoryPermissions.PERM_COPY) != 0L
    val canBaseModify: Boolean get() = (baseMask and InventoryPermissions.PERM_MODIFY) != 0L
    val canBaseTransfer: Boolean get() = (baseMask and InventoryPermissions.PERM_TRANSFER) != 0L

    val canNextOwnerCopy: Boolean get() = (nextOwnerMask and InventoryPermissions.PERM_COPY) != 0L
    val canNextOwnerModify: Boolean get() = (nextOwnerMask and InventoryPermissions.PERM_MODIFY) != 0L
    val canNextOwnerTransfer: Boolean get() = (nextOwnerMask and InventoryPermissions.PERM_TRANSFER) != 0L

    val canGroupCopy: Boolean get() = (groupMask and InventoryPermissions.PERM_COPY) != 0L
    val canGroupModify: Boolean get() = (groupMask and InventoryPermissions.PERM_MODIFY) != 0L
    val canGroupTransfer: Boolean get() = (groupMask and InventoryPermissions.PERM_TRANSFER) != 0L

    val canEveryoneCopy: Boolean get() = (everyoneMask and InventoryPermissions.PERM_COPY) != 0L
    val canEveryoneModify: Boolean get() = (everyoneMask and InventoryPermissions.PERM_MODIFY) != 0L
    val canEveryoneTransfer: Boolean get() = (everyoneMask and InventoryPermissions.PERM_TRANSFER) != 0L

    /** Intersection of [ownerMask] and [baseMask]: bits the current owner is permitted to grant. */
    fun effectiveAllowedMask(): Long = ownerMask and baseMask

    /** Concise owner permission summary matching viewer conventions (e.g. `Copy · Mod · No Trans`). */
    fun permissionSummary(): String = buildString {
        append(if (canOwnerCopy) "Copy" else "No Copy")
        append(" · ")
        append(if (canOwnerModify) "Mod" else "No Mod")
        append(" · ")
        append(if (canOwnerTransfer) "Trans" else "No Trans")
    }

    /** Classic/BoM wearable slot index (`flags and 0xFF`) when [assetType] is Clothing (5) or Bodypart (13). */
    val wearableType: WearableType?
        get() = if (assetType == 5 || assetType == 13) WearableType.fromCode(flags and 0xFF) else null

    /** Authentic CRC32 for UDP messages (`RezObject` / `UpdateCreateInventoryItem`), computed per `LLInventoryItem::getCRC32()` when [crc32] is 0. */
    val effectiveCrc32: Long
        get() = if (crc32 != 0L) crc32 else computeCrc32()

    /** Compute the Second Life `LLInventoryItem::getCRC32()` unsigned 32-bit checksum. */
    fun computeCrc32(): Long = computeCrc32(
        itemId = id,
        parentId = parentId,
        creatorId = creatorId,
        ownerId = ownerId,
        lastOwnerId = lastOwnerId,
        groupId = groupId,
        baseMask = baseMask,
        ownerMask = ownerMask,
        everyoneMask = everyoneMask,
        groupMask = groupMask,
        nextOwnerMask = nextOwnerMask,
        assetId = assetId ?: UUID(0L, 0L),
        assetType = assetType,
        invType = invType,
        flags = flags,
        salePrice = salePrice,
        saleType = saleType,
        creationDate = creationDate,
    )

    companion object {
        /** Official Second Life inventory permission bits (`llpermissionsflags.h`). */
        const val PERM_TRANSFER = 0x00002000L
        const val PERM_MODIFY = 0x00004000L
        const val PERM_COPY = 0x00008000L
        const val PERM_MOVE = 0x00080000L
        const val PERM_ALL = 0x7FFFFFFFL

        private const val SALE_TYPE_CRC_MULTIPLIER = 0x07073096L

        private fun uuidCrc32(id: UUID): Long {
            val msb = id.mostSignificantBits
            val lsb = id.leastSignificantBits
            // LLUUID::getCRC32() sums the four little-endian U32 words of the 16-byte big-endian UUID array.
            val w0 = Integer.reverseBytes((msb ushr 32).toInt()).toLong() and 0xFFFFFFFFL
            val w1 = Integer.reverseBytes(msb.toInt()).toLong() and 0xFFFFFFFFL
            val w2 = Integer.reverseBytes((lsb ushr 32).toInt()).toLong() and 0xFFFFFFFFL
            val w3 = Integer.reverseBytes(lsb.toInt()).toLong() and 0xFFFFFFFFL
            return (w0 + w1 + w2 + w3) and 0xFFFFFFFFL
        }

        /** Pure-JVM implementation of `LLInventoryItem::getCRC32()` (`llinventory.cpp`). */
        fun computeCrc32(
            itemId: UUID,
            parentId: UUID,
            creatorId: UUID,
            ownerId: UUID,
            lastOwnerId: UUID,
            groupId: UUID,
            baseMask: Long,
            ownerMask: Long,
            everyoneMask: Long,
            groupMask: Long,
            nextOwnerMask: Long,
            assetId: UUID,
            assetType: Int,
            invType: Int,
            flags: Int,
            salePrice: Int,
            saleType: Int,
            creationDate: Int,
        ): Long {
            var crc = 0L
            crc = (crc + uuidCrc32(itemId)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(parentId)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(creatorId)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(ownerId)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(lastOwnerId)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(groupId)) and 0xFFFFFFFFL
            crc = (crc + (baseMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (ownerMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (everyoneMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (groupMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (nextOwnerMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + uuidCrc32(assetId)) and 0xFFFFFFFFL
            crc = (crc + (assetType.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (invType.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (flags.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (salePrice.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (((saleType and 0xFF).toLong() * SALE_TYPE_CRC_MULTIPLIER) and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            crc = (crc + (creationDate.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            return crc
        }
    }
}

/** Live inventory delivery notification emitted when `UpdateCreateInventoryItem` or `BulkUpdateInventory` arrives. */
data class InventoryDeliveryEvent(
    val folderIds: Set<UUID>,
    val folders: List<InventoryFolder> = emptyList(),
    val items: List<InventoryItem> = emptyList(),
)

/** Outcome of `ViewerSession.buyObject` / `buyObjectAsync`. */
sealed class BuyObjectResult {
    data class Sent(
        val destinationFolderId: UUID,
        val notice: PaymentNotice?,
    ) : BuyObjectResult()

    data class InsufficientBalance(
        val balance: Int,
        val price: Int,
    ) : BuyObjectResult()

    data class InvalidSale(
        val reason: String,
    ) : BuyObjectResult()

    data object Disconnected : BuyObjectResult()
}

/** Outcome of `ViewerSession.saveWornShape` / `ViewerSession.saveWornShapeAs`. */
sealed class ShapeSaveResult {
    data class Success(
        val item: InventoryItem,
        val assetId: UUID,
        val usedUdpFallback: Boolean = false,
    ) : ShapeSaveResult()

    data class BlockedByRlva(
        val reason: String,
    ) : ShapeSaveResult()

    data class NotModifiable(
        val reason: String,
    ) : ShapeSaveResult()

    data class Error(
        val reason: String,
    ) : ShapeSaveResult()
}

/** Standard Second Life / OpenSim wearable slots (including Bakes on Mesh Tattoo, Alpha, Physics, Universal). */
enum class WearableCategory(val label: String) {
    BODY_PART("Body Part"),
    CLOTHING("Clothing"),
    BOM_COMPOSITE("Bakes on Mesh"),
}

enum class WearableType(
    val code: Int,
    val label: String,
    val isBodyPart: Boolean = false,
) {
    SHAPE(0, "Shape", isBodyPart = true),
    SKIN(1, "Skin", isBodyPart = true),
    HAIR(2, "Hair", isBodyPart = true),
    EYES(3, "Eyes", isBodyPart = true),
    SHIRT(4, "Shirt"),
    PANTS(5, "Pants"),
    SHOES(6, "Shoes"),
    SOCKS(7, "Socks"),
    JACKET(8, "Jacket"),
    GLOVES(9, "Gloves"),
    UNDERSHIRT(10, "Undershirt"),
    UNDERPANTS(11, "Underpants"),
    SKIRT(12, "Skirt"),
    ALPHA(13, "Alpha Mask"),
    TATTOO(14, "Tattoo"),
    PHYSICS(15, "Physics"),
    UNIVERSAL(16, "Universal BoM"),
    ;

    val isBomLayer: Boolean get() = this == ALPHA || this == TATTOO || this == UNIVERSAL

    val category: WearableCategory
        get() = when {
            isBodyPart -> WearableCategory.BODY_PART
            isBomLayer -> WearableCategory.BOM_COMPOSITE
            else -> WearableCategory.CLOTHING
        }

    /** Mandatory base body parts (`SHAPE`, `SKIN`, `HAIR`, `EYES`) cannot be removed without a replacement. */
    val isMandatoryBodyPart: Boolean
        get() = this == SHAPE || this == SKIN || this == HAIR || this == EYES

    /** True when multiple wearables can be stacked in this slot (false for mandatory body parts and Physics). */
    val isStackable: Boolean
        get() = !isMandatoryBodyPart && this != PHYSICS

    /**
     * True when multiple ordered wearables may be stacked in this slot simultaneously
     * (clothing and Bakes on Mesh layers). Mandatory body parts and [PHYSICS] allow only one active item.
     */
    val allowsMultipleLayers: Boolean
        get() = isStackable

    /** Lowercase RLVa wearable slot name for `@addoutfit:<slot>` / `@remoutfit:<slot>`. */
    val rlvaName: String get() = name.lowercase()

    companion object {
        /** Second Life server limit on total worn wearables across all slots. */
        const val MAX_WORN_WEARABLES: Int = 60

        fun fromCode(code: Int): WearableType? = entries.firstOrNull { it.code == code }
    }
}

/** Live status of shape upload and server-side or legacy avatar appearance baking. */
sealed class AppearanceSyncState {
    /** No upload or bake is currently active. */
    data object Idle : AppearanceSyncState()

    /** Serialized Shape wearable asset is being uploaded to the grid. */
    data class Uploading(
        val message: String = "Uploading Shape wearable…",
    ) : AppearanceSyncState()

    /** Simulator bake (`UpdateAvatarAppearance` or legacy `AgentSetAppearance`) is in progress. */
    data class Baking(
        val message: String = "Requesting grid bake…",
    ) : AppearanceSyncState()

    /** Upload and/or bake completed and was accepted by the simulator. */
    data class Succeeded(
        val message: String = "Appearance synced to grid",
    ) : AppearanceSyncState()

    /** Upload or bake failed, or the worn Shape requires saving as a new editable copy. */
    data class Failed(
        val message: String,
        val requiresSaveAsNew: Boolean = false,
        val retryable: Boolean = true,
    ) : AppearanceSyncState()

    /** True while an upload or bake operation is actively running. */
    val isActive: Boolean get() = this is Uploading || this is Baking
}

/** A wearable slot currently active on the local avatar (from `AgentWearablesUpdate` or local wear actions). */
data class WornWearable(
    val wearableType: WearableType,
    val itemId: UUID,
    val assetId: UUID = UUID(0L, 0L),
    val name: String = "",
) {
    /** Alias for [wearableType]. */
    val type: WearableType get() = wearableType

    /** True when this wearable occupies one of the four mandatory base body-part slots (`SHAPE`, `SKIN`, `HAIR`, `EYES`). */
    val isMandatoryBodyPart: Boolean get() = wearableType.isMandatoryBodyPart
}

/** Typed outcome for outfit, wearable, attachment, rez, and outfit-folder actions. */
sealed interface OutfitActionResult {
    val isSuccess: Boolean get() = this is Success

    data class Success(
        val itemCount: Int = 1,
        val detail: String? = null,
    ) : OutfitActionResult

    data object NotConnected : OutfitActionResult

    data class BlockedByRlva(
        val reason: String? = null,
    ) : OutfitActionResult

    data class MandatoryBodyPart(
        val wearableType: WearableType? = null,
    ) : OutfitActionResult

    data class UnsupportedItem(
        val assetType: Int? = null,
        val detail: String? = null,
    ) : OutfitActionResult

    data class NotWorn(
        val detail: String? = null,
    ) : OutfitActionResult

    data class Failed(
        val reason: String,
    ) : OutfitActionResult
}

/** Typed outcome for saving the current outfit into a new outfit folder. */
sealed interface SaveOutfitResult {
    val isSuccess: Boolean get() = this is Success

    data class Success(
        val folderId: UUID,
        val outfitName: String,
        val linkedItemCount: Int,
        val unconfirmedItemCount: Int = 0,
        val cofUpdated: Boolean = true,
    ) : SaveOutfitResult

    data class PartialFailure(
        val folderId: UUID,
        val outfitName: String,
        val linkedItemCount: Int,
        val failedItemCount: Int,
        val reason: String? = null,
    ) : SaveOutfitResult

    data class Failed(
        val reason: String,
        val rolledBack: Boolean = false,
    ) : SaveOutfitResult

    data object NotConnected : SaveOutfitResult
}

/** Diff between an existing outfit folder's links and the desired target item UUIDs. */
data class OutfitLinkDiff(
    val staleLinkIds: List<UUID>,
    val missingTargetIds: List<UUID>,
) {
    val isEmpty: Boolean get() = staleLinkIds.isEmpty() && missingTargetIds.isEmpty()
}

/**
 * Compute the minimal link diff to reconcile [existingItems] in an outfit folder with
 * [desiredTargetIds].
 *
 * - Ignores `AT_LINK_FOLDER` (`assetType == 25`) entries.
 * - Unwraps `AT_LINK` (`assetType == 24`) entries to their target `assetId` when present.
 * - Marks entries whose target UUID is not in [desiredTargetIds] — as well as duplicate links
 *   to the same target UUID — as [OutfitLinkDiff.staleLinkIds].
 * - Marks target UUIDs in [desiredTargetIds] not yet present in [existingItems] (preserving
 *   unique desired order) as [OutfitLinkDiff.missingTargetIds].
 */
fun computeOutfitLinkDiff(
    existingItems: List<InventoryItem>,
    desiredTargetIds: Collection<UUID>,
): OutfitLinkDiff {
    val desiredUnique = LinkedHashSet<UUID>(desiredTargetIds.size)
    for (id in desiredTargetIds) {
        desiredUnique.add(id)
    }
    val keptTargets = HashSet<UUID>()
    val staleLinkIds = ArrayList<UUID>()
    for (item in existingItems) {
        if (item.assetType == 25) continue
        val targetId = if (item.assetType == 24 && item.assetId != null) item.assetId else item.id
        if (targetId in desiredUnique && keptTargets.add(targetId)) {
            continue
        }
        staleLinkIds.add(item.id)
    }
    val missingTargetIds = ArrayList<UUID>()
    for (desiredId in desiredUnique) {
        if (desiredId !in keptTargets) {
            missingTargetIds.add(desiredId)
        }
    }
    return OutfitLinkDiff(
        staleLinkIds = staleLinkIds,
        missingTargetIds = missingTargetIds,
    )
}

/** The resident's inventory as far as it has been fetched: the folder tree from login plus folder contents on demand. */
data class InventoryState(
    val rootId: UUID? = null,
    val folders: Map<UUID, InventoryFolder> = emptyMap(),
    val items: Map<UUID, List<InventoryItem>> = emptyMap(),
    /** Folders whose contents have been fetched. */
    val loaded: Set<UUID> = emptySet(),
) {
    private val itemById: Map<UUID, InventoryItem> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (items.isEmpty()) return@lazy emptyMap()
        var total = 0
        for (list in items.values) {
            total += list.size
        }
        if (total == 0) return@lazy emptyMap()
        val index = HashMap<UUID, InventoryItem>((total * 4) / 3 + 1)
        for (list in items.values) {
            for (item in list) {
                index.putIfAbsent(item.id, item)
            }
        }
        index
    }

    private val childrenByParent: Map<UUID, List<InventoryFolder>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (folders.isEmpty()) return@lazy emptyMap()
        val grouped = HashMap<UUID, ArrayList<InventoryFolder>>()
        for (folder in folders.values) {
            val parentId = folder.parentId ?: continue
            grouped.getOrPut(parentId) { ArrayList() }.add(folder)
        }
        for (list in grouped.values) {
            if (list.size > 1) {
                list.sortWith(CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR)
            }
        }
        grouped
    }

    private val trashFolderIdCached: UUID? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        folders.values.firstOrNull { it.typeDefault == 14 }?.id
    }

    private val trashSubtreeIds: Set<UUID> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val trashId = trashFolderIdCached ?: return@lazy emptySet()
        val inTrash = HashSet<UUID>()
        inTrash.add(trashId)
        val notInTrash = HashSet<UUID>()
        val path = ArrayList<UUID>()
        for (folderId in folders.keys) {
            if (folderId in inTrash || folderId in notInTrash) continue
            path.clear()
            var cur: UUID? = folderId
            var foundTrash = false
            while (cur != null) {
                if (cur in inTrash) {
                    foundTrash = true
                    break
                }
                if (cur in notInTrash || cur in path) {
                    break
                }
                path.add(cur)
                cur = folders[cur]?.parentId
            }
            if (foundTrash) {
                inTrash.addAll(path)
            } else {
                notInTrash.addAll(path)
            }
        }
        inTrash
    }

    private val loadedItemCount: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (items.isEmpty()) return@lazy 0
        var total = 0
        for (folderItems in items.values) {
            total += folderItems.size
        }
        if (total == 0) return@lazy 0
        val seen = HashSet<UUID>((total * 4) / 3 + 1)
        for (folderItems in items.values) {
            for (item in folderItems) {
                seen.add(item.id)
            }
        }
        seen.size
    }

    private val unloadedFolderCountCached: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        folders.keys.count { it !in loaded }
    }

    fun children(folder: UUID): List<InventoryFolder> = childrenByParent[folder].orEmpty()

    /** Find an item anywhere in the currently loaded folders by its [itemId]. */
    fun findItem(itemId: UUID): InventoryItem? = itemById[itemId]

    /**
     * Follow `AT_LINK` (`assetType == 24`) targets when the linked target item is loaded in
     * [items]. Returns the original [item] if it is not a link or its target is not loaded yet.
     */
    fun resolveItem(item: InventoryItem): InventoryItem {
        if (item.assetType != 24) return item
        var cur = item
        val visited = HashSet<UUID>()
        while (cur.assetType == 24 && visited.add(cur.id)) {
            val targetId = cur.assetId ?: break
            cur = findItem(targetId) ?: break
        }
        return cur
    }

    /** Return the target item UUID for an `AT_LINK` item, or `item.id` when direct/unresolved. */
    fun linkTargetId(item: InventoryItem): UUID {
        if (item.assetType != 24) return item.id
        var cur = item
        val visited = HashSet<UUID>()
        while (cur.assetType == 24 && visited.add(cur.id)) {
            val targetId = cur.assetId ?: break
            val next = findItem(targetId) ?: return targetId
            cur = next
        }
        return cur.id
    }

    /** Return the target folder UUID for an `AT_LINK_FOLDER` (`assetType == 25`) item when present in [folders]. */
    fun resolveLinkedFolderId(item: InventoryItem): UUID? {
        if (item.assetType != 25) return null
        val targetId = item.assetId ?: return null
        return targetId.takeIf { it in folders }
    }

    /**
     * Determine the effective asset type of [item], resolving `AT_LINK` targets when loaded
     * and falling back to [InventoryItem.invType] when the target folder has not been fetched.
     */
    fun effectiveAssetType(item: InventoryItem): Int = effectiveAssetTypeForResolved(resolveItem(item))

    /**
     * Determine the effective asset type from an already-resolved [InventoryItem] (the result of
     * [resolveItem]), avoiding redundant link resolution in hot filtering loops.
     */
    fun effectiveAssetTypeForResolved(resolved: InventoryItem): Int {
        if (resolved.assetType != 24) return resolved.assetType
        return when (resolved.invType) {
            0, 15 -> {
                0
            }

            1 -> {
                1
            }

            2 -> {
                2
            }

            3 -> {
                3
            }

            6, 17 -> {
                6
            }

            7 -> {
                7
            }

            10 -> {
                10
            }

            18 -> {
                val code = resolved.flags and 0xFF
                if (code in 1..16 && WearableType.fromCode(code)?.isBodyPart == true) 13 else 5
            }

            19 -> {
                20
            }

            20 -> {
                21
            }

            22 -> {
                49
            }

            25 -> {
                56
            }

            26 -> {
                57
            }

            else -> {
                resolved.assetType
            }
        }
    }

    /** Resolve the [WearableType] for [item], inspecting loaded link targets when available. */
    fun resolveWearableType(item: InventoryItem): WearableType? {
        val resolved = resolveItem(item)
        return when (resolved.assetType) {
            13 -> WearableType.fromCode(resolved.flags and 0xFF)?.takeIf { it.isBodyPart } ?: WearableType.SHAPE

            5 -> WearableType.fromCode(resolved.flags and 0xFF)?.takeIf { !it.isBodyPart } ?: WearableType.SHIRT

            24 -> if (resolved.invType == 18) {
                val code = resolved.flags and 0xFF
                if (code in 1..16) WearableType.fromCode(code) else null
            } else {
                null
            }

            else -> null
        }
    }

    /** Returns the Trash system folder (`FT_TRASH = 14`), if present in the folder skeleton. */
    fun trashFolderId(): UUID? = trashFolderIdCached

    /** Returns the Received Items / Marketplace inbox folder (`FT_INBOX = 50`), if present. */
    fun receivedItemsFolderId(): UUID? = folders.values.firstOrNull { it.typeDefault == 50 }?.id

    /** Returns the Current Outfit folder (`FT_CURRENT_OUTFIT = 46`), if present. */
    fun currentOutfitFolderId(): UUID? = folders.values.firstOrNull { it.typeDefault == 46 }?.id

    /** Deduplicated list of all currently loaded items across loaded folders. */
    fun allLoadedItems(excludeTrash: Boolean = false): List<InventoryItem> {
        val seen = HashSet<UUID>()
        val result = ArrayList<InventoryItem>()
        for (folderItems in items.values) {
            for (item in folderItems) {
                if (excludeTrash && isItemInTrash(item)) continue
                if (seen.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    /** Total number of distinct loaded items across all loaded folders. */
    fun totalLoadedItemCount(): Int = loadedItemCount

    /** True when [folderId] is the root folder or carries a protected system `typeDefault != -1` (excluding `FT_OUTFIT = 47`). */
    fun isProtectedFolder(folderId: UUID): Boolean {
        if (folderId == rootId) return true
        val folder = folders[folderId] ?: return false
        return folder.isProtectedDefault
    }

    /**
     * Cycle-safe check returning true when [folderOrAncestorId] equals [ancestorId] or lies inside
     * [ancestorId]'s subtree.
     */
    fun isInSubtree(
        folderOrAncestorId: UUID,
        ancestorId: UUID,
    ): Boolean {
        var cur: UUID? = folderOrAncestorId
        val visited = HashSet<UUID>()
        while (cur != null && visited.add(cur)) {
            if (cur == ancestorId) return true
            cur = folders[cur]?.parentId
        }
        return false
    }

    /** True when [item] resides directly in Trash or inside a subfolder under Trash. */
    fun isItemInTrash(item: InventoryItem): Boolean {
        if (trashFolderIdCached == null) return false
        return item.parentId in trashSubtreeIds
    }

    /** True when [folderId] is inside Trash (strictly below the Trash root itself). */
    fun isFolderInTrash(folderId: UUID): Boolean {
        val trash = trashFolderIdCached ?: return false
        return folderId != trash && folderId in trashSubtreeIds
    }

    /** True when [folderId] is the Current Outfit folder (`typeDefault == 46`) or lies inside its subtree. */
    fun isInCurrentOutfit(folderId: UUID): Boolean {
        var cur: UUID? = folderId
        val visited = HashSet<UUID>()
        while (cur != null && visited.add(cur)) {
            val folder = folders[cur] ?: break
            if (folder.typeDefault == 46) return true
            cur = folder.parentId
        }
        return false
    }

    /** True when [folderId] is the Current Outfit folder (`FT_CURRENT_OUTFIT = 46`) or lies inside its subtree. */
    fun isCurrentOutfitFolder(folderId: UUID): Boolean {
        val cofId = currentOutfitFolderId()
        return isInCurrentOutfit(folderId) || (cofId != null && isInSubtree(folderId, cofId))
    }

    /** True when [item] resides directly in Current Outfit or inside a subfolder under Current Outfit. */
    fun isItemInCurrentOutfit(item: InventoryItem): Boolean = isCurrentOutfitFolder(item.parentId)

    /**
     * Returns a user-facing error message when [destinationFolderId] is not a valid destination for
     * a move, copy, or link operation, or `null` when the destination is allowed.
     *
     * Rejects:
     * - Unknown folder IDs not present in [folders]
     * - Current Outfit (`typeDefault == 46`) and any of its descendants
     * - Trash (`typeDefault == 14`) and its descendants unless [allowTrash] is true
     * - [movingFolderId] itself or any of its descendants (to prevent folder cycles)
     */
    fun destinationValidationError(
        destinationFolderId: UUID,
        movingFolderId: UUID? = null,
        allowTrash: Boolean = false,
    ): String? {
        val destination = folders[destinationFolderId]
            ?: return "Destination folder not found."
        if (isInCurrentOutfit(destination.id)) {
            return "Cannot place items or folders in Current Outfit."
        }
        if (!allowTrash) {
            val trash = trashFolderId()
            if (destination.typeDefault == 14 || (trash != null && isInSubtree(destination.id, trash))) {
                return "Use Move to Trash to move items or folders into Trash."
            }
        }
        if (movingFolderId != null && isInSubtree(destination.id, movingFolderId)) {
            val movingName = folders[movingFolderId]?.name
            return if (movingName != null) {
                "Cannot move \"$movingName\" into itself or one of its subfolders."
            } else {
                "Cannot move a folder into itself or one of its subfolders."
            }
        }
        return null
    }

    /** True when [destinationFolderId] satisfies [destinationValidationError]. */
    fun isValidDestinationFolder(
        destinationFolderId: UUID,
        movingFolderId: UUID? = null,
        allowTrash: Boolean = false,
    ): Boolean = destinationValidationError(
        destinationFolderId = destinationFolderId,
        movingFolderId = movingFolderId,
        allowTrash = allowTrash,
    ) == null

    /** Collects [folderId] and all loaded/known descendant folder UUIDs recursively. */
    fun subtreeFolderIds(folderId: UUID): Set<UUID> {
        val result = LinkedHashSet<UUID>()
        val queue = ArrayDeque<UUID>()
        queue.add(folderId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!result.add(current)) continue
            for (child in childrenByParent[current].orEmpty()) {
                if (child.id !in result) {
                    queue.add(child.id)
                }
            }
        }
        return result
    }

    /**
     * Prunes redundant descendants from a bulk selection: removes any folder whose strict ancestor
     * is also selected, and removes any item whose `parentId` resides inside a selected folder
     * subtree. Preserves input order and deduplicates IDs.
     */
    fun pruneSelectedDescendants(
        folderIds: Collection<UUID>,
        itemIds: Collection<UUID>,
    ): Pair<List<UUID>, List<UUID>> {
        val uniqueFolders = folderIds.distinct()
        val uniqueItems = itemIds.distinct()
        if (uniqueFolders.isEmpty()) return uniqueFolders to uniqueItems

        val activeFolders = uniqueFolders.toHashSet()
        val prunedFolders = uniqueFolders.filter { fid ->
            var cur = folders[fid]?.parentId
            val visited = HashSet<UUID>()
            visited.add(fid)
            var coveredByAncestor = false
            while (cur != null && visited.add(cur)) {
                if (cur in activeFolders) {
                    coveredByAncestor = true
                    break
                }
                cur = folders[cur]?.parentId
            }
            if (coveredByAncestor) {
                activeFolders.remove(fid)
            }
            !coveredByAncestor
        }

        val topFolderSet = prunedFolders.toHashSet()
        val prunedItems = uniqueItems.filter { iid ->
            val item = findItem(iid) ?: return@filter true
            var cur: UUID? = item.parentId
            val visited = HashSet<UUID>()
            var coveredByFolder = false
            while (cur != null && visited.add(cur)) {
                if (cur in topFolderSet) {
                    coveredByFolder = true
                    break
                }
                cur = folders[cur]?.parentId
            }
            !coveredByFolder
        }

        return prunedFolders to prunedItems
    }

    /** Ordered ancestor folders from [rootId] down to [folderId] for clickable breadcrumb navigation. */
    fun folderBreadcrumbFolders(folderId: UUID): List<InventoryFolder> {
        val chain = ArrayList<InventoryFolder>()
        var cur: UUID? = folderId
        val visited = HashSet<UUID>()
        while (cur != null && visited.add(cur)) {
            val f = folders[cur] ?: break
            chain.add(f)
            if (cur == rootId) break
            cur = f.parentId
        }
        return chain.asReversed()
    }

    /** Human-readable `/` path for [folderId] (e.g. `My Inventory / Notecards`). */
    fun folderBreadcrumb(folderId: UUID): String {
        val segments = folderBreadcrumbFolders(folderId)
        if (segments.isEmpty()) return "—"
        return segments.joinToString(" / ") { it.name.ifBlank { "Folder" } }
    }

    /** Navigation path from immediately below [rootId] down to [folderId], suitable for UI `path` state. */
    fun navigationPathTo(folderId: UUID): List<UUID> {
        if (folderId == rootId) return emptyList()
        val chain = ArrayList<UUID>()
        var cur: UUID? = folderId
        val visited = HashSet<UUID>()
        while (cur != null && cur != rootId && visited.add(cur)) {
            val f = folders[cur] ?: break
            chain.add(f.id)
            cur = f.parentId
        }
        return chain.asReversed()
    }

    /**
     * Searches across all known folders (excluding [rootId] itself) matching [query] case-insensitively.
     * Excludes Trash and its descendants unless [includeTrash] is true.
     */
    fun searchFolders(
        query: String,
        includeTrash: Boolean = false,
    ): List<InventoryFolder> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val excludedTrash = if (includeTrash || trashFolderIdCached == null) emptySet() else trashSubtreeIds
        return folders.values
            .filter { folder ->
                folder.id != rootId &&
                    folder.id !in excludedTrash &&
                    folder.name.contains(q, ignoreCase = true)
            }.sortedWith(CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR)
    }

    /** Count of known folders in the skeleton whose contents have not yet been loaded. */
    val unloadedFolderCount: Int
        get() = unloadedFolderCountCached

    /** Filters [source] by [assetTypes] (using effective asset types for links) and sorts by [sortOrder]. */
    fun filterAndSortItems(
        source: List<InventoryItem>,
        assetTypes: Set<Int> = emptySet(),
        sortOrder: InventorySortOrder = InventorySortOrder.NAME_ASC,
    ): List<InventoryItem> {
        val filtered =
            if (assetTypes.isEmpty()) {
                source
            } else {
                source.filter { effectiveAssetType(it) in assetTypes }
            }
        return sortItems(filtered, sortOrder)
    }

    /**
     * Returns loaded non-trashed items created at or after [minCreationDateSec] (Unix epoch seconds),
     * optionally filtered by [assetTypes] and [query], and ordered by [sortOrder].
     */
    fun recentItems(
        minCreationDateSec: Int = 0,
        assetTypes: Set<Int> = emptySet(),
        query: String = "",
        sortOrder: InventorySortOrder = InventorySortOrder.NEWEST_FIRST,
    ): List<InventoryItem> {
        val q = query.trim()
        val seen = HashSet<UUID>()
        val matches = ArrayList<InventoryItem>()
        for (folderItems in items.values) {
            for (item in folderItems) {
                if (!seen.add(item.id)) continue
                if (isItemInTrash(item)) continue
                if (minCreationDateSec > 0 && item.creationDate < minCreationDateSec) continue
                if (assetTypes.isNotEmpty() && effectiveAssetType(item) !in assetTypes) continue
                if (q.isNotEmpty() &&
                    !item.name.contains(q, ignoreCase = true) &&
                    !item.description.contains(q, ignoreCase = true)
                ) {
                    continue
                }
                matches.add(item)
            }
        }
        return sortItems(matches, sortOrder)
    }

    /**
     * Searches across all loaded items in all loaded folders matching [query] by raw or resolved
     * `AT_LINK` target name or description. Excludes items inside Trash unless [includeTrash] is
     * true, and optionally filters by [assetTypes] using [effectiveAssetType] so `AT_LINK` items
     * match their target type.
     */
    fun searchItems(
        query: String,
        assetTypes: Set<Int>? = null,
        includeTrash: Boolean = false,
        sortOrder: InventorySortOrder = InventorySortOrder.NAME_ASC,
    ): List<InventoryItem> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val excludedTrash = if (includeTrash || trashFolderIdCached == null) emptySet() else trashSubtreeIds
        val seen = HashSet<UUID>()
        val matches = ArrayList<InventoryItem>()
        for (folderItems in items.values) {
            for (item in folderItems) {
                if (item.parentId in excludedTrash) continue
                if (!assetTypes.isNullOrEmpty() && effectiveAssetType(item) !in assetTypes) continue
                val resolved = resolveItem(item)
                val matchesQuery =
                    item.name.contains(q, ignoreCase = true) ||
                        item.description.contains(q, ignoreCase = true) ||
                        resolved.name.contains(q, ignoreCase = true) ||
                        resolved.description.contains(q, ignoreCase = true)
                if (matchesQuery && seen.add(item.id)) {
                    matches.add(item)
                }
            }
        }
        return sortItems(matches, sortOrder)
    }

    private fun sortItems(
        source: List<InventoryItem>,
        sortOrder: InventorySortOrder,
    ): List<InventoryItem> = when (sortOrder) {
        InventorySortOrder.NAME_ASC -> source.sortedWith(CASE_INSENSITIVE_ITEM_NAME_COMPARATOR)
        InventorySortOrder.NEWEST_FIRST -> source.sortedWith(NEWEST_FIRST_ITEM_COMPARATOR)
    }

    /**
     * Eligible destination folders when moving, copying, or linking an item or folder:
     * enforces [isValidDestinationFolder] so Trash, Current Outfit (`typeDefault == 46`), and
     * their descendants are excluded, and when moving [movingFolderId], excludes that folder and
     * its descendants to prevent cycles.
     */
    fun eligibleMoveTargets(movingFolderId: UUID? = null): List<InventoryFolder> = folders.values
        .filter { candidate ->
            isValidDestinationFolder(
                destinationFolderId = candidate.id,
                movingFolderId = movingFolderId,
                allowTrash = false,
            )
        }.sortedWith(
            compareBy<InventoryFolder> { if (it.id == rootId) 0 else 1 }
                .thenBy { folderBreadcrumb(it.id).lowercase() },
        )

    companion object {
        private val CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR: Comparator<InventoryFolder> =
            Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }

        private val CASE_INSENSITIVE_ITEM_NAME_COMPARATOR: Comparator<InventoryItem> =
            Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }

        private val NEWEST_FIRST_ITEM_COMPARATOR: Comparator<InventoryItem> =
            Comparator { a, b ->
                val byDate = b.creationDate.compareTo(a.creationDate)
                if (byDate != 0) byDate else String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name)
            }
    }
}

/** Sort order for displaying inventory items. */
enum class InventorySortOrder {
    NAME_ASC,
    NEWEST_FIRST,
}

/** Aggregated result of a bulk inventory mutation (move, trash, wear/add, detach, share). */
data class BulkInventoryResult(
    val succeeded: Int,
    val failed: Int,
    val failedIds: Set<UUID> = emptySet(),
    val errors: List<String> = emptyList(),
) {
    val total: Int get() = succeeded + failed
    val allSucceeded: Boolean get() = failed == 0 && succeeded > 0
    val hasFailures: Boolean get() = failed > 0
}

/** Official Second Life group power bitmasks (`roles_constants.h`). */
object GroupPowers {
    const val NONE: Long = 0L
    const val MEMBER_INVITE: Long = 1L shl 1
    const val MEMBER_EJECT: Long = 1L shl 2
    const val MEMBER_OPTIONS: Long = 1L shl 3
    const val ROLE_CREATE: Long = 1L shl 4
    const val ROLE_DELETE: Long = 1L shl 5
    const val ROLE_PROPERTIES: Long = 1L shl 6
    const val ROLE_ASSIGN_MEMBER_LIMITED: Long = 1L shl 7
    const val ROLE_ASSIGN_MEMBER: Long = 1L shl 8
    const val ROLE_REMOVE_MEMBER: Long = 1L shl 9
    const val ROLE_CHANGE_ACTIONS: Long = 1L shl 10
    const val GROUP_CHANGE_IDENTITY: Long = 1L shl 11

    /** Deed land and buy land for group (`GP_LAND_DEED = 0x1 << 12`). */
    const val GP_LAND_DEED: Long = 1L shl 12
    const val NOTICES_SEND: Long = 1L shl 42
    const val NOTICES_RECEIVE: Long = 1L shl 43

    /** Manage the group ban list (`GP_GROUP_BAN_ACCESS = 0x1 << 47`). */
    const val GROUP_BAN_ACCESS: Long = 1L shl 47
    const val ALL_POWERS: Long = -1L

    fun hasPower(
        mask: Long,
        power: Long,
    ): Boolean = power != 0L && (mask and power) == power
}

data class GroupInfo(
    val id: UUID,
    val name: String,
    val acceptNotices: Boolean,
    /** Group ability bitmask (`GroupPowers` U64 from `AgentGroupDataUpdate`). */
    val powers: Long = 0L,
    val contribution: Int = 0,
    val listInProfile: Boolean = true,
) {
    /** Alias for [powers] used by group management callers. */
    val groupPowers: Long get() = powers

    fun hasPower(power: Long): Boolean = GroupPowers.hasPower(powers, power)

    /** True when the resident holds the `GP_LAND_DEED` ability to buy or deed land for this group. */
    val canBuyLandForGroup: Boolean get() = (powers and GroupPowers.GP_LAND_DEED) != 0L
}

/**
 * Second Life group power bitmasks (`llgroupmgr.h`) that authorize land/parcel management
 * on group-owned parcels.
 */
object ParcelGroupPowers {
    const val LAND_CHANGE_IDENTITY = 1L shl 15
    const val LAND_SET_LANDING_POINT = 1L shl 16
    const val LAND_CHANGE_MEDIA = 1L shl 17
    const val LAND_EDIT = 1L shl 18
    const val LAND_OPTIONS = 1L shl 19
    const val LAND_ALLOW_EDIT_LAND = 1L shl 20
    const val LAND_ALLOW_FLY = 1L shl 21
    const val LAND_ALLOW_CREATE = 1L shl 22
    const val LAND_ALLOW_LANDMARK = 1L shl 23
    const val LAND_ALLOW_SET_HOME = 1L shl 25
    const val LAND_MANAGE_ALLOWED = 1L shl 26
    const val LAND_MANAGE_BANNED = 1L shl 27
    const val LAND_MANAGE_PASSES = 1L shl 28
    const val LAND_ADMIN = 1L shl 29
    const val LAND_RETURN_GROUP_SET = 1L shl 33
    const val LAND_RETURN_NON_GROUP = 1L shl 34
    const val SESSION_MODERATOR = 1L shl 37
    const val LAND_RETURN_GROUP_OWNED = 1L shl 48

    const val MANAGE_PARCEL_MASK: Long =
        LAND_CHANGE_IDENTITY or
            LAND_SET_LANDING_POINT or
            LAND_CHANGE_MEDIA or
            LAND_EDIT or
            LAND_OPTIONS or
            LAND_ALLOW_EDIT_LAND or
            LAND_ALLOW_FLY or
            LAND_ALLOW_CREATE or
            LAND_ALLOW_LANDMARK or
            LAND_ALLOW_SET_HOME or
            LAND_MANAGE_ALLOWED or
            LAND_MANAGE_BANNED or
            LAND_MANAGE_PASSES or
            LAND_ADMIN or
            LAND_RETURN_GROUP_SET or
            LAND_RETURN_NON_GROUP or
            LAND_RETURN_GROUP_OWNED
}

/**
 * Returns true when the resident identified by [selfId] is authorized to modify [parcel]
 * properties, access/ban lists, or return objects:
 * - Godlike agents
 * - Estate owners of the current region
 * - Direct parcel owners (`parcel.ownerId == selfId`)
 * - Members of the owning group who hold at least one parcel-management group power
 *
 * Public/unowned parcels (`ownerId == null` or nil UUID) and parcels owned by another
 * resident return `false` for non-god, non-estate-owner visitors.
 */
fun canManageParcel(
    parcel: ParcelInfo?,
    selfId: UUID?,
    groups: List<GroupInfo>,
    estateOwnerId: UUID? = null,
    isGodlike: Boolean = false,
): Boolean {
    if (parcel == null || parcel.localId < 0) return false
    if (isGodlike) return true
    if (selfId == null || (selfId.mostSignificantBits == 0L && selfId.leastSignificantBits == 0L)) return false
    if (estateOwnerId != null && estateOwnerId == selfId) return true
    val owner = parcel.ownerId ?: return false
    if (owner.mostSignificantBits == 0L && owner.leastSignificantBits == 0L) return false
    if (owner == selfId) return true
    val owningGroup = groups.firstOrNull { it.id == owner } ?: return false
    return (owningGroup.powers and ParcelGroupPowers.MANAGE_PARCEL_MASK) != 0L
}

data class ParcelInfo(
    val localId: Int,
    val name: String,
    val description: String,
    val areaSqm: Int,
    val ownerId: UUID?,
    val maxPrims: Int?,
    val totalPrims: Int?,
    val musicUrl: String,
    val mediaUrl: String,
    /** The parcel's media settings, or null when it has no media. */
    val media: ParcelMedia? = null,
    /** Standard SL ParcelFlags bitmask (fly, scripts, build, push, voice, access/ban lists). */
    val parcelFlags: Long = 0L,
    val groupId: UUID? = null,
    val salePrice: Int = 0,
    val passPrice: Int = 0,
    val passHours: Float = 0f,
    val landingType: Int = 0,
    /** Authorized buyer UUID when a parcel sale is restricted to a specific resident, or null when open to anyone. */
    val authBuyerId: UUID? = null,
    /** True when the parcel is currently owned by a group rather than an individual resident. */
    val ownerIsGroup: Boolean = false,
    /** Whether this parcel is deeded to a group (`ParcelProperties.IsGroupOwned` / `OwnerIsGroup`). */
    val isGroupOwned: Boolean = ownerIsGroup,
    /** Parcel landing point coordinates in region-local space (`ParcelProperties.UserLocation`). */
    val userLocation: Vec3 = Vec3.ZERO,
    /** Parcel landing point look direction (`ParcelProperties.UserLookAt`). */
    val userLookAt: Vec3 = Vec3(1f, 0f, 0f),
    /** Auto-return timer in minutes for non-group objects (`ParcelProperties.OtherCleanTime`; 0 = disabled). */
    val otherCleanTime: Int = 0,
)

/** Per-owner prim count entry returned by `ParcelObjectOwnersReply` (Low 57). */
data class ParcelObjectOwner(
    val ownerId: UUID,
    val isGroupOwned: Boolean,
    val count: Int,
    val onlineStatus: Boolean = false,
    val timestamp: Long = 0L,
    val name: String = "",
)

/** Official Second Life parcel teleport routing modes (`LLParcel::ELandingType`). */
enum class ParcelLandingType(
    val code: Int,
) {
    NONE(0),
    LANDING_POINT(1),
    DIRECT(2),
    ;

    companion object {
        fun fromCode(code: Int): ParcelLandingType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/**
 * Scoped field bitmask for `ParcelPropertiesUpdate.ParcelData.Flags` so each admin section
 * updates only its own fields without clobbering unrelated simulator parcel state.
 */
object ParcelUpdateFlags {
    const val PARCEL_FLAGS = 0x00000001L
    const val SALE_PRICE = 0x00000002L
    const val NAME = 0x00000004L
    const val DESC = 0x00000008L
    const val MUSIC_URL = 0x00000010L
    const val MEDIA_URL = 0x00000020L
    const val MEDIA_ID = 0x00000040L
    const val MEDIA_AUTO_SCALE = 0x00000080L
    const val GROUP_ID = 0x00000100L
    const val PASS_PRICE = 0x00000200L
    const val PASS_HOURS = 0x00000400L
    const val CATEGORY = 0x00000800L
    const val AUTH_BUYER_ID = 0x00001000L
    const val SNAPSHOT_ID = 0x00002000L
    const val USER_LOCATION = 0x00004000L
    const val USER_LOOK_AT = 0x00008000L
    const val LANDING_TYPE = 0x00010000L

    /** General tab fields: name, description, music stream URL, and media URL. */
    const val GENERAL: Long = NAME or DESC or MUSIC_URL or MEDIA_URL

    /** Options tab permission flags only. */
    const val OPTIONS_FLAGS: Long = PARCEL_FLAGS

    /** Landing point coordinates, look direction, and teleport routing mode. */
    const val LANDING: Long = USER_LOCATION or USER_LOOK_AT or LANDING_TYPE

    /** Combined Options tab flags and landing routing settings. */
    const val OPTIONS: Long = OPTIONS_FLAGS or LANDING

    /** All 17 defined `ParcelPropertiesUpdate` fields. */
    const val ALL: Long =
        PARCEL_FLAGS or
            SALE_PRICE or
            NAME or
            DESC or
            MUSIC_URL or
            MEDIA_URL or
            MEDIA_ID or
            MEDIA_AUTO_SCALE or
            GROUP_ID or
            PASS_PRICE or
            PASS_HOURS or
            CATEGORY or
            AUTH_BUYER_ID or
            SNAPSHOT_ID or
            USER_LOCATION or
            USER_LOOK_AT or
            LANDING_TYPE
}

/** Official Second Life ParcelFlags bits (llparcel.h). */
object ParcelFlags {
    const val ALLOW_FLY = 0x00000001L
    const val ALLOW_OTHER_SCRIPTS = 0x00000002L
    const val FOR_SALE = 0x00000008L
    const val ALLOW_LANDMARK = 0x00000010L
    const val ALLOW_TERRAFORM = 0x00000020L
    const val ALLOW_DAMAGE = 0x00000040L
    const val CREATE_OBJECTS = 0x00000080L
    const val USE_ACCESS_GROUP = 0x00000100L
    const val USE_ACCESS_LIST = 0x00000200L
    const val USE_BAN_LIST = 0x00000400L
    const val USE_PASS_LIST = 0x00000800L
    const val SHOW_DIRECTORY = 0x00002000L
    const val ALLOW_DEED_TO_GROUP = 0x00008000L
    const val RESTRICT_PUSHOBJECT = 0x00200000L
    const val ALLOW_ALL_OBJECT_ENTRY = 0x00800000L
    const val ALLOW_GROUP_OBJECT_ENTRY = 0x01000000L
    const val ALLOW_GROUP_SCRIPTS = 0x02000000L
    const val CREATE_GROUP_OBJECTS = 0x04000000L
    const val ALLOW_VOICE_CHAT = 0x08000000L
    const val USE_ESTATE_VOICE_CHAN = 0x10000000L
}

/** One entry in a parcel's Allowed Residents (flags=1) or Banned Residents (flags=2) list. */
data class ParcelAccessEntry(
    val agentId: UUID,
    val time: Int = 0,
    val flags: Long = 0L,
    val name: String = "",
)

/** Official Second Life `ModifyLand` (Low 124) terrain brush operations. */
enum class TerraformAction(
    val code: Int,
    val label: String,
) {
    FLATTEN(0, "Flatten"),
    RAISE(1, "Raise"),
    LOWER(2, "Lower"),
    SMOOTH(3, "Smooth"),
    NOISE(4, "Roughen"),
    REVERT(5, "Revert"),
}

/** A parcel's media: [url] is a stream or page, [mediaId] is the texture the media replaces on objects that use it. */
data class ParcelMedia(
    val url: String,
    val mediaId: UUID?,
    val autoScale: Boolean,
    val type: String,
    val description: String,
    val width: Int,
    val height: Int,
    val loop: Boolean,
) {
    /** True when the type or address says this is sound only (an Internet radio stream) rather than video or a page. */
    val isAudioOnly: Boolean get() =
        type.startsWith("audio/", true) ||
            url.substringBefore('?').lowercase().let { u ->
                listOf(".mp3", ".ogg", ".aac", ".m3u", ".pls").any { u.endsWith(it) }
            }
}

enum class MediaState { STOPPED, PLAYING, PAUSED }

/** What the simulator has told us about playback of the parcel media (ParcelMediaCommandMessage). */
data class MediaPlayback(
    val state: MediaState = MediaState.STOPPED,
    val timeSeconds: Float = 0f,
    val loop: Boolean = false,
)

data class AvatarProfile(
    val id: UUID,
    val about: String,
    val bornOn: String,
    val partnerId: UUID?,
    val profileUrl: String,
    val flags: Long,
    val imageId: UUID? = null,
    val flAbout: String = "",
    val flImageId: UUID? = null,
)

/** A public group entry returned on a resident's profile via `AvatarGroupsReply` (Low 173). */
data class AvatarGroupEntry(
    val groupId: UUID,
    val groupName: String,
    val groupTitle: String = "",
    val insigniaId: UUID? = null,
    val groupPowers: Long = 0L,
    val acceptNotices: Boolean = false,
)

data class AvatarPickSummary(
    val pickId: UUID,
    val name: String,
)

data class AvatarPickDetail(
    val pickId: UUID,
    val creatorId: UUID,
    val topPick: Boolean,
    val parcelId: UUID,
    val name: String,
    val description: String,
    val snapshotId: UUID,
    val userName: String,
    val originalName: String,
    val simName: String,
    val posGlobalX: Double,
    val posGlobalY: Double,
    val posGlobalZ: Double,
    val sortOrder: Int,
    val enabled: Boolean,
)

data class AvatarClassifiedSummary(
    val classifiedId: UUID,
    val name: String,
)

data class AvatarClassifiedDetail(
    val classifiedId: UUID,
    val creatorId: UUID,
    val creationDate: Long,
    val expirationDate: Long,
    val category: Int,
    val name: String,
    val description: String,
    val parcelId: UUID,
    val parentEstate: Long,
    val snapshotId: UUID,
    val simName: String,
    val posGlobalX: Double,
    val posGlobalY: Double,
    val posGlobalZ: Double,
    val parcelName: String,
    val flags: Int,
    val priceForListing: Int,
)

data class EstateCovenantInfo(
    val covenantId: UUID,
    val timestamp: Long,
    val estateName: String,
    val estateOwnerId: UUID,
)

/** Something another resident or scripted object asked of us that needs an explicit answer. */
sealed class PendingOffer {
    abstract val id: UUID
    abstract val fromName: String
    abstract val text: String
    abstract val fromAgentId: UUID?

    data class Lure(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        override val fromAgentId: UUID? = null,
    ) : PendingOffer()

    data class Friend(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        override val fromAgentId: UUID? = null,
    ) : PendingOffer()

    /**
     * An incoming inventory offer from another resident (`dialog = 4`, [isTaskOffer] = false)
     * or a scripted in-world object (`dialog = 9`, [isTaskOffer] = true).
     */
    data class InventoryOffer(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        val fromId: UUID,
        val assetType: Int = -1,
        val objectId: UUID? = null,
        val isTaskOffer: Boolean = false,
        val fromGroup: Boolean = false,
        val isOffline: Boolean = false,
    ) : PendingOffer() {
        override val fromAgentId: UUID get() = fromId
        val assetTypeLabel: String get() = assetTypeLabelFor(assetType)
    }

    /**
     * An incoming group invitation (`dialog = 3`). [membershipFee] is the enrollment fee in `L$`
     * decoded from the binary bucket (`0` when free to join).
     */
    data class GroupInvitation(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        val groupId: UUID,
        val groupName: String,
        val membershipFee: Int = 0,
        val roleId: UUID? = null,
        val useOfflineCap: Boolean = false,
    ) : PendingOffer() {
        override val fromAgentId: UUID get() = groupId
    }

    /**
     * An incoming teleport request (`IM_TELEPORT_REQUEST`, dialog = 26) where another resident
     * asks us to send them a teleport offer (`StartLure`).
     */
    data class TeleportRequest(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        val fromId: UUID,
    ) : PendingOffer() {
        override val fromAgentId: UUID get() = fromId
    }

    /**
     * An incoming ad-hoc conference chat invitation (`IM_SESSION_INVITE`, dialog = 16, or
     * non-group `ChatterBoxInvitation` EventQueue event), kept separate from formal group chat.
     */
    data class ConferenceInvitation(
        override val id: UUID,
        override val fromName: String,
        override val text: String,
        val sessionId: UUID,
        val sessionName: String,
        val fromId: UUID? = null,
        val initialParticipants: List<UUID> = emptyList(),
    ) : PendingOffer() {
        override val fromAgentId: UUID? get() = fromId
    }

    companion object {
        fun assetTypeLabelFor(assetType: Int): String = when (assetType) {
            0 -> "Texture"
            1 -> "Sound"
            2 -> "Calling Card"
            3 -> "Landmark"
            5 -> "Clothing"
            6 -> "Object"
            7 -> "Notecard"
            8 -> "Folder"
            10 -> "Script"
            13 -> "Body Part"
            20 -> "Animation"
            21 -> "Gesture"
            49 -> "Mesh"
            56 -> "Settings"
            57 -> "Material"
            else -> "Item"
        }
    }
}

/** One line in a group chat session (`IM_SESSION_SEND` / `ChatterBox`), kept separate from 1-to-1 resident IMs. */
data class GroupChatEntry(
    val id: Long,
    val groupId: UUID,
    val fromId: UUID?,
    val fromName: String,
    val text: String,
    val outgoing: Boolean = false,
    val timestampMs: Long,
    /** True when hydrated from persisted local chat logs rather than received live in this session. */
    val isHistorical: Boolean = false,
)

/** One line in an ad-hoc conference session (`IM_SESSION_SEND`), kept separate from formal group chat and 1-to-1 IMs. */
data class ConferenceChatEntry(
    val id: Long,
    val sessionId: UUID,
    val fromId: UUID?,
    val fromName: String,
    val text: String,
    val outgoing: Boolean = false,
    val timestampMs: Long,
)

/** Active ad-hoc multi-resident conference session state, kept separate from formal [GroupInfo] records. */
data class ConferenceSession(
    val sessionId: UUID,
    val title: String,
    val participantIds: Set<UUID> = emptySet(),
    val participantNames: Map<UUID, String> = emptyMap(),
    val startedAtMs: Long = 0L,
    val hostInitiated: Boolean = false,
)

enum class NoticeAttachmentState { AVAILABLE, ACCEPTED, DECLINED }

/** A received group notice (`IM_GROUP_NOTICE`, dialog = 32) with optional inventory attachment metadata. */
data class GroupNotice(
    val id: UUID,
    val groupId: UUID,
    val groupName: String,
    val senderName: String,
    val subject: String,
    val body: String,
    val timestampMs: Long,
    val hasAttachment: Boolean = false,
    val attachmentAssetType: Int? = null,
    val attachmentName: String? = null,
    val attachmentState: NoticeAttachmentState = NoticeAttachmentState.AVAILABLE,
) {
    val attachmentTypeLabel: String?
        get() = if (hasAttachment) PendingOffer.assetTypeLabelFor(attachmentAssetType ?: -1) else null
}

/**
 * A script dialog an object is showing us (llDialog), or a text box (llTextBox) when one of
 * the button labels is [TEXT_BOX_MARKER] — the behaviour follows the official viewer's
 * dialog handling, as in React-Linkpoint's interactions layer: the typed text is sent back
 * as the label of the marker button. Nothing here is invented: an instance exists only
 * because the simulator sent the ScriptDialog message.
 */
data class ScriptDialog(
    val objectId: UUID,
    val objectName: String,
    /** The object owner's name, first and last joined as the simulator sent them. */
    val ownerName: String,
    val message: String,
    /** The chat channel the script listens on; the reply is addressed to it. */
    val channel: Int,
    val imageId: UUID,
    /** Button labels in wire order, including the text-box marker when present. */
    val buttons: List<String>,
    /** The owner's agent id when the simulator sent the OwnerData block, else null. */
    val ownerId: UUID? = null,
    val receivedAt: Long = 0,
) {
    /** Index of the text-box marker button, or -1 for an ordinary button dialog. */
    val textBoxIndex: Int get() = buttons.indexOf(TEXT_BOX_MARKER)
    val isTextBox: Boolean get() = textBoxIndex >= 0

    /** Labels offered as buttons; the text-box marker is a prompt for typed text, not a choice. */
    val visibleButtons: List<String> get() =
        if (isTextBox) buttons.filterIndexed { i, _ -> i != textBoxIndex } else buttons

    companion object {
        /** The button label a script uses (llTextBox) to ask for typed text instead of a choice. */
        const val TEXT_BOX_MARKER = "!!llTextBox!!"

        /**
         * Longest reply label in UTF-8 bytes: a ScriptDialogReply label is a Variable 1
         * field, and the wire writer adds a NUL terminator inside the same 255-byte budget.
         */
        const val MAX_REPLY_BYTES = 254
    }
}

enum class TeleportPhase {
    INITIATING,
    CONTACTING,
    PREPARING,
    ARRIVING,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val wireName: String get() = name.lowercase()
}

/** How a teleport transition should be presented in the UI (Aurora-Viewer fast-teleport model). */
enum class TeleportPresentationMode {
    /** Same-region jump: zero loading overlay, instant camera/position snap without GPU teardown. */
    SILENT_LOCAL,

    /** Cross-region transfer: lightweight non-blocking top status banner instead of a blocking dialog. */
    BANNER_REMOTE,
}

/** Active teleport session state for lightweight teleport banner and visual progress indicators. */
data class TeleportSessionState(
    val active: Boolean = true,
    val destination: String,
    val regionName: String? = null,
    val phase: TeleportPhase = TeleportPhase.INITIATING,
    val stepPercent: Int = 10,
    val statusText: String = "",
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    /**
     * Monotonic id of the teleport attempt this state belongs to, stamped by
     * [ViewerSession.startTeleportSession] (session 236, all-effects audit).
     * Async failures carry the attempt id they belong to and only mark the
     * session FAILED when it still matches — a stale attempt's failure can
     * no longer clobber a newer retry's session. 0 = unstamped (legacy).
     */
    val attemptId: Long = 0,
    val presentationMode: TeleportPresentationMode = TeleportPresentationMode.BANNER_REMOTE,
    /**
     * Canonical Second Life teleport failure code (for example `"no_host"` or `"region_full"`)
     * when the failure was classified from a simulator reason token, allowing the Android UI
     * layer to display a localized explanation.
     */
    val reasonCode: String? = null,
)

/**
 * Classifies and formats Second Life simulator `TeleportFailed` reason tokens and
 * `TeleportProgress` status tokens.
 *
 * Second Life simulators send internal snake_case localization keys (such as `"no_host"`,
 * `"sending_landmark"`, and `"resolving"`) rather than localized prose. Mapping them here
 * ensures users never see raw keys like `"Teleport failed: no_host"` and lets the host
 * suppress spurious auto-bug reports for expected server-side rejections (e.g., an offline
 * landmark destination region).
 */
object TeleportMessages {
    const val CODE_NO_HOST = "no_host"
    const val CODE_LANDMARK_NOT_FOUND = "landmark_not_found"
    const val CODE_REGION_FULL = "region_full"
    const val CODE_ACCESS_DENIED = "access_denied"
    const val CODE_MATURITY_RESTRICTED = "maturity_restricted"
    const val CODE_PAYMENT_INFO_REQUIRED = "payment_info_required"
    const val CODE_IN_PROGRESS = "in_progress"
    const val CODE_CANCELLED = "cancelled"

    data class ClassifiedFailure(
        val message: String,
        val reasonCode: String? = null,
        val expectedUserError: Boolean = false,
    )

    private val expectedServerProseFragments = listOf(
        "destination region is full",
        "region is full",
        "target region is full",
        "could not find teleport destination",
        "unable to locate teleport destination",
        "destination is offline",
        "region is offline",
        "region is currently offline",
        "region is restarting",
        "teleport refused",
        "you are banned",
        "not allowed to enter",
        "access to this region",
        "access to the parcel",
        "maturity rating",
        "payment info",
        "too many teleports",
        "cannot teleport",
        "teleport cancelled",
        "teleport canceled",
    )

    fun classifyFailure(rawReason: String): ClassifiedFailure {
        val trimmed = rawReason.trim()
        if (trimmed.isEmpty()) {
            return ClassifiedFailure(
                message = "Unable to complete teleport.",
                reasonCode = null,
                expectedUserError = false,
            )
        }
        val normalized = trimmed.lowercase().replace('-', '_').replace(' ', '_')
        return when (normalized) {
            "no_host",
            "cannot_find_destination",
            "could_not_find_destination",
            "no_destination",
            "region_offline",
            "region_down",
            "teleportnohost",
            -> ClassifiedFailure(
                message = "Unable to locate teleport destination. The region may be offline or no longer exists.",
                reasonCode = CODE_NO_HOST,
                expectedUserError = true,
            )

            "could_not_find_landmark",
            "no_landmark",
            "landmark_not_found",
            -> ClassifiedFailure(
                message = "The landmark destination could not be found.",
                reasonCode = CODE_LANDMARK_NOT_FOUND,
                expectedUserError = true,
            )

            "region_full",
            "destination_full",
            -> ClassifiedFailure(
                message = "The destination region is full.",
                reasonCode = CODE_REGION_FULL,
                expectedUserError = true,
            )

            "no_access",
            "banned",
            "blocked",
            "telehub_blocked",
            "access_denied",
            -> ClassifiedFailure(
                message = "Access to the teleport destination is restricted.",
                reasonCode = CODE_ACCESS_DENIED,
                expectedUserError = true,
            )

            "maturity",
            "too_young",
            "age_restricted",
            "maturity_restricted",
            -> ClassifiedFailure(
                message = "Your account maturity settings do not allow access to this destination.",
                reasonCode = CODE_MATURITY_RESTRICTED,
                expectedUserError = true,
            )

            "payment_info_required",
            -> ClassifiedFailure(
                message = "The destination requires payment information on file.",
                reasonCode = CODE_PAYMENT_INFO_REQUIRED,
                expectedUserError = true,
            )

            "busy",
            "in_progress",
            -> ClassifiedFailure(
                message = "Another teleport is already in progress.",
                reasonCode = CODE_IN_PROGRESS,
                expectedUserError = true,
            )

            "cancelled",
            "canceled",
            -> ClassifiedFailure(
                message = "Teleport was cancelled.",
                reasonCode = CODE_CANCELLED,
                expectedUserError = true,
            )

            else -> {
                val lower = trimmed.lowercase()
                val isExpectedProse = expectedServerProseFragments.any { lower.contains(it) }
                ClassifiedFailure(
                    message = trimmed,
                    reasonCode = null,
                    expectedUserError = isExpectedProse,
                )
            }
        }
    }

    fun formatProgress(rawMessage: String): String {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return ""
        return when (trimmed.lowercase()) {
            "sending_landmark" -> "Sending landmark…"
            "sending_home" -> "Sending home…"
            "sending_dest" -> "Sending destination…"
            "resolving" -> "Resolving destination…"
            "requesting" -> "Requesting teleport…"
            "contacting" -> "Contacting destination region…"
            "arriving" -> "Arriving at destination…"
            "redirecting" -> "Redirecting teleport…"
            else -> trimmed
        }
    }
}

/** One departure/arrival snapshot in the session's Teleport Back / Forward navigation stack and recent history. */
data class TeleportHistoryEntry(
    val regionName: String,
    val regionHandle: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val timestampMs: Long,
) {
    val coordinatesLabel: String
        get() = "(${x.toInt()}, ${y.toInt()}, ${z.toInt()})"

    val displayLabel: String
        get() = "$regionName $coordinatesLabel"

    fun matchesQuery(query: String): Boolean {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return true
        val xi = x.toInt()
        val yi = y.toInt()
        val zi = z.toInt()
        val regionLower = regionName.lowercase()
        val coordsSlash = "$xi/$yi/$zi"
        val coordsComma = "$xi, $yi, $zi"
        val slurlLike = "$regionLower/$coordsSlash"
        return needle in regionLower ||
            needle in coordsComma ||
            needle in coordsSlash ||
            needle in slurlLike
    }
}

/** Deduplication and search filtering helpers for [TeleportHistoryEntry] lists. */
object TeleportHistoryFilter {
    const val DEFAULT_MAX_RECENT = 32
    private const val SAME_SPOT_DISTANCE_SQ = 4f // 2m radius

    fun isSameSpot(
        a: TeleportHistoryEntry,
        b: TeleportHistoryEntry,
    ): Boolean {
        val sameRegion =
            if (a.regionHandle != 0L && b.regionHandle != 0L) {
                a.regionHandle == b.regionHandle
            } else {
                a.regionName.equals(b.regionName, ignoreCase = true)
            }
        if (!sameRegion) return false
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return (dx * dx + dy * dy + dz * dz) <= SAME_SPOT_DISTANCE_SQ
    }

    /** Prepend [incoming] to [existing] (newest first), deduplicating nearby spots in the same region. */
    fun mergeRecent(
        incoming: List<TeleportHistoryEntry>,
        existing: List<TeleportHistoryEntry>,
        maxEntries: Int = DEFAULT_MAX_RECENT,
    ): List<TeleportHistoryEntry> {
        val ordered =
            (incoming + existing)
                .filter { it.regionName.isNotBlank() }
                .sortedByDescending { it.timestampMs }
        val result = ArrayList<TeleportHistoryEntry>(minOf(ordered.size, maxEntries))
        for (candidate in ordered) {
            if (result.any { isSameSpot(it, candidate) }) continue
            result += candidate
            if (result.size >= maxEntries) break
        }
        return result
    }

    fun filter(
        entries: List<TeleportHistoryEntry>,
        query: String,
    ): List<TeleportHistoryEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return entries
        val tokens = trimmed.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return entries.filter { entry -> tokens.all { token -> entry.matchesQuery(token) } }
    }
}

/** Session-scoped Teleport Back / Forward navigation state and recent teleport locations. */
data class TeleportHistoryState(
    val backStack: List<TeleportHistoryEntry> = emptyList(),
    val forwardStack: List<TeleportHistoryEntry> = emptyList(),
    val recentLocations: List<TeleportHistoryEntry> = emptyList(),
) {
    val canGoBack: Boolean get() = backStack.isNotEmpty()
    val canGoForward: Boolean get() = forwardStack.isNotEmpty()
}

/** Session-level Auto-Pilot / Follow-Avatar movement controller state. */
sealed class AutoPilotState {
    data object Idle : AutoPilotState()

    data class WalkingTo(
        val label: String,
        val targetX: Float,
        val targetY: Float,
        val targetZ: Float?,
        val distanceMeters: Float,
    ) : AutoPilotState()

    data class Following(
        val targetId: UUID,
        val targetName: String,
        val distanceMeters: Float,
    ) : AutoPilotState()
}

/** Simulator-supplied sit camera configuration from `AvatarSitResponse` (High 21). */
data class SitCameraConfig(
    val targetId: UUID,
    val sitPosition: Vec3 = Vec3.ZERO,
    val sitRotation: Quat = Quat.IDENTITY,
    val cameraEyeOffset: Vec3 = Vec3.ZERO,
    val cameraAtOffset: Vec3 = Vec3.ZERO,
    val forceMouselook: Boolean = false,
) {
    val hasCameraOffsets: Boolean
        get() = cameraEyeOffset != Vec3.ZERO || cameraAtOffset != Vec3.ZERO
}

/** A script runtime permission request (llRequestPermissions / ScriptQuestion Low 188). */
data class ScriptPermissionPrompt(
    val taskId: UUID,
    val itemId: UUID,
    val objectName: String,
    val objectOwner: String,
    val questions: Int,
    val receivedAt: Long = 0L,
) {
    /** True when the script requests a high-risk financial/elevated permission (`0x0002` or `0x80000`). */
    val requiresCaution: Boolean get() = (questions and CAUTION_PERMISSIONS) != 0

    /** True when the script specifically requests `PERMISSION_DEBIT` (`0x0002`) to take L$ from the account. */
    val isDebitRequest: Boolean get() = (questions and PERM_DEBIT) != 0

    /** Human-readable list of requested LSL permission flags matching `llscriptruntimeperms.h`. */
    val permissionLabels: List<String> get() {
        val out = ArrayList<String>()
        if (questions and PERM_DEBIT != 0) out += "Debit L$"
        if (questions and PERM_TAKE_CONTROLS != 0) out += "Take Controls"
        if (questions and PERM_REMAP_CONTROLS != 0) out += "Remap Controls"
        if (questions and PERM_TRIGGER_ANIMATION != 0) out += "Animate Avatar"
        if (questions and PERM_ATTACH != 0) out += "Attach to Avatar"
        if (questions and PERM_RELEASE_OWNERSHIP != 0) out += "Release Ownership"
        if (questions and PERM_CHANGE_LINKS != 0) out += "Change Links"
        if (questions and PERM_CHANGE_JOINTS != 0) out += "Change Joints"
        if (questions and PERM_CHANGE_PERMISSIONS != 0) out += "Change Permissions"
        if (questions and PERM_TRACK_CAMERA != 0) out += "Track Camera"
        if (questions and PERM_CONTROL_CAMERA != 0) out += "Control Camera"
        if (questions and PERM_TELEPORT != 0) out += "Teleport"
        if (questions and PERM_EXPERIENCE != 0) out += "Experience"
        if (questions and PERM_SILENT_ESTATE_MANAGEMENT != 0) out += "Manage Estate"
        if (questions and PERM_OVERRIDE_ANIMATIONS != 0) out += "Override Animations"
        if (questions and PERM_RETURN_OBJECTS != 0) out += "Return Objects"
        if (questions and PERM_FORCE_SIT_AVATAR != 0) out += "Force Sit Avatar"
        if (questions and PERM_CHANGE_ENV != 0) out += "Change Environment"
        if (questions and PERM_PRIVILEGED_DEBIT != 0) out += "Transfer L$ (Elevated)"
        if (out.isEmpty()) out += "Script Permission (0x${questions.toString(16)})"
        return out
    }

    companion object {
        const val PERM_DEBIT = 0x0002
        const val PERM_TAKE_CONTROLS = 0x0004
        const val PERM_REMAP_CONTROLS = 0x0008
        const val PERM_TRIGGER_ANIMATION = 0x0010
        const val PERM_ATTACH = 0x0020
        const val PERM_RELEASE_OWNERSHIP = 0x0040
        const val PERM_CHANGE_LINKS = 0x0080
        const val PERM_CHANGE_JOINTS = 0x0100
        const val PERM_CHANGE_PERMISSIONS = 0x0200
        const val PERM_TRACK_CAMERA = 0x0400
        const val PERM_CONTROL_CAMERA = 0x0800
        const val PERM_TELEPORT = 0x1000
        const val PERM_EXPERIENCE = 0x2000
        const val PERM_SILENT_ESTATE_MANAGEMENT = 0x4000
        const val PERM_OVERRIDE_ANIMATIONS = 0x8000
        const val PERM_RETURN_OBJECTS = 0x10000
        const val PERM_FORCE_SIT_AVATAR = 0x20000
        const val PERM_CHANGE_ENV = 0x40000
        const val PERM_PRIVILEGED_DEBIT = 0x80000

        /** Caution bitmask: financial debit (`0x0002`) and elevated transfer (`0x80000`). */
        const val CAUTION_PERMISSIONS = PERM_DEBIT or PERM_PRIVILEGED_DEBIT

        /** Combined bitmask of all revocable LSL runtime permissions for `RevokePermissions`. */
        const val ALL_REVOCABLE_PERMISSIONS =
            PERM_DEBIT or
                PERM_TAKE_CONTROLS or
                PERM_REMAP_CONTROLS or
                PERM_TRIGGER_ANIMATION or
                PERM_ATTACH or
                PERM_RELEASE_OWNERSHIP or
                PERM_CHANGE_LINKS or
                PERM_CHANGE_JOINTS or
                PERM_CHANGE_PERMISSIONS or
                PERM_TRACK_CAMERA or
                PERM_CONTROL_CAMERA or
                PERM_TELEPORT or
                PERM_EXPERIENCE or
                PERM_SILENT_ESTATE_MANAGEMENT or
                PERM_OVERRIDE_ANIMATIONS or
                PERM_RETURN_OBJECTS or
                PERM_FORCE_SIT_AVATAR or
                PERM_CHANGE_ENV or
                PERM_PRIVILEGED_DEBIT
    }
}

/**
 * Active script control capture state updated from simulator `ScriptControlChange` (Low 193) packets.
 *
 * [capturedMask] records all `AgentControl` bit flags currently held by scripts. [passOnMask] is the
 * subset of [capturedMask] where `PassToAgent` is true (normal avatar movement still applies alongside
 * script control events); controls in [blockedMask] have normal local locomotion suppressed.
 */
data class ScriptControlState(
    val capturedMask: Long = 0L,
    val passOnMask: Long = 0L,
) {
    /** True when one or more scripts currently hold any avatar controls. */
    val hasCapturedControls: Boolean get() = capturedMask != 0L

    /** Bitmask of captured controls whose normal avatar locomotion is suppressed (`PassToAgent = false`). */
    val blockedMask: Long get() = capturedMask and passOnMask.inv()

    /** True when all captured controls pass through to the agent (or when no controls are captured). */
    val passOn: Boolean get() = blockedMask == 0L

    /** True when any primary-fire / mouse button control (`LBUTTON` or `ML_LBUTTON`) is captured. */
    val hasButtonCapture: Boolean get() = (capturedMask and BUTTON_CAPTURE_MASK) != 0L

    /** True when any vertical movement control (`UP_POS` or `UP_NEG`) is captured. */
    val hasVerticalCapture: Boolean get() = (capturedMask and VERTICAL_CAPTURE_MASK) != 0L

    /** True when [controlBit] is captured by a script with `PassToAgent = false`. */
    fun isBlocked(controlBit: Long): Boolean = (blockedMask and controlBit) != 0L

    companion object {
        val NONE = ScriptControlState()

        /** Bitmask covering `UP_POS` and `UP_NEG` (bits 4–5). */
        const val VERTICAL_CAPTURE_MASK: Long = 0x10L or 0x20L

        /** Bitmask covering `LBUTTON_DOWN`, `LBUTTON_UP`, `ML_LBUTTON_DOWN`, and `ML_LBUTTON_UP` (bits 28–31). */
        const val BUTTON_CAPTURE_MASK: Long =
            0x10000000L or 0x20000000L or 0x40000000L or 0x80000000L
    }
}

/** Standard Second Life attachment point IDs (0 = Default/Last worn, 1..55). */
object AttachmentPoints {
    val ALL: List<Pair<Int, String>> =
        listOf(
            0 to "Default",
            1 to "Chest",
            2 to "Skull",
            3 to "Left Shoulder",
            4 to "Right Shoulder",
            5 to "Left Hand",
            6 to "Right Hand",
            7 to "Left Foot",
            8 to "Right Foot",
            9 to "Spine",
            10 to "Pelvis",
            11 to "Mouth",
            12 to "Chin",
            13 to "Left Ear",
            14 to "Right Ear",
            15 to "Left Eyeball",
            16 to "Right Eyeball",
            17 to "Nose",
            18 to "Right Upper Arm",
            19 to "Right Forearm",
            20 to "Left Upper Arm",
            21 to "Left Forearm",
            22 to "Right Hip",
            23 to "Right Upper Leg",
            24 to "Right Lower Leg",
            25 to "Left Hip",
            26 to "Left Upper Leg",
            27 to "Left Lower Leg",
            28 to "Stomach",
            29 to "Left Pec",
            30 to "Right Pec",
            31 to "HUD Center 2",
            32 to "HUD Top Right",
            33 to "HUD Top",
            34 to "HUD Top Left",
            35 to "HUD Center",
            36 to "HUD Bottom Left",
            37 to "HUD Bottom",
            38 to "HUD Bottom Right",
            39 to "Neck",
            40 to "Avatar Center",
            41 to "Left Ring Finger",
            42 to "Right Ring Finger",
            43 to "Tail Base",
            44 to "Tail Tip",
            45 to "Left Wing",
            46 to "Right Wing",
            47 to "Jaw",
            48 to "Alt Left Ear",
            49 to "Alt Right Ear",
            50 to "Alt Left Eye",
            51 to "Alt Right Eye",
            52 to "Tongue",
            53 to "Groin",
            54 to "Left Hind Foot",
            55 to "Right Hind Foot",
        )

    fun nameOf(point: Int): String = ALL.firstOrNull { it.first == point }?.second ?: "Point $point"

    fun isHud(point: Int): Boolean = point in 31..38
}

/** Category tabs for Grid Directory Search (Dir*Query / Dir*Reply). */
enum class GridSearchTab(
    val label: String,
) {
    PLACES("Places"),
    LAND_SALES("Land Sales"),
    EVENTS("Events"),
    GROUPS("Groups"),
    PEOPLE("People"),
    CLASSIFIEDS("Classifieds"),
}

data class DirPlaceResult(
    val parcelId: UUID,
    val name: String,
    val forSale: Boolean,
    val auction: Boolean,
    val dwell: Float,
)

/** One parcel-for-sale row returned by `DirLandReply` (Low 50). */
data class DirLandResult(
    val parcelId: UUID,
    val name: String,
    val auction: Boolean,
    val forSale: Boolean,
    val salePrice: Int,
    val actualArea: Int,
)

data class DirEventResult(
    val ownerId: UUID,
    val name: String,
    val eventId: Long,
    val date: String,
    val unixTime: Long,
    val eventFlags: Long,
)

data class DirGroupResult(
    val groupId: UUID,
    val groupName: String,
    val members: Int,
    val searchOrder: Float,
)

data class DirPeopleResult(
    val agentId: UUID,
    val firstName: String,
    val lastName: String,
    val online: Boolean,
) {
    val fullName: String get() = "$firstName $lastName".trim()
}

data class DirClassifiedResult(
    val classifiedId: UUID,
    val name: String,
    val creationDate: Long,
    val expirationDate: Long,
    val priceForListing: Int,
)

/** Land Sales search type (`ST_*` constants from Second Life `llqueryflags.h`). */
enum class GridSearchLandType(
    val label: String,
    val searchType: Long,
) {
    ALL("All", 0xFFFFFFFFL),
    AUCTION("Auction", 0x00000002L),
    MAINLAND("Mainland", 0x00000008L),
    ESTATE("Estate", 0x00000010L),
}

/** Sort orders for directory queries (`DFQ_*_SORT` flags from Second Life `llqueryflags.h`). */
enum class GridSearchSortOrder(
    val label: String,
    val queryFlags: Long,
) {
    DEFAULT("Default", 0L),
    PRICE_ASC("Price ↑", 0x00018000L), // DFQ_PRICE_SORT | DFQ_SORT_ASC
    PRICE_DESC("Price ↓", 0x00010000L), // DFQ_PRICE_SORT
    PER_METER_ASC("L$/m² ↑", 0x00028000L), // DFQ_PER_METER_SORT | DFQ_SORT_ASC
    AREA_DESC("Area ↓", 0x00040000L), // DFQ_AREA_SORT
    NAME_ASC("Name A-Z", 0x00088000L), // DFQ_NAME_SORT | DFQ_SORT_ASC
    DWELL_DESC("Traffic ↓", 0x00000400L), // DFQ_DWELL_SORT
}

/** Named category choice for Places, Events, or Classifieds directory queries. */
data class GridSearchCategoryOption(
    val id: Int,
    val label: String,
)

/** Official Second Life directory category tables (`llparcel.h`, `llpaneldirevents.cpp`, `llclassifiedflags.h`). */
object GridSearchCategories {
    val PLACES: List<GridSearchCategoryOption> = listOf(
        GridSearchCategoryOption(-1, "All"),
        GridSearchCategoryOption(0, "Linden Location"),
        GridSearchCategoryOption(3, "Arts & Culture"),
        GridSearchCategoryOption(4, "Business"),
        GridSearchCategoryOption(5, "Educational"),
        GridSearchCategoryOption(6, "Gaming"),
        GridSearchCategoryOption(7, "Hangout"),
        GridSearchCategoryOption(8, "Newcomer Friendly"),
        GridSearchCategoryOption(9, "Parks & Nature"),
        GridSearchCategoryOption(10, "Residential"),
        GridSearchCategoryOption(11, "Shopping"),
        GridSearchCategoryOption(13, "Stage"),
        GridSearchCategoryOption(14, "Other"),
    )

    val EVENTS: List<GridSearchCategoryOption> = listOf(
        GridSearchCategoryOption(0, "All"),
        GridSearchCategoryOption(20, "Live Music"),
        GridSearchCategoryOption(23, "Nightlife"),
        GridSearchCategoryOption(27, "Arts & Culture"),
        GridSearchCategoryOption(26, "Education"),
        GridSearchCategoryOption(24, "Games & Contests"),
        GridSearchCategoryOption(19, "Sports"),
        GridSearchCategoryOption(18, "Discussion"),
        GridSearchCategoryOption(22, "Commercial"),
        GridSearchCategoryOption(25, "Pageants"),
        GridSearchCategoryOption(28, "Charity & Support"),
        GridSearchCategoryOption(29, "Miscellaneous"),
    )

    val CLASSIFIEDS: List<GridSearchCategoryOption> = listOf(
        GridSearchCategoryOption(0, "All"),
        GridSearchCategoryOption(1, "Shopping"),
        GridSearchCategoryOption(2, "Land Rental"),
        GridSearchCategoryOption(3, "Property Rental"),
        GridSearchCategoryOption(4, "Special Attraction"),
        GridSearchCategoryOption(5, "New Products"),
        GridSearchCategoryOption(6, "Employment"),
        GridSearchCategoryOption(7, "Wanted"),
        GridSearchCategoryOption(8, "Service"),
        GridSearchCategoryOption(9, "Personal"),
    )
}

/**
 * Typed filter configuration for Grid Directory Search (`Dir*Query`), matching Second Life
 * `llqueryflags.h` and `llclassifiedflags.h` bitmasks.
 */
data class GridSearchFilter(
    val includeGeneral: Boolean = true,
    val includeModerate: Boolean = true,
    val includeAdult: Boolean = false,
    val placeCategory: Int = PLACE_CATEGORY_ANY,
    val eventCategory: Int = EVENT_CATEGORY_ALL,
    val classifiedCategory: Int = CLASSIFIED_CATEGORY_ALL,
    val landType: GridSearchLandType = GridSearchLandType.ALL,
    val maxPrice: Int? = null,
    val minArea: Int? = null,
    val sortOrder: GridSearchSortOrder = GridSearchSortOrder.DEFAULT,
    val queryStart: Int = 0,
) {
    /** Keeps General maturity enabled if all three maturity toggles are off. */
    fun normalized(): GridSearchFilter {
        val safeStart = queryStart.coerceAtLeast(0)
        val safePrice = maxPrice?.takeIf { it > 0 }
        val safeArea = minArea?.takeIf { it > 0 }
        val safeGeneral = if (!includeGeneral && !includeModerate && !includeAdult) true else includeGeneral
        return copy(
            includeGeneral = safeGeneral,
            maxPrice = safePrice,
            minArea = safeArea,
            queryStart = safeStart,
        )
    }

    /** Updates maturity toggles while preserving the non-empty maturity mask invariant. */
    fun withMaturity(
        general: Boolean = includeGeneral,
        moderate: Boolean = includeModerate,
        adult: Boolean = includeAdult,
    ): GridSearchFilter = copy(
        includeGeneral = general,
        includeModerate = moderate,
        includeAdult = adult,
    ).normalized()

    /** Standard `DFQ_INC_*` maturity bitmask for Places, Events, Groups, and Land Sales. */
    fun directoryMaturityFlags(): Long {
        val n = normalized()
        var flags = 0L
        if (n.includeGeneral) flags = flags or DFQ_INC_PG
        if (n.includeModerate) flags = flags or DFQ_INC_MATURE
        if (n.includeAdult) flags = flags or DFQ_INC_ADULT
        return flags
    }

    /** Classified maturity bitmask (`llclassifiedflags.cpp` `pack_classified_flags_request`). */
    fun classifiedMaturityFlags(): Long {
        val n = normalized()
        var flags = 0L
        if (n.includeGeneral) flags = flags or CLASSIFIED_QUERY_INC_PG
        if (n.includeModerate) flags = flags or CLASSIFIED_QUERY_INC_MATURE
        if (n.includeAdult) flags = flags or CLASSIFIED_QUERY_INC_ADULT
        return flags
    }

    fun placesQueryFlags(): Long {
        val sort = if (sortOrder == GridSearchSortOrder.DEFAULT) DFQ_DWELL_SORT else sortOrder.queryFlags
        return DFQ_PLACES or sort or directoryMaturityFlags()
    }

    fun eventsQueryFlags(): Long = DFQ_DATE_EVENTS or directoryMaturityFlags()

    fun groupsQueryFlags(): Long = DFQ_GROUPS or DFQ_DWELL_SORT or directoryMaturityFlags()

    fun landQueryFlags(): Long {
        val n = normalized()
        val sort = if (n.sortOrder == GridSearchSortOrder.DEFAULT) {
            GridSearchSortOrder.PRICE_ASC.queryFlags
        } else {
            n.sortOrder.queryFlags
        }
        var flags = sort or n.directoryMaturityFlags()
        if (n.maxPrice != null && n.maxPrice > 0) flags = flags or DFQ_LIMIT_BY_PRICE
        if (n.minArea != null && n.minArea > 0) flags = flags or DFQ_LIMIT_BY_AREA
        return flags
    }

    /** Formats `DirEventsQuery.QueryText` as `"u|<categoryId>|<query>"` (`llpaneldirevents.cpp`). */
    fun formattedEventQueryText(query: String): String = "u|$eventCategory|${query.trim()}"

    /** Counts active non-default filters for the given [tab] (shown in the collapsed filter badge). */
    fun activeFilterCount(tab: GridSearchTab): Int {
        val n = normalized()
        var count = 0
        if (tab != GridSearchTab.PEOPLE) {
            if (!n.includeGeneral) count++
            if (!n.includeModerate) count++
            if (n.includeAdult) count++
        }
        when (tab) {
            GridSearchTab.PLACES -> {
                if (n.placeCategory != PLACE_CATEGORY_ANY) count++
                if (n.sortOrder != GridSearchSortOrder.DEFAULT) count++
            }

            GridSearchTab.LAND_SALES -> {
                if (n.landType != GridSearchLandType.ALL) count++
                if (n.maxPrice != null && n.maxPrice > 0) count++
                if (n.minArea != null && n.minArea > 0) count++
                if (n.sortOrder != GridSearchSortOrder.DEFAULT) count++
            }

            GridSearchTab.EVENTS -> {
                if (n.eventCategory != EVENT_CATEGORY_ALL) count++
            }

            GridSearchTab.CLASSIFIEDS -> {
                if (n.classifiedCategory != CLASSIFIED_CATEGORY_ALL) count++
            }

            GridSearchTab.GROUPS, GridSearchTab.PEOPLE -> Unit
        }
        return count
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 100
        const val PLACE_CATEGORY_ANY: Int = -1
        const val EVENT_CATEGORY_ALL: Int = 0
        const val CLASSIFIED_CATEGORY_ALL: Int = 0

        const val DFQ_PEOPLE: Long = 0x00000001L
        const val DFQ_PLACES: Long = 0x00000004L
        const val DFQ_GROUPS: Long = 0x00000010L
        const val DFQ_DATE_EVENTS: Long = 0x00000020L
        const val DFQ_DWELL_SORT: Long = 0x00000400L
        const val DFQ_SORT_ASC: Long = 0x00008000L
        const val DFQ_PRICE_SORT: Long = 0x00010000L
        const val DFQ_PER_METER_SORT: Long = 0x00020000L
        const val DFQ_AREA_SORT: Long = 0x00040000L
        const val DFQ_NAME_SORT: Long = 0x00080000L
        const val DFQ_LIMIT_BY_PRICE: Long = 0x00100000L
        const val DFQ_LIMIT_BY_AREA: Long = 0x00200000L
        const val DFQ_INC_PG: Long = 0x01000000L
        const val DFQ_INC_MATURE: Long = 0x02000000L
        const val DFQ_INC_ADULT: Long = 0x04000000L

        const val CLASSIFIED_QUERY_INC_PG: Long = 0x00000004L
        const val CLASSIFIED_QUERY_INC_MATURE: Long = 0x00000008L
        const val CLASSIFIED_QUERY_INC_ADULT: Long = 0x00000040L
    }
}

/** Standard Second Life / OpenSim parcel directory categories (`LLParcel::ECategory`). */
enum class GridSearchPlaceCategory(
    val id: Int,
    val label: String,
) {
    ANY(-1, "Any"),
    LINDEN(1, "Linden Location"),
    ADULT(2, "Adult"),
    ARTS(3, "Arts & Culture"),
    BUSINESS(4, "Business"),
    EDUCATIONAL(5, "Educational"),
    GAMING(6, "Gaming"),
    HANGOUT(7, "Hangout"),
    NEWCOMER(8, "Newcomer Friendly"),
    PARK(9, "Parks & Nature"),
    RESIDENTIAL(10, "Residential"),
    SHOPPING(11, "Shopping"),
    STAGE(12, "Stage"),
    OTHER(13, "Other"),
    RENTAL(14, "Rental"),
    ;

    companion object {
        fun fromId(id: Int): GridSearchPlaceCategory = entries.firstOrNull { it.id == id } ?: ANY
    }
}

/** Wire-level constants and pagination helpers for Second Life / OpenSim `Dir*Query` messages. */
object GridSearchDirectory {
    /** Base dwell-sorted query flag used by Places, Events, and Groups directory queries. */
    const val DFQ_BASE: Long = 0x00000401L

    /** Base flag for `DirPeopleQuery` (`DFQ_PEOPLE`). */
    const val DFQ_PEOPLE: Long = 0x00000001L

    /** Include General (PG) maturity results in `DirPlacesQuery`, `DirEventsQuery`, and `DirGroupsQuery`. */
    const val DFQ_INC_PG: Long = 0x01000000L

    /** Include Moderate (Mature) maturity results in `DirPlacesQuery`, `DirEventsQuery`, and `DirGroupsQuery`. */
    const val DFQ_INC_MATURE: Long = 0x02000000L

    /** Include Adult maturity results in `DirPlacesQuery`, `DirEventsQuery`, and `DirGroupsQuery`. */
    const val DFQ_INC_ADULT: Long = 0x04000000L

    /** Include General (PG) maturity results in `DirClassifiedQuery`. */
    const val CLASSIFIED_QUERY_INC_PG: Long = 0x00000004L

    /** Include Moderate (Mature) maturity results in `DirClassifiedQuery`. */
    const val CLASSIFIED_QUERY_INC_MATURE: Long = 0x00000008L

    /** Include Adult maturity results in `DirClassifiedQuery`. */
    const val CLASSIFIED_QUERY_INC_ADULT: Long = 0x00000040L

    const val PLACE_CATEGORY_ANY: Int = -1
    const val CLASSIFIED_CATEGORY_ANY: Long = 0L

    const val DEFAULT_PAGE_SIZE: Int = 100
    const val CLASSIFIED_PAGE_SIZE: Int = 16

    fun pageSize(tab: GridSearchTab): Int = when (tab) {
        GridSearchTab.CLASSIFIEDS -> CLASSIFIED_PAGE_SIZE

        GridSearchTab.PLACES,
        GridSearchTab.LAND_SALES,
        GridSearchTab.EVENTS,
        GridSearchTab.GROUPS,
        GridSearchTab.PEOPLE,
        -> DEFAULT_PAGE_SIZE
    }

    /** Encodes the Second Life `QueryFlags` bitmask for [tab] and active maturity ratings. */
    fun encodeQueryFlags(
        tab: GridSearchTab,
        includeGeneral: Boolean = true,
        includeModerate: Boolean = true,
        includeAdult: Boolean = false,
    ): Long = when (tab) {
        GridSearchTab.PEOPLE -> DFQ_PEOPLE

        GridSearchTab.CLASSIFIEDS -> {
            var flags = 0L
            if (includeGeneral) flags = flags or CLASSIFIED_QUERY_INC_PG
            if (includeModerate) flags = flags or CLASSIFIED_QUERY_INC_MATURE
            if (includeAdult) flags = flags or CLASSIFIED_QUERY_INC_ADULT
            flags
        }

        GridSearchTab.PLACES,
        GridSearchTab.LAND_SALES,
        GridSearchTab.EVENTS,
        GridSearchTab.GROUPS,
        -> {
            var flags = DFQ_BASE
            if (includeGeneral) flags = flags or DFQ_INC_PG
            if (includeModerate) flags = flags or DFQ_INC_MATURE
            if (includeAdult) flags = flags or DFQ_INC_ADULT
            flags
        }
    }

    fun nextQueryStart(currentStart: Int, tab: GridSearchTab): Int = currentStart.coerceAtLeast(0) + pageSize(tab)

    fun previousQueryStart(currentStart: Int, tab: GridSearchTab): Int = (currentStart - pageSize(tab)).coerceAtLeast(0)

    fun pageNumber(queryStart: Int, tab: GridSearchTab): Int = (queryStart.coerceAtLeast(0) / pageSize(tab)) + 1
}

data class GridSearchState(
    val queryId: UUID? = null,
    val tab: GridSearchTab = GridSearchTab.PLACES,
    val query: String = "",
    val filter: GridSearchFilter = GridSearchFilter(),
    val queryStart: Int = 0,
    val hasMorePages: Boolean = false,
    val searching: Boolean = false,
    val hasSearched: Boolean = false,
    val timedOut: Boolean = false,
    val places: List<DirPlaceResult> = emptyList(),
    val landSales: List<DirLandResult> = emptyList(),
    val events: List<DirEventResult> = emptyList(),
    val groups: List<DirGroupResult> = emptyList(),
    val people: List<DirPeopleResult> = emptyList(),
    val classifieds: List<DirClassifiedResult> = emptyList(),
    val includeGeneral: Boolean = true,
    val includeModerate: Boolean = true,
    val includeAdult: Boolean = false,
    val placeCategory: Int = GridSearchDirectory.PLACE_CATEGORY_ANY,
    val classifiedCategory: Long = GridSearchDirectory.CLASSIFIED_CATEGORY_ANY,
    val regionFilter: String = "",
    val hasMore: Boolean = false,
)

/**
 * Scripted object pay-price configuration from `PayPriceReply` (Low 162, `llSetPayPrice`),
 * matching Official Viewer `llfloaterpay.cpp` / `llpayinfo.h`.
 */
data class ObjectPayPrice(
    val objectId: UUID,
    val defaultPayPrice: Int,
    val rawButtons: List<Int>,
) {
    /** True unless `DefaultPayPrice == PAY_HIDE` (-1). */
    val allowCustomAmount: Boolean get() = defaultPayPrice != PAY_HIDE

    /** Pre-filled positive custom amount when `DefaultPayPrice > 0`, else null. */
    val suggestedCustomAmount: Int? get() = defaultPayPrice.takeIf { it > 0 }

    /**
     * Resolved quick-pay preset amounts in wire order (`llfloaterpay.cpp` `processPayPriceReply`):
     * slots marked [PAY_HIDE] (-1) or non-positive are omitted; slots marked [PAY_DEFAULT] (-2)
     * resolve to [DEFAULT_BUTTONS] at the same index.
     */
    val visiblePresetButtons: List<Int>
        get() =
            rawButtons.take(MAX_PAY_BUTTONS).mapIndexedNotNull { index, raw ->
                when {
                    raw == PAY_HIDE -> null
                    raw == PAY_DEFAULT -> DEFAULT_BUTTONS.getOrNull(index)
                    raw > 0 -> raw
                    else -> null
                }
            }

    /** True when at least one preset button or custom amount entry is available. */
    val isPayable: Boolean get() = allowCustomAmount || visiblePresetButtons.isNotEmpty()

    companion object {
        const val PAY_HIDE = -1
        const val PAY_DEFAULT = -2
        const val MAX_PAY_BUTTONS = 4
        val DEFAULT_BUTTONS: List<Int> = listOf(1, 5, 10, 20)
    }
}

/** Local pre-flight validation result for an L$ transfer before enabling confirmation or sending packets. */
sealed class PaymentValidationResult {
    data class Valid(
        val amount: Int,
    ) : PaymentValidationResult()

    data object EmptyAmount : PaymentValidationResult()

    data object InvalidAmount : PaymentValidationResult()

    data object BalanceUnavailable : PaymentValidationResult()

    data class InsufficientBalance(
        val available: Int,
        val requested: Int,
    ) : PaymentValidationResult()

    data object SelfTransferNotAllowed : PaymentValidationResult()

    data object CustomAmountHidden : PaymentValidationResult()

    data object ObjectNotPayable : PaymentValidationResult()
}

object PaymentValidator {
    /** Official Viewer `MoneyTransferRequest` transaction types (`lltransactiontypes.h`). */
    const val TRANS_GIFT = 5001
    const val TRANS_PAY_OBJECT = 5008

    /** Variable 1 UTF-8 budget excluding the trailing NUL byte written by `WireWriter.str1`. */
    const val MAX_DESCRIPTION_BYTES = 254

    /** Parse a strictly positive integer L$ amount (`>= 1`), rejecting zero, negatives, decimals, and overflow. */
    fun parsePositiveAmount(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.all(Char::isDigit)) return null
        val value = trimmed.toIntOrNull() ?: return null
        return value.takeIf { it >= 1 }
    }

    /** Validate a proposed L$ payment against the current session balance and optional `PayPriceReply` rules. */
    fun validate(
        amount: Int?,
        rawInputEmpty: Boolean = amount == null,
        currentBalance: Int?,
        isResident: Boolean,
        targetId: UUID,
        selfId: UUID?,
        payPrice: ObjectPayPrice? = null,
        usingCustomInput: Boolean = false,
    ): PaymentValidationResult {
        if (isResident && selfId != null && targetId == selfId) {
            return PaymentValidationResult.SelfTransferNotAllowed
        }
        if (!isResident && payPrice != null) {
            if (!payPrice.isPayable) return PaymentValidationResult.ObjectNotPayable
            if (usingCustomInput && !payPrice.allowCustomAmount) return PaymentValidationResult.CustomAmountHidden
        }
        if (amount == null) {
            return if (rawInputEmpty) PaymentValidationResult.EmptyAmount else PaymentValidationResult.InvalidAmount
        }
        if (amount < 1) return PaymentValidationResult.InvalidAmount
        if (currentBalance == null) return PaymentValidationResult.BalanceUnavailable
        if (amount > currentBalance) return PaymentValidationResult.InsufficientBalance(currentBalance, amount)
        return PaymentValidationResult.Valid(amount)
    }

    /** Truncate a UTF-8 description cleanly on code-point/character boundaries within [maxBytes]. */
    fun sanitizeDescription(
        description: String,
        maxBytes: Int = MAX_DESCRIPTION_BYTES,
    ): String {
        val trimmed = description.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.toByteArray(Charsets.UTF_8).size <= maxBytes) return trimmed
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            val charCount = Character.charCount(cp)
            val chunk = trimmed.substring(i, i + charCount)
            val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
            if (used + chunkBytes > maxBytes) break
            sb.append(chunk)
            used += chunkBytes
            i += charCount
        }
        return sb.toString()
    }
}

enum class PaymentDirection { OUTGOING, INCOMING, SYSTEM }

enum class PaymentStatus { SENT, CONFIRMED, RECEIVED, FAILED }

/** Session-scoped record of an L$ transfer or simulator `MoneyBalanceReply` payment notice. */
data class PaymentNotice(
    val id: Long,
    val direction: PaymentDirection,
    val status: PaymentStatus,
    val targetId: UUID?,
    val targetName: String,
    val isResident: Boolean,
    val ownerName: String? = null,
    val amount: Int,
    val description: String = "",
    val simulatorMessage: String = "",
    val balanceAfter: Int? = null,
    val timestampMs: Long,
)

/** Outcome of `ViewerSession.submitConfirmedPayment`. */
sealed class PaymentSubmissionResult {
    data class Sent(
        val notice: PaymentNotice,
    ) : PaymentSubmissionResult()

    data class Rejected(
        val reason: PaymentValidationResult,
    ) : PaymentSubmissionResult()

    data object Disconnected : PaymentSubmissionResult()
}

/** Raised when a one-time simulator `uploader` capability URL has expired and a fresh quote is required. */
class UploadQuoteExpiredException(
    message: String,
) : java.io.IOException(message)

/** Standard Second Life `SimStats` (`LLStatID`) indices. */
object SimStatId {
    const val TIME_DILATION = 0
    const val SIM_FPS = 1
    const val PHYSICS_FPS = 2
    const val AGENT_UPDATES = 3
    const val FRAME_MS = 4
    const val AGENTS = 13
    const val ACTIVE_SCRIPTS = 15
    const val MIN_TELEMETRY_INTERVAL_MS = 1_000L
}

/**
 * Live simulator and circuit health snapshot combining `SimStats` UDP metrics with
 * `Circuit.lastPingRttMs` and `Circuit.packetLossRatio`.
 */
data class SimTelemetry(
    val simFps: Float? = null,
    val timeDilation: Float? = null,
    val physicsFps: Float? = null,
    val pingRttMs: Long? = null,
    val packetLossRatio: Float = 0f,
    val activeAgents: Int? = null,
    val activeScripts: Int? = null,
    val updatedAtMs: Long = 0L,
) {
    val hasLiveSample: Boolean get() = updatedAtMs > 0L

    /** C.17 freshness: live only within [LIVE_MAX_AGE_MS]; future timestamps are stale. */
    fun freshness(nowMs: Long): SimStatsFreshness = when {
        updatedAtMs <= 0L -> SimStatsFreshness.NO_SAMPLE
        nowMs < updatedAtMs -> SimStatsFreshness.STALE
        nowMs - updatedAtMs <= LIVE_MAX_AGE_MS -> SimStatsFreshness.LIVE
        else -> SimStatsFreshness.STALE
    }

    /** Age of the sample, or null when there is no sample or the timestamp is in the future. */
    fun ageMs(nowMs: Long): Long? = if (updatedAtMs > 0L && nowMs >= updatedAtMs) nowMs - updatedAtMs else null

    /** "updated Ns/Nm/Nh/Nd ago" (floored); unknown age is stated, never invented. */
    fun ageLabel(nowMs: Long): String {
        val age = ageMs(nowMs) ?: return "age unknown"
        val sec = age / 1_000L
        return when {
            sec < 60L -> "updated ${sec}s ago"
            sec < 3_600L -> "updated ${sec / 60L}m ago"
            sec < 86_400L -> "updated ${sec / 3_600L}h ago"
            else -> "updated ${sec / 86_400L}d ago"
        }
    }

    /** Last-update wall time `yyyy-MM-dd HH:mm:ss` local, or null without a sample. */
    fun lastUpdateLabel(): String? = if (updatedAtMs > 0L) {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date(updatedAtMs))
    } else {
        null
    }

    fun formatSnapshot(regionName: String? = null): String {
        val fpsText = simFps?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—"
        val dilationText = timeDilation?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "—"
        val pingText = pingRttMs?.takeIf { it >= 0L }?.let { "$it ms" } ?: "—"
        val lossText = String.format(java.util.Locale.US, "%.1f%%", (packetLossRatio * 100f).coerceIn(0f, 100f))
        val regionLabel = regionName?.takeIf { it.isNotBlank() } ?: "—"
        return "Region: $regionLabel | Sim FPS: $fpsText | Time Dilation: $dilationText | Ping RTT: $pingText | Packet Loss: $lossText"
    }

    /**
     * Snapshot with C.17 freshness suffix, so a paste cannot pass stale figures
     * off as current: live carries age+source, stale carries last-update
     * date+source+last-known, no-sample says so.
     */
    fun formatSnapshotWithFreshness(regionName: String? = null, nowMs: Long): String {
        val source = regionName?.takeIf { it.isNotBlank() }
            ?.let { "source: SimStats from $it" } ?: "source: unknown"
        val suffix = when (freshness(nowMs)) {
            SimStatsFreshness.LIVE -> "SIMSTATS·LIVE | ${ageLabel(nowMs)} | $source"

            SimStatsFreshness.STALE ->
                "SIMSTATS·STALE (last-known) | last update ${lastUpdateLabel() ?: "unknown"} | ${ageLabel(nowMs)} | $source"

            SimStatsFreshness.NO_SAMPLE -> "SIMSTATS·NO SAMPLE | $source"
        }
        return formatSnapshot(regionName) + " | " + suffix
    }

    companion object {
        /** Live window pinned by mirror cycle 578 / design C.17. */
        const val LIVE_MAX_AGE_MS: Long = 2_500L
    }
}

/** C.17 SimStats freshness states; stale never reads as live. */
enum class SimStatsFreshness { NO_SAMPLE, LIVE, STALE }

/** Quick pre-modal availability check for enabling/disabling the Buy Land entry button. */
sealed class ParcelBuyAvailability {
    data object Available : ParcelBuyAvailability()

    data object NotForSale : ParcelBuyAvailability()

    data class RestrictedToAnotherBuyer(
        val authorizedBuyerId: UUID,
    ) : ParcelBuyAvailability()
}

/** Local validation outcome before transmitting `ParcelBuy` or `ParcelBuyPass`. */
sealed class ParcelPurchaseValidationResult {
    data class Valid(
        val price: Int,
    ) : ParcelPurchaseValidationResult()

    data object NoParcelSelected : ParcelPurchaseValidationResult()

    data object NotForSale : ParcelPurchaseValidationResult()

    data object InvalidPrice : ParcelPurchaseValidationResult()

    data class RestrictedToAnotherBuyer(
        val authorizedBuyerId: UUID,
    ) : ParcelPurchaseValidationResult()

    data object BalanceUnavailable : ParcelPurchaseValidationResult()

    data class InsufficientBalance(
        val available: Int,
        val required: Int,
    ) : ParcelPurchaseValidationResult() {
        val shortfall: Int get() = (required - available).coerceAtLeast(0)
    }

    data object CovenantNotLoaded : ParcelPurchaseValidationResult()

    data object CovenantNotAccepted : ParcelPurchaseValidationResult()

    data object NoEligibleGroupSelected : ParcelPurchaseValidationResult()

    data class MissingGroupLandDeedPower(
        val groupName: String,
    ) : ParcelPurchaseValidationResult()

    data object PassNotEnabled : ParcelPurchaseValidationResult()
}

/** Outcome of `ViewerSession.buyCurrentParcel` or `ViewerSession.buyParcelPass`. */
sealed class ParcelPurchaseSubmissionResult {
    data class Sent(
        val notice: PaymentNotice,
    ) : ParcelPurchaseSubmissionResult()

    data class Rejected(
        val reason: ParcelPurchaseValidationResult,
    ) : ParcelPurchaseSubmissionResult()

    data object Disconnected : ParcelPurchaseSubmissionResult()
}

/**
 * Pure local validator for `ParcelBuy` (Low 213) and `ParcelBuyPass` (Low 206), mirroring the
 * Official Second Life Viewer (`llfloaterbuyland.cpp`) guardrails.
 */
object ParcelPurchaseValidator {
    private val ZERO_UUID = UUID(0L, 0L)

    /** True when the estate covenant UUID is non-zero and requires display + explicit acceptance. */
    fun requiresCovenantAcceptance(covenantId: UUID?): Boolean = covenantId != null && covenantId != ZERO_UUID

    /** Determine whether the Buy Land button should be enabled for [parcel] and [selfId]. */
    fun checkAvailability(
        parcel: ParcelInfo,
        selfId: UUID?,
    ): ParcelBuyAvailability {
        if ((parcel.parcelFlags and ParcelFlags.FOR_SALE) == 0L) {
            return ParcelBuyAvailability.NotForSale
        }
        val authBuyer = parcel.authBuyerId?.takeIf { it != ZERO_UUID }
        if (authBuyer != null && authBuyer != selfId) {
            return ParcelBuyAvailability.RestrictedToAnotherBuyer(authBuyer)
        }
        return ParcelBuyAvailability.Available
    }

    /** Validate a personal or group land purchase prior to transmitting `ParcelBuy`. */
    fun validatePurchase(
        parcel: ParcelInfo?,
        selfId: UUID?,
        currentBalance: Int?,
        buyForGroup: Boolean = false,
        selectedGroup: GroupInfo? = null,
        covenantId: UUID? = null,
        covenantLoaded: Boolean = false,
        covenantAccepted: Boolean = false,
    ): ParcelPurchaseValidationResult {
        if (parcel == null || parcel.localId < 0) {
            return ParcelPurchaseValidationResult.NoParcelSelected
        }
        if ((parcel.parcelFlags and ParcelFlags.FOR_SALE) == 0L) {
            return ParcelPurchaseValidationResult.NotForSale
        }
        if (parcel.salePrice < 0) {
            return ParcelPurchaseValidationResult.InvalidPrice
        }
        val authBuyer = parcel.authBuyerId?.takeIf { it != ZERO_UUID }
        if (authBuyer != null && authBuyer != selfId) {
            return ParcelPurchaseValidationResult.RestrictedToAnotherBuyer(authBuyer)
        }
        if (buyForGroup) {
            if (selectedGroup == null || selectedGroup.id == ZERO_UUID) {
                return ParcelPurchaseValidationResult.NoEligibleGroupSelected
            }
            if (!selectedGroup.canBuyLandForGroup) {
                return ParcelPurchaseValidationResult.MissingGroupLandDeedPower(selectedGroup.name)
            }
        }
        if (requiresCovenantAcceptance(covenantId)) {
            if (!covenantLoaded) return ParcelPurchaseValidationResult.CovenantNotLoaded
            if (!covenantAccepted) return ParcelPurchaseValidationResult.CovenantNotAccepted
        }
        if (parcel.salePrice > 0) {
            if (currentBalance == null) return ParcelPurchaseValidationResult.BalanceUnavailable
            if (currentBalance < parcel.salePrice) {
                return ParcelPurchaseValidationResult.InsufficientBalance(currentBalance, parcel.salePrice)
            }
        }
        return ParcelPurchaseValidationResult.Valid(parcel.salePrice)
    }

    /** Validate a timed parcel access pass purchase prior to transmitting `ParcelBuyPass`. */
    fun validatePassPurchase(
        parcel: ParcelInfo?,
        currentBalance: Int?,
    ): ParcelPurchaseValidationResult {
        if (parcel == null || parcel.localId < 0) {
            return ParcelPurchaseValidationResult.NoParcelSelected
        }
        if ((parcel.parcelFlags and ParcelFlags.USE_PASS_LIST) == 0L || parcel.passPrice <= 0) {
            return ParcelPurchaseValidationResult.PassNotEnabled
        }
        if (currentBalance == null) {
            return ParcelPurchaseValidationResult.BalanceUnavailable
        }
        if (currentBalance < parcel.passPrice) {
            return ParcelPurchaseValidationResult.InsufficientBalance(currentBalance, parcel.passPrice)
        }
        return ParcelPurchaseValidationResult.Valid(parcel.passPrice)
    }
}

/** Official Second Life mute entry types (`LLMute::EType` in `llmutelist.h`). */
enum class MuteType(
    val code: Int,
    val label: String,
) {
    BY_NAME(0, "By name"),
    AGENT(1, "Resident"),
    OBJECT(2, "Object"),
    GROUP(3, "Group"),
    EXTERNAL(4, "External"),
    ;

    companion object {
        fun fromCode(code: Int): MuteType = entries.firstOrNull { it.code == code } ?: BY_NAME
    }
}

/**
 * Official Second Life mute property bitmask (`LLMute::EFlags` in `llmutelist.h`).
 * For backwards compatibility with pre-flags viewers, `0` means *all* properties are muted;
 * setting a flag bit *allows* (does NOT mute) that specific property.
 */
object MuteFlags {
    const val DEFAULT = 0L
    const val TEXT_CHAT = 0x1L
    const val VOICE_CHAT = 0x2L
    const val PARTICLES = 0x4L
    const val OBJECT_SOUNDS = 0x8L
    const val ALL = 0xFL
}

/** One entry in the resident's grid-synchronised mute / block list. */
data class MuteEntry(
    val id: UUID,
    val name: String,
    val type: MuteType = MuteType.AGENT,
    val flags: Long = MuteFlags.DEFAULT,
) {
    /**
     * Returns true when this entry blocks [propertyFlag] (`llmutelist.cpp:L798-L804`).
     * Passing `0L` checks whether the entry is muted as a whole.
     */
    fun blocksProperty(propertyFlag: Long = 0L): Boolean = if (propertyFlag == 0L) true else (flags and propertyFlag) == 0L
}

/** Cached mute list text and its `LLCRC` (CRC-32) for `MuteListRequest` / `UseCachedMuteList`. */
data class CachedMuteList(
    val rawText: String,
    val crc: Long,
    val entries: List<MuteEntry> = MuteListCodec.parse(rawText),
)

/** Persistence hook for per-agent cached mute list files and CRCs. */
interface MuteCacheStore {
    fun load(agentId: UUID): CachedMuteList?

    fun save(
        agentId: UUID,
        rawText: String,
        crc: Long,
    )
}

/** Default in-memory [MuteCacheStore] so standalone [app.linkpoint.core.ViewerSession] instances work without Android Prefs. */
class InMemoryMuteCacheStore : MuteCacheStore {
    private val map = java.util.concurrent.ConcurrentHashMap<UUID, CachedMuteList>()

    override fun load(agentId: UUID): CachedMuteList? = map[agentId]

    override fun save(
        agentId: UUID,
        rawText: String,
        crc: Long,
    ) {
        map[agentId] = CachedMuteList(rawText, crc and 0xFFFFFFFFL)
    }
}

/**
 * Codec for Second Life pipe-delimited mute xfer files and `LLCRC` checksums
 * (`LLMuteList::loadFromFile`, `LLMuteList::saveToFile`, `LLCRC`).
 */
object MuteListCodec {
    val NULL_UUID: UUID = UUID(0L, 0L)

    /**
     * Parse a pipe-delimited mute file (`"%d %s %s|%u\n"`, or legacy `"0 <null-uuid> Name|\n"`).
     * Malformed lines are skipped rather than failing the whole list.
     */
    fun parse(text: String): List<MuteEntry> {
        if (text.isBlank()) return emptyList()
        val ordered = LinkedHashMap<String, MuteEntry>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trimEnd('\r').trimStart()
            if (line.isEmpty()) continue
            val sp1 = line.indexOfFirst { it == ' ' || it == '\t' }
            if (sp1 <= 0) continue
            val typeCode = line.substring(0, sp1).toIntOrNull() ?: continue
            val afterType = line.substring(sp1 + 1).trimStart(' ', '\t')
            val sp2 = afterType.indexOfFirst { it == ' ' || it == '\t' }
            if (sp2 <= 0) continue
            val uuid = runCatching { UUID.fromString(afterType.substring(0, sp2)) }.getOrNull() ?: continue
            val afterId = afterType.substring(sp2 + 1).trimStart(' ', '\t')
            val pipeIdx = afterId.indexOf('|')
            if (pipeIdx < 0) continue
            val name = afterId.substring(0, pipeIdx)
            val flagsToken = afterId.substring(pipeIdx + 1).trim()
            val flags = if (flagsToken.isEmpty()) 0L else (flagsToken.toLongOrNull()?.and(0xFFFFFFFFL) ?: 0L)
            if (uuid == NULL_UUID || typeCode == MuteType.BY_NAME.code) {
                if (name.isNotEmpty()) {
                    val key = "name:${name.lowercase()}"
                    ordered.remove(key)
                    ordered[key] = MuteEntry(NULL_UUID, name, MuteType.BY_NAME, 0L)
                }
            } else {
                val key = "id:$uuid"
                ordered.remove(key)
                ordered[key] = MuteEntry(uuid, name, MuteType.fromCode(typeCode), flags)
            }
        }
        return ArrayList(ordered.values)
    }

    /** Format mute entries in canonical `LLMuteList::saveToFile` pipe-delimited syntax. */
    fun format(entries: List<MuteEntry>): String {
        if (entries.isEmpty()) return ""
        val sb = StringBuilder()
        for (e in entries) {
            when {
                e.type == MuteType.EXTERNAL -> {}

                e.type == MuteType.BY_NAME || e.id == NULL_UUID -> {
                    if (e.name.isNotEmpty()) {
                        sb
                            .append(
                                MuteType.BY_NAME.code,
                            ).append(' ')
                            .append(NULL_UUID)
                            .append(' ')
                            .append(e.name)
                            .append("|\n")
                    }
                }

                else -> {
                    sb
                        .append(e.type.code)
                        .append(' ')
                        .append(e.id)
                        .append(' ')
                        .append(e.name)
                        .append('|')
                        .append(e.flags and 0xFFFFFFFFL)
                        .append('\n')
                }
            }
        }
        return sb.toString()
    }

    /** Compute `LLCRC` (standard IEEE 802.3 CRC-32, unsigned 32-bit `0..0xFFFFFFFF`). Empty input yields `0L`. */
    fun crc32(bytes: ByteArray): Long {
        if (bytes.isEmpty()) return 0L
        return java.util.zip
            .CRC32()
            .apply { update(bytes) }
            .value and 0xFFFFFFFFL
    }

    fun crc32(text: String): Long = crc32(text.toByteArray(Charsets.UTF_8))

    /** Official Viewer `LLMuteList::isLinden` check: residents with last name `"Linden"` cannot be text-muted. */
    fun isLinden(name: String): Boolean {
        val tokens =
            name
                .replace('.', ' ')
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        return tokens.size >= 2 && tokens[1].equals("linden", ignoreCase = true)
    }
}

/**
 * Simulator-reported metadata, permissions, and sale details for an in-world object
 * (`ObjectProperties` Medium 9 / `ObjectPropertiesFamily` Medium 10).
 * Nothing here is invented; fields absent in `ObjectPropertiesFamily` stay empty or null
 * until full `ObjectProperties` arrives.
 */
data class ObjectInspectInfo(
    val objectId: UUID,
    val creatorId: UUID? = null,
    val ownerId: UUID? = null,
    val groupId: UUID? = null,
    val lastOwnerId: UUID? = null,
    val baseMask: Long = 0L,
    val ownerMask: Long = 0L,
    val groupMask: Long = 0L,
    val everyoneMask: Long = 0L,
    val nextOwnerMask: Long = 0L,
    val saleType: Int = 0,
    val salePrice: Int = 0,
    val name: String = "",
    val description: String = "",
    val touchName: String = "",
    val sitName: String = "",
) {
    val isForSale: Boolean get() = saleType in 1..3 && salePrice >= 0
    val saleTypeLabel: String get() =
        when (saleType) {
            1 -> "Original"
            2 -> "Copy"
            3 -> "Contents"
            else -> "Not for sale"
        }
}

typealias ObjectPropertiesInfo = ObjectInspectInfo

/** Detailed group metadata returned by `GroupProfileReply` (Low 352). */
data class GroupProfile(
    val groupId: UUID,
    val name: String,
    val charter: String,
    val memberTitle: String,
    val founderId: UUID,
    val insigniaId: UUID,
    val membershipFee: Int,
    val openEnrollment: Boolean,
    val memberCount: Int,
    val roleCount: Int,
    val showInList: Boolean = true,
    val powersMask: Long = 0L,
    val ownerRole: UUID = UUID(0L, 0L),
    val allowPublish: Boolean = true,
    val maturePublish: Boolean = false,
)

/** Role title available to the current resident in a group (`GroupTitlesReply`, Low 376). */
data class GroupTitle(
    val roleId: UUID,
    val title: String,
    val selected: Boolean,
)

/** Role metadata returned by `GroupRoleDataReply` (Low 372). */
data class GroupRoleData(
    val roleId: UUID,
    val name: String,
    val title: String,
    val description: String,
    val powers: Long,
    val memberCount: Int,
)

/** Member entry returned by `GroupMembersReply` (Low 367). */
data class GroupMember(
    val agentId: UUID,
    val contribution: Int,
    val onlineStatus: String,
    val agentPowers: Long,
    val title: String,
    val isOwner: Boolean,
)

/** Incremental roster assembly state for a group (`GroupMembersRequest` -> `GroupMembersReply`). */
data class GroupMembersState(
    val groupId: UUID,
    val totalCount: Int = 0,
    val members: List<GroupMember> = emptyList(),
    val loading: Boolean = false,
    val complete: Boolean = false,
)

/** Banned resident entry returned by the `GroupBanList` capability. */
data class GroupBanEntry(
    val agentId: UUID,
    val banDateIso: String = "",
)

/** Per-group ban list state fetched from the `GroupBanList` capability. */
data class GroupBanListState(
    val groupId: UUID,
    val entries: List<GroupBanEntry> = emptyList(),
    val loading: Boolean = false,
    val capAvailable: Boolean = true,
    val error: String? = null,
)

/** Role-to-member association returned by `GroupRoleMembersReply` (Low 374). */
data class GroupRoleMemberPair(
    val roleId: UUID,
    val memberId: UUID,
)

/** Single role assignment mutation sent in `GroupRoleChanges` (Low 342). */
data class GroupRoleChange(
    val roleId: UUID,
    val memberId: UUID,
    /** `true` adds the member to [roleId] (`0`), `false` removes them (`1`). */
    val add: Boolean,
)

/** Action code for `GroupRoleUpdate` (Low 378). */
enum class GroupRoleUpdateType(val code: Int) {
    NO_CHANGE(0),
    UPDATE_POWERS(1),
    UPDATE_PROPERTIES(2),
    UPDATE_ALL(3),
    CREATE(4),
    DELETE(5),
}

/** Single role mutation entry sent in `GroupRoleUpdate` (Low 378). */
data class GroupRoleUpdateAction(
    val roleId: UUID,
    val name: String,
    val description: String,
    val title: String,
    val powers: Long,
    val updateType: GroupRoleUpdateType,
)

/** Mutable group profile properties sent in `UpdateGroupInfo` (Low 341). */
data class GroupInfoUpdate(
    val groupId: UUID,
    val charter: String,
    val showInList: Boolean,
    val insigniaId: UUID = UUID(0L, 0L),
    val membershipFee: Int = 0,
    val openEnrollment: Boolean = false,
    val allowPublish: Boolean = true,
    val maturePublish: Boolean = false,
)

/** Result of `CreateGroupRequest` -> `CreateGroupReply` (Low 339 / 340). */
data class CreateGroupResult(
    val groupId: UUID,
    val success: Boolean,
    val message: String,
)

/** Detailed parcel metadata returned by `ParcelInfoReply` (Low 55) for directory search results. */
data class ParcelDirectoryInfo(
    val parcelId: UUID,
    val ownerId: UUID,
    val name: String,
    val description: String,
    val actualArea: Int,
    val billableArea: Int,
    val flags: Int,
    val globalX: Float,
    val globalY: Float,
    val globalZ: Float,
    val simName: String,
    val snapshotId: UUID,
    val dwell: Float,
    val salePrice: Int,
    val auctionId: Int,
) {
    val gridX: Int get() = (globalX / 256f).toInt().coerceAtLeast(0)
    val gridY: Int get() = (globalY / 256f).toInt().coerceAtLeast(0)
    val localX: Float get() = (((globalX % 256f) + 256f) % 256f).coerceIn(1f, 254f)
    val localY: Float get() = (((globalY % 256f) + 256f) % 256f).coerceIn(1f, 254f)
    val localZ: Float get() = globalZ.coerceIn(0f, 4096f)
    val regionHandle: Long
        get() =
            if (globalX > 0f || globalY > 0f) {
                ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)
            } else {
                0L
            }
    val maturityLabel: String
        get() =
            when {
                (flags and 0x02) != 0 -> "Adult"
                (flags and 0x01) != 0 -> "Moderate"
                else -> "General"
            }
}

/** Detailed event metadata returned by `EventInfoReply` (Low 180) for directory search results. */
data class EventDirectoryInfo(
    val eventId: Long,
    val creator: String,
    val name: String,
    val category: String,
    val description: String,
    val date: String,
    val dateUtc: Long,
    val durationMinutes: Long,
    val cover: Long,
    val amount: Long,
    val simName: String,
    val globalX: Double,
    val globalY: Double,
    val globalZ: Double,
    val eventFlags: Long,
) {
    val gridX: Int get() = (globalX / 256.0).toInt().coerceAtLeast(0)
    val gridY: Int get() = (globalY / 256.0).toInt().coerceAtLeast(0)
    val localX: Float get() = ((((globalX % 256.0) + 256.0) % 256.0).toFloat()).coerceIn(1f, 254f)
    val localY: Float get() = ((((globalY % 256.0) + 256.0) % 256.0).toFloat()).coerceIn(1f, 254f)
    val localZ: Float get() = globalZ.toFloat().coerceIn(0f, 4096f)
    val regionHandle: Long
        get() =
            if (globalX > 0.0 || globalY > 0.0) {
                ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)
            } else {
                0L
            }
    val maturityLabel: String
        get() =
            when {
                (eventFlags and 0x02L) != 0L -> "Adult"
                (eventFlags and 0x01L) != 0L -> "Moderate"
                else -> "General"
            }
}

/** One summary row returned by `GroupNoticesListReply` (Low 59). */
data class GroupNoticeSummary(
    val groupId: UUID,
    val noticeId: UUID,
    val timestamp: Long,
    val fromName: String,
    val subject: String,
    val hasAttachment: Boolean,
    val assetType: Int,
)

/** Full notice body received via `ImprovedInstantMessage` dialog 37/38 after `GroupNoticeRequest`. */
data class GroupNoticeMessage(
    val groupId: UUID,
    val subject: String,
    val message: String,
    val fromName: String,
    val receivedAt: Long,
)

/** Standard SL prim presets for the Build Studio rezzer and shape converter. */
enum class PrimPreset(
    val label: String,
    val pathCurve: Int,
    val profileCurve: Int,
    val pathScaleX: Int = 100,
    val pathScaleY: Int = 100,
) {
    BOX("Box", pathCurve = 16, profileCurve = 1),
    CYLINDER("Cylinder", pathCurve = 16, profileCurve = 0),
    PRISM("Prism", pathCurve = 16, profileCurve = 2),
    SPHERE("Sphere", pathCurve = 32, profileCurve = 5),
    TORUS("Torus", pathCurve = 32, profileCurve = 0, pathScaleX = 100, pathScaleY = 175),
    TUBE("Tube", pathCurve = 32, profileCurve = 1, pathScaleX = 100, pathScaleY = 175),
    RING("Ring", pathCurve = 32, profileCurve = 2, pathScaleX = 100, pathScaleY = 175),
}

/** One item inside an in-world object's contents (Task Inventory). */
data class TaskInventoryItem(
    val itemId: UUID,
    val parentId: UUID,
    val assetId: UUID?,
    val name: String,
    val description: String,
    val assetType: Int,
    val invType: Int,
    val flags: Long = 0L,
    val ownerMask: Long = 0L,
    val nextOwnerMask: Long = 0L,
) {
    val isScript: Boolean get() = assetType == 10
    val isNotecard: Boolean get() = assetType == 7
    val typeLabel: String get() =
        when (assetType) {
            0 -> "Texture"
            1 -> "Sound"
            3 -> "Landmark"
            5 -> "Clothing"
            6 -> "Object"
            7 -> "Notecard"
            10 -> "LSL Script"
            13 -> "Body Part"
            20 -> "Animation"
            21 -> "Gesture"
            49 -> "Mesh"
            56 -> "Settings"
            else -> "Asset ($assetType)"
        }
}

/** Runtime status of an LSL script inside an object (`ScriptRunningReply`). */
data class ScriptRunStatus(
    val objectId: UUID,
    val itemId: UUID,
    val running: Boolean,
    val mono: Boolean,
)

/** Outcome of compiling/saving an LSL script via `UpdateScriptTask` capability. */
data class ScriptCompileResult(
    val success: Boolean,
    val compiled: Boolean,
    val running: Boolean,
    val errors: List<String> = emptyList(),
    val newAssetId: UUID? = null,
)

/** Load lifecycle for an in-world object's task inventory Xfer. */
sealed class TaskInventoryLoadState {
    data object Loading : TaskInventoryLoadState()

    data class Loaded(
        val items: List<TaskInventoryItem>,
    ) : TaskInventoryLoadState()

    data class Failed(
        val reason: String,
    ) : TaskInventoryLoadState()
}

/**
 * Parser for Second Life's ASCII `taskinventory` Xfer file (`inv_item\t0 { ... }` blocks)
 * produced by `ReplyTaskInventory`.
 */
object TaskInventoryParser {
    private val assetTypeMap =
        mapOf(
            "texture" to 0,
            "sound" to 1,
            "callcard" to 2,
            "landmark" to 3,
            "clothing" to 5,
            "object" to 6,
            "notecard" to 7,
            "lsltext" to 10,
            "lslbyte" to 11,
            "bodypart" to 13,
            "animation" to 20,
            "gesture" to 21,
            "mesh" to 49,
            "settings" to 56,
            "material" to 57,
        )

    private val invTypeMap =
        mapOf(
            "texture" to 0,
            "sound" to 1,
            "callcard" to 2,
            "landmark" to 3,
            "clothing" to 18,
            "wearable" to 18,
            "bodypart" to 18,
            "object" to 6,
            "notecard" to 7,
            "category" to 8,
            "root" to 9,
            "lsl" to 10,
            "script" to 10,
            "snapshot" to 15,
            "attach" to 17,
            "attachment" to 17,
            "animation" to 19,
            "gesture" to 20,
            "mesh" to 22,
            "settings" to 25,
            "material" to 26,
        )

    fun parse(rawText: String): List<TaskInventoryItem> {
        if (rawText.isBlank()) return emptyList()
        val items = ArrayList<TaskInventoryItem>()
        var inItem = false
        var braceDepth = 0
        var itemId: UUID? = null
        var parentId = UUID(0, 0)
        var assetId: UUID? = null
        var name = ""
        var desc = ""
        var assetType = -1
        var invType = -1
        var flags = 0L
        var ownerMask = 0L
        var nextMask = 0L

        fun flush() {
            val id = itemId ?: return
            items += TaskInventoryItem(
                itemId = id,
                parentId = parentId,
                assetId = assetId?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L },
                name = name.ifBlank { "Unnamed Item" },
                description = desc,
                assetType = assetType,
                invType = invType,
                flags = flags,
                ownerMask = ownerMask,
                nextOwnerMask = nextMask,
            )
            itemId = null
            parentId = UUID(0, 0)
            assetId = null
            name = ""
            desc = ""
            assetType = -1
            invType = -1
            flags = 0L
            ownerMask = 0L
            nextMask = 0L
        }

        for (raw in rawText.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("inv_item") -> {
                    if (inItem) flush()
                    inItem = true
                    braceDepth = if (line.endsWith("{")) 1 else 0
                }

                inItem && line == "{" -> {
                    braceDepth++
                }

                inItem && line == "}" -> {
                    braceDepth--
                    if (braceDepth <= 0) {
                        flush()
                        inItem = false
                        braceDepth = 0
                    }
                }

                inItem && line.endsWith("{") -> {
                    braceDepth++
                }

                inItem -> {
                    val sep = line.indexOfFirst { it == ' ' || it == '\t' }
                    if (sep <= 0) continue
                    val key = line.substring(0, sep).trim()
                    val value = line.substring(sep + 1).trim()
                    when (key) {
                        "item_id" -> itemId = runCatching { UUID.fromString(value) }.getOrNull()
                        "parent_id" -> parentId = runCatching { UUID.fromString(value) }.getOrDefault(UUID(0, 0))
                        "asset_id" -> assetId = runCatching { UUID.fromString(value) }.getOrNull()
                        "name" -> name = value.removeSuffix("|")
                        "desc" -> desc = value.removeSuffix("|")
                        "type" -> assetType = value.toIntOrNull() ?: (assetTypeMap[value.lowercase()] ?: -1)
                        "inv_type" -> invType = value.toIntOrNull() ?: (invTypeMap[value.lowercase()] ?: -1)
                        "flags" -> flags = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "owner_mask" -> ownerMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "next_owner_mask", "next_mask" -> nextMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                    }
                }
            }
        }
        if (inItem) flush()
        return items.sortedWith(compareByDescending<TaskInventoryItem> { it.isScript }.thenBy { it.name.lowercase() })
    }
}
