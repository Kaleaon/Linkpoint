package app.linkpoint.core.model

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.floor

/**
 * Second Life / OpenSimulator account maturity preference (`agent_access` / `agent_access_max`
 * and `access_prefs.max` wire codes: `PG`, `M`, `A`).
 */
enum class MaturityRating(
    val code: String,
    val label: String,
    val level: Int,
) {
    GENERAL("PG", "General", 0),
    MODERATE("M", "Moderate", 1),
    ADULT("A", "Adult", 2),
    ;

    fun allows(other: MaturityRating): Boolean = level >= other.level

    companion object {
        fun fromWire(raw: String?): MaturityRating? {
            val normalized = raw?.trim()?.uppercase().orEmpty()
            return when (normalized) {
                "PG", "G", "GENERAL" -> GENERAL
                "M", "MATURE", "MODERATE" -> MODERATE
                "A", "ADULT" -> ADULT
                else -> null
            }
        }
    }
}

/** Server-synced account maturity state initialized from login and updated via capabilities. */
data class AccountMaturityState(
    val current: MaturityRating? = null,
    val maxAllowed: MaturityRating? = null,
    val serverBacked: Boolean = false,
    val canUpdate: Boolean = false,
    val updating: Boolean = false,
    val lastError: String? = null,
    val lastConfirmedAtMs: Long = 0L,
) {
    val canRaise: Boolean
        get() = canUpdate && current != null && maxAllowed != null && maxAllowed.level > current.level
}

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
    /** True when hydrated from persisted local chat logs or server history rather than received live in this session. */
    val isHistorical: Boolean = false,
    /** Server-assigned UUIDv1 message identifier when known (e.g. Second Life 26.5 direct message history). */
    val serverMessageId: String? = null,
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

/** Standard Second Life region and estate flag bitmasks (`llregionflags.h`). */
object RegionFlags {
    const val ALLOW_DAMAGE: Long = 1L shl 0
    const val ALLOW_LANDMARK: Long = 1L shl 1
    const val ALLOW_SET_HOME: Long = 1L shl 2
    const val RESET_HOME_ON_TELEPORT: Long = 1L shl 3
    const val SUN_FIXED: Long = 1L shl 4
    const val ALLOW_ACCESS_OVERRIDE: Long = 1L shl 5
    const val BLOCK_TERRAFORM: Long = 1L shl 6
    const val BLOCK_LAND_RESELL: Long = 1L shl 7
    const val SANDBOX: Long = 1L shl 8
    const val DISABLE_COLLISIONS: Long = 1L shl 12
    const val DISABLE_SCRIPTS: Long = 1L shl 13
    const val DISABLE_PHYSICS: Long = 1L shl 14
    const val EXTERNALLY_VISIBLE: Long = 1L shl 15
    const val MAINLAND_VISIBLE: Long = 1L shl 16
    const val PUBLIC_ALLOWED: Long = 1L shl 17
    const val BLOCK_DWELL: Long = 1L shl 18
    const val NO_FLY: Long = 1L shl 19
    const val ALLOW_DIRECT_TELEPORT: Long = 1L shl 20
    const val ESTATE_SKIP_SCRIPTS: Long = 1L shl 21
    const val RESTRICT_PUSHOBJECT: Long = 1L shl 22
    const val DENY_ANONYMOUS: Long = 1L shl 23
    const val ALLOW_PARCEL_CHANGES: Long = 1L shl 26
    const val BLOCK_FLYOVER: Long = 1L shl 27
    const val ALLOW_VOICE: Long = 1L shl 28
    const val BLOCK_PARCEL_SEARCH: Long = 1L shl 29
    const val DENY_AGEUNVERIFIED: Long = 1L shl 30
    const val ALLOW_ENVIRONMENT_OVERRIDE: Long = 1L shl 31
}

/** Bitmask flags for outgoing `EstateOwnerMessage("estateaccessdelta", ...)` commands (`llregionflags.h`). */
object EstateAccessDeltaFlags {
    const val APPLY_TO_ALL_ESTATES: Int = 1
    const val APPLY_TO_MANAGED_ESTATES: Int = 2
    const val ALLOWED_AGENT_ADD: Int = 4
    const val ALLOWED_AGENT_REMOVE: Int = 8
    const val ALLOWED_GROUP_ADD: Int = 16
    const val ALLOWED_GROUP_REMOVE: Int = 32
    const val BANNED_AGENT_ADD: Int = 64
    const val BANNED_AGENT_REMOVE: Int = 128
    const val MANAGER_ADD: Int = 256
    const val MANAGER_REMOVE: Int = 512
    const val NO_REPLY: Int = 1024
}

/** Bitmask flags carried in incoming `EstateOwnerMessage("setaccess", ...)` replies. */
object EstateAccessListFlags {
    const val ALLOWED_AGENTS: Int = 1
    const val ALLOWED_GROUPS: Int = 2
    const val BANNED_AGENTS: Int = 4
    const val MANAGERS: Int = 8
}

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
    /** 32-bit region flags from `RegionHandshake` or `RegionInfo`. */
    val regionFlags: Long = 0L,
    /** 64-bit extended region flags from `RegionHandshake.RegionInfo4` or `RegionInfo.RegionInfo3`. */
    val regionFlagsExtended: Long = 0L,
    /** Estate ID from `RegionInfo` (Low 142). */
    val estateId: Long = 0L,
    /** Maximum concurrent agents allowed in the region (`MaxAgents` / `MaxAgents32`). */
    val maxAgents: Int = 0,
    /** Region prim/object bonus multiplier (`ObjectBonusFactor`). */
    val objectBonusFactor: Float = 1f,
    /** Parent estate ID from `RegionInfo` (Low 142). */
    val parentEstateId: Long = 0L,
    /** Simulator billable factor from `RegionInfo`. */
    val billableFactor: Float = 1f,
    /** Terrain raise/lower limits in metres from `RegionInfo`. */
    val terrainRaiseLimit: Float = 4f,
    val terrainLowerLimit: Float = -4f,
    /** Price per square metre from `RegionInfo`. */
    val pricePerMeter: Int = 0,
    /** Whether the region uses estate sun settings. */
    val useEstateSun: Boolean = true,
    /** Fixed sun hour when `useEstateSun` is false. */
    val sunHour: Float = 0f,
    /** Simulator product SKU and human-readable product name from `RegionInfo2`. */
    val productSku: String = "",
    val productName: String = "",
    /** Hard simulator limits from `RegionInfo2`. */
    val hardMaxAgents: Int = 0,
    val hardMaxObjects: Int = 0,
) {
    /** Region grid coordinates (region index, not metres) from the region handle. */
    val gridX: Int get() = ((handle ushr 32) / 256).toInt()
    val gridY: Int get() = ((handle and 0xFFFFFFFFL) / 256).toInt()

    /** Effective region flags combining 64-bit extended flags with 32-bit base flags. */
    val effectiveRegionFlags: Long
        get() = if (regionFlagsExtended != 0L) regionFlagsExtended else regionFlags

    val blockTerraform: Boolean get() = (effectiveRegionFlags and RegionFlags.BLOCK_TERRAFORM) != 0L
    val blockFly: Boolean get() = (effectiveRegionFlags and RegionFlags.NO_FLY) != 0L
    val allowDamage: Boolean get() = (effectiveRegionFlags and RegionFlags.ALLOW_DAMAGE) != 0L
    val restrictPushObject: Boolean get() = (effectiveRegionFlags and RegionFlags.RESTRICT_PUSHOBJECT) != 0L
    val allowLandResell: Boolean get() = (effectiveRegionFlags and RegionFlags.BLOCK_LAND_RESELL) == 0L
    val allowParcelChanges: Boolean get() = (effectiveRegionFlags and RegionFlags.ALLOW_PARCEL_CHANGES) != 0L
    val blockFlyOver: Boolean get() = (effectiveRegionFlags and RegionFlags.BLOCK_FLYOVER) != 0L
    val disableScripts: Boolean get() = (effectiveRegionFlags and RegionFlags.DISABLE_SCRIPTS) != 0L
    val disableCollisions: Boolean get() = (effectiveRegionFlags and RegionFlags.DISABLE_COLLISIONS) != 0L
    val disablePhysics: Boolean get() = (effectiveRegionFlags and RegionFlags.DISABLE_PHYSICS) != 0L
}

/** Reactive estate access lists populated from incoming `EstateOwnerMessage` replies. */
data class EstateAccessState(
    val estateId: Long = 0L,
    val allowedAgents: List<UUID> = emptyList(),
    val allowedGroups: List<UUID> = emptyList(),
    val bannedAgents: List<UUID> = emptyList(),
    val managers: List<UUID> = emptyList(),
    val loaded: Boolean = false,
)

/** Reactive estate-level settings populated from incoming `estateupdateinfo` replies. */
data class EstateSettingsState(
    val estateId: Long = 0L,
    val parentEstateId: Long = 0L,
    val estateName: String = "",
    val estateOwnerId: UUID? = null,
    val estateFlags: Long = 0L,
    val sunHour: Float = 0f,
    val covenantId: UUID? = null,
    val covenantTimestamp: Long = 0L,
    val abuseEmail: String = "",
    val loaded: Boolean = false,
) {
    val publicAccess: Boolean get() = (estateFlags and RegionFlags.EXTERNALLY_VISIBLE) != 0L
    val allowDirectTeleport: Boolean get() = (estateFlags and RegionFlags.ALLOW_DIRECT_TELEPORT) != 0L
    val denyAnonymous: Boolean get() = (estateFlags and RegionFlags.DENY_ANONYMOUS) != 0L
    val denyAgeUnverified: Boolean get() = (estateFlags and RegionFlags.DENY_AGEUNVERIFIED) != 0L
    val allowVoiceChat: Boolean get() = (estateFlags and RegionFlags.ALLOW_VOICE) != 0L
    val blockFlyOver: Boolean get() = (estateFlags and RegionFlags.BLOCK_FLYOVER) != 0L
    val sunFixed: Boolean get() = (estateFlags and RegionFlags.SUN_FIXED) != 0L
    val allowAccessOverride: Boolean get() = (estateFlags and RegionFlags.ALLOW_ACCESS_OVERRIDE) != 0L
}

/** Typed decoded payload for incoming `EstateOwnerMessage` (Low 260) replies. */
sealed class EstateOwnerReply {
    data class EstateUpdateInfo(
        val estateName: String,
        val estateOwnerId: UUID?,
        val estateId: Long,
        val estateFlags: Long,
        val sunHour: Float = 0f,
        val parentEstateId: Long = 0L,
        val covenantId: UUID? = null,
        val covenantTimestamp: Long = 0L,
        val abuseEmail: String = "",
    ) : EstateOwnerReply()

    data class SetAccess(
        val estateId: Long,
        val flags: Int,
        val allowedAgents: List<UUID>? = null,
        val allowedGroups: List<UUID>? = null,
        val bannedAgents: List<UUID>? = null,
        val managers: List<UUID>? = null,
    ) : EstateOwnerReply()

    data class SetManagers(
        val estateId: Long?,
        val managers: List<UUID>,
    ) : EstateOwnerReply()

    data class SetAllowedGroups(
        val estateId: Long?,
        val allowedGroups: List<UUID>,
    ) : EstateOwnerReply()

    data class SetBanned(
        val estateId: Long?,
        val bannedAgents: List<UUID>,
    ) : EstateOwnerReply()

    data class Unknown(
        val method: String,
        val params: List<String>,
    ) : EstateOwnerReply()
}

/** Terrain texturing parameters from the region handshake. */
class TerrainInfo(
    val detailTextureIds: List<UUID>,
    val startHeights: FloatArray,
    val heightRanges: FloatArray,
    /** Optional four glTF 2.0 PBR terrain material UUIDs (null where a layer uses legacy diffuse). */
    val materialIds: List<UUID?> = List(4) { null },
    /** Optional per-layer UV transforms for PBR terrain layers (identity when absent). */
    val materialTransforms: List<TextureTransform> = List(4) { TextureTransform() },
) {
    /** True when at least one terrain layer specifies a non-null PBR material UUID. */
    val hasPbrMaterials: Boolean
        get() = materialIds.any { it != null && (it.mostSignificantBits != 0L || it.leastSignificantBits != 0L) }
}

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, LOGGING_OUT }

/**
 * Pure-JVM typed reason for [ViewerNotice.Disconnected], mapped exhaustively to localized Android
 * string resources in `:app` while [ViewerNotice.Disconnected.debugMessage] retains raw English.
 */
sealed interface DisconnectReason {
    data object SimulatorUnresponsive : DisconnectReason
    data object EventQueueExpired : DisconnectReason
    data object CapabilitiesExpired : DisconnectReason
    data class CapabilitiesUnreachable(val detail: String? = null) : DisconnectReason
    data object EventQueueUnresponsive : DisconnectReason
    data class KickedByGrid(val gridMessage: String) : DisconnectReason
    data class Other(val detail: String) : DisconnectReason

    companion object {
        fun fromLegacyReason(reason: String, kicked: Boolean = false): DisconnectReason {
            if (kicked) return KickedByGrid(reason)
            val trimmed = reason.trim()
            return when {
                trimmed.isEmpty() || trimmed.equals("The simulator stopped responding", ignoreCase = true) ->
                    SimulatorUnresponsive

                trimmed.equals("The region's event queue expired (HTTP 404)", ignoreCase = true) ->
                    EventQueueExpired

                trimmed.equals("The region's capabilities expired and could not be restored", ignoreCase = true) ->
                    CapabilitiesExpired

                trimmed.startsWith("Could not reach the region's capabilities:", ignoreCase = true) ->
                    CapabilitiesUnreachable(trimmed.substringAfter(':').trim().takeIf { it.isNotEmpty() })

                trimmed.equals("The region's event queue stopped responding and could not be restored", ignoreCase = true) ->
                    EventQueueUnresponsive

                else -> Other(trimmed)
            }
        }
    }
}

/** Pure-JVM action kind for world object target validation errors. */
enum class WorldObjectAction {
    DELETE,
    TAKE,
    TAKE_COPY,
    RETURN,
    TRASH,
    ATTACH,
}

/** Pure-JVM inventory creation target kind for library/trash/COF restrictions. */
enum class InventoryCreationKind {
    FOLDER,
    NOTECARD,
    SCRIPT,
    WEARABLE,
    GESTURE,
    UPLOAD,
    LANDMARK,
}

/** Pure-JVM action blocked on read-only Library items. */
enum class LibraryItemAction {
    MODIFY,
    RENAME,
    SHARE,
    MOVE,
    MOVE_TO_TRASH,
    DELETE,
    ADD_TO_OBJECT,
}

/** Pure-JVM action blocked on items inside Current Outfit Folder. */
enum class CurrentOutfitItemAction {
    RENAME,
    MOVE,
    MOVE_TO_TRASH,
    COPY,
    CREATE_LINK,
    DELETE,
}

/** Pure-JVM editable inventory item kind for notecard/script/gesture edit checks. */
enum class EditableInventoryItemKind {
    NOTECARD,
    SCRIPT,
    GESTURE,
}

/** Pure-JVM issue preventing editing an inventory item. */
enum class EditableInventoryItemIssue {
    LINK_TARGET_NOT_LOADED,
    LIBRARY_READ_ONLY,
    IN_TRASH,
    NO_MODIFY,
}

/** Pure-JVM action blocked while an inventory item is in Trash. */
enum class TrashBlockedAction {
    COPY,
    CREATE_LINK,
    WEAR,
    ATTACH,
    REZ,
    ACTIVATE_GESTURE,
    PLAY_GESTURE,
}

/** Pure-JVM inventory mutation operation for failure notices. */
enum class InventoryMutationOp {
    PIN_FAVORITE,
    UNPIN_FAVORITE,
    CREATE_FOLDER,
    RENAME_FOLDER,
    MOVE_FOLDER,
    DELETE_FOLDER,
    RENAME_ITEM,
    MOVE_ITEM,
    COPY_ITEM,
    DELETE_ITEM,
    EMPTY_FOLDER,
    REMOVE_OUTFIT_ITEM,
}

/** Pure-JVM outfit folder action for COF/Trash validation notices. */
enum class OutfitFolderAction {
    WEAR,
    REMOVE,
    UPDATE,
}

/** Pure-JVM failure kind for Current Outfit Folder server sync. */
enum class CofSyncFailureKind {
    SAVE_LINK,
    REFRESH_AFTER_CREATE,
    SAVE_LAYER_ORDER,
    LOAD_BEFORE_UPDATE,
    DELETE_LINK,
}

/**
 * Pure-JVM typed reason for [ViewerNotice.Error] and [ViewerNotice.Info], mapped exhaustively
 * to localized Android string resources in `:app` while `debugMessage` retains raw English.
 */
sealed interface SessionNoticeReason {
    data object NotConnected : SessionNoticeReason
    data object RlvaEnvironmentRestricted : SessionNoticeReason
    data object RlvaPublicChatRestricted : SessionNoticeReason
    data object RlvaTeleportLocationRestricted : SessionNoticeReason
    data object RlvaTeleportHomeRestricted : SessionNoticeReason
    data object RlvaTeleportLandmarkRestricted : SessionNoticeReason
    data object RlvaTeleportSeatedRestricted : SessionNoticeReason
    data object RlvaTeleportLureRestricted : SessionNoticeReason
    data object RlvaFlyingRestricted : SessionNoticeReason
    data object RlvaSittingRestricted : SessionNoticeReason
    data object RlvaGroundSittingRestricted : SessionNoticeReason
    data object RlvaStandingUpRestricted : SessionNoticeReason
    data object RlvaAlwaysRunRestricted : SessionNoticeReason
    data object RlvaOutfitRestricted : SessionNoticeReason
    data object RlvaShapeRestricted : SessionNoticeReason
    data class RlvaTouchDistanceExceeded(val maxMeters: Float) : SessionNoticeReason
    data class RlvaSitDistanceExceeded(val maxMeters: Float) : SessionNoticeReason
    data class RlvaRemoveWearableRestricted(val wearableType: WearableType) : SessionNoticeReason
    data class RlvaReorderWearableRestricted(val wearableType: WearableType) : SessionNoticeReason
    data class RlvaAllClothingRestricted(val lockedCount: Int) : SessionNoticeReason
    data class RlvaAllOutfitItemsRestricted(val folderName: String, val lockedCount: Int) : SessionNoticeReason
    data class RlvaAllAttachmentsRestricted(val lockedCount: Int) : SessionNoticeReason
    data object RlvaAttachDefaultPointRestricted : SessionNoticeReason
    data object RlvaAttachObjectsRestricted : SessionNoticeReason
    data class RlvaAttachPointRestricted(val pointLabel: String) : SessionNoticeReason
    data object RlvaReplaceAttachmentsRestricted : SessionNoticeReason
    data class RlvaReplaceAttachmentOnPointRestricted(val pointLabel: String) : SessionNoticeReason
    data class RlvaReplaceLockedAttachmentOnPointRestricted(val pointLabel: String) : SessionNoticeReason
    data object RlvaReplaceDefaultPointRestricted : SessionNoticeReason
    data object RlvaDetachRestricted : SessionNoticeReason
    data object RlvaDetachLockedAttachmentRestricted : SessionNoticeReason
    data class RlvaDetachPointRestricted(val pointLabel: String) : SessionNoticeReason
    data class RlvaAttachSharedFolderRestricted(val folderPath: String) : SessionNoticeReason
    data class RlvaDetachSharedFolderRestricted(val folderPath: String) : SessionNoticeReason
    data object RlvaRezRestricted : SessionNoticeReason
    data object RlvaShareRestricted : SessionNoticeReason
    data object TeleportTimedOut : SessionNoticeReason
    data class TeleportFailed(val detail: String? = null) : SessionNoticeReason
    data object CircuitRequestUnanswered : SessionNoticeReason
    data object EventQueueGone : SessionNoticeReason
    data class EventQueueError(val detail: String) : SessionNoticeReason
    data object CapabilitiesExpiredRestoring : SessionNoticeReason
    data class CapabilitiesUnreachable(val detail: String? = null) : SessionNoticeReason
    data class RegionCrossingFailed(val detail: String? = null) : SessionNoticeReason
    data class RegionRestartCancelled(val regionName: String? = null, val serverDetail: String? = null) : SessionNoticeReason
    data object StandUpBeforeFlying : SessionNoticeReason
    data object UnableToSitOnObject : SessionNoticeReason
    data object ResidentNotInRegion : SessionNoticeReason
    data object ResidentNotNearbyToFollow : SessionNoticeReason
    data object ParcelDetailsUnavailableForTeleport : SessionNoticeReason
    data class DestinationCoordinatesUnavailable(val destinationName: String) : SessionNoticeReason
    data object GroupEjectFailed : SessionNoticeReason
    data object GroupJoinFailed : SessionNoticeReason
    data object GroupLeaveFailed : SessionNoticeReason
    data class GroupBanRequestHttpFailed(val statusCode: Int) : SessionNoticeReason
    data class GroupBanRequestFailed(val detail: String? = null) : SessionNoticeReason
    data class GroupServerMessage(val message: String) : SessionNoticeReason
    data object GroupLandContributionNegative : SessionNoticeReason
    data class PaymentFailed(val serverDetail: String? = null) : SessionNoticeReason
    data class InsufficientLindenBalance(val requiredAmount: Int, val currentBalance: Int) : SessionNoticeReason
    data class CannotTargetAvatar(val action: WorldObjectAction) : SessionNoticeReason
    data class CannotTargetWornAttachment(val action: WorldObjectAction) : SessionNoticeReason
    data object NoModifyPermissionForObject : SessionNoticeReason
    data object NoModifyPermissionForScript : SessionNoticeReason
    data class LibraryFolderReadOnly(val folderName: String? = null) : SessionNoticeReason
    data class LibraryFolderCannotEmpty(val folderName: String) : SessionNoticeReason
    data class SystemFolderProtected(val folderName: String) : SessionNoticeReason
    data class SystemFolderCannotEmpty(val folderName: String) : SessionNoticeReason
    data object CurrentOutfitFoldersProtected : SessionNoticeReason
    data class CannotCreateInLibrary(val kind: InventoryCreationKind) : SessionNoticeReason
    data object CannotCreateInCurrentOutfit : SessionNoticeReason
    data class CannotCreateInTrash(val kind: InventoryCreationKind) : SessionNoticeReason
    data class LibraryItemReadOnly(val action: LibraryItemAction) : SessionNoticeReason
    data class CurrentOutfitItemProtected(val action: CurrentOutfitItemAction) : SessionNoticeReason
    data class EditableInventoryItemError(
        val itemKind: EditableInventoryItemKind,
        val issue: EditableInventoryItemIssue,
    ) : SessionNoticeReason
    data object DestinationFolderNotFound : SessionNoticeReason
    data object CannotPlaceInLibrary : SessionNoticeReason
    data object CannotPlaceInCurrentOutfit : SessionNoticeReason
    data object UseMoveToTrashForTrash : SessionNoticeReason
    data class CannotMoveFolderIntoSelf(val folderName: String? = null) : SessionNoticeReason
    data class ItemInTrashBeforeAction(val itemName: String, val action: TrashBlockedAction) : SessionNoticeReason
    data class CannotCopyInventoryLink(val itemName: String) : SessionNoticeReason
    data class NoCopyPermission(val itemName: String) : SessionNoticeReason
    data class InventoryMutationFailed(val operation: InventoryMutationOp, val detail: String? = null) : SessionNoticeReason
    data object PersonalInventoryNotReady : SessionNoticeReason
    data object InventoryRootUnavailable : SessionNoticeReason
    data class CopyToMyInventoryFailed(val itemName: String, val detail: String? = null) : SessionNoticeReason
    data class CopySkippedItems(val count: Int, val sourceName: String) : SessionNoticeReason
    data class CreatePersonalFolderFailed(val folderName: String, val detail: String? = null) : SessionNoticeReason
    data class ItemCannotBeRezzed(val itemName: String) : SessionNoticeReason
    data class RezLinkOpenOriginalFolderFirst(val itemName: String) : SessionNoticeReason
    data class ItemAlreadyBeingRezzed(val itemName: String) : SessionNoticeReason
    data object OutfitOperationInProgress : SessionNoticeReason
    data class BrokenOutfitLinksSkipped(val count: Int) : SessionNoticeReason
    data class LinkedItemLoadFailed(val itemName: String, val detail: String? = null) : SessionNoticeReason
    data object WearablesSyncingFromServer : SessionNoticeReason
    data class MaxWornWearablesExceeded(val maxWearables: Int) : SessionNoticeReason
    data class CannotRemoveRequiredBodyPart(val wearableType: WearableType? = null) : SessionNoticeReason
    data class CurrentOutfitFolderActionDisallowed(val action: OutfitFolderAction) : SessionNoticeReason
    data class FolderInTrashBeforeOutfitAction(val action: OutfitFolderAction) : SessionNoticeReason
    data class OutfitFolderLoadFailed(val detail: String? = null) : SessionNoticeReason
    data object CofLoadFailedBeforeSave : SessionNoticeReason
    data object CofLoadFailedBeforeUpdate : SessionNoticeReason
    data class CreateOutfitFolderFailed(val outfitName: String, val detail: String? = null) : SessionNoticeReason
    data class SaveOutfitAllLinksFailed(val outfitName: String, val linkCount: Int, val detail: String? = null) : SessionNoticeReason
    data class SaveOutfitPartiallySaved(val outfitName: String, val savedCount: Int, val failedCount: Int) : SessionNoticeReason
    data class UpdateOutfitPartiallyUpdated(val savedCount: Int, val failedCount: Int, val detail: String? = null) : SessionNoticeReason
    data class UpdateOutfitLinksFailed(val detail: String? = null) : SessionNoticeReason
    data class UpdateOutfitLayerOrderFailed(val detail: String? = null) : SessionNoticeReason
    data class RemoveStaleOutfitLinksFailed(val detail: String? = null) : SessionNoticeReason
    data object SomeStaleOutfitLinksNotRemoved : SessionNoticeReason
    data class OutfitUpdatedRefreshFailed(val folderName: String, val detail: String? = null) : SessionNoticeReason
    data class SaveShapeFailed(val isNewShape: Boolean, val detail: String? = null) : SessionNoticeReason
    data class CofSyncFailed(val kind: CofSyncFailureKind) : SessionNoticeReason
    data object GesturesDisabled : SessionNoticeReason
    data class Generic(val detail: String) : SessionNoticeReason
}

sealed class ViewerNotice {
    data class Teleport(
        val text: String,
    ) : ViewerNotice()

    data class Info(
        val text: String,
        val typedReason: SessionNoticeReason,
    ) : ViewerNotice() {
        /** Raw English diagnostic message preserved for telemetry logs and bug reports. */
        val debugMessage: String get() = text
    }

    data class Disconnected(
        val reason: String,
        val kicked: Boolean = false,
        val typedReason: DisconnectReason = DisconnectReason.fromLegacyReason(reason, kicked),
    ) : ViewerNotice() {
        /** Raw English diagnostic reason preserved for telemetry logs and bug reports. */
        val debugMessage: String get() = reason
    }

    data class Error(
        val text: String,
        val typedReason: SessionNoticeReason,
        val expectedUserError: Boolean = false,
        val reasonCode: String? = null,
        val transientRecovery: Boolean = false,
    ) : ViewerNotice() {
        /** Raw English diagnostic message preserved for telemetry logs and bug reports. */
        val debugMessage: String get() = text
    }

    companion object {
        const val REASON_BROKEN_OUTFIT_LINKS: String = "BROKEN_OUTFIT_LINKS"
    }
}

data class InventoryFolder(
    val id: UUID,
    val parentId: UUID?,
    val name: String,
    val typeDefault: Int,
    val version: Int,
    val descendents: Int = -1,
    val thumbnailId: UUID? = null,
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
    val thumbnailId: UUID? = null,
    val clearThumbnail: Boolean = false,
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
    val thumbnailId: UUID? = null,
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

    /** Return a copy of this item with [crc32] refreshed from its current fields. */
    fun withRecomputedCrc32(): InventoryItem = copy(crc32 = computeCrc32())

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

/** Typed reason why an in-world object cannot be purchased as listed. */
enum class InvalidObjectSaleReason {
    /** The object's sale type or sale price is not a valid Second Life sale configuration. */
    NOT_VALIDLY_LISTED_FOR_SALE,
}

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
        val saleReason: InvalidObjectSaleReason = InvalidObjectSaleReason.NOT_VALIDLY_LISTED_FOR_SALE,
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

/** Typed stage emitted while uploading or creating a wearable asset. */
sealed interface AppearanceUploadStage {
    data object UploadingShape : AppearanceUploadStage

    data object SavingNewShape : AppearanceUploadStage

    data class UploadingWearable(
        val wearableType: WearableType,
    ) : AppearanceUploadStage

    data class SavingNewWearable(
        val wearableType: WearableType,
    ) : AppearanceUploadStage
}

/** Typed stage emitted while a simulator or legacy appearance bake is in flight. */
enum class AppearanceBakeStage {
    REQUESTING_GRID_BAKE,
    SYNCING_BODY_SHAPE,
    BAKING_APPEARANCE,
}

/** Typed outcome emitted when an appearance upload or bake succeeds. */
sealed interface AppearanceSyncSuccessReason {
    data object SyncedToGrid : AppearanceSyncSuccessReason

    data object BakedOnGrid : AppearanceSyncSuccessReason

    data object SyncedBodyShape : AppearanceSyncSuccessReason

    data object SavedAndSyncedShape : AppearanceSyncSuccessReason

    data class SavedNewShapeBaked(
        val shapeName: String,
    ) : AppearanceSyncSuccessReason

    data class SavedNewShapeSynced(
        val shapeName: String,
    ) : AppearanceSyncSuccessReason

    data class SavedBodyShape(
        val shapeName: String,
    ) : AppearanceSyncSuccessReason

    data class SavedAndEquippedNewShape(
        val shapeName: String,
    ) : AppearanceSyncSuccessReason

    data class SavedWearable(
        val wearableType: WearableType,
        val wearableName: String,
    ) : AppearanceSyncSuccessReason

    data class SavedWearableCopyBaked(
        val wearableName: String,
    ) : AppearanceSyncSuccessReason
}

/** Typed failure reason emitted when an appearance upload or bake fails. */
sealed interface AppearanceSyncFailureReason {
    /** Optional raw server or transport detail for diagnostics and localized fallback wrapping. */
    val diagnosticDetail: String? get() = null

    data object NotConnected : AppearanceSyncFailureReason

    data object RlvaShapeRestricted : AppearanceSyncFailureReason

    data object WornShapeMetadataUnavailable : AppearanceSyncFailureReason

    data object WornShapeNoModify : AppearanceSyncFailureReason

    data object ShapeUploadedBakeFailed : AppearanceSyncFailureReason

    data object WearableUploadedBakeFailed : AppearanceSyncFailureReason

    data class GridBakeHttpError(
        val statusCode: Int,
    ) : AppearanceSyncFailureReason

    data class GridBakeRequestFailed(
        val detail: String? = null,
    ) : AppearanceSyncFailureReason {
        override val diagnosticDetail: String? get() = detail
    }

    data class LegacyBakeFailed(
        val detail: String? = null,
    ) : AppearanceSyncFailureReason {
        override val diagnosticDetail: String? get() = detail
    }

    data class ShapeSyncFailed(
        val detail: String? = null,
    ) : AppearanceSyncFailureReason {
        override val diagnosticDetail: String? get() = detail
    }

    data class SaveShapeFailed(
        val isNewShape: Boolean,
        val detail: String? = null,
    ) : AppearanceSyncFailureReason {
        override val diagnosticDetail: String? get() = detail
    }

    data class SaveWearableFailed(
        val isCopy: Boolean,
        val detail: String? = null,
    ) : AppearanceSyncFailureReason {
        override val diagnosticDetail: String? get() = detail
    }
}

/** Live status of shape upload and server-side or legacy avatar appearance baking. */
sealed class AppearanceSyncState {
    /** No upload or bake is currently active. */
    data object Idle : AppearanceSyncState()

    /** Serialized wearable asset is being uploaded to the grid. */
    data class Uploading(
        val stage: AppearanceUploadStage = AppearanceUploadStage.UploadingShape,
    ) : AppearanceSyncState()

    /** Simulator bake (`UpdateAvatarAppearance` or legacy `AgentSetAppearance`) is in progress. */
    data class Baking(
        val stage: AppearanceBakeStage = AppearanceBakeStage.REQUESTING_GRID_BAKE,
    ) : AppearanceSyncState()

    /** Upload and/or bake completed and was accepted by the simulator. */
    data class Succeeded(
        val outcome: AppearanceSyncSuccessReason = AppearanceSyncSuccessReason.SyncedToGrid,
    ) : AppearanceSyncState()

    /**
     * Upload or bake failed, or the worn Shape requires saving as a new editable copy.
     *
     * When [persisted] is true, the wearable asset upload and equip/COF persistence already
     * succeeded and only the subsequent grid rebake failed.
     */
    data class Failed(
        val failureReason: AppearanceSyncFailureReason,
        val requiresSaveAsNew: Boolean = false,
        val retryable: Boolean = true,
        val persisted: Boolean = false,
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

    /** Formats this outcome into a readable user-facing message while keeping [toString] structured for logs. */
    fun toUserMessage(): String = when (this) {
        is Success -> detail?.takeIf { it.isNotBlank() } ?: "Outfit action succeeded."

        NotConnected -> "Not connected to Second Life. Connect first to make outfit changes."

        is BlockedByRlva -> reason?.takeIf { it.isNotBlank() } ?: "Action is restricted by RLVa."

        is MandatoryBodyPart -> wearableType?.let {
            "Cannot remove required ${it.label} without a replacement."
        } ?: "Cannot remove required body part without a replacement."

        is UnsupportedItem -> detail?.takeIf { it.isNotBlank() }
            ?: "This item type cannot be worn, attached, or rezzed."

        is NotWorn -> detail?.takeIf { it.isNotBlank() } ?: "Item is not currently worn."

        is Failed -> reason.takeIf { it.isNotBlank() } ?: "Outfit action failed."
    }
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
        val skippedBrokenLinkCount: Int = 0,
    ) : SaveOutfitResult

    data class PartialFailure(
        val folderId: UUID,
        val outfitName: String,
        val linkedItemCount: Int,
        val failedItemCount: Int,
        val reason: String? = null,
    ) : SaveOutfitResult

    data class Failed(
        val failureReason: SessionNoticeReason,
        val rolledBack: Boolean = false,
    ) : SaveOutfitResult

    data object NotConnected : SaveOutfitResult
}

/** In-place link description update for an existing kept outfit link. */
data class OutfitLinkDescriptionUpdate(
    val existingItem: InventoryItem,
    val newDescription: String,
)

/** Diff between an existing outfit folder's links and the desired target item UUIDs. */
data class OutfitLinkDiff(
    val staleLinkIds: List<UUID>,
    val missingTargetIds: List<UUID>,
    val descriptionUpdates: List<OutfitLinkDescriptionUpdate> = emptyList(),
) {
    val isEmpty: Boolean
        get() = staleLinkIds.isEmpty() && missingTargetIds.isEmpty() && descriptionUpdates.isEmpty()
}

/**
 * Compute the minimal link diff to reconcile [existingItems] in an outfit folder with
 * [desiredTargetIds] and optional [desiredDescriptions].
 *
 * - Ignores `AT_LINK_FOLDER` (`assetType == 25`) entries.
 * - Unwraps `AT_LINK` (`assetType == 24`) entries to their target `assetId` when present.
 * - Marks `AT_LINK` (`assetType == 24`) entries whose target UUID is not in [desiredTargetIds] — as
 *   well as duplicate links to the same target UUID — as [OutfitLinkDiff.staleLinkIds]. Non-link
 *   items (`assetType != 24`) are never marked stale, though worn non-link items still satisfy
 *   [desiredTargetIds] so duplicate links are not created for them.
 * - For kept `AT_LINK` entries (`assetType == 24`, non-null `assetId`, `id != assetId`) whose target
 *   UUID has an entry in [desiredDescriptions] that differs from the existing link's description,
 *   records an in-place [OutfitLinkDescriptionUpdate] in [OutfitLinkDiff.descriptionUpdates] instead
 *   of marking the link stale. Non-link real items are never emitted in `descriptionUpdates`.
 * - Marks target UUIDs in [desiredTargetIds] not yet present in [existingItems] (preserving
 *   unique desired order) as [OutfitLinkDiff.missingTargetIds].
 */
fun computeOutfitLinkDiff(
    existingItems: List<InventoryItem>,
    desiredTargetIds: Collection<UUID>,
    desiredDescriptions: Map<UUID, String> = emptyMap(),
): OutfitLinkDiff {
    val desiredUnique = LinkedHashSet<UUID>(desiredTargetIds.size)
    for (id in desiredTargetIds) {
        desiredUnique += id
    }
    val keptTargets = HashSet<UUID>()
    val staleLinkIds = ArrayList<UUID>()
    val descriptionUpdates = ArrayList<OutfitLinkDescriptionUpdate>()
    for (item in existingItems) {
        if (item.assetType == 25) continue
        val linkTargetId = item.assetId.takeIf { item.assetType == 24 && it != null && item.id != it }
        val isLink = linkTargetId != null
        val targetId = linkTargetId ?: item.id
        if (targetId in desiredUnique && keptTargets.add(targetId)) {
            if (isLink) {
                val desiredDesc = desiredDescriptions[targetId]
                if (desiredDesc != null && item.description != desiredDesc) {
                    descriptionUpdates += OutfitLinkDescriptionUpdate(
                        existingItem = item,
                        newDescription = desiredDesc,
                    )
                }
            }
            continue
        }
        if (item.assetType == 24) {
            staleLinkIds += item.id
        }
    }
    val missingTargetIds = ArrayList<UUID>()
    for (desiredId in desiredUnique) {
        if (desiredId !in keptTargets) {
            missingTargetIds += desiredId
        }
    }
    return OutfitLinkDiff(
        staleLinkIds = staleLinkIds,
        missingTargetIds = missingTargetIds,
        descriptionUpdates = descriptionUpdates,
    )
}

/**
 * Immutable incremental index of landmark (`assetType == 3`) and link (`assetType == 24`) items
 * per folder, plus an ID lookup table of tracked items for `AT_LINK` resolution without building
 * [InventoryState.itemById] over all loaded inventory items.
 */
internal class InventoryLandmarkIndex private constructor(
    val candidatesByFolder: Map<UUID, List<InventoryItem>>,
    val targetById: Map<UUID, InventoryItem>,
) {
    /**
     * Resolve `AT_LINK` (`assetType == 24`) chains against [targetById] without triggering a full
     * [InventoryState.itemById] map build.
     */
    fun resolveItem(item: InventoryItem): InventoryItem {
        if (item.assetType != 24) return item
        val firstTargetId = item.assetId ?: return item
        if (firstTargetId == item.id) return item
        val firstTarget = targetById[firstTargetId] ?: return item
        if (firstTarget.assetType != 24) return firstTarget
        var cur = firstTarget
        val visited = HashSet<UUID>(4)
        visited += item.id
        while (cur.assetType == 24 && visited.add(cur.id)) {
            val targetId = cur.assetId ?: break
            cur = targetById[targetId] ?: break
        }
        return cur
    }

    /**
     * Incrementally update this index in `O(k)` where `k` is the item count in [updatedFolders].
     * Returns `this` without allocating when neither removed nor updated folders affect tracked
     * landmark or link items.
     */
    fun applyFolderDelta(
        removedFolderIds: Collection<UUID> = emptyList(),
        updatedFolders: Map<UUID, List<InventoryItem>> = emptyMap(),
    ): InventoryLandmarkIndex {
        if (removedFolderIds.isEmpty() && updatedFolders.isEmpty()) return this

        var anyOldAffected = false
        for (fid in removedFolderIds) {
            if (fid in candidatesByFolder) {
                anyOldAffected = true
                break
            }
        }
        if (!anyOldAffected) {
            for (fid in updatedFolders.keys) {
                if (fid in candidatesByFolder) {
                    anyOldAffected = true
                    break
                }
            }
        }

        var newCandidatesByFolder: LinkedHashMap<UUID, List<InventoryItem>>? = null
        for ((fid, folderItems) in updatedFolders) {
            var filtered: ArrayList<InventoryItem>? = null
            for (item in folderItems) {
                if (isTracked(item)) {
                    if (filtered == null) filtered = ArrayList()
                    filtered += item
                }
            }
            if (filtered != null) {
                if (newCandidatesByFolder == null) newCandidatesByFolder = LinkedHashMap()
                newCandidatesByFolder[fid] = filtered
            }
        }

        if (!anyOldAffected && newCandidatesByFolder == null) {
            return this
        }

        val nextCandidates = LinkedHashMap<UUID, List<InventoryItem>>(candidatesByFolder)
        val nextTargets = HashMap<UUID, InventoryItem>(targetById)
        val removedIds = HashSet<UUID>()

        for (fid in removedFolderIds) {
            val oldList = nextCandidates.remove(fid) ?: continue
            for (oldItem in oldList) {
                val _ = nextTargets.remove(oldItem.id)
                removedIds += oldItem.id
            }
        }
        for (fid in updatedFolders.keys) {
            val oldList = nextCandidates.remove(fid) ?: continue
            for (oldItem in oldList) {
                val _ = nextTargets.remove(oldItem.id)
                removedIds += oldItem.id
            }
        }
        if (newCandidatesByFolder != null) {
            for ((fid, newList) in newCandidatesByFolder) {
                nextCandidates[fid] = newList
                for (item in newList) {
                    nextTargets[item.id] = item
                    removedIds -= item.id
                }
            }
        }
        if (removedIds.isNotEmpty() && nextCandidates.isNotEmpty()) {
            for (list in nextCandidates.values) {
                for (item in list) {
                    if (item.id in removedIds) {
                        val _ = nextTargets.putIfAbsent(item.id, item)
                        removedIds -= item.id
                        if (removedIds.isEmpty()) break
                    }
                }
                if (removedIds.isEmpty()) break
            }
        }

        if (nextCandidates.isEmpty()) return EMPTY
        return InventoryLandmarkIndex(
            candidatesByFolder = nextCandidates,
            targetById = nextTargets,
        )
    }

    fun applySingleFolderDelta(
        folderId: UUID,
        folderItems: List<InventoryItem>,
    ): InventoryLandmarkIndex = applyFolderDelta(updatedFolders = mapOf(folderId to folderItems))

    companion object {
        val EMPTY: InventoryLandmarkIndex = InventoryLandmarkIndex(
            candidatesByFolder = emptyMap(),
            targetById = emptyMap(),
        )

        fun isTracked(item: InventoryItem): Boolean = item.assetType == 3 || item.assetType == 24

        fun fromItems(items: Map<UUID, List<InventoryItem>>): InventoryLandmarkIndex {
            if (items.isEmpty()) return EMPTY
            var candidatesByFolder: LinkedHashMap<UUID, List<InventoryItem>>? = null
            var targetById: HashMap<UUID, InventoryItem>? = null
            for ((folderId, folderItems) in items) {
                var folderCandidates: ArrayList<InventoryItem>? = null
                for (item in folderItems) {
                    if (isTracked(item)) {
                        if (folderCandidates == null) folderCandidates = ArrayList()
                        folderCandidates += item
                        if (targetById == null) targetById = HashMap()
                        val _ = targetById.putIfAbsent(item.id, item)
                    }
                }
                if (folderCandidates != null) {
                    if (candidatesByFolder == null) candidatesByFolder = LinkedHashMap()
                    candidatesByFolder[folderId] = folderCandidates
                }
            }
            if (candidatesByFolder == null) return EMPTY
            return InventoryLandmarkIndex(
                candidatesByFolder = candidatesByFolder,
                targetById = targetById ?: emptyMap(),
            )
        }
    }
}

/** The resident's inventory as far as it has been fetched: the folder tree from login plus folder contents on demand. */
data class InventoryState(
    val rootId: UUID? = null,
    val folders: Map<UUID, InventoryFolder> = emptyMap(),
    val items: Map<UUID, List<InventoryItem>> = emptyMap(),
    /** Folders whose contents have been fetched. */
    val loaded: Set<UUID> = emptySet(),
    val libraryRootId: UUID? = null,
    val libraryOwnerId: UUID? = null,
) {
    private val itemByIdLazy: Lazy<Map<UUID, InventoryItem>> = lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (items.isEmpty()) return@lazy emptyMap()
        var total = 0
        for (list in items.values) {
            total += list.size
        }
        if (total == 0) return@lazy emptyMap()
        val index = HashMap<UUID, InventoryItem>((total * 4) / 3 + 1)
        for (list in items.values) {
            for (item in list) {
                val _ = index.putIfAbsent(item.id, item)
            }
        }
        index
    }

    private val itemById: Map<UUID, InventoryItem>
        get() = itemByIdLazy.value

    internal fun isItemByIdInitialized(): Boolean = itemByIdLazy.isInitialized()

    @Volatile
    private var precomputedLandmarkIndex: InventoryLandmarkIndex? = null

    private val landmarkIndexLazy: Lazy<InventoryLandmarkIndex> = lazy(LazyThreadSafetyMode.PUBLICATION) {
        precomputedLandmarkIndex ?: InventoryLandmarkIndex.fromItems(items)
    }

    internal val landmarkIndex: InventoryLandmarkIndex
        get() = precomputedLandmarkIndex ?: if (items.isEmpty()) InventoryLandmarkIndex.EMPTY else landmarkIndexLazy.value

    internal fun landmarkIndexIfInitialized(): InventoryLandmarkIndex? = precomputedLandmarkIndex
        ?: if (items.isEmpty()) {
            InventoryLandmarkIndex.EMPTY
        } else if (landmarkIndexLazy.isInitialized()) {
            landmarkIndexLazy.value
        } else {
            null
        }

    internal fun withLandmarkIndex(index: InventoryLandmarkIndex): InventoryState = apply {
        precomputedLandmarkIndex = index
    }

    internal fun copyWithFolderItemsDelta(
        folders: Map<UUID, InventoryFolder> = this.folders,
        items: Map<UUID, List<InventoryItem>> = this.items,
        loaded: Set<UUID> = this.loaded,
        removedFolderIds: Collection<UUID> = emptyList(),
        updatedFolders: Map<UUID, List<InventoryItem>> = emptyMap(),
    ): InventoryState {
        val nextIndex = landmarkIndex.applyFolderDelta(
            removedFolderIds = removedFolderIds,
            updatedFolders = updatedFolders,
        )
        return copy(
            folders = folders,
            items = items,
            loaded = loaded,
        ).withLandmarkIndex(nextIndex)
    }

    internal fun copyWithSingleFolderItems(
        folderId: UUID,
        folderItems: List<InventoryItem>,
        folders: Map<UUID, InventoryFolder> = this.folders,
        items: Map<UUID, List<InventoryItem>> = this.items + (folderId to folderItems),
        loaded: Set<UUID> = this.loaded,
    ): InventoryState {
        val nextIndex = landmarkIndex.applySingleFolderDelta(folderId, folderItems)
        return copy(
            folders = folders,
            items = items,
            loaded = loaded,
        ).withLandmarkIndex(nextIndex)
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

    private val librarySubtreeIds: Set<UUID> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val libRoot = libraryRootId ?: return@lazy emptySet()
        val inLibrary = HashSet<UUID>()
        inLibrary.add(libRoot)
        val notInLibrary = HashSet<UUID>()
        val path = ArrayList<UUID>()
        for (folderId in folders.keys) {
            if (folderId in inLibrary || folderId in notInLibrary) continue
            path.clear()
            var cur: UUID? = folderId
            var foundLibrary = false
            while (cur != null) {
                if (cur in inLibrary) {
                    foundLibrary = true
                    break
                }
                if (cur in notInLibrary || cur in path) {
                    break
                }
                path.add(cur)
                cur = folders[cur]?.parentId
            }
            if (foundLibrary) {
                inLibrary.addAll(path)
            } else {
                notInLibrary.addAll(path)
            }
        }
        inLibrary
    }

    private val personalFoldersByTypeDefault: Map<Int, List<InventoryFolder>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (folders.isEmpty()) return@lazy emptyMap()
        val grouped = HashMap<Int, ArrayList<InventoryFolder>>()
        for (folder in folders.values) {
            if (folder.typeDefault < 0) continue
            if (isLibraryFolder(folder.id)) continue
            grouped.getOrPut(folder.typeDefault) { ArrayList(1) }.add(folder)
        }
        grouped
    }

    private val trashFolderIdCached: UUID? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        personalSystemFolderId(14)
    }

    private val lostAndFoundFolderIdCached: UUID? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        personalSystemFolderId(16)
    }

    private val favoritesFolderIdCached: UUID? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        personalSystemFolderId(23)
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
        for ((folderId, folderItems) in items) {
            if (isLibraryFolder(folderId)) continue
            total += if (libraryOwnerId != null && folderId !in folders) {
                folderItems.count { !isLibraryItem(it) }
            } else {
                folderItems.size
            }
        }
        total
    }

    private val unloadedFolderCountCached: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        folders.keys.count { it !in loaded && !isLibraryFolder(it) }
    }

    /** True when [folderId] is the grid Library root or lies inside its subtree. */
    fun isLibraryFolder(folderId: UUID): Boolean = libraryRootId != null && folderId in librarySubtreeIds

    /** True when [item] belongs to the read-only grid Library. */
    fun isLibraryItem(item: InventoryItem): Boolean = isLibraryFolder(item.parentId) ||
        (item.parentId !in folders && libraryOwnerId != null && item.ownerId == libraryOwnerId)

    /** Count of personal (non-Library) folders in [folders]. */
    fun personalFolderCount(): Int = folders.keys.count { !isLibraryFolder(it) }

    /** Count of personal (non-Library) folders whose contents have been loaded. */
    fun loadedPersonalFolderCount(): Int = loaded.count { !isLibraryFolder(it) }

    fun children(folder: UUID): List<InventoryFolder> = childrenByParent[folder].orEmpty()

    /** Find an item anywhere in the currently loaded folders by its [itemId]. */
    fun findItem(itemId: UUID): InventoryItem? = itemById[itemId]

    /**
     * Follow `AT_LINK` (`assetType == 24`) targets when the linked target item is loaded in
     * [items]. Returns the original [item] if it is not a link or its target is not loaded yet.
     */
    fun resolveItem(item: InventoryItem): InventoryItem {
        if (item.assetType != 24) return item
        // Landmark/link targets are already in the incremental landmark
        // index: resolving a tracked chain (e.g. a Favorites AT_LINK to a
        // loaded landmark, which automatic favorite resolution does on
        // every crawl wave) must not build the full itemById map. Chains
        // ending at an untracked or missing target fall through to the
        // full lookup below, preserving the previous result exactly.
        val tracked = landmarkIndex.resolveItem(item)
        if (tracked.assetType != 24) return tracked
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
        val tracked = landmarkIndex.resolveItem(item)
        if (tracked.assetType != 24) return tracked.id
        var cur = item
        val visited = HashSet<UUID>()
        while (cur.assetType == 24 && visited.add(cur.id)) {
            val targetId = cur.assetId ?: break
            val next = findItem(targetId) ?: return targetId
            cur = next
        }
        return cur.id
    }

    /**
     * Return the validated target item UUID for [item], or `null` when an `AT_LINK` has a null or
     * zero (`00000000-0000-0000-0000-000000000000`) target UUID, forms a cycle, or when a direct
     * item has a zero UUID.
     */
    fun validatedLinkTargetId(item: InventoryItem): UUID? {
        val zeroUuid = UUID(0L, 0L)
        if (item.assetType != 24) return item.id.takeUnless { it == zeroUuid }
        var cur = item
        val visited = HashSet<UUID>()
        while (cur.assetType == 24) {
            if (!visited.add(cur.id)) return null
            val targetId = cur.assetId ?: return null
            if (targetId == zeroUuid || targetId in visited) return null
            val next = findItem(targetId) ?: return targetId
            cur = next
        }
        return cur.id.takeUnless { it == zeroUuid }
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
     * True when [item] (or its resolved `AT_LINK` target / unloaded link `invType` fallback)
     * is an attachable object (`6`) or mesh (`49`).
     */
    fun isAttachableItem(item: InventoryItem): Boolean = isAttachableAssetType(effectiveAssetType(item))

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

    /**
     * True when [item] resolves to an unloaded wearable link (`assetType == 24`, `invType == 18`)
     * with `(flags and 0xFF) == 0`, whose underlying target could be either a mandatory `SHAPE`
     * body part or an AISv3 zero-flag clothing wearable.
     */
    fun isUnresolvedAmbiguousWearableLink(item: InventoryItem): Boolean {
        val resolved = resolveItem(item)
        return resolved.assetType == 24 && resolved.invType == 18 && (resolved.flags and 0xFF) == 0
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

    /** Returns the first personal (non-Library) system folder matching [typeDefault], or `null` if absent. */
    fun personalSystemFolder(typeDefault: Int): InventoryFolder? = if (typeDefault < 0) null else personalFoldersByTypeDefault[typeDefault]?.firstOrNull()

    /** Returns the UUID of the first personal (non-Library) system folder matching [typeDefault], or `null` if absent. */
    fun personalSystemFolderId(typeDefault: Int): UUID? = personalSystemFolder(typeDefault)?.id

    /** Returns all personal (non-Library) system folders matching [typeDefault] in folder iteration order. */
    fun personalSystemFolders(typeDefault: Int): List<InventoryFolder> = if (typeDefault < 0) emptyList() else personalFoldersByTypeDefault[typeDefault].orEmpty()

    /** Returns the Trash system folder (`FT_TRASH = 14`), if present in the folder skeleton. */
    fun trashFolderId(): UUID? = trashFolderIdCached

    /** Returns the Lost And Found system folder (`FT_LOST_AND_FOUND = 16`), if present in the folder skeleton. */
    fun lostAndFoundFolderId(): UUID? = lostAndFoundFolderIdCached

    /** Returns the Favorites system folder (`FT_FAVORITES = 23`), if present in the folder skeleton. */
    fun favoritesFolderId(): UUID? = favoritesFolderIdCached

    /** Returns the Landmarks system folder (`FT_LANDMARK = 3`), if present in the folder skeleton. */
    fun landmarksFolderId(): UUID? = personalSystemFolderId(3)

    /**
     * Extract landmark items from the `Favorites` system folder (`typeDefault == 23`),
     * resolving `AT_LINK` items through [landmarkIndex] without building [itemById].
     *
     * When [customOrder] is non-empty, items whose UUID appears in [customOrder] are placed first
     * in that exact sequence, and any newly added or unlisted Favorites are appended in
     * alphabetical order by lowercase name.
     */
    fun extractFavoriteLandmarks(customOrder: List<UUID> = emptyList()): List<InventoryItem> {
        val favFolderId = favoritesFolderId() ?: return emptyList()
        val index = landmarkIndex
        val candidates = index.candidatesByFolder[favFolderId] ?: return emptyList()
        val result = ArrayList<InventoryItem>(candidates.size)
        for (item in candidates) {
            if (effectiveAssetTypeForResolved(index.resolveItem(item)) == 3) {
                result += item
            }
        }
        if (result.size > 1) {
            if (customOrder.isEmpty()) {
                result.sortBy { it.name.lowercase() }
            } else {
                val orderIndex = HashMap<UUID, Int>(customOrder.size)
                for (id in customOrder) {
                    if (id !in orderIndex) {
                        orderIndex[id] = orderIndex.size
                    }
                }
                result.sortWith { a, b ->
                    val idxA = orderIndex[a.id]
                    val idxB = orderIndex[b.id]
                    when {
                        idxA != null && idxB != null -> idxA.compareTo(idxB)
                        idxA != null -> -1
                        idxB != null -> 1
                        else -> a.name.lowercase().compareTo(b.name.lowercase())
                    }
                }
            }
        }
        return result
    }

    /**
     * Extract a hierarchical landmark folder tree rooted at the personal `Landmarks` system folder
     * (`typeDefault == 3`), excluding Trash and Library folders, and grouping non-Trash,
     * non-Library landmarks outside `Landmarks` under a virtual `Other Folders` node.
     */
    fun extractLandmarkFolderTree(): LandmarkFolderTree {
        val index = landmarkIndex
        val trashId = trashFolderId()
        val favId = favoritesFolderId()
        val landmarksRootId = landmarksFolderId()?.takeIf {
            it != trashId && !isFolderInTrash(it) && !isLibraryFolder(it)
        }
        val visitedLandmarksSubtree = HashSet<UUID>()
        val folderPathByItemId = LinkedHashMap<UUID, String>()
        val destinationFolders = ArrayList<LandmarkDestinationFolder>()
        val seenAssetIds = HashSet<UUID>()
        val seenNameDesc = HashSet<Pair<String, String>>()

        fun directLandmarksIn(folderId: UUID): List<InventoryItem> {
            val candidates = index.candidatesByFolder[folderId] ?: return emptyList()
            val list = ArrayList<InventoryItem>(candidates.size)
            for (item in candidates) {
                val resolved = index.resolveItem(item)
                if (effectiveAssetTypeForResolved(resolved) != 3) continue
                list += item
                resolved.assetId?.let {
                    val _ = seenAssetIds.add(it)
                }
                val _ = seenNameDesc.add(item.name.lowercase() to item.description.lowercase())
            }
            if (list.size > 1) {
                list.sortBy { it.name.lowercase() }
            }
            return list
        }

        fun buildSubfolderNode(
            folderId: UUID,
            parentPath: String,
            uiDepth: Int,
            pickerDepth: Int,
        ): LandmarkFolderNode {
            val _ = visitedLandmarksSubtree.add(folderId)
            val folder = folders[folderId]
            val folderName = folder?.name?.takeIf { it.isNotBlank() } ?: "Folder"
            val path = if (parentPath.isEmpty()) folderName else "$parentPath / $folderName"
            destinationFolders += LandmarkDestinationFolder(
                folderId = folderId,
                name = folderName,
                path = path,
                depth = pickerDepth,
            )
            val direct = directLandmarksIn(folderId)
            for (item in direct) {
                folderPathByItemId[item.id] = path
            }
            val childFolders = children(folderId)
                .filter { child ->
                    child.id !in visitedLandmarksSubtree &&
                        child.id != trashId &&
                        !isFolderInTrash(child.id) &&
                        !isLibraryFolder(child.id)
                }
                .sortedBy { it.name.lowercase() }
                .map { child ->
                    buildSubfolderNode(
                        folderId = child.id,
                        parentPath = path,
                        uiDepth = uiDepth + 1,
                        pickerDepth = pickerDepth + 1,
                    )
                }
            return LandmarkFolderNode(
                folderId = folderId,
                name = folderName,
                path = path,
                depth = uiDepth,
                isVirtualOther = false,
                isLoaded = folderId in loaded,
                directLandmarks = direct,
                subfolders = childFolders,
            )
        }

        val rootLandmarks: List<InventoryItem>
        val rootSubfolders: List<LandmarkFolderNode>
        if (landmarksRootId != null) {
            val _ = visitedLandmarksSubtree.add(landmarksRootId)
            val rootName = folders[landmarksRootId]?.name?.takeIf { it.isNotBlank() } ?: "Landmarks"
            destinationFolders += LandmarkDestinationFolder(
                folderId = landmarksRootId,
                name = rootName,
                path = rootName,
                depth = 0,
            )
            rootLandmarks = directLandmarksIn(landmarksRootId)
            for (item in rootLandmarks) {
                folderPathByItemId[item.id] = rootName
            }
            rootSubfolders = children(landmarksRootId)
                .filter { child ->
                    child.id !in visitedLandmarksSubtree &&
                        child.id != trashId &&
                        !isFolderInTrash(child.id) &&
                        !isLibraryFolder(child.id)
                }
                .sortedBy { it.name.lowercase() }
                .map { child ->
                    buildSubfolderNode(
                        folderId = child.id,
                        parentPath = rootName,
                        uiDepth = 0,
                        pickerDepth = 1,
                    )
                }
        } else {
            rootLandmarks = emptyList()
            rootSubfolders = emptyList()
        }

        fun folderPathFor(folderId: UUID): String {
            val segments = ArrayList<String>()
            var cur: UUID? = folderId
            val seen = HashSet<UUID>()
            while (cur != null && cur != rootId && seen.add(cur)) {
                val folder = folders[cur] ?: break
                val name = folder.name.trim()
                if (name.isNotEmpty()) {
                    segments += name
                }
                cur = folder.parentId
            }
            if (segments.isEmpty()) return "Other Folders"
            segments.reverse()
            return segments.joinToString(" / ")
        }

        val otherLandmarks = ArrayList<InventoryItem>()
        for ((folderId, candidates) in index.candidatesByFolder) {
            if (
                folderId in visitedLandmarksSubtree ||
                folderId == trashId ||
                folderId == favId ||
                isFolderInTrash(folderId) ||
                isLibraryFolder(folderId)
            ) {
                continue
            }
            val checkOrphanLibrary = folderId !in folders
            val pathLabel = folderPathFor(folderId)
            for (item in candidates) {
                if (checkOrphanLibrary && isLibraryItem(item)) continue
                val resolved = index.resolveItem(item)
                if (effectiveAssetTypeForResolved(resolved) != 3) continue
                otherLandmarks += item
                folderPathByItemId[item.id] = pathLabel
                resolved.assetId?.let {
                    val _ = seenAssetIds.add(it)
                }
                val _ = seenNameDesc.add(item.name.lowercase() to item.description.lowercase())
            }
        }
        if (favId != null) {
            val favCandidates = index.candidatesByFolder[favId]
            if (favCandidates != null) {
                val favLabel = folders[favId]?.name?.takeIf { it.isNotBlank() } ?: "Favorites"
                for (item in favCandidates) {
                    val resolved = index.resolveItem(item)
                    if (effectiveAssetTypeForResolved(resolved) != 3) continue
                    val resolvedAsset = resolved.assetId
                    val alreadyPresent = (resolvedAsset != null && resolvedAsset in seenAssetIds) ||
                        (item.name.lowercase() to item.description.lowercase()) in seenNameDesc
                    if (!alreadyPresent) {
                        otherLandmarks += item
                        folderPathByItemId[item.id] = favLabel
                    }
                }
            }
        }
        if (otherLandmarks.size > 1) {
            otherLandmarks.sortBy { it.name.lowercase() }
        }
        val otherNode = if (otherLandmarks.isNotEmpty()) {
            LandmarkFolderNode(
                folderId = null,
                name = "Other Folders",
                path = "Other Folders",
                depth = 0,
                isVirtualOther = true,
                isLoaded = true,
                directLandmarks = otherLandmarks,
            )
        } else {
            null
        }
        return LandmarkFolderTree(
            rootFolderId = landmarksRootId,
            rootLandmarks = rootLandmarks,
            subfolders = rootSubfolders,
            otherFoldersNode = otherNode,
            folderPathByItemId = folderPathByItemId,
            destinationFolders = destinationFolders,
        )
    }

    /**
     * Extract all non-Trash, non-Library landmarks across loaded inventory folders, preferring entries
     * outside `Favorites` (`typeDefault == 23`) to avoid duplicating pinned copies while
     * still including landmarks that only live inside `Favorites`, without building [itemById].
     */
    fun extractAllLandmarks(): List<InventoryItem> {
        val index = landmarkIndex
        if (index.candidatesByFolder.isEmpty()) return emptyList()
        val trashId = trashFolderId()
        val favId = favoritesFolderId()
        val primary = ArrayList<InventoryItem>()
        val seenAssetIds = HashSet<UUID>()
        val seenNameDesc = HashSet<Pair<String, String>>()
        for ((folderId, candidates) in index.candidatesByFolder) {
            if (folderId == trashId || folderId == favId || isFolderInTrash(folderId) || isLibraryFolder(folderId)) continue
            val checkOrphanLibrary = folderId !in folders
            for (item in candidates) {
                if (checkOrphanLibrary && isLibraryItem(item)) continue
                val resolved = index.resolveItem(item)
                if (effectiveAssetTypeForResolved(resolved) != 3) continue
                primary += item
                resolved.assetId?.let { seenAssetIds += it }
                seenNameDesc += item.name.lowercase() to item.description.lowercase()
            }
        }
        if (favId != null) {
            val favCandidates = index.candidatesByFolder[favId]
            if (favCandidates != null) {
                for (item in favCandidates) {
                    val resolved = index.resolveItem(item)
                    if (effectiveAssetTypeForResolved(resolved) != 3) continue
                    val resolvedAsset = resolved.assetId
                    val alreadyPresent = (resolvedAsset != null && resolvedAsset in seenAssetIds) ||
                        (item.name.lowercase() to item.description.lowercase()) in seenNameDesc
                    if (!alreadyPresent) {
                        primary += item
                    }
                }
            }
        }
        if (primary.size > 1) {
            primary.sortBy { it.name.lowercase() }
        }
        return primary
    }

    /** Returns the Received Items / Marketplace inbox folder (`FT_INBOX = 50`), if present. */
    fun receivedItemsFolderId(): UUID? = personalSystemFolderId(50)

    /** Returns the Current Outfit folder (`FT_CURRENT_OUTFIT = 46`), if present. */
    fun currentOutfitFolderId(): UUID? = personalSystemFolderId(46)

    /** Deduplicated list of all currently loaded items across loaded folders. Excludes Library items by default. */
    fun allLoadedItems(
        excludeTrash: Boolean = false,
        excludeLibrary: Boolean = true,
    ): List<InventoryItem> {
        val seen = HashSet<UUID>()
        val result = ArrayList<InventoryItem>()
        for ((folderId, folderItems) in items) {
            if (excludeLibrary && isLibraryFolder(folderId)) continue
            for (item in folderItems) {
                if (excludeLibrary && isLibraryItem(item)) continue
                if (excludeTrash && isItemInTrash(item)) continue
                if (seen.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    /** Deduplicated list of all currently loaded Library items. */
    fun allLoadedLibraryItems(): List<InventoryItem> {
        if (libraryRootId == null) return emptyList()
        val seen = HashSet<UUID>()
        val result = ArrayList<InventoryItem>()
        for ((folderId, folderItems) in items) {
            if (!isLibraryFolder(folderId)) continue
            for (item in folderItems) {
                if (seen.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    /** Total number of distinct loaded personal items across loaded non-Library folders. */
    fun totalLoadedItemCount(): Int = loadedItemCount

    /** True when [folderId] is the root folder, a Library folder, or carries a protected system `typeDefault != -1` (excluding `FT_OUTFIT = 47`). */
    fun isProtectedFolder(folderId: UUID): Boolean {
        if (folderId == rootId || isLibraryFolder(folderId)) return true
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

    /**
     * True when [item] or its resolved `AT_LINK` target resides in Trash or inside a subfolder
     * under Trash. Callers that have already resolved [item] may pass [resolved] to avoid a
     * duplicate link lookup.
     */
    fun isItemOrTargetInTrash(
        item: InventoryItem,
        resolved: InventoryItem? = null,
    ): Boolean {
        if (trashFolderIdCached == null) return false
        if (isItemInTrash(item)) return true
        val target = resolved ?: resolveItem(item)
        return target !== item && isItemInTrash(target)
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
     * Typed counterpart of [destinationValidationError] for localized UI notices.
     *
     * Rejects:
     * - Unknown folder IDs not present in [folders]
     * - Library folders (`isLibraryFolder`)
     * - Current Outfit (`typeDefault == 46`) and any of its descendants
     * - Trash (`typeDefault == 14`) and its descendants unless [allowTrash] is true
     * - [movingFolderId] itself or any of its descendants (to prevent folder cycles)
     */
    fun destinationValidationReason(
        destinationFolderId: UUID,
        movingFolderId: UUID? = null,
        allowTrash: Boolean = false,
    ): SessionNoticeReason? {
        val destination = folders[destinationFolderId]
            ?: return SessionNoticeReason.DestinationFolderNotFound
        if (isLibraryFolder(destination.id)) {
            return SessionNoticeReason.CannotPlaceInLibrary
        }
        if (isInCurrentOutfit(destination.id)) {
            return SessionNoticeReason.CannotPlaceInCurrentOutfit
        }
        if (!allowTrash) {
            val trash = trashFolderId()
            if (destination.typeDefault == 14 || (trash != null && isInSubtree(destination.id, trash))) {
                return SessionNoticeReason.UseMoveToTrashForTrash
            }
        }
        if (movingFolderId != null && isInSubtree(destination.id, movingFolderId)) {
            return SessionNoticeReason.CannotMoveFolderIntoSelf(folders[movingFolderId]?.name)
        }
        return null
    }

    fun destinationValidationError(
        destinationFolderId: UUID,
        movingFolderId: UUID? = null,
        allowTrash: Boolean = false,
    ): String? = when (
        val reason = destinationValidationReason(
            destinationFolderId = destinationFolderId,
            movingFolderId = movingFolderId,
            allowTrash = allowTrash,
        )
    ) {
        null -> null

        SessionNoticeReason.DestinationFolderNotFound -> "Destination folder not found."

        SessionNoticeReason.CannotPlaceInLibrary -> "Cannot place items or folders in the Library."

        SessionNoticeReason.CannotPlaceInCurrentOutfit -> "Cannot place items or folders in Current Outfit."

        SessionNoticeReason.UseMoveToTrashForTrash -> "Use Move to Trash to move items or folders into Trash."

        is SessionNoticeReason.CannotMoveFolderIntoSelf -> if (reason.folderName != null) {
            "Cannot move \"${reason.folderName}\" into itself or one of its subfolders."
        } else {
            "Cannot move a folder into itself or one of its subfolders."
        }

        else -> null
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

    /** Ordered ancestor folders from [rootId] (or [libraryRootId]) down to [folderId] for clickable breadcrumb navigation. */
    fun folderBreadcrumbFolders(folderId: UUID): List<InventoryFolder> {
        val chain = ArrayList<InventoryFolder>()
        var cur: UUID? = folderId
        val visited = HashSet<UUID>()
        while (cur != null && visited.add(cur)) {
            val f = folders[cur] ?: break
            chain.add(f)
            if (cur == rootId || cur == libraryRootId) break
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

    /** Navigation path from immediately below [rootId] (or [libraryRootId]) down to [folderId], suitable for UI `path` state. */
    fun navigationPathTo(folderId: UUID): List<UUID> {
        if (folderId == rootId || folderId == libraryRootId) return emptyList()
        val chain = ArrayList<UUID>()
        var cur: UUID? = folderId
        val visited = HashSet<UUID>()
        while (cur != null && cur != rootId && cur != libraryRootId && visited.add(cur)) {
            val f = folders[cur] ?: break
            chain.add(f.id)
            cur = f.parentId
        }
        return chain.asReversed()
    }

    /**
     * Searches across all known personal folders (excluding [rootId] and Library folders) matching
     * [query] case-insensitively. Excludes Trash and its descendants unless [includeTrash] is true.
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
                    !isLibraryFolder(folder.id) &&
                    folder.id !in excludedTrash &&
                    folder.name.contains(q, ignoreCase = true)
            }.sortedWith(CASE_INSENSITIVE_FOLDER_NAME_COMPARATOR)
    }

    /** Searches across known Library folders (excluding [libraryRootId] itself) matching [query] case-insensitively. */
    fun searchLibraryFolders(query: String): List<InventoryFolder> {
        val q = query.trim()
        val libRoot = libraryRootId ?: return emptyList()
        if (q.isEmpty()) return emptyList()
        return folders.values
            .filter { folder ->
                folder.id != libRoot &&
                    isLibraryFolder(folder.id) &&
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
     * Returns true when [item] (or its resolved `AT_LINK` target [resolved]) matches [query]
     * against item name, description, item UUID, non-zero asset UUID, non-zero creator UUID, or
     * cached creator name in [knownNames].
     */
    fun matchesSearchQuery(
        item: InventoryItem,
        query: String,
        knownNames: Map<UUID, String> = emptyMap(),
        resolved: InventoryItem = resolveItem(item),
    ): Boolean = matchesSearchQuery(item, PreparedInventoryQuery.from(query), knownNames, resolved)

    /**
     * Returns true when [item] (or its resolved `AT_LINK` target [resolved]) matches
     * [preparedQuery] against item name, description, item UUID, non-zero asset UUID, non-zero
     * creator UUID, or cached creator name in [knownNames].
     */
    fun matchesSearchQuery(
        item: InventoryItem,
        preparedQuery: PreparedInventoryQuery,
        knownNames: Map<UUID, String> = emptyMap(),
        resolved: InventoryItem = resolveItem(item),
    ): Boolean {
        if (preparedQuery.isEmpty) return true
        if (matchesSingleItemQuery(item, preparedQuery, knownNames)) return true
        return resolved !== item && matchesSingleItemQuery(resolved, preparedQuery, knownNames)
    }

    private fun matchesSingleItemQuery(
        candidate: InventoryItem,
        preparedQuery: PreparedInventoryQuery,
        knownNames: Map<UUID, String>,
    ): Boolean {
        val trimmedQuery = preparedQuery.trimmed
        if (candidate.name.contains(trimmedQuery, ignoreCase = true)) return true
        if (candidate.description.contains(trimmedQuery, ignoreCase = true)) return true
        if (preparedQuery.canMatchUuid) {
            if (candidate.id != ZERO_UUID && preparedQuery.matchesUuid(candidate.id)) return true
            val assetId = candidate.assetId
            if (assetId != null && assetId != ZERO_UUID && preparedQuery.matchesUuid(assetId)) return true
            if (candidate.creatorId != ZERO_UUID && preparedQuery.matchesUuid(candidate.creatorId)) return true
        }
        if (knownNames.isNotEmpty() && candidate.creatorId != ZERO_UUID) {
            if (knownNames[candidate.creatorId]?.contains(trimmedQuery, ignoreCase = true) == true) return true
        }
        return false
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
        knownNames: Map<UUID, String> = emptyMap(),
    ): List<InventoryItem> {
        val preparedQuery = PreparedInventoryQuery.from(query)
        val hasAssetTypes = assetTypes.isNotEmpty()
        val hasQuery = preparedQuery.isNotEmpty
        val needsResolve = hasAssetTypes || hasQuery
        val seen = HashSet<UUID>()
        val matches = ArrayList<InventoryItem>()
        for ((folderId, folderItems) in items) {
            if (isLibraryFolder(folderId)) continue
            for (item in folderItems) {
                if (!seen.add(item.id)) continue
                if (isLibraryItem(item)) continue
                if (isItemInTrash(item)) continue
                if (minCreationDateSec > 0 && item.creationDate < minCreationDateSec) continue
                val resolved = if (needsResolve) resolveItem(item) else item
                if (hasAssetTypes && effectiveAssetTypeForResolved(resolved) !in assetTypes) continue
                if (hasQuery && !matchesSearchQuery(item, preparedQuery, knownNames, resolved)) {
                    continue
                }
                matches.add(item)
            }
        }
        return sortItems(matches, sortOrder)
    }

    /**
     * Searches across all loaded items in all loaded folders matching [query] by raw or resolved
     * `AT_LINK` target name, description, UUID fields, or cached creator name in [knownNames].
     * Excludes items inside Trash unless [includeTrash] is true, and optionally filters by
     * [assetTypes] using [effectiveAssetType] so `AT_LINK` items match their target type.
     */
    fun searchItems(
        query: String,
        assetTypes: Set<Int>? = null,
        includeTrash: Boolean = false,
        sortOrder: InventorySortOrder = InventorySortOrder.NAME_ASC,
        knownNames: Map<UUID, String> = emptyMap(),
    ): List<InventoryItem> = searchItems(
        preparedQuery = PreparedInventoryQuery.from(query),
        assetTypes = assetTypes,
        includeTrash = includeTrash,
        sortOrder = sortOrder,
        knownNames = knownNames,
    )

    /**
     * Searches across all loaded items using a pre-parsed [preparedQuery], resolving `AT_LINK`
     * chains at most once per candidate item.
     */
    fun searchItems(
        preparedQuery: PreparedInventoryQuery,
        assetTypes: Set<Int>? = null,
        includeTrash: Boolean = false,
        sortOrder: InventorySortOrder = InventorySortOrder.NAME_ASC,
        knownNames: Map<UUID, String> = emptyMap(),
    ): List<InventoryItem> {
        if (preparedQuery.isEmpty) return emptyList()
        val excludedTrash = if (includeTrash || trashFolderIdCached == null) emptySet() else trashSubtreeIds
        val hasAssetTypes = !assetTypes.isNullOrEmpty()
        val seen = HashSet<UUID>()
        val matches = ArrayList<InventoryItem>()
        for ((folderId, folderItems) in items) {
            if (isLibraryFolder(folderId)) continue
            for (item in folderItems) {
                if (isLibraryItem(item)) continue
                if (item.parentId in excludedTrash) continue
                val resolved = resolveItem(item)
                if (hasAssetTypes && effectiveAssetTypeForResolved(resolved) !in assetTypes) continue
                if (matchesSearchQuery(item, preparedQuery, knownNames, resolved) && seen.add(item.id)) {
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
        private val ZERO_UUID = UUID(0L, 0L)

        /** True when [assetType] is an attachable object (`6`) or mesh (`49`). */
        fun isAttachableAssetType(assetType: Int): Boolean = assetType == 6 || assetType == 49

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

/** A writable personal landmark folder destination eligible for saving or moving landmarks. */
data class LandmarkDestinationFolder(
    val folderId: UUID,
    val name: String,
    val path: String,
    val depth: Int,
)

/** Hierarchical node representing a landmark folder (or the virtual `Other Folders` group). */
data class LandmarkFolderNode(
    val folderId: UUID?,
    val name: String,
    val path: String,
    val depth: Int,
    val isVirtualOther: Boolean = false,
    val isLoaded: Boolean = true,
    val directLandmarks: List<InventoryItem> = emptyList(),
    val subfolders: List<LandmarkFolderNode> = emptyList(),
) {
    val totalLandmarkCount: Int
        get() = directLandmarks.size + subfolders.sumOf { it.totalLandmarkCount }
}

/** Hierarchical landmark folder tree extracted from [InventoryState]. */
data class LandmarkFolderTree(
    val rootFolderId: UUID?,
    val rootLandmarks: List<InventoryItem> = emptyList(),
    val subfolders: List<LandmarkFolderNode> = emptyList(),
    val otherFoldersNode: LandmarkFolderNode? = null,
    val folderPathByItemId: Map<UUID, String> = emptyMap(),
    val destinationFolders: List<LandmarkDestinationFolder> = emptyList(),
) {
    val isEmpty: Boolean
        get() = rootLandmarks.isEmpty() && subfolders.isEmpty() && otherFoldersNode == null
}

/** Sort order for displaying inventory items. */
enum class InventorySortOrder {
    NAME_ASC,
    NEWEST_FIRST,
}

/**
 * Pre-parsed inventory search query reused across all candidate items in a single search pass.
 *
 * Precomputes whether [trimmed] can possibly match a canonical 36-character UUID substring
 * (`8-4-4-4-12` ASCII hex digits with hyphens at positions 8, 13, 18, and 23) and matches UUID
 * bits directly against [UUID.mostSignificantBits] and [UUID.leastSignificantBits] with zero
 * string allocations.
 */
class PreparedInventoryQuery private constructor(
    val trimmed: String,
    private val validUuidStartMask: Long,
) {
    val isEmpty: Boolean
        get() = trimmed.isEmpty()

    val isNotEmpty: Boolean
        get() = trimmed.isNotEmpty()

    val canMatchUuid: Boolean
        get() = validUuidStartMask != 0L

    /**
     * Returns true when the canonical lowercase string form of [uuid] would contain [trimmed]
     * case-insensitively, comparing directly against [UUID.mostSignificantBits] and
     * [UUID.leastSignificantBits] without allocating a string.
     */
    fun matchesUuid(uuid: UUID): Boolean {
        var mask = validUuidStartMask
        if (mask == 0L) return false
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        val len = trimmed.length
        while (mask != 0L) {
            val start = mask.countTrailingZeroBits()
            mask = mask and (mask - 1L)
            var matched = true
            for (i in 0 until len) {
                val shift = UUID_POS_SHIFTS[start + i]
                if (shift < 0) continue
                val expectedNibble = hexNibble(trimmed[i])
                val actualNibble =
                    if (shift < 64) {
                        ((msb ushr shift) and 0xFL).toInt()
                    } else {
                        ((lsb ushr (shift - 64)) and 0xFL).toInt()
                    }
                if (actualNibble != expectedNibble) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    override fun equals(other: Any?): Boolean = this === other || (other is PreparedInventoryQuery && trimmed == other.trimmed)

    override fun hashCode(): Int = trimmed.hashCode()

    override fun toString(): String = "PreparedInventoryQuery(trimmed=$trimmed, canMatchUuid=$canMatchUuid)"

    companion object {
        private const val CANONICAL_UUID_LENGTH = 36

        /**
         * Maps each canonical UUID character position `0..35` to:
         * - `-1` for canonical hyphen positions (`8, 13, 18, 23`)
         * - `0..60` for the right-shift into `UUID.mostSignificantBits`
         * - `64..124` for `64 + right-shift` into `UUID.leastSignificantBits`
         */
        private val UUID_POS_SHIFTS = IntArray(CANONICAL_UUID_LENGTH) { pos ->
            when (pos) {
                in 0..7 -> (15 - pos) * 4
                8 -> -1
                in 9..12 -> (16 - pos) * 4
                13 -> -1
                in 14..17 -> (17 - pos) * 4
                18 -> -1
                in 19..22 -> 64 + (34 - pos) * 4
                23 -> -1
                else -> 64 + (35 - pos) * 4
            }
        }

        private fun hexNibble(c: Char): Int = when (c) {
            in '0'..'9' -> c.code - '0'.code
            in 'a'..'f' -> c.code - 'a'.code + 10
            in 'A'..'F' -> c.code - 'A'.code + 10
            else -> -1
        }

        /** Pre-parses [rawQuery] by trimming whitespace and computing valid canonical UUID alignments. */
        fun from(rawQuery: String): PreparedInventoryQuery {
            val trimmed = rawQuery.trim()
            val len = trimmed.length
            if (len == 0 || len > CANONICAL_UUID_LENGTH) {
                return PreparedInventoryQuery(trimmed, 0L)
            }
            for (i in 0 until len) {
                val c = trimmed[i]
                if (c != '-' && hexNibble(c) < 0) {
                    return PreparedInventoryQuery(trimmed, 0L)
                }
            }
            var mask = 0L
            val maxStart = CANONICAL_UUID_LENGTH - len
            for (start in 0..maxStart) {
                var aligns = true
                for (i in 0 until len) {
                    val isQueryHyphen = trimmed[i] == '-'
                    val isUuidHyphen = UUID_POS_SHIFTS[start + i] < 0
                    if (isQueryHyphen != isUuidHyphen) {
                        aligns = false
                        break
                    }
                }
                if (aligns) {
                    mask = mask or (1L shl start)
                }
            }
            return PreparedInventoryQuery(trimmed, mask)
        }
    }
}

/** Aggregated result of a bulk inventory mutation (move, trash, wear/add, detach, share). */
data class BulkInventoryResult(
    val succeeded: Int,
    val failed: Int,
    val failedIds: Set<UUID> = emptySet(),
    val errors: List<String> = emptyList(),
    val outfitFailures: List<OutfitActionResult> = emptyList(),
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

    /** Abandon/release group-owned land (`GP_LAND_RELEASE = 0x1 << 13`). */
    const val GP_LAND_RELEASE: Long = 1L shl 13

    /** Set parcel sale price and authorized buyer for group-owned land (`GP_LAND_SET_SALE_INFO = 0x1 << 14`). */
    const val GP_LAND_SET_SALE_INFO: Long = 1L shl 14

    /** Subdivide and join group-owned land parcels (`GP_LAND_DIVIDE_JOIN = 0x1 << 15`). */
    const val GP_LAND_DIVIDE_JOIN: Long = 1L shl 15

    /** Deed objects to group (`GP_OBJECT_DEED = 0x1 << 36`). */
    const val GP_OBJECT_DEED: Long = 1L shl 36

    /** Moderate group chat and voice sessions (`GP_SESSION_MODERATOR = 0x1 << 37`). */
    const val SESSION_MODERATE: Long = 1L shl 37

    /** View group L$ accounting summary, details, and sales/transaction logs (`GP_ACCOUNTING_ACCOUNTABLE = 0x1 << 40`). */
    const val GP_ACCOUNTING_ACCOUNTABLE: Long = 1L shl 40
    const val NOTICES_SEND: Long = 1L shl 42
    const val NOTICES_RECEIVE: Long = 1L shl 43

    /**
     * Manage the group ban list (`GP_GROUP_BAN_ACCESS = 0x1LL << 51` in
     * official `roles_constants.h`; bit 47 is `GP_MEMBER_VISIBLE_IN_DIR`,
     * which must not read as ban access).
     */
    const val GROUP_BAN_ACCESS: Long = 1L shl 51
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

    /** True when the resident holds the `GP_OBJECT_DEED` ability to deed objects to this group. */
    val canDeedObjectsToGroup: Boolean get() = (powers and GroupPowers.GP_OBJECT_DEED) != 0L
}

/**
 * Second Life group power bitmasks (`llgroupmgr.h`) that authorize land/parcel management
 * on group-owned parcels.
 */
object ParcelGroupPowers {
    // Bit positions are official roles_constants.h GP_LAND_* values
    // (secondlife/viewer); the land block is not sequential from 15.
    const val LAND_CHANGE_IDENTITY = 1L shl 18
    const val LAND_SET_LANDING_POINT = 1L shl 19
    const val LAND_CHANGE_MEDIA = 1L shl 20
    const val LAND_EDIT = 1L shl 21
    const val LAND_OPTIONS = 1L shl 22
    const val LAND_ALLOW_EDIT_LAND = 1L shl 23
    const val LAND_ALLOW_FLY = 1L shl 24
    const val LAND_ALLOW_CREATE = 1L shl 25
    const val LAND_ALLOW_LANDMARK = 1L shl 26
    const val LAND_ALLOW_SET_HOME = 1L shl 28
    const val LAND_MANAGE_ALLOWED = 1L shl 29
    const val LAND_MANAGE_BANNED = 1L shl 30
    const val LAND_MANAGE_PASSES = 1L shl 31
    const val LAND_ADMIN = 1L shl 32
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

/**
 * Returns true when [selfId] is authorized to list, edit, or cancel a parcel sale on [parcel]:
 * - Godlike agents
 * - Direct individual parcel owners (`!parcel.isGroupOwned && parcel.ownerId == selfId`)
 * - Members of the owning group who hold `GroupPowers.GP_LAND_SET_SALE_INFO`
 */
fun canSetParcelSale(
    parcel: ParcelInfo?,
    selfId: UUID?,
    groups: List<GroupInfo>,
    isGodlike: Boolean = false,
): Boolean {
    if (parcel == null || parcel.localId < 0) return false
    if (isGodlike) return true
    if (selfId == null || (selfId.mostSignificantBits == 0L && selfId.leastSignificantBits == 0L)) return false
    val owner = parcel.ownerId ?: return false
    if (owner.mostSignificantBits == 0L && owner.leastSignificantBits == 0L) return false
    if (!parcel.isGroupOwned && owner == selfId) return true
    val owningGroup = groups.firstOrNull { it.id == owner } ?: return false
    return GroupPowers.hasPower(owningGroup.powers, GroupPowers.GP_LAND_SET_SALE_INFO)
}

/**
 * Returns true when [selfId] is authorized to permanently abandon/release [parcel]:
 * - Godlike agents
 * - Direct individual parcel owners (`!parcel.isGroupOwned && parcel.ownerId == selfId`)
 * - Members of the owning group who hold `GroupPowers.GP_LAND_RELEASE`
 */
fun canReleaseParcel(
    parcel: ParcelInfo?,
    selfId: UUID?,
    groups: List<GroupInfo>,
    isGodlike: Boolean = false,
): Boolean {
    if (parcel == null || parcel.localId < 0) return false
    if (isGodlike) return true
    if (selfId == null || (selfId.mostSignificantBits == 0L && selfId.leastSignificantBits == 0L)) return false
    val owner = parcel.ownerId ?: return false
    if (owner.mostSignificantBits == 0L && owner.leastSignificantBits == 0L) return false
    if (!parcel.isGroupOwned && owner == selfId) return true
    val owningGroup = groups.firstOrNull { it.id == owner } ?: return false
    return GroupPowers.hasPower(owningGroup.powers, GroupPowers.GP_LAND_RELEASE)
}

/**
 * Returns true when [selfId] is authorized to subdivide or join [parcel]:
 * - Godlike agents
 * - Estate owners of the current region
 * - Direct individual parcel owners (`!parcel.isGroupOwned && parcel.ownerId == selfId`)
 * - Members of the owning group who hold `GroupPowers.GP_LAND_DIVIDE_JOIN`
 */
fun canDivideOrJoinParcel(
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
    if (!parcel.isGroupOwned && owner == selfId) return true
    val owningGroup = groups.firstOrNull { it.id == owner } ?: return false
    return GroupPowers.hasPower(owningGroup.powers, GroupPowers.GP_LAND_DIVIDE_JOIN)
}

data class ParcelInfo(
    val localId: Int,
    val name: String,
    val description: String,
    val areaSqm: Int,
    val ownerId: UUID?,
    val maxPrims: Int?,
    val totalPrims: Int?,
    val ownerPrims: Int? = null,
    val groupPrims: Int? = null,
    val otherPrims: Int? = null,
    val tempPrims: Int? = null,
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
    /** Global parcel UUID when provided by the simulator (`ParcelProperties.ParcelID` or `RemoteParcelRequest`). */
    val parcelId: UUID? = null,
    /** When true, visitors cannot see the parcel's music stream URL (`MediaData.ObscureMusic`). */
    val obscureMusic: Boolean = false,
    /** When true, visitors cannot see the parcel's media URL (`MediaData.ObscureMedia`). */
    val obscureMedia: Boolean = false,
    /** Second Life parcel search directory category byte code (`ParcelProperties.Category` / `LLParcel::ECategory`). */
    val category: Int = 0,
    /** Place snapshot texture UUID shown in search and About Land (`ParcelProperties.SnapshotID`). */
    val snapshotId: UUID? = null,
)

/** Official Second Life parcel search directory categories (`LLParcel::ECategory`). */
enum class ParcelCategory(
    val code: Int,
    val label: String,
) {
    NONE(0, "None"),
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
        fun fromCode(code: Int): ParcelCategory = entries.firstOrNull { it.code == code } ?: NONE
    }
}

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

    /** Sale listing fields only: `FOR_SALE` parcel flag, sale price, and authorized buyer UUID. */
    const val SALE: Long = PARCEL_FLAGS or SALE_PRICE or AUTH_BUYER_ID

    /** Access and pass fields only: parcel flags, pass price (L$), and pass duration (hours). */
    const val ACCESS: Long = PARCEL_FLAGS or PASS_PRICE or PASS_HOURS

    /** Entry pass selling fields only: `USE_PASS_LIST` parcel flag, pass price, and pass duration in hours. */
    const val PASS: Long = PARCEL_FLAGS or PASS_PRICE or PASS_HOURS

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

/** Official Second Life ParcelFlags bits (`indra/llinventory/llparcelflags.h`). */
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
    const val SHOW_DIRECTORY = 0x00001000L
    const val ALLOW_DEED_TO_GROUP = 0x00002000L
    const val SOUND_LOCAL = 0x00008000L
    const val RESTRICT_PUSHOBJECT = 0x00200000L
    const val DENY_ANONYMOUS = 0x00400000L
    const val ALLOW_GROUP_SCRIPTS = 0x02000000L
    const val CREATE_GROUP_OBJECTS = 0x04000000L
    const val ALLOW_ALL_OBJECT_ENTRY = 0x08000000L
    const val ALLOW_GROUP_OBJECT_ENTRY = 0x10000000L
    const val ALLOW_VOICE_CHAT = 0x20000000L
    const val USE_ESTATE_VOICE_CHAN = 0x40000000L
    const val DENY_AGEUNVERIFIED = 0x80000000L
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

/** Report type for Second Life `LandStatRequest` / `LandStatReply` (`Low 421` / `Low 422`). */
enum class LandStatReportType(val code: Long) {
    TOP_SCRIPTS(0L),
    TOP_COLLIDERS(1L),
    ;

    companion object {
        fun fromCode(code: Long): LandStatReportType = entries.firstOrNull { it.code == code } ?: TOP_SCRIPTS
    }
}

/** Request flag bitmask constants for `LandStatRequest` (`Low 421`). */
object LandStatRequestFlags {
    const val NONE: Long = 0L
    const val FILTER_BY_PARCEL: Long = 1L
    const val FILTER_BY_OWNER: Long = 2L
    const val FILTER_BY_OBJECT: Long = 4L
    const val FILTER_BY_PARCEL_NAME: Long = 8L
}

/** One scripted or colliding object row returned by `LandStatReply` (`Low 422`). */
data class LandStatEntry(
    val taskLocalId: Long,
    val taskId: UUID,
    val locationX: Float,
    val locationY: Float,
    val locationZ: Float,
    val score: Float,
    val taskName: String,
    val ownerName: String,
    val timeStamp: Float? = null,
    val monoScore: Float? = null,
    val publicUrls: Int? = null,
)

/** Reactive state for the active estate Top Scripts / Top Colliders inspection in [ViewerSession]. */
data class LandStatReportState(
    val reportType: LandStatReportType = LandStatReportType.TOP_SCRIPTS,
    val requestFlags: Long = LandStatRequestFlags.NONE,
    val entries: List<LandStatEntry> = emptyList(),
    val totalObjectCount: Int = 0,
    val isLoading: Boolean = false,
    val hasReceivedReply: Boolean = false,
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

/** Live participant state reported by `ChatterBoxSessionAgentListUpdates` for a group chat session. */
data class GroupSessionParticipant(
    val agentId: UUID,
    val name: String = "—",
    val isModerator: Boolean = false,
    val isTextMuted: Boolean = false,
    val isVoiceMuted: Boolean = false,
)

/** Result of a group chat moderation `ChatSessionRequest` (`"mute update"`). */
data class GroupModerationResult(
    val ok: Boolean,
    val errorMessage: String? = null,
)

/**
 * Evaluates whether the local resident has moderation authority for [groupId], either via the
 * simulator's live `is_moderator` flag in [liveRoster] or via [GroupPowers.SESSION_MODERATE] on
 * the resident's [GroupInfo].
 */
fun isLocalGroupModerator(
    groupId: UUID,
    selfId: UUID?,
    groups: List<GroupInfo>,
    liveRoster: Map<UUID, GroupSessionParticipant>,
): Boolean {
    if (selfId != null && liveRoster[selfId]?.isModerator == true) return true
    val group = groups.firstOrNull { it.id == groupId }
    return group?.hasPower(GroupPowers.SESSION_MODERATE) == true
}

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
    /** True when the dialog originated from an object worn on one of the local avatar's HUD slots. */
    val isFromWornHud: Boolean = false,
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

/** A decoded `ScriptTeleportRequest` (`Low 195` / `llMapDestination`) event emitted for the World Map. */
data class ScriptTeleportRequestEvent(
    val objectName: String,
    val simName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val lookAtX: Float = 0f,
    val lookAtY: Float = 0f,
    val lookAtZ: Float = 0f,
) {
    fun toSlurlDestination(): app.linkpoint.core.tools.SlurlDestination = app.linkpoint.core.tools.SlurlDestination(
        region = simName,
        x = x,
        y = y,
        z = z,
    )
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
    const val CODE_INVALID_TELEPORT = "invalid_tport"
    const val CODE_LANDMARK_NOT_FOUND = "landmark_not_found"
    const val CODE_REGION_FULL = "region_full"
    const val CODE_PARCEL_FULL = "parcel_full"
    const val CODE_REGION_RESTARTING = "region_restarting"
    const val CODE_ACCESS_DENIED = "access_denied"
    const val CODE_MATURITY_RESTRICTED = "maturity_restricted"
    const val CODE_PAYMENT_INFO_REQUIRED = "payment_info_required"
    const val CODE_IN_PROGRESS = "in_progress"
    const val CODE_CANCELLED = "cancelled"
    const val CODE_NO_RESPONSE = "no_response"
    const val CODE_COULDNT_START = "couldnt_start_teleport"
    const val CODE_TOO_MANY_REQUESTS = "too_many_requests"
    const val CODE_NO_HOME = "no_home"
    const val CODE_CANNOT_TELEPORT_SITTING = "cannot_teleport_while_sitting"

    data class ClassifiedFailure(
        val message: String,
        val reasonCode: String? = null,
        val expectedUserError: Boolean = false,
    )

    private val expectedServerProseFragments = listOf(
        "destination region is full",
        "region is full",
        "target region is full",
        "parcel is full",
        "could not find teleport destination",
        "unable to locate teleport destination",
        "destination is offline",
        "region is offline",
        "region is currently offline",
        "region is restarting",
        "destination is restarting",
        "region is shutting down",
        "teleport refused",
        "you are banned",
        "not allowed to enter",
        "not allowed to teleport",
        "do not have access",
        "don't have access",
        "no access to",
        "access to this region",
        "access to the parcel",
        "maturity rating",
        "age verification",
        "payment info",
        "too many teleports",
        "cannot teleport",
        "cannot teleport while sitting",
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
            "region_not_found",
            "destination_not_found",
            "no_region",
            "teleportnohost",
            -> ClassifiedFailure(
                message = "Unable to locate teleport destination. The region may be offline or no longer exists.",
                reasonCode = CODE_NO_HOST,
                expectedUserError = true,
            )

            "invalid_tport",
            "invalid_teleport",
            "teleport_invalid",
            -> ClassifiedFailure(
                message = "Problem encountered processing your teleport request. Please try again, or log out and back in if the issue persists.",
                reasonCode = CODE_INVALID_TELEPORT,
                expectedUserError = true,
            )

            "could_not_find_landmark",
            "no_landmark",
            "landmark_not_found",
            "invalid_landmark",
            "bad_landmark",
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

            "parcel_full",
            "parcel_at_capacity",
            -> ClassifiedFailure(
                message = "The destination parcel is full.",
                reasonCode = CODE_PARCEL_FULL,
                expectedUserError = true,
            )

            "region_restarting",
            "region_shutting_down",
            "sim_restarting",
            "restarting",
            -> ClassifiedFailure(
                message = "The destination region is restarting. Please try again in a few minutes.",
                reasonCode = CODE_REGION_RESTARTING,
                expectedUserError = true,
            )

            "noaccess_tport",
            "no_access_tport",
            "noaccess_teleport",
            "no_access",
            "banned",
            "estate_banned",
            "parcel_banned",
            "blocked",
            "telehub_blocked",
            "access_denied",
            "access_list",
            "not_on_access_list",
            "parcel_access_denied",
            "region_access_denied",
            "estate_access_denied",
            "god_only",
            "linden_only",
            -> ClassifiedFailure(
                message = "Access to the teleport destination is restricted.",
                reasonCode = CODE_ACCESS_DENIED,
                expectedUserError = true,
            )

            "maturity",
            "too_young",
            "age_restricted",
            "maturity_restricted",
            "adult_only",
            "moderate_only",
            "age_verified_required",
            "maturity_mismatch",
            "account_maturity",
            -> ClassifiedFailure(
                message = "Your account maturity settings do not allow access to this destination.",
                reasonCode = CODE_MATURITY_RESTRICTED,
                expectedUserError = true,
            )

            "payment_info_required",
            "no_payment_info",
            "payment_required",
            "payment_info_on_file_required",
            "piof_required",
            -> ClassifiedFailure(
                message = "The destination requires payment information on file.",
                reasonCode = CODE_PAYMENT_INFO_REQUIRED,
                expectedUserError = true,
            )

            "busy",
            "busy_tport",
            "in_progress",
            "teleport_in_progress",
            "already_teleporting",
            -> ClassifiedFailure(
                message = "Another teleport is already in progress.",
                reasonCode = CODE_IN_PROGRESS,
                expectedUserError = true,
            )

            "cancelled",
            "canceled",
            "teleport_cancelled",
            "teleport_canceled",
            "user_cancelled",
            "user_canceled",
            -> ClassifiedFailure(
                message = "Teleport was cancelled.",
                reasonCode = CODE_CANCELLED,
                expectedUserError = true,
            )

            "no_response",
            "no_reply",
            "destination_no_response",
            -> ClassifiedFailure(
                message = "The destination region did not respond to the teleport request.",
                reasonCode = CODE_NO_RESPONSE,
                expectedUserError = true,
            )

            "couldnt_start_teleport",
            "could_not_start_teleport",
            "failed_to_start_teleport",
            "cant_tport_initiate",
            "cannot_start_teleport",
            "no_tport",
            -> ClassifiedFailure(
                message = "Unable to start teleport. Please try again in a moment.",
                reasonCode = CODE_COULDNT_START,
                expectedUserError = true,
            )

            "too_many_requests",
            "teleport_throttled",
            "rate_limited",
            "toofast_tport",
            "too_fast_tport",
            "throttle_tport",
            "too_many_teleports",
            -> ClassifiedFailure(
                message = "Too many teleport requests. Please wait a moment and try again.",
                reasonCode = CODE_TOO_MANY_REQUESTS,
                expectedUserError = true,
            )

            "no_home",
            "home_not_set",
            "no_home_location",
            -> ClassifiedFailure(
                message = "You do not have a home location set.",
                reasonCode = CODE_NO_HOME,
                expectedUserError = true,
            )

            "sitting",
            "cannot_teleport_while_sitting",
            "avatar_sitting",
            -> ClassifiedFailure(
                message = "You cannot teleport while sitting. Stand up and try again.",
                reasonCode = CODE_CANNOT_TELEPORT_SITTING,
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
    /** Region grid coordinates (region index, not metres) from the region handle. */
    val gridX: Int get() = ((regionHandle ushr 32) / 256).toInt()
    val gridY: Int get() = ((regionHandle and 0xFFFFFFFFL) / 256).toInt()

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

/** Resident decision for an incoming Second Life Experience permission prompt. */
enum class ExperiencePermissionDecision {
    ALLOW,
    IGNORE,
    BLOCK,
}

/** Management action submitted to the `UpdateAgentExperiences` capability. */
enum class AgentExperienceAction {
    ALLOW,
    BLOCK,
    FORGET,
}

/**
 * Metadata summary for a Second Life Experience fetched from the `GetExperienceInfo` capability.
 */
data class ExperienceSummary(
    val experienceId: UUID,
    val name: String,
    val description: String = "",
    val ownerId: UUID? = null,
    val ownerName: String = "",
    val groupId: UUID? = null,
    val logoId: UUID? = null,
    val maturity: Int = 0,
    val properties: Int = 0,
    val slurl: String = "",
) {
    /** Human-readable maturity rating label derived from Second Life sim access codes (13/21/42). */
    val maturityLabel: String
        get() = when (maturity) {
            13 -> "General"
            21 -> "Moderate"
            42 -> "Adult"
            else -> "—"
        }
}

/**
 * Bitmask flags used in Second Life `ParcelAccessListRequest`, `ParcelAccessListReply`,
 * and `ParcelAccessListUpdate` UDP messages (`llparcel.h`).
 */
object ParcelAccessFlags {
    const val ACCESS: Long = 1L // AL_ACCESS (1 << 0)
    const val BAN: Long = 2L // AL_BAN (1 << 1)
    const val ALLOW_EXPERIENCE: Long = 8L // AL_ALLOW_EXPERIENCE (1 << 3)
    const val BLOCK_EXPERIENCE: Long = 16L // AL_BLOCK_EXPERIENCE (1 << 4)
}

/**
 * Session-scoped state for a resident's allowed and blocked Second Life Experiences,
 * synced lazily via `AgentExperiences` and enriched via cached `GetExperienceInfo` lookups.
 */
data class AgentExperiencesState(
    val allowedIds: List<UUID> = emptyList(),
    val blockedIds: List<UUID> = emptyList(),
    val summaries: Map<UUID, ExperienceSummary> = emptyMap(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val capabilitiesAvailable: Boolean = false,
    val canManage: Boolean = false,
)

/**
 * Session-scoped state for parcel-level Allowed and Blocked Second Life Experiences,
 * synced via `ParcelAccessListRequest`/`Reply` (`AL_ALLOW_EXPERIENCE` / `AL_BLOCK_EXPERIENCE`)
 * and enriched through the shared `GetExperienceInfo` cache.
 */
data class ParcelExperiencesState(
    val parcelLocalId: Int = -1,
    val allowedIds: List<UUID> = emptyList(),
    val blockedIds: List<UUID> = emptyList(),
    val summaries: Map<UUID, ExperienceSummary> = emptyMap(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val capabilitiesAvailable: Boolean = false,
    val findByNameAvailable: Boolean = false,
)

/**
 * Session-scoped state for region/estate-level Key (`trusted`), Allowed, and Blocked Second Life
 * Experiences, synced via the `RegionExperiences` HTTP capability and enriched through the shared
 * `GetExperienceInfo` cache.
 */
data class RegionExperiencesState(
    val keyIds: List<UUID> = emptyList(),
    val allowedIds: List<UUID> = emptyList(),
    val blockedIds: List<UUID> = emptyList(),
    val summaries: Map<UUID, ExperienceSummary> = emptyMap(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val capabilitiesAvailable: Boolean = false,
    val findByNameAvailable: Boolean = false,
)

/**
 * Incoming Second Life Experience permission request delivered via `EventQueueGet`
 * (`ExperiencePermissionRequest`), optionally enriched asynchronously via `GetExperienceInfo`.
 */
data class ExperiencePermissionPrompt(
    val experienceId: UUID,
    val objectId: UUID? = null,
    val objectName: String = "",
    val ownerId: UUID? = null,
    val ownerName: String = "",
    val experienceName: String = "",
    val description: String = "",
    val permissionMessage: String = "",
    val summary: ExperienceSummary? = null,
    val receivedAt: Long = System.currentTimeMillis(),
) {
    /** Resolved Experience title, falling back to the raw object name or Experience UUID. */
    val displayTitle: String
        get() = summary?.name?.takeIf { it.isNotBlank() }
            ?: experienceName.takeIf { it.isNotBlank() }
            ?: objectName.takeIf { it.isNotBlank() }
            ?: experienceId.toString()

    /** Resolved Experience owner name, or "—" when unknown. */
    val displayOwner: String
        get() = summary?.ownerName?.takeIf { it.isNotBlank() }
            ?: ownerName.takeIf { it.isNotBlank() }
            ?: "—"

    /** Resolved Experience description or simulator-supplied permission explanation. */
    val displayDescription: String
        get() = summary?.description?.takeIf { it.isNotBlank() }
            ?: description.takeIf { it.isNotBlank() }
            ?: permissionMessage.takeIf { it.isNotBlank() }
            ?: ""

    /** Requesting scripted object name when provided by the simulator. */
    val displayObjectName: String
        get() = objectName.takeIf { it.isNotBlank() } ?: ""
}

/**
 * Active script control capture state updated from simulator `ScriptControlChange` (Low 189) packets.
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

/**
 * Per-bit reference counter for active script control holds across all 32 unsigned `AgentControl`
 * bits (`0..31`).
 *
 * `ScriptControlChange` (Low 193) packets carry no script ID, so overlapping scripts holding the
 * same control bits must be reference-counted per bit:
 * - A bit is present in [ScriptControlState.capturedMask] whenever its taken count is greater than `0`.
 * - A bit is present in [ScriptControlState.passOnMask] only when every holder of that bit passed
 *   controls through to the agent (`passedOnCount[bit] == takenCount[bit]`).
 *
 * Not thread-safe on its own; callers must synchronize access externally.
 */
class ScriptControlTracker {
    private val takenCount = IntArray(CONTROL_BIT_COUNT)
    private val passedOnCount = IntArray(CONTROL_BIT_COUNT)

    /** Apply one `ScriptControlChange` entry, updating per-bit take and pass-on counts. */
    fun apply(takeControls: Boolean, controls: Long, passToAgent: Boolean) {
        if (controls == 0L) return
        for (bit in 0 until CONTROL_BIT_COUNT) {
            val flag = 1L shl bit
            if ((controls and flag) == 0L) continue
            if (takeControls) {
                if (takenCount[bit] < Int.MAX_VALUE) {
                    takenCount[bit]++
                }
                if (passToAgent && passedOnCount[bit] < takenCount[bit]) {
                    passedOnCount[bit]++
                }
            } else {
                if (takenCount[bit] > 0) {
                    takenCount[bit]--
                }
                if (passToAgent && passedOnCount[bit] > 0) {
                    passedOnCount[bit]--
                }
                if (passedOnCount[bit] > takenCount[bit]) {
                    passedOnCount[bit] = takenCount[bit]
                }
            }
        }
    }

    /** Derive the current [ScriptControlState] bitmasks from the per-bit reference counts. */
    fun toState(): ScriptControlState {
        var captured = 0L
        var passOn = 0L
        for (bit in 0 until CONTROL_BIT_COUNT) {
            val taken = takenCount[bit]
            if (taken > 0) {
                val flag = 1L shl bit
                captured = captured or flag
                if (passedOnCount[bit] == taken) {
                    passOn = passOn or flag
                }
            }
        }
        return if (captured == 0L) {
            ScriptControlState.NONE
        } else {
            ScriptControlState(capturedMask = captured, passOnMask = passOn)
        }
    }

    /** Reset all per-bit take and pass-on counts to zero. */
    fun reset() {
        takenCount.fill(0)
        passedOnCount.fill(0)
    }

    /** Current total holder count for [bit] (`0..31`), or `0` if out of range. */
    fun takenCountForBit(bit: Int): Int = if (bit in 0 until CONTROL_BIT_COUNT) takenCount[bit] else 0

    /** Current pass-on holder count for [bit] (`0..31`), or `0` if out of range. */
    fun passedOnCountForBit(bit: Int): Int = if (bit in 0 until CONTROL_BIT_COUNT) passedOnCount[bit] else 0

    companion object {
        const val CONTROL_BIT_COUNT: Int = 32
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
    const val NET_TIME = 5
    const val SIM_OTHER_TIME = 6
    const val PHYSICS_TIME = 7
    const val AGENT_TIME = 8
    const val IMAGE_TIME = 9
    const val SCRIPTS_TIME = 10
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
    val frameTimeMs: Float? = null,
    val netTimeMs: Float? = null,
    val physicsTimeMs: Float? = null,
    val scriptsTimeMs: Float? = null,
    val agentTimeMs: Float? = null,
    val imageTimeMs: Float? = null,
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
        LAST_UPDATE_FORMATTER.format(Instant.ofEpochMilli(updatedAtMs).atZone(ZoneId.systemDefault()))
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

        private val LAST_UPDATE_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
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

/** Validation outcome for listing, updating, or canceling a parcel sale via `ParcelPropertiesUpdate`. */
sealed class ParcelSaleValidationResult {
    data class Valid(
        val salePrice: Int,
        val authBuyerId: UUID?,
        val isFreePublicSale: Boolean,
    ) : ParcelSaleValidationResult()

    data object NoParcelSelected : ParcelSaleValidationResult()

    data object NotAuthorized : ParcelSaleValidationResult()

    data object InvalidPrice : ParcelSaleValidationResult()

    data object MissingAuthorizedBuyer : ParcelSaleValidationResult()
}

/** Pure local validator for `SellLandModal` and `ViewerSession.setParcelForSale`. */
object ParcelSaleValidator {
    private val ZERO_UUID = UUID(0L, 0L)

    /** Parse a user-entered non-negative L$ sale price (allowing commas/spaces), or null if invalid. */
    fun parseSalePrice(raw: String): Int? {
        val cleaned = raw.trim().replace(",", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        val parsed = cleaned.toIntOrNull() ?: return null
        return parsed.takeIf { it >= 0 }
    }

    /** True when listing a parcel for L$ 0 to Anyone, which requires an inline warning before submission. */
    fun isFreeSaleToAnyone(
        salePrice: Int,
        authBuyerId: UUID?,
    ): Boolean = salePrice == 0 && (authBuyerId == null || authBuyerId == ZERO_UUID)

    /** Validate a parcel sale listing or sale cancellation request. */
    fun validateSale(
        parcel: ParcelInfo?,
        selfId: UUID?,
        groups: List<GroupInfo>,
        forSale: Boolean,
        salePrice: Int?,
        specificBuyer: Boolean = false,
        authBuyerId: UUID? = null,
        isGodlike: Boolean = false,
    ): ParcelSaleValidationResult {
        if (parcel == null || parcel.localId < 0) {
            return ParcelSaleValidationResult.NoParcelSelected
        }
        if (!canSetParcelSale(parcel = parcel, selfId = selfId, groups = groups, isGodlike = isGodlike)) {
            return ParcelSaleValidationResult.NotAuthorized
        }
        if (!forSale) {
            return ParcelSaleValidationResult.Valid(
                salePrice = 0,
                authBuyerId = null,
                isFreePublicSale = false,
            )
        }
        if (salePrice == null || salePrice < 0) {
            return ParcelSaleValidationResult.InvalidPrice
        }
        val normalizedBuyer = authBuyerId?.takeIf { it != ZERO_UUID }
        if (specificBuyer && normalizedBuyer == null) {
            return ParcelSaleValidationResult.MissingAuthorizedBuyer
        }
        val effectiveBuyer = if (specificBuyer) normalizedBuyer else null
        return ParcelSaleValidationResult.Valid(
            salePrice = salePrice,
            authBuyerId = effectiveBuyer,
            isFreePublicSale = isFreeSaleToAnyone(salePrice, effectiveBuyer),
        )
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
    val money: Int = 0,
)

/** Group-owned parcel entry returned by `PlacesReply` (Low 30). */
data class GroupParcelInfo(
    val ownerId: UUID,
    val name: String,
    val description: String = "",
    val actualArea: Int = 0,
    val billableArea: Int = 0,
    val flags: Int = 0,
    val globalX: Float = 0f,
    val globalY: Float = 0f,
    val globalZ: Float = 0f,
    val simName: String = "",
    val snapshotId: UUID = UUID(0L, 0L),
    val dwell: Float = 0f,
    val price: Int = 0,
    val parcelId: UUID = UUID(0L, 0L),
) {
    /** 64-bit simulator region handle derived from [globalX] and [globalY], or `0L` when unknown. */
    val regionHandle: Long
        get() {
            if (globalX <= 0f && globalY <= 0f) return 0L
            val gx = (globalX.toLong() / 256L) * 256L
            val gy = (globalY.toLong() / 256L) * 256L
            return (gx shl 32) or (gy and 0xFFFFFFFFL)
        }

    val localX: Float get() = if (globalX > 0f) globalX % 256f else 128f
    val localY: Float get() = if (globalY > 0f) globalY % 256f else 128f
    val localZ: Float get() = globalZ
}

/** Per-group parcel listing state assembled from `PlacesQuery` / `PlacesReply` (Low 29/30). */
data class GroupParcelsState(
    val groupId: UUID,
    val parcels: List<GroupParcelInfo> = emptyList(),
    val totalLandInUse: Int = 0,
    val loading: Boolean = false,
    val complete: Boolean = false,
    val hasReceivedReply: Boolean = false,
    val error: String? = null,
)

/** Sub-views inside the Group L$ Accounting section. */
enum class GroupAccountingSubView {
    PLANNING,
    DETAILS,
    SALES,
}

/** Weekly planning summary returned by `GroupAccountSummaryReply` (Low 354). */
data class GroupAccountSummary(
    val groupId: UUID,
    val requestId: UUID,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val balance: Int,
    val totalCredits: Int,
    val totalDebits: Int,
    val objectTaxCurrent: Int = 0,
    val lightTaxCurrent: Int = 0,
    val landTaxCurrent: Int = 0,
    val groupTaxCurrent: Int = 0,
    val parcelDirFeeCurrent: Int = 0,
    val objectTaxEstimate: Int = 0,
    val lightTaxEstimate: Int = 0,
    val landTaxEstimate: Int = 0,
    val groupTaxEstimate: Int = 0,
    val parcelDirFeeEstimate: Int = 0,
    val nonExemptMembers: Int = 0,
    val lastTaxDate: String = "",
    val taxDate: String = "",
) {
    /** Combined land tax and parcel directory listing fees for the current interval. */
    val landAndDirectoryFeesCurrent: Int get() = landTaxCurrent + parcelDirFeeCurrent

    /** Total estimated liabilities for the upcoming tax date. */
    val totalEstimatedLiabilities: Int
        get() = objectTaxEstimate + lightTaxEstimate + landTaxEstimate + groupTaxEstimate + parcelDirFeeEstimate

    /** Projected L$ stipend per non-exempt member, or `null` when [nonExemptMembers] is not positive. */
    val projectedStipendPerMember: Int?
        get() = if (nonExemptMembers > 0) (balance - totalEstimatedLiabilities) / nonExemptMembers else null
}

/** Single line item in `GroupAccountDetailsReply` (Low 356). */
data class GroupAccountDetailEntry(
    val description: String,
    val amount: Int,
)

/** Itemized accounting breakdown returned by `GroupAccountDetailsReply` (Low 356). */
data class GroupAccountDetails(
    val groupId: UUID,
    val requestId: UUID,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val items: List<GroupAccountDetailEntry> = emptyList(),
)

/** Single transaction entry in `GroupAccountTransactionsReply` (Low 358). */
data class GroupAccountTransaction(
    val time: String,
    val user: String,
    val type: Int,
    val item: String,
    val amount: Int,
)

/** Group sales/payout transaction log returned by `GroupAccountTransactionsReply` (Low 358). */
data class GroupAccountTransactions(
    val groupId: UUID,
    val requestId: UUID,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val items: List<GroupAccountTransaction> = emptyList(),
)

/** Typed outcome of a `SetGroupContribution` (Low 369) submission attempt. */
sealed interface GroupContributionResult {
    /** The `SetGroupContribution` packet was sent to the simulator. */
    data object Submitted : GroupContributionResult

    /** The requested contribution was negative and rejected locally without sending a packet. */
    data object InvalidAmount : GroupContributionResult

    /** The session was disconnected or reconnecting so the packet could not be sent. */
    data object NotConnected : GroupContributionResult
}

/** Per-group L$ accounting state managed by `GroupLandAccountingController`. */
data class GroupAccountingState(
    val groupId: UUID,
    val intervalDays: Int = 7,
    val currentInterval: Int = 0,
    val summary: GroupAccountSummary? = null,
    val details: GroupAccountDetails? = null,
    val transactions: GroupAccountTransactions? = null,
    val loadingSummary: Boolean = false,
    val loadingDetails: Boolean = false,
    val loadingTransactions: Boolean = false,
    val summaryError: String? = null,
    val detailsError: String? = null,
    val transactionsError: String? = null,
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
    val truncated: Boolean = false,
    val totalContribution: Int? = null,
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
) {
    val attachmentTypeLabel: String?
        get() = if (hasAttachment) PendingOffer.assetTypeLabelFor(assetType) else null
}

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
    val ownerId: UUID? = null,
    val baseMask: Long = 0L,
    val groupMask: Long = 0L,
    val everyoneMask: Long = 0L,
    val groupId: UUID? = null,
) {
    val isScript: Boolean get() = assetType == 10
    val isNotecard: Boolean get() = assetType == 7

    /** True when the owner permission mask grants modify (`PERM_MODIFY = 0x4000L`). */
    val canModify: Boolean get() = (ownerMask and InventoryPermissions.PERM_MODIFY) != 0L
    val typeLabel: String get() =
        when (assetType) {
            0 -> "Texture"
            1 -> "Sound"
            2 -> "Calling Card"
            3 -> "Landmark"
            4 -> "Legacy Script"
            5 -> "Clothing"
            6 -> "Object"
            7 -> "Notecard"
            8 -> "Folder"
            10 -> "LSL Script"
            11 -> "LSL Bytecode"
            12 -> "Texture (TGA)"
            13 -> "Body Part"
            15 -> "Snapshot"
            17 -> "Sound (WAV)"
            18 -> "Image (TGA)"
            19 -> "Image (JPEG)"
            20 -> "Animation"
            21 -> "Gesture"
            22 -> "Simstate"
            24 -> "Link"
            25 -> "Folder Link"
            49 -> "Mesh"
            56 -> "Settings"
            57 -> "Material"
            else -> "Asset ($assetType)"
        }
}

/** High-level scripting language family supported by the mobile script studio. */
enum class ScriptLanguage {
    LSL,
    SLUA,
}

/**
 * Compiler/runtime target serialized in `UpdateScriptTask` and `UpdateScriptAgent` LLSD payloads.
 *
 * `SLUA` serializes as `"luau"` by default (or `"slua"` when explicitly advertised by the
 * simulator's `SimulatorFeatures`), while `MONO` and `LSL2` preserve legacy `"mono"` and `"lsl2"`.
 */
enum class ScriptTarget(
    val wireValue: String,
    val language: ScriptLanguage,
) {
    MONO(wireValue = "mono", language = ScriptLanguage.LSL),
    LSL2(wireValue = "lsl2", language = ScriptLanguage.LSL),
    SLUA(wireValue = "luau", language = ScriptLanguage.SLUA),
    ;

    val isMono: Boolean get() = this == MONO
    val isSlua: Boolean get() = this == SLUA

    /** Resolve the exact `target` wire string for a region's advertised SLua target name. */
    fun wireValueFor(sluaWireOverride: String? = null): String = when (this) {
        MONO -> "mono"
        LSL2 -> "lsl2"
        SLUA -> sluaWireOverride?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: wireValue
    }

    companion object {
        fun fromMonoFlag(isMono: Boolean): ScriptTarget = if (isMono) MONO else LSL2

        fun fromWireValue(raw: String?): ScriptTarget = when (raw?.trim()?.lowercase()) {
            "lsl2", "lso" -> LSL2
            "luau", "slua" -> SLUA
            else -> MONO
        }
    }
}

/** Runtime status of a script inside an object (`ScriptRunningReply` and `UpdateScriptTask`). */
data class ScriptRunStatus(
    val objectId: UUID,
    val itemId: UUID,
    val running: Boolean,
    val mono: Boolean,
    val target: ScriptTarget = ScriptTarget.fromMonoFlag(mono),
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
            "lndmrk" to 3,
            "script" to 4,
            "clothing" to 5,
            "object" to 6,
            "notecard" to 7,
            "category" to 8,
            "lsltext" to 10,
            "lslbyte" to 11,
            "txtr_tga" to 12,
            "bodypart" to 13,
            "snapshot" to 15,
            "snd_wav" to 17,
            "img_tga" to 18,
            "jpeg" to 19,
            "animatn" to 20,
            "animation" to 20,
            "gesture" to 21,
            "simstate" to 22,
            "link" to 24,
            "link_f" to 25,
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
            "lndmrk" to 3,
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
            "animatn" to 19,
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
        var baseMask = 0L
        var ownerMask = 0L
        var groupMask = 0L
        var everyoneMask = 0L
        var nextMask = 0L
        var ownerId: UUID? = null
        var groupId: UUID? = null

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
                ownerId = ownerId?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L },
                baseMask = baseMask,
                groupMask = groupMask,
                everyoneMask = everyoneMask,
                groupId = groupId?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L },
            )
            itemId = null
            parentId = UUID(0, 0)
            assetId = null
            name = ""
            desc = ""
            assetType = -1
            invType = -1
            flags = 0L
            baseMask = 0L
            ownerMask = 0L
            groupMask = 0L
            everyoneMask = 0L
            nextMask = 0L
            ownerId = null
            groupId = null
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
                        "base_mask" -> baseMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "owner_mask" -> ownerMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "group_mask" -> groupMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "everyone_mask" -> everyoneMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "next_owner_mask", "next_mask" -> nextMask = value.toLongOrNull(16) ?: value.toLongOrNull() ?: 0L
                        "owner_id" -> ownerId = runCatching { UUID.fromString(value) }.getOrNull()
                        "group_id" -> groupId = runCatching { UUID.fromString(value) }.getOrNull()
                    }
                }
            }
        }
        if (inItem) flush()
        return items.sortedWith(compareByDescending<TaskInventoryItem> { it.isScript }.thenBy { it.name.lowercase() })
    }
}
