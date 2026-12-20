package app.linkpoint.core.net

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.AvatarClassifiedDetail
import app.linkpoint.core.model.AvatarClassifiedSummary
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarPickDetail
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.DirClassifiedResult
import app.linkpoint.core.model.DirEventResult
import app.linkpoint.core.model.DirGroupResult
import app.linkpoint.core.model.DirLandResult
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.DirPlaceResult
import app.linkpoint.core.model.EstateAccessListFlags
import app.linkpoint.core.model.EstateCovenantInfo
import app.linkpoint.core.model.EstateOwnerReply
import app.linkpoint.core.model.EventDirectoryInfo
import app.linkpoint.core.model.GroupAccountDetailEntry
import app.linkpoint.core.model.GroupAccountDetails
import app.linkpoint.core.model.GroupAccountSummary
import app.linkpoint.core.model.GroupAccountTransaction
import app.linkpoint.core.model.GroupAccountTransactions
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRoleChange
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.GroupRoleMemberPair
import app.linkpoint.core.model.GroupRoleUpdateAction
import app.linkpoint.core.model.GroupTitle
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.LandStatEntry
import app.linkpoint.core.model.LandStatReportType
import app.linkpoint.core.model.LandStatRequestFlags
import app.linkpoint.core.model.MeanCollisionEntry
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelDirectoryInfo
import app.linkpoint.core.model.ParcelObjectOwner
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.model.PaymentValidator
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.Vec4
import app.linkpoint.core.scene.VisualParams
import java.util.UUID
import kotlin.math.PI

/** Maximum bytes accepted for a single `ParcelOverlay` chunk payload (clamps malformed/varregion packets). */
private const val MAX_PARCEL_OVERLAY_CHUNK_BYTES = 4096

/** Standard Second Life / OpenSimulator `ImprovedInstantMessage` dialog codes (`EInstantMessage` in `llinstantmessage.h`). */
object ImDialog {
    const val MESSAGE_FROM_AGENT = 0
    const val MESSAGE_BOX = 1
    const val GROUP_INVITATION = 3
    const val INVENTORY_OFFERED = 4
    const val INVENTORY_ACCEPTED = 5
    const val INVENTORY_DECLINED = 6
    const val GROUP_VOTE = 7
    const val TASK_INVENTORY_OFFERED = 9
    const val TASK_INVENTORY_ACCEPTED = 10
    const val TASK_INVENTORY_DECLINED = 11
    const val SESSION_CONFERENCE_START = 14
    const val SESSION_GROUP_START = 15
    const val SESSION_INVITE = 16
    const val SESSION_SEND = 17
    const val SESSION_LEAVE = 18
    const val MESSAGE_FROM_OBJECT = 19
    const val BUSY_AUTO_RESPONSE = 20
    const val LURE_USER = 22
    const val ACCEPT_LURE = 23
    const val DENY_LURE = 24
    const val TELEPORT_REQUEST = 26
    const val GOTO_URL = 28
    const val FROM_TASK_AS_ALERT = 31
    const val GROUP_NOTICE = 32
    const val GROUP_NOTICE_INVENTORY_ACCEPTED = 33
    const val GROUP_NOTICE_INVENTORY_DECLINED = 34
    const val GROUP_INVITATION_ACCEPT = 35
    const val GROUP_INVITATION_DECLINE = 36
    const val GROUP_NOTICE_REQUESTED = 37
    const val FRIENDSHIP_OFFERED = 38
    const val FRIENDSHIP_ACCEPTED = 39
    const val FRIENDSHIP_DECLINED = 40
    const val TYPING_START = 41
    const val TYPING_STOP = 42
}

/** `ChatFromViewer` / `ChatFromSimulator` chat type byte values. */
object ChatType {
    const val WHISPER = 0
    const val NORMAL = 1
    const val SHOUT = 2
    const val START_TYPING = 4
    const val STOP_TYPING = 5
    const val DEBUG_MSG = 6
}

/** A message ready to be sent on a circuit. */
class Outgoing(val id: Int, val body: ByteArray, val reliable: Boolean, val zeroCoded: Boolean = false)

/** Messages the viewer receives, decoded. Anything not listed arrives as [Unhandled]. */
sealed class Incoming {
    data class ChatFromSimulator(
        val fromName: String,
        val sourceId: UUID,
        val ownerId: UUID,
        val sourceType: Int,
        val chatType: Int,
        val audible: Int,
        val position: FloatArray,
        val message: String,
    ) : Incoming()

    data class InstantMessage(
        val fromGroup: Boolean,
        val fromAgentId: UUID,
        val toAgentId: UUID,
        val regionId: UUID,
        val position: FloatArray,
        val offline: Int,
        val dialog: Int,
        val sessionId: UUID,
        val timestamp: Long,
        val fromName: String,
        val message: String,
        val binaryBucket: ByteArray,
    ) : Incoming()

    data class RegionHandshake(
        val regionName: String,
        val simAccess: Int,
        val regionFlags: Long,
        val waterHeight: Float,
        val regionId: UUID?,
        /** The four terrain detail texture ids, lowest layer first, or empty if the block was short. */
        val terrainDetail: List<UUID> = emptyList(),
        /** Terrain start heights and height ranges at the SW, SE, NW, NE corners (message order 00, 01, 10, 11). */
        val terrainStartHeights: FloatArray? = null,
        val terrainHeightRanges: FloatArray? = null,
        val simOwner: UUID? = null,
        val isEstateManager: Boolean = false,
        /** Optional four glTF 2.0 PBR terrain material asset UUIDs (null where a layer uses legacy diffuse). */
        val terrainMaterialIds: List<UUID?> = emptyList(),
        /** Optional per-layer UV transforms for PBR terrain layers (identity when absent). */
        val terrainMaterialTransforms: List<TextureTransform> = emptyList(),
        /** Optional 64-bit extended region flags from `RegionInfo4`. */
        val regionFlagsExtended: Long = 0L,
    ) : Incoming()

    /** RegionInfo (Low 142): live simulator region & estate metadata reply. */
    data class RegionInfo(
        val simName: String,
        val estateId: Long,
        val parentEstateId: Long,
        val regionFlags: Long,
        val simAccess: Int,
        val maxAgents: Int,
        val billableFactor: Float,
        val objectBonusFactor: Float,
        val waterHeight: Float,
        val terrainRaiseLimit: Float,
        val terrainLowerLimit: Float,
        val pricePerMeter: Int,
        val redirectGridX: Int,
        val redirectGridY: Int,
        val useEstateSun: Boolean,
        val sunHour: Float,
        val productSku: String = "",
        val productName: String = "",
        val maxAgents32: Int = 0,
        val hardMaxAgents: Int = 0,
        val hardMaxObjects: Int = 0,
        val regionFlagsExtended: Long = 0L,
    ) : Incoming() {
        val effectiveMaxAgents: Int get() = if (maxAgents32 > 0) maxAgents32 else maxAgents
    }
    data class TerrainLayer(val type: Int, val data: ByteArray) : Incoming()
    data class AvatarProperties(
        val avatarId: UUID,
        val imageId: UUID,
        val partnerId: UUID,
        val aboutText: String,
        val bornOn: String,
        val profileUrl: String,
        val flags: Long,
        val flImageId: UUID = Messages.NULL_UUID,
        val flAboutText: String = "",
    ) : Incoming()

    /** AvatarGroupsReply (Low 173): public groups displayed on a resident's profile. */
    data class AvatarGroupsReply(
        val avatarId: UUID,
        val groups: List<AvatarGroupEntry>,
        val listInProfile: Boolean = true,
    ) : Incoming()

    /** AvatarAppearance (Low 158): baked texture entry, visual shape parameters, hover offset, and attachments for an avatar. */
    data class AvatarAppearance(
        val avatarId: UUID,
        val isTrial: Boolean,
        val textureEntry: ByteArray,
        val visualParams: ByteArray,
        val appearanceVersion: Int = 0,
        val cofVersion: Int = 0,
        val hoverHeight: Vec3 = Vec3.ZERO,
        val attachments: List<Pair<UUID, Int>> = emptyList(),
    ) : Incoming()

    /** AvatarAnimation (High 20): active animation UUIDs, sequence IDs, and source object UUIDs currently animating an avatar. */
    data class AvatarAnimation(
        val avatarId: UUID,
        val animations: List<UUID>,
        val animationSources: List<UUID> = emptyList(),
        val animationSequences: List<Pair<UUID, Int>> = animations.map { it to 0 },
    ) : Incoming()

    /** ObjectAnimation (High 30): active animation UUIDs and sequence IDs currently animating an Animesh object. */
    data class ObjectAnimation(
        val objectId: UUID,
        val animations: List<UUID>,
        val animationSequences: List<Pair<UUID, Int>> = animations.map { it to 0 },
    ) : Incoming()

    /** AvatarSitResponse (High 21): simulator reply to AgentRequestSit with target, autopilot, sit transform, and camera offsets. */
    data class AvatarSitResponse(
        val targetId: UUID,
        val autoPilot: Boolean,
        val sitPosition: Vec3,
        val sitRotation: Quat,
        val cameraEyeOffset: Vec3,
        val cameraAtOffset: Vec3,
        val forceMouselook: Boolean,
    ) : Incoming()

    /** AgentWearablesUpdate (Low 382): active wearable slots (body parts & clothing) reported by the simulator. */
    data class AgentWearablesUpdate(
        val agentId: UUID,
        val sessionId: UUID,
        val serialNum: Long,
        val wearables: List<WornWearable>,
    ) : Incoming()

    /** RebakeAvatarTextures (Low 87): simulator request to rebake a specific baked texture UUID on legacy grids. */
    data class RebakeAvatarTextures(
        val textureId: UUID,
    ) : Incoming()

    /** Single cached bake slot returned in `AgentCachedTextureResponse` (Low 385). */
    data class CachedTextureEntry(
        val textureIndex: Int,
        val textureId: UUID,
        val hostName: String = "",
    )

    /** AgentCachedTextureResponse (Low 385): simulator reply mapping bake indices to cached texture UUIDs. */
    data class AgentCachedTextureResponse(
        val agentId: UUID,
        val sessionId: UUID,
        val serialNum: Int,
        val wearables: List<CachedTextureEntry>,
    ) : Incoming()
    data class AgentMovementComplete(val position: FloatArray, val lookAt: FloatArray, val regionHandle: Long) : Incoming()
    data class OnlineStatus(val ids: List<UUID>, val online: Boolean) : Incoming()

    /** FindAgent (Low 256): simulator reply with a tracked friend's global X/Y coordinates (or 0.0, 0.0 when unavailable). */
    data class FindAgent(
        val hunterId: UUID,
        val preyId: UUID,
        val globalX: Double,
        val globalY: Double,
    ) : Incoming()
    data class UuidNames(val names: List<Triple<UUID, String, String>>) : Incoming()
    data class UuidGroupNames(val names: List<Pair<UUID, String>>) : Incoming()
    data class AgentGroupData(val agentId: UUID, val groups: List<GroupInfo>) : Incoming()
    data class CoarseLocations(val locations: List<IntArray>, val youIndex: Int, val ids: List<UUID>) : Incoming()
    data class MoneyBalance(
        val balance: Int,
        val success: Boolean,
        val description: String,
        val transactionId: UUID = UUID(0, 0),
        val transactionType: Int = 0,
        val sourceId: UUID = UUID(0, 0),
        val destId: UUID = UUID(0, 0),
        val amount: Int = 0,
        val itemDescription: String = "",
    ) : Incoming()

    /** PayPriceReply (Low 162): configured default L$ pay price and quick-pay button slots for an object. */
    data class PayPriceReply(
        val objectId: UUID,
        val defaultPayPrice: Int,
        val buttons: List<Int>,
    ) : Incoming()

    /** ObjectPropertiesFamily (Medium 10): object name, description, owner, group, permissions, and sale metadata. */
    data class ObjectPropertiesFamily(
        val requestFlags: Long,
        val objectId: UUID,
        val ownerId: UUID,
        val groupId: UUID,
        val name: String,
        val description: String,
        val baseMask: Long = 0L,
        val ownerMask: Long = 0L,
        val groupMask: Long = 0L,
        val everyoneMask: Long = 0L,
        val nextOwnerMask: Long = 0L,
        val saleType: Int = 0,
        val salePrice: Int = 0,
        val lastOwnerId: UUID = UUID(0, 0),
    ) : Incoming()
    data class TeleportStart(val flags: Long) : Incoming()
    data class TeleportProgress(val flags: Long, val message: String) : Incoming()
    data class TeleportFinish(
        val ip: String,
        val port: Int,
        val regionHandle: Long,
        val seedCap: String,
        val simAccess: Int,
        val flags: Long,
    ) : Incoming()
    data class TeleportFailed(val reason: String) : Incoming()
    data class TeleportLocal(val position: FloatArray, val lookAt: FloatArray, val flags: Long) : Incoming()
    data class CrossedRegion(val ip: String, val port: Int, val regionHandle: Long, val seedCap: String, val position: FloatArray, val lookAt: FloatArray) : Incoming()

    /** A one-shot sound played at a place (llTriggerSound, collision sounds, UI sounds from the simulator). */
    data class SoundTrigger(val soundId: UUID, val ownerId: UUID, val objectId: UUID, val parentId: UUID, val regionHandle: Long, val position: FloatArray, val gain: Float) : Incoming()

    /** A sound attached to an object (llPlaySound / llLoopSound); [flags] are the [app.linkpoint.core.scene.SoundFlags] bits. */
    data class AttachedSound(val soundId: UUID, val objectId: UUID, val ownerId: UUID, val gain: Float, val flags: Int) : Incoming()
    data class AttachedSoundGainChange(val objectId: UUID, val gain: Float) : Incoming()

    /** (objectId, ownerId, soundId) triples the simulator suggests fetching before they are needed. */
    data class PreloadSound(val entries: List<Triple<UUID, UUID, UUID>>) : Incoming()
    data class ParcelMediaUpdate(
        val url: String,
        val mediaId: UUID,
        val autoScale: Boolean,
        val type: String,
        val description: String,
        val width: Int,
        val height: Int,
        val loop: Boolean,
    ) : Incoming()
    data class ParcelMediaCommand(val flags: Long, val command: Long, val time: Float) : Incoming()

    /**
     * A ScriptDialog (Low 190): an object's llDialog / llTextBox prompt. The owner's name
     * travels as separate first/last fields; [buttons] are the labels in wire order, and a
     * label equal to the text-box marker turns the dialog into a text box (see the model).
     * [ownerId] comes from the OwnerData block newer simulators append; null when absent.
     */
    data class ScriptDialog(
        val objectId: UUID,
        val ownerFirstName: String,
        val ownerLastName: String,
        val objectName: String,
        val message: String,
        val channel: Int,
        val imageId: UUID,
        val buttons: List<String>,
        val ownerId: UUID? = null,
    ) : Incoming()

    /** ScriptQuestion (Low 188): a script asking for runtime permissions (llRequestPermissions). */
    data class ScriptQuestion(
        val taskId: UUID,
        val itemId: UUID,
        val objectName: String,
        val objectOwner: String,
        val questions: Int,
    ) : Incoming()

    /** One Data block entry in a ScriptControlChange (Low 189) packet. */
    data class ScriptControlChangeEntry(
        val takeControls: Boolean,
        val controls: Long,
        val passToAgent: Boolean,
    )

    /** ScriptControlChange (Low 189): simulator notification that a script took or released avatar controls. */
    data class ScriptControlChange(
        val entries: List<ScriptControlChangeEntry>,
    ) : Incoming()

    /** One CameraProperty entry in a SetFollowCamProperties (Low 159) packet. */
    data class FollowCamProperty(
        val type: Int,
        val value: Float,
    )

    /** SetFollowCamProperties (Low 159): scripted follow-camera parameter updates keyed by object ID. */
    data class SetFollowCamProperties(
        val objectId: UUID,
        val properties: List<FollowCamProperty>,
    ) : Incoming()

    /** ClearFollowCamProperties (Low 160): clears scripted follow-camera overrides for a specific object. */
    data class ClearFollowCamProperties(
        val objectId: UUID,
    ) : Incoming()

    /** CameraConstraint (High 22): simulator camera collide plane `(nx, ny, nz, d)` where `n · p + d >= 0`. */
    data class CameraConstraint(
        val plane: Vec4,
    ) : Incoming()

    /** AlertMessage (Low 134): simulator broadcast or region alert with optional AlertInfo pairs. */
    data class AlertMessage(
        val message: String,
        val extraParams: List<Pair<String, String>> = emptyList(),
    ) : Incoming()

    /** ParcelOverlay (High 24): one 1024-byte quadrant (SequenceID 0..3) of the region's 64x64 parcel overlay. */
    data class ParcelOverlay(
        val sequenceId: Int,
        val data: ByteArray,
    ) : Incoming() {
        override fun equals(other: Any?): Boolean = this === other || (
            other is ParcelOverlay &&
                sequenceId == other.sequenceId &&
                data.contentEquals(other.data)
            )

        override fun hashCode(): Int = 31 * sequenceId + data.contentHashCode()
    }

    /** AgentAlertMessage (Low 135): targeted simulator alert for a specific agent, optionally modal. */
    data class AgentAlertMessage(
        val agentId: UUID,
        val modal: Boolean,
        val message: String,
    ) : Incoming()

    /** MeanCollisionAlert (Low 136): bump, llPushObject, or object collision reports from the simulator. */
    data class MeanCollisionAlert(
        val collisions: List<MeanCollisionEntry>,
    ) : Incoming()

    /** LoadURL (Low 194): an object script's `llLoadURL` web page request. */
    data class LoadURL(
        val objectName: String,
        val objectId: UUID,
        val ownerId: UUID,
        val ownerIsGroup: Boolean,
        val message: String,
        val url: String,
    ) : Incoming()

    /** ScriptTeleportRequest (Low 195): an object script's `llMapDestination` world-map request. */
    data class ScriptTeleportRequest(
        val objectName: String,
        val simName: String,
        val simPosition: FloatArray,
        val lookAt: FloatArray,
    ) : Incoming() {
        override fun equals(other: Any?): Boolean = this === other || (
            other is ScriptTeleportRequest &&
                objectName == other.objectName &&
                simName == other.simName &&
                simPosition.contentEquals(other.simPosition) &&
                lookAt.contentEquals(other.lookAt)
            )

        override fun hashCode(): Int {
            var result = objectName.hashCode()
            result = 31 * result + simName.hashCode()
            result = 31 * result + simPosition.contentHashCode()
            result = 31 * result + lookAt.contentHashCode()
            return result
        }
    }

    /**
     * SimulatorViewerTimeMessage (Low 150): the simulator's space-time counter plus the sun's
     * direction, phase and angular velocity. The official viewer (design §6) keeps only
     * UsecSinceStart — SunPhase (radians, 0 = 06:00 sunrise) and SunDirection are decoded and
     * explicitly ignored; the EEP day cycle comes from wall-clock + day offset instead.
     */
    data class SimulatorViewerTime(
        val usecSinceStart: Long,
        val secPerDay: Long,
        val secPerYear: Long,
        val sunDirection: FloatArray,
        val sunPhase: Float,
        val sunAngVelocity: FloatArray,
    ) : Incoming()

    /**
     * SimStats (Low 140): periodic simulator health metrics (`Region` block + variable `Stat` blocks).
     * Standard `LLStatID` values include `0` (time dilation), `1` (sim FPS), `2` (physics FPS),
     * `13` (agents), and `15` (active scripts).
     */
    data class SimStats(
        val regionX: Long,
        val regionY: Long,
        val regionFlags: Long,
        val objectCapacity: Long,
        val stats: Map<Int, Float>,
    ) : Incoming()
    data class MapBlocks(val blocks: List<MapBlockInfo>) : Incoming()
    data class MapItems(val flags: Long, val itemType: Int, val items: List<MapItemInfo>) : Incoming()
    data class KickUser(val reason: String) : Incoming()
    data object LogoutReply : Incoming()

    /**
     * A GenericStreamingMessage (High 31): an experimental streaming method plus its
     * payload. The only method the viewer handles is 0x4175 (GLTF material override,
     * LLSD Notation); anything else gets a once-only warning at the dispatch site.
     */
    data class GenericStreaming(val method: Int, val data: ByteArray) : Incoming()
    data class DirPlacesReply(val queryId: UUID, val results: List<DirPlaceResult>, val hasMore: Boolean = false) : Incoming()
    data class DirLandReply(val queryId: UUID, val results: List<DirLandResult>, val hasMore: Boolean = false) : Incoming()
    data class DirPeopleReply(val queryId: UUID, val results: List<DirPeopleResult>, val hasMore: Boolean = false) : Incoming()
    data class DirEventsReply(val queryId: UUID, val results: List<DirEventResult>, val hasMore: Boolean = false) : Incoming()
    data class DirGroupsReply(val queryId: UUID, val results: List<DirGroupResult>, val hasMore: Boolean = false) : Incoming()
    data class DirClassifiedReply(val queryId: UUID, val results: List<DirClassifiedResult>, val hasMore: Boolean = false) : Incoming()
    data class ParcelAccessListReply(val localId: Int, val flags: Long, val entries: List<ParcelAccessEntry>) : Incoming()
    data class ParcelObjectOwnersReply(val owners: List<ParcelObjectOwner>) : Incoming()

    /** MuteListUpdate (Low 318): simulator announces a mute list file ready for Xfer download from LL_PATH_CACHE. */
    data class MuteListUpdate(val agentId: UUID, val filename: String) : Incoming()

    /** UseCachedMuteList (Low 319): simulator confirms the viewer's cached MuteCRC is current. */
    data class UseCachedMuteList(val agentId: UUID) : Incoming()

    /** GenericMessage (Low 261): method-dispatched simulator message (e.g. `"emptymutelist"`). */
    data class GenericMessage(
        val agentId: UUID,
        val sessionId: UUID,
        val transactionId: UUID,
        val method: String,
        val invoice: UUID,
        val params: List<String>,
    ) : Incoming()

    /** RequestXfer (Low 156): simulator requesting an outbound Xfer stream (e.g. for a >1000-byte asset upload). */
    data class RequestXfer(
        val xferId: Long,
        val filename: String,
        val filePath: Int,
        val deleteOnCompletion: Boolean,
        val useBigPackets: Boolean,
        val vFileId: UUID,
        val vFileType: Int,
    ) : Incoming()

    /** ConfirmXferPacket (High 19): simulator acknowledging receipt of an outbound Xfer chunk. */
    data class ConfirmXferPacket(val xferId: Long, val packet: Long) : Incoming() {
        val packetNum: Int get() = (packet and 0x0FFFFFFFL).toInt()
    }

    /** SendXferPacket (High 18): one Xfer chunk; bit 0x80000000 on [packet] marks EOF, and packet 0 prefixes a 4-byte S32 total size. */
    data class SendXferPacket(val xferId: Long, val packet: Long, val data: ByteArray) : Incoming() {
        val packetNum: Int get() = (packet and 0x0FFFFFFFL).toInt()
        val isLastPacket: Boolean get() = (packet and 0x80000000L) != 0L
    }

    /** AbortXfer (Low 157): simulator aborted an Xfer transfer. */
    data class AbortXfer(val xferId: Long, val result: Int) : Incoming()

    /** TransferInfo (Low 154): simulator metadata for a UDP asset transfer (status, size, params). */
    data class TransferInfo(
        val transferId: UUID,
        val channelType: Int,
        val targetType: Int,
        val status: Int,
        val size: Int,
        val params: ByteArray,
    ) : Incoming()

    /** TransferPacket (High 17): one ordered chunk of a UDP asset transfer. */
    data class TransferPacket(
        val transferId: UUID,
        val channelType: Int,
        val packet: Int,
        val status: Int,
        val data: ByteArray,
    ) : Incoming()

    /** TransferAbort (Low 155): abort notification for a UDP asset transfer. */
    data class TransferAbort(
        val transferId: UUID,
        val channelType: Int,
    ) : Incoming()

    /** ImageData (High 9): header + packet 0 payload of a UDP texture transfer. */
    data class ImageData(
        val imageId: UUID,
        val codec: Int,
        val size: Long,
        val packets: Int,
        val data: ByteArray,
    ) : Incoming()

    /** ImagePacket (High 10): subsequent packet (1..packets-1) of a UDP texture transfer. */
    data class ImagePacket(
        val imageId: UUID,
        val packet: Int,
        val data: ByteArray,
    ) : Incoming()

    /** ImageNotInDatabase (Low 86): simulator report that a requested UDP texture UUID does not exist. */
    data class ImageNotInDatabase(val imageId: UUID) : Incoming()
    data class ObjectProperties(val items: List<ObjectInspectInfo>) : Incoming()
    data class GroupProfileReply(val profile: GroupProfile) : Incoming()
    data class PlacesReply(
        val queryId: UUID,
        val transactionId: UUID,
        val parcels: List<GroupParcelInfo>,
        val hasMore: Boolean = false,
    ) : Incoming()
    data class GroupAccountSummaryReply(val summary: GroupAccountSummary) : Incoming()
    data class GroupAccountDetailsReply(val details: GroupAccountDetails) : Incoming()
    data class GroupAccountTransactionsReply(val transactions: GroupAccountTransactions) : Incoming()
    data class GroupNoticesListReply(val groupId: UUID, val notices: List<GroupNoticeSummary>) : Incoming()
    data class JoinGroupReply(val groupId: UUID, val success: Boolean) : Incoming()
    data class LeaveGroupReply(val groupId: UUID, val success: Boolean) : Incoming()
    data class GroupTitlesReply(val groupId: UUID, val requestId: UUID, val titles: List<GroupTitle>) : Incoming()
    data class GroupMembersReply(
        val groupId: UUID,
        val requestId: UUID,
        val totalMemberCount: Int,
        val members: List<GroupMember>,
    ) : Incoming()
    data class GroupRoleDataReply(
        val groupId: UUID,
        val requestId: UUID,
        val totalRoleCount: Int,
        val roles: List<GroupRoleData>,
    ) : Incoming()
    data class GroupRoleMembersReply(
        val groupId: UUID,
        val requestId: UUID,
        val totalPairs: Int,
        val pairs: List<GroupRoleMemberPair>,
    ) : Incoming()
    data class CreateGroupReply(
        val groupId: UUID,
        val success: Boolean,
        val message: String,
    ) : Incoming()
    data class EjectGroupMemberReply(val groupId: UUID, val success: Boolean) : Incoming()
    data class ParcelInfoReply(val info: ParcelDirectoryInfo) : Incoming()
    data class EventInfoReply(val info: EventDirectoryInfo) : Incoming()
    data class ReplyTaskInventory(val taskId: UUID, val serial: Int, val filename: String) : Incoming()
    data class ScriptRunningReply(val objectId: UUID, val itemId: UUID, val running: Boolean, val mono: Boolean) : Incoming()
    data class AvatarNotesReply(val targetId: UUID, val notes: String) : Incoming()
    data class AvatarPicksReply(val targetId: UUID, val picks: List<AvatarPickSummary>) : Incoming()
    data class PickInfoReply(val detail: AvatarPickDetail) : Incoming()
    data class AvatarClassifiedReply(val targetId: UUID, val classifieds: List<AvatarClassifiedSummary>) : Incoming()
    data class ClassifiedInfoReply(val detail: AvatarClassifiedDetail) : Incoming()
    data class EstateCovenantReply(val info: EstateCovenantInfo) : Incoming()
    data class EstateOwnerMessage(
        val agentId: UUID,
        val sessionId: UUID,
        val transactionId: UUID,
        val method: String,
        val invoice: UUID,
        val params: List<String>,
        val reply: EstateOwnerReply,
    ) : Incoming()
    data class LandStatReply(
        val reportType: LandStatReportType,
        val requestFlags: Long,
        val totalObjectCount: Int,
        val entries: List<LandStatEntry>,
    ) : Incoming()
    data class TerminateFriendship(val agentId: UUID, val exFriendId: UUID) : Incoming()
    data class ChangeUserRights(val agentId: UUID, val rights: List<Pair<UUID, Int>>) : Incoming()

    /** UpdateCreateInventoryItem (Low 267): live simulator inventory item creation or update. */
    data class UpdateCreateInventoryItem(
        val agentId: UUID,
        val simApproved: Boolean,
        val transactionId: UUID,
        val items: List<InventoryItem>,
        val callbackIds: List<Long> = emptyList(),
    ) : Incoming()

    /** BulkUpdateInventory (Low 281): live simulator bulk delivery of folders and/or items. */
    data class BulkUpdateInventory(
        val agentId: UUID,
        val transactionId: UUID,
        val folders: List<InventoryFolder>,
        val items: List<InventoryItem>,
        val callbackIds: List<Long> = emptyList(),
    ) : Incoming()

    /** RemoveInventoryItem (Low 270): simulator notification that inventory items were removed. */
    data class RemoveInventoryItem(
        val agentId: UUID,
        val itemIds: List<UUID>,
    ) : Incoming()

    /** DeRezAck (Low 292): simulator acknowledgement of a `DeRezObject` request. */
    data class DeRezAck(
        val transactionId: UUID,
        val success: Boolean,
    ) : Incoming()

    /** AssetUploadComplete (Low 334): legacy UDP confirmation of an uploaded asset payload. */
    data class AssetUploadComplete(
        val assetId: UUID,
        val assetType: Int,
        val success: Boolean,
    ) : Incoming()

    /** InventoryDescendents (Low 278): UDP reply to FetchInventoryDescendents with folder children. */
    data class InventoryDescendents(
        val folderId: UUID,
        val ownerId: UUID,
        val version: Int,
        val descendents: Int,
        val folders: List<InventoryFolder>,
        val items: List<InventoryItem>,
    ) : Incoming()
    data class Unhandled(val id: Int) : Incoming()
}

data class MapBlockInfo(val x: Int, val y: Int, val name: String, val access: Int, val regionFlags: Long, val waterHeight: Int, val agents: Int, val mapImageId: UUID)

/** Standard Second Life / OpenSimulator `MapItemRequest` / `MapItemReply` item types (`LLMapItemType`). */
object MapItemType {
    const val TELEHUB = 1
    const val PG_EVENT = 2
    const val MATURE_EVENT = 3
    const val POPULAR = 4
    const val INFOHUB = 5
    const val LAND_FOR_SALE_OLD = 6
    const val AGENT_LOCATIONS = 7
    const val LAND_FOR_SALE = 8
    const val CLASSIFIED = 9
    const val ADULT_LAND_FOR_SALE = 10
    const val ADULT_EVENT = 11

    val DEFAULT_SIM_INFO_TYPES: List<Int> = listOf(
        AGENT_LOCATIONS,
        TELEHUB,
        INFOHUB,
        PG_EVENT,
        MATURE_EVENT,
        ADULT_EVENT,
        POPULAR,
        CLASSIFIED,
    )

    /**
     * Resolves the ordered list of `MapItemRequest` item types for the active World Map overlay
     * layers, including [LAND_FOR_SALE] (8) and [ADULT_LAND_FOR_SALE] (10) when land sales are
     * enabled.
     */
    fun activeItemTypesForLayers(
        showPeople: Boolean = true,
        showInfohubs: Boolean = true,
        showLandForSale: Boolean = true,
        showGeneralEvents: Boolean = true,
        showModerateEvents: Boolean = true,
        showAdultEvents: Boolean = false,
    ): List<Int> = buildList {
        if (showPeople) add(AGENT_LOCATIONS)
        if (showInfohubs) {
            add(TELEHUB)
            add(INFOHUB)
        }
        if (showLandForSale) {
            add(LAND_FOR_SALE)
            add(ADULT_LAND_FOR_SALE)
        }
        if (showGeneralEvents) add(PG_EVENT)
        if (showModerateEvents) add(MATURE_EVENT)
        if (showAdultEvents) add(ADULT_EVENT)
    }

    fun label(itemType: Int): String = when (itemType) {
        TELEHUB -> "Telehub"
        PG_EVENT -> "General Event"
        MATURE_EVENT -> "Moderate Event"
        ADULT_EVENT -> "Adult Event"
        POPULAR -> "Popular Place"
        INFOHUB -> "Infohub"
        LAND_FOR_SALE_OLD, LAND_FOR_SALE -> "Land for Sale"
        ADULT_LAND_FOR_SALE -> "Adult Land for Sale"
        AGENT_LOCATIONS -> "Residents"
        CLASSIFIED -> "Classified"
        else -> "Map Item"
    }
}

/** One item returned by `MapItemReply` (Low 411). [globalX] and [globalY] are world coordinates in meters. */
data class MapItemInfo(
    val itemType: Int,
    val globalX: Long,
    val globalY: Long,
    val id: UUID,
    val extra: Int,
    val extra2: Int,
    val name: String,
) {
    val gridX: Int get() = (globalX / 256L).toInt().coerceAtLeast(0)
    val gridY: Int get() = (globalY / 256L).toInt().coerceAtLeast(0)
    val localX: Float get() = (globalX % 256L).toFloat().coerceIn(0f, 255f)
    val localY: Float get() = (globalY % 256L).toFloat().coerceIn(0f, 255f)
    val regionHandle: Long get() = ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)
}

object Messages {
    val NULL_UUID: UUID = UUID(0L, 0L)

    /** `ELLPath::LL_PATH_CACHE` (`lldir.h`), used by `RequestXfer` when fetching mute list files. */
    const val XFER_FILE_PATH_CACHE = 4

    /** EOF flag bit in `SendXferPacket.XferID.Packet` (`LLXferManager::encodePacketNum`). */
    const val XFER_EOF_FLAG = 0x80000000L

    private fun agentData(agentId: UUID, sessionId: UUID) = WireWriter().uuid(agentId).uuid(sessionId)

    fun useCircuitCode(code: Int, sessionId: UUID, agentId: UUID) = Outgoing(Msg.UseCircuitCode, WireWriter().u32(code.toLong() and 0xFFFFFFFFL).uuid(sessionId).uuid(agentId).toByteArray(), true)

    fun completeAgentMovement(agentId: UUID, sessionId: UUID, code: Int) = Outgoing(Msg.CompleteAgentMovement, agentData(agentId, sessionId).u32(code.toLong() and 0xFFFFFFFFL).toByteArray(), true)

    fun regionHandshakeReply(agentId: UUID, sessionId: UUID) = Outgoing(Msg.RegionHandshakeReply, agentData(agentId, sessionId).u32(0).toByteArray(), true)

    /** Bandwidth in bits/s for resend, land, wind, cloud, task, texture and asset. */
    fun agentThrottle(agentId: UUID, sessionId: UUID, code: Int, bps: List<Float> = DEFAULT_THROTTLE): Outgoing {
        val t = WireWriter().apply { bps.forEach { f32(it) } }.toByteArray()
        return Outgoing(Msg.AgentThrottle, agentData(agentId, sessionId).u32(code.toLong() and 0xFFFFFFFFL).u32(0).bin1(t).toByteArray(), true)
    }

    /** Wrap an angle to [-pi, pi] so the quaternion's implied w (cos of half the angle) is never negative. */
    fun wrapAngle(a: Float): Float {
        val twoPi = (2.0 * PI).toFloat()
        var x = a % twoPi
        if (x > PI) {
            x -= twoPi
        } else if (x < -PI) {
            x += twoPi
        }
        return x
    }

    val DEFAULT_THROTTLE = listOf(150_000f, 170_000f, 34_000f, 34_000f, 446_000f, 446_000f, 220_000f)

    /**
     * Low-bandwidth background throttle (58,000 bits/s aggregate vs. 1,500,000 bits/s foreground)
     * across resend, land, wind, cloud, task, texture, and asset channels. Preserves reliable
     * control, chat, and IM delivery while sharply curbing background terrain/texture/asset traffic.
     */
    val BACKGROUND_THROTTLE = listOf(15_000f, 1_000f, 1_000f, 1_000f, 32_000f, 4_000f, 4_000f)

    /** An AgentUpdate carrying camera position, facing orientation, camera basis axes, and movement control flags. */
    fun agentUpdate(
        agentId: UUID,
        sessionId: UUID,
        cameraX: Float = 0f,
        cameraY: Float = 0f,
        cameraZ: Float = 0f,
        farMeters: Float = 128f,
        controlFlags: Long = 0,
        bodyYaw: Float = 0f,
        headRotation: Quat? = null,
        atAxis: Vec3? = null,
        leftAxis: Vec3? = null,
        upAxis: Vec3? = null,
    ): Outgoing {
        val yaw = wrapAngle(bodyYaw)
        val qz = kotlin.math.sin(yaw / 2f)
        val cosY = kotlin.math.cos(yaw)
        val sinY = kotlin.math.sin(yaw)
        val packedHead = if (headRotation != null) {
            val q = headRotation.normalized()
            if (q.w < 0f) Quat(-q.x, -q.y, -q.z, -q.w) else q
        } else {
            Quat(0f, 0f, qz, kotlin.math.cos(yaw / 2f))
        }
        val camAt = atAxis ?: Vec3(cosY, sinY, 0f)
        val camLeft = leftAxis ?: Vec3(-sinY, cosY, 0f)
        val camUp = upAxis ?: Vec3(0f, 0f, 1f)
        val w = agentData(agentId, sessionId)
            .quat(0f, 0f, qz) // body rotation about Z; w is implied and positive in [-pi, pi]
            .quat(packedHead.x, packedHead.y, packedHead.z) // head rotation (pitch-aware when provided, yaw-aligned by default)
            .u8(0) // state
            .vec3(cameraX, cameraY, cameraZ) // camera centre: the simulator sends objects near here
            .vec3(camAt.x, camAt.y, camAt.z)
            .vec3(camLeft.x, camLeft.y, camLeft.z)
            .vec3(camUp.x, camUp.y, camUp.z)
            .f32(farMeters).u32(controlFlags).u8(0)
        return Outgoing(Msg.AgentUpdate, w.toByteArray(), false)
    }

    /** chatType: 0 whisper, 1 normal, 2 shout, 4 start typing, 5 stop typing (see [ChatType]). */
    fun chatFromViewer(agentId: UUID, sessionId: UUID, text: String, chatType: Int, channel: Int) = Outgoing(Msg.ChatFromViewer, agentData(agentId, sessionId).str2(text).u8(chatType).s32(channel).toByteArray(), true)

    /**
     * Answer a script dialog (message_template.msg: ScriptDialogReply, Low 191, Zerocoded).
     * The simulator delivers [buttonLabel] to the script as a listen event on [channel] from
     * the answering resident, with [buttonIndex] identifying the button; for a text box the
     * label is the typed text and the index is the marker button's. The label travels in a
     * Variable 1 field, so with its NUL terminator it must fit 255 bytes (see WireWriter.str1).
     */
    fun scriptDialogReply(agentId: UUID, sessionId: UUID, objectId: UUID, channel: Int, buttonIndex: Int, buttonLabel: String) = Outgoing(
        Msg.ScriptDialogReply,
        agentData(agentId, sessionId).uuid(objectId).s32(channel).s32(buttonIndex).str1(buttonLabel).toByteArray(),
        true,
    )

    private fun WireWriter.surfaceInfo(
        faceIndex: Int,
        position: Vec3,
        uv: Vec3,
        st: Vec3,
        normal: Vec3,
        binormal: Vec3,
    ): WireWriter = u8(1)
        .vec3(uv.x, uv.y, uv.z)
        .vec3(st.x, st.y, st.z)
        .s32(faceIndex)
        .vec3(position.x, position.y, position.z)
        .vec3(normal.x, normal.y, normal.z)
        .vec3(binormal.x, binormal.y, binormal.z)

    /**
     * Touch an object face (message_template.msg: ObjectGrab, Low 117). This is
     * how HUD buttons are pressed: the simulator fires the object's touch event
     * with the [SurfaceInfo] the picker computed — [position] in the coordinate
     * frame the object's scripts expect (for HUDs, [HudLayout.touchPosition]),
     * [uv] the texture coordinates after the face's TE transform, [st] the raw
     * surface coordinates, and [normal]/[binormal] the surface frame vectors.
     * A tap is a grab followed by [objectDeGrab], the pair Lumiya's
     * TouchObjectFace sends.
     */
    fun objectGrab(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        faceIndex: Int,
        position: Vec3,
        uv: Vec3,
        st: Vec3,
        normal: Vec3 = Vec3.ZERO,
        binormal: Vec3 = Vec3.ZERO,
    ) = Outgoing(
        Msg.ObjectGrab,
        agentData(agentId, sessionId)
            .u32(localId).vec3(0f, 0f, 0f) // ObjectLocalID, GrabOffset (zero for a touch)
            .surfaceInfo(faceIndex, position, uv, st, normal, binormal)
            .toByteArray(),
        true,
    )

    /**
     * Stream updated surface coordinates while holding/dragging a touched object face
     * (message_template.msg: ObjectGrabUpdate, Low 118). Used by LSL HUD sliders and
     * color pickers between [objectGrab] and [objectDeGrab].
     */
    fun objectGrabUpdate(
        agentId: UUID,
        sessionId: UUID,
        objectId: UUID,
        faceIndex: Int,
        position: Vec3,
        uv: Vec3,
        st: Vec3,
        timeSinceLastMs: Long = 0L,
        grabOffsetInitial: Vec3 = Vec3.ZERO,
        grabPosition: Vec3 = position,
        normal: Vec3 = Vec3.ZERO,
        binormal: Vec3 = Vec3.ZERO,
    ) = Outgoing(
        Msg.ObjectGrabUpdate,
        agentData(agentId, sessionId)
            .uuid(objectId)
            .vec3(grabOffsetInitial.x, grabOffsetInitial.y, grabOffsetInitial.z)
            .vec3(grabPosition.x, grabPosition.y, grabPosition.z)
            .u32(timeSinceLastMs.coerceAtLeast(0L))
            .surfaceInfo(faceIndex, position, uv, st, normal, binormal)
            .toByteArray(),
        true,
    )

    /** Release a touched object face (message_template.msg: ObjectDeGrab, Low 119). Same SurfaceInfo as the grab. */
    fun objectDeGrab(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        faceIndex: Int,
        position: Vec3,
        uv: Vec3,
        st: Vec3,
        normal: Vec3 = Vec3.ZERO,
        binormal: Vec3 = Vec3.ZERO,
    ) = Outgoing(
        Msg.ObjectDeGrab,
        agentData(agentId, sessionId)
            .u32(localId)
            .surfaceInfo(faceIndex, position, uv, st, normal, binormal)
            .toByteArray(),
        true,
    )

    fun retrieveInstantMessages(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(
        Msg.RetrieveInstantMessages,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    fun instantMessage(
        agentId: UUID,
        sessionId: UUID,
        fromName: String,
        toId: UUID,
        text: String,
        dialog: Int = 0,
        sessionIdForIm: UUID = imSessionId(agentId, toId),
        binaryBucket: ByteArray = ByteArray(0),
        fromGroup: Boolean = false,
    ) = Outgoing(
        Msg.ImprovedInstantMessage,
        agentData(agentId, sessionId)
            .bool(fromGroup).uuid(toId).u32(0).uuid(NULL_UUID).vec3(0f, 0f, 0f)
            .u8(0).u8(dialog).uuid(sessionIdForIm).u32(0).str1(fromName).str2(text).bin2(binaryBucket)
            .u32(0) // EstateBlock
            .toByteArray(),
        true,
    )

    /** Encode a 16-byte big-endian UUID for `ImprovedInstantMessage` binary buckets (e.g. target inventory folder). */
    fun uuidBytes(id: UUID): ByteArray = WireWriter().uuid(id).toByteArray()

    /**
     * Encode packed 16-byte big-endian resident UUIDs for `IM_SESSION_CONFERENCE_START` (`dialog = 14`)
     * binary buckets. Filters out [NULL_UUID] and deduplicates while preserving iteration order.
     */
    fun conferenceBucket(residentIds: Collection<UUID>): ByteArray {
        val uniqueIds = LinkedHashSet<UUID>(residentIds.size)
        for (id in residentIds) {
            if (id != NULL_UUID) uniqueIds.add(id)
        }
        if (uniqueIds.isEmpty()) return ByteArray(0)
        val writer = WireWriter()
        for (id in uniqueIds) {
            writer.uuid(id)
        }
        return writer.toByteArray()
    }

    /**
     * Extract a printable UTF-8 session title from an incoming `IM_SESSION_INVITE` binary bucket
     * when present, falling back to `"<sender>'s Conference"`.
     */
    fun parseConferenceInviteTitle(bucket: ByteArray, fallbackSender: String): String {
        val fallback = "${fallbackSender.ifBlank { "Resident" }}'s Conference"
        if (bucket.isEmpty()) return fallback
        val nulIdx = bucket.indexOf(0.toByte())
        val slice = if (nulIdx >= 0) bucket.copyOfRange(0, nulIdx) else bucket
        if (slice.isEmpty()) return fallback
        // Ignore raw binary UUID payloads (exact multiples of 16 bytes containing non-printable bytes).
        val hasControl = slice.any { b ->
            val u = b.toInt() and 0xFF
            u < 0x20 && u != 0x09
        }
        if (hasControl) return fallback
        val decoded = slice.toString(Charsets.UTF_8).trim()
        return decoded.takeIf { it.isNotEmpty() && !it.contains('\uFFFD') } ?: fallback
    }

    data class ParsedInventoryOfferBucket(val assetType: Int, val objectId: UUID?)
    data class ParsedGroupInvitationBucket(val membershipFee: Int, val roleId: UUID?, val useOfflineCap: Boolean)
    data class ParsedGroupNotice(
        val groupId: UUID,
        val subject: String,
        val body: String,
        val hasAttachment: Boolean,
        val attachmentAssetType: Int?,
        val attachmentName: String?,
    )

    /** Parse `IM_INVENTORY_OFFERED` / `IM_TASK_INVENTORY_OFFERED` binary bucket (`[S8 assetType][UUID itemId?]`). */
    fun parseInventoryOfferBucket(bucket: ByteArray): ParsedInventoryOfferBucket {
        if (bucket.isEmpty()) return ParsedInventoryOfferBucket(-1, null)
        val assetType = bucket[0].toInt()
        val objectId = if (bucket.size >= 17) {
            WireReader(bucket.copyOfRange(1, 17)).uuid().takeIf { it != NULL_UUID }
        } else {
            null
        }
        return ParsedInventoryOfferBucket(assetType, objectId)
    }

    fun encodeInventoryOfferBucket(assetType: Int, objectId: UUID = NULL_UUID): ByteArray = WireWriter().u8(assetType and 0xFF).uuid(objectId).toByteArray()

    /** Parse `IM_GROUP_INVITATION` binary bucket (`[S32 feeBE][UUID roleId?][U8 useOfflineCap?]`). */
    fun parseGroupInvitationBucket(bucket: ByteArray): ParsedGroupInvitationBucket {
        if (bucket.size < 4) return ParsedGroupInvitationBucket(0, null, false)
        val r = WireReader(bucket)
        val fee = r.s32().coerceAtLeast(0)
        return when {
            bucket.size == 5 -> ParsedGroupInvitationBucket(fee, null, r.u8() != 0)

            bucket.size >= 20 -> {
                val roleId = r.uuid().takeIf { it != NULL_UUID }
                val offlineCap = if (r.remaining >= 1) r.u8() != 0 else false
                ParsedGroupInvitationBucket(fee, roleId, offlineCap)
            }

            else -> ParsedGroupInvitationBucket(fee, null, false)
        }
    }

    fun encodeGroupInvitationBucket(membershipFee: Int, roleId: UUID? = null, useOfflineCap: Boolean = false): ByteArray {
        val w = WireWriter().s32(membershipFee.coerceAtLeast(0))
        if (roleId != null) {
            w.uuid(roleId)
            w.u8(if (useOfflineCap) 1 else 0)
        } else if (useOfflineCap) {
            w.u8(1)
        }
        return w.toByteArray()
    }

    /** Parse `IM_GROUP_NOTICE` (`Subject|Body` + `[U8 hasInv][U8 assetType][UUID groupId][itemName\0]`). */
    fun parseGroupNoticePayload(fromAgentId: UUID, rawMessage: String, bucket: ByteArray): ParsedGroupNotice {
        val pipeIdx = rawMessage.indexOf('|')
        val subject: String
        val body: String
        if (pipeIdx >= 0) {
            subject = rawMessage.substring(0, pipeIdx).trim()
            body = rawMessage.substring(pipeIdx + 1).trim()
        } else {
            val trimmed = rawMessage.trim()
            val nl = trimmed.indexOf('\n')
            if (nl in 1..80) {
                subject = trimmed.substring(0, nl).trim()
                body = trimmed.substring(nl + 1).trim()
            } else {
                subject = trimmed.take(80)
                body = trimmed
            }
        }
        if (bucket.size >= 18) {
            val hasInv = bucket[0].toInt() != 0
            val assetType = bucket[1].toInt()
            val bucketGroup = WireReader(bucket.copyOfRange(2, 18)).uuid()
            val groupId = if (bucketGroup != NULL_UUID) bucketGroup else fromAgentId
            val itemName = if (hasInv && bucket.size > 18) {
                val end = (18 until bucket.size).firstOrNull { bucket[it] == 0.toByte() } ?: bucket.size
                bucket.copyOfRange(18, end).toString(Charsets.UTF_8).trim().ifEmpty { null }
            } else {
                null
            }
            return ParsedGroupNotice(
                groupId = groupId,
                subject = subject,
                body = body,
                hasAttachment = hasInv,
                attachmentAssetType = if (hasInv) assetType else null,
                attachmentName = itemName,
            )
        }
        return ParsedGroupNotice(fromAgentId, subject, body, false, null, null)
    }

    /**
     * Encode an **inbound** simulator display bucket for `IM_GROUP_NOTICE`
     * (`[U8 hasInv][U8 assetType][UUID groupId][itemName\0]`).
     *
     * Use [encodeOutboundGroupNoticeBucket] for client-to-simulator group notice sends.
     */
    fun encodeGroupNoticeBucket(groupId: UUID, hasAttachment: Boolean = false, assetType: Int = 0, itemName: String = ""): ByteArray {
        val w = WireWriter().u8(if (hasAttachment) 1 else 0).u8(assetType and 0xFF).uuid(groupId)
        if (hasAttachment && itemName.isNotEmpty()) {
            val bytes = itemName.toByteArray(Charsets.UTF_8)
            bytes.forEach { w.u8(it.toInt() and 0xFF) }
            w.u8(0)
        }
        return w.toByteArray()
    }

    /**
     * Encode the **outbound** `IM_GROUP_NOTICE` (`dialog = 32`) binary bucket sent to the simulator.
     *
     * Serializes `item_id` and `owner_id` as UTF-8 LLSD XML when an attachment is provided, or
     * returns an empty [ByteArray] when [itemId] is null.
     */
    fun encodeOutboundGroupNoticeBucket(itemId: UUID? = null, ownerId: UUID? = null): ByteArray {
        if (itemId == null) return ByteArray(0)
        val resolvedOwnerId = requireNotNull(ownerId) { "ownerId is required when attaching an inventory item" }
        val xml =
            Llsd.toXml(
                linkedMapOf(
                    "item_id" to itemId,
                    "owner_id" to resolvedOwnerId,
                ),
            )
        return xml.toByteArray(Charsets.UTF_8)
    }

    private val INVITE_COLON_GROUP = Regex("""invited you to join (?:(?:a|the)\s+)?group:\s*\r?\n\s*([^\r\n]+)""", RegexOption.IGNORE_CASE)
    private val INVITE_QUOTED_GROUP = Regex("""invited you to join (?:(?:a|the)\s+group\s+)?["'“]([^"'”\r\n]+)["'”]""", RegexOption.IGNORE_CASE)

    /** Extract an explicit group name when formatted by standard SL/OpenSim group invite templates, or null if absent. */
    fun extractGroupNameFromInvitationText(text: String): String? {
        INVITE_COLON_GROUP.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        INVITE_QUOTED_GROUP.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    /** The id of a one-to-one IM session: the two agent ids combined with XOR. */
    fun imSessionId(a: UUID, b: UUID) = UUID(a.mostSignificantBits xor b.mostSignificantBits, a.leastSignificantBits xor b.leastSignificantBits)

    /** Ask for objects the simulator announced by id only (cache miss type 0 = full update). */
    fun requestMultipleObjects(agentId: UUID, sessionId: UUID, localIds: List<Long>): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u8(0).u32(it) }
        return Outgoing(Msg.RequestMultipleObjects, w.toByteArray(), true)
    }

    /**
     * Create a new prim in the world (message_template.msg: ObjectAdd, Medium 1, Zerocoded).
     * The defaults describe the build floater's default box: a wood prim, straight path /
     * square profile, full path and profile (begin 0, end 100 in 0.01 quanta), scale 1.0
     * (100), one revolution (67 in 0.015 quanta). [bypassRaycast] places the prim at
     * [rayEnd] without a raycast; with it false the simulator raycasts from [rayStart]
     * to [rayEnd] and creates the prim where the ray lands. The simulator assigns the
     * local id and announces the new object with a full ObjectUpdate.
     */
    fun objectAdd(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID = UUID(0, 0),
        pcode: Int = 9,
        material: Int = 3,
        addFlags: Long = 0,
        pathCurve: Int = 16,
        profileCurve: Int = 0,
        pathBegin: Int = 0,
        pathEnd: Int = 100,
        pathScaleX: Int = 100,
        pathScaleY: Int = 100,
        pathShearX: Int = 0,
        pathShearY: Int = 0,
        pathTwist: Int = 0,
        pathTwistBegin: Int = 0,
        pathRadiusOffset: Int = 0,
        pathTaperX: Int = 0,
        pathTaperY: Int = 0,
        pathRevolutions: Int = 67,
        pathSkew: Int = 0,
        profileBegin: Int = 0,
        profileEnd: Int = 100,
        profileHollow: Int = 0,
        bypassRaycast: Boolean = true,
        rayStartX: Float = 0f,
        rayStartY: Float = 0f,
        rayStartZ: Float = 0f,
        rayEndX: Float = 0f,
        rayEndY: Float = 0f,
        rayEndZ: Float = 0f,
        rayTargetId: UUID = UUID(0, 0),
        rayEndIsIntersection: Boolean = false,
        scaleX: Float = 0.5f,
        scaleY: Float = 0.5f,
        scaleZ: Float = 0.5f,
        rotX: Float = 0f,
        rotY: Float = 0f,
        rotZ: Float = 0f,
        state: Int = 0,
    ): Outgoing {
        val w = agentData(agentId, sessionId).uuid(groupId)
            .u8(pcode).u8(material).u32(addFlags)
            .u8(pathCurve).u8(profileCurve)
            .u16(pathBegin).u16(pathEnd)
            .u8(pathScaleX).u8(pathScaleY)
            .u8(pathShearX).u8(pathShearY)
            .u8(pathTwist).u8(pathTwistBegin).u8(pathRadiusOffset)
            .u8(pathTaperX).u8(pathTaperY)
            .u8(pathRevolutions).u8(pathSkew)
            .u16(profileBegin).u16(profileEnd).u16(profileHollow)
            .u8(if (bypassRaycast) 1 else 0)
            .vec3(rayStartX, rayStartY, rayStartZ).vec3(rayEndX, rayEndY, rayEndZ)
            .uuid(rayTargetId).u8(if (rayEndIsIntersection) 1 else 0)
            .vec3(scaleX, scaleY, scaleZ).quat(rotX, rotY, rotZ)
            .u8(state)
        return Outgoing(Msg.ObjectAdd, w.toByteArray(), true)
    }

    /**
     * Set (or clear) one ExtraParams entry on an object (message_template.msg:
     * ObjectExtraParams, Low 99, Zerocoded) — the viewer-to-simulator half of the
     * ExtraParams block the simulator echoes in ObjectUpdate. [paramType] is the
     * LLNetworkData extra-parameter type (0x80 PARAMS_RENDER_MATERIAL carries an
     * LLRenderMaterialParams payload: U32 face count + one UUID per face);
     * [paramData] is the raw ParamData bytes (Variable 1, at most 255 bytes).
     * [paramInUse] false clears the parameter.
     */
    fun objectExtraParams(agentId: UUID, sessionId: UUID, localId: Long, paramType: Int, paramInUse: Boolean, paramData: ByteArray): Outgoing {
        val w = agentData(agentId, sessionId)
            .u8(1).u32(localId).u16(paramType).bool(paramInUse).u32(paramData.size.toLong()).bin1(paramData)
        return Outgoing(Msg.ObjectExtraParams, w.toByteArray(), true)
    }

    /** Delete objects by local id (message_template.msg: ObjectDelete, Low 89, Zerocoded). */
    fun objectDelete(agentId: UUID, sessionId: UUID, localIds: List<Long>, force: Boolean = false): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId).bool(force).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectDelete, w.toByteArray(), true)
    }

    /** Select objects by local id so the simulator sends full [Msg.ObjectProperties] (Low 110, Zerocoded). */
    fun objectSelect(agentId: UUID, sessionId: UUID, localIds: List<Long>): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectSelect, w.toByteArray(), true)
    }

    /** Deselect objects after querying their properties (Low 111, Zerocoded). */
    fun objectDeselect(agentId: UUID, sessionId: UUID, localIds: List<Long>): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectDeselect, w.toByteArray(), true)
    }

    /** Lightweight object hover/inspect properties request (`RequestObjectPropertiesFamily`, Medium 5). */
    fun requestObjectPropertiesFamily(
        agentId: UUID,
        sessionId: UUID,
        objectId: UUID,
        requestFlags: Long = 0L,
    ): Outgoing = Outgoing(
        Msg.RequestObjectPropertiesFamily,
        agentData(agentId, sessionId).u32(requestFlags).uuid(objectId).toByteArray(),
        true,
    )

    /** Request to sit on an in-world object (AgentRequestSit, High 6). */
    fun agentRequestSit(
        agentId: UUID,
        sessionId: UUID,
        targetId: UUID,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        offsetZ: Float = 0f,
    ): Outgoing = Outgoing(
        Msg.AgentRequestSit,
        agentData(agentId, sessionId).uuid(targetId).vec3(offsetX, offsetY, offsetZ).toByteArray(),
        true,
    )

    /** Confirm sit after sit-target response (AgentSit, High 7). */
    fun agentSit(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(Msg.AgentSit, agentData(agentId, sessionId).toByteArray(), true)

    /** Toggle server-side Always Run flag (SetAlwaysRun, Low 88). */
    fun setAlwaysRun(agentId: UUID, sessionId: UUID, alwaysRun: Boolean): Outgoing = Outgoing(Msg.SetAlwaysRun, agentData(agentId, sessionId).bool(alwaysRun).toByteArray(), true)

    /** Query an object's scripted L$ pay buttons and default price (RequestPayPrice, Low 161). */
    fun requestPayPrice(objectId: UUID): Outgoing = Outgoing(Msg.RequestPayPrice, WireWriter().uuid(objectId).toByteArray(), true)

    /** Pay L$ to an object or resident (MoneyTransferRequest, Low 311). */
    fun moneyTransferRequest(
        agentId: UUID,
        sessionId: UUID,
        destId: UUID,
        amount: Int,
        transactionType: Int = 5008, // TRANS_PAY_OBJECT (5001 for gift)
        description: String = "",
    ): Outgoing = Outgoing(
        Msg.MoneyTransferRequest,
        agentData(agentId, sessionId)
            .uuid(agentId)
            .uuid(destId)
            .u8(0)
            .s32(amount)
            .u8(0)
            .u8(0)
            .s32(transactionType)
            .str1(PaymentValidator.sanitizeDescription(description))
            .toByteArray(),
        true,
    )

    /** DeRezObject destination codes (`EDeRezDestination` in `llderez.h`). */
    const val DEST_TAKE_COPY = 1
    const val DEST_TAKE_TO_INVENTORY = 4
    const val DEST_TRASH = 6
    const val DEST_RETURN_TO_OWNER = 9

    /**
     * Take / return / derez objects into inventory (DeRezObject, Low 291).
     * [destination]: [DEST_TAKE_TO_INVENTORY] (4) = Take to Inventory,
     * [DEST_TAKE_COPY] (1) = Take Copy, [DEST_TRASH] (6) = Move to Trash,
     * [DEST_RETURN_TO_OWNER] (9) = Return to Owner.
     */
    fun deRezObject(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
        destination: Int = DEST_TAKE_TO_INVENTORY,
        destFolderId: UUID = NULL_UUID,
        groupId: UUID = NULL_UUID,
        transactionId: UUID = UUID.randomUUID(),
    ): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(destination)
            .uuid(destFolderId)
            .uuid(transactionId) // TransactionID
            .u8(1) // PacketCount
            .u8(0) // PacketNumber
            .u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.DeRezObject, w.toByteArray(), true)
    }

    /**
     * Update an object's position, rotation, and/or scale (MultipleObjectUpdate, Medium 2).
     * Type bitmask: 0x01 = Position, 0x02 = Rotation (packed XYZ quat), 0x04 = Scale.
     */
    fun multipleObjectUpdate(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        position: Vec3? = null,
        rotationXyz: Vec3? = null,
        scale: Vec3? = null,
    ): Outgoing {
        var type = 0
        val data = WireWriter()
        if (position != null) {
            type = type or 0x01
            data.vec3(position.x, position.y, position.z)
        }
        if (rotationXyz != null) {
            type = type or 0x02
            data.quat(rotationXyz.x, rotationXyz.y, rotationXyz.z)
        }
        if (scale != null) {
            type = type or 0x04
            data.vec3(scale.x, scale.y, scale.z)
        }
        val w = agentData(agentId, sessionId)
            .u8(1)
            .u32(localId)
            .u8(type)
            .bin1(data.toByteArray())
        return Outgoing(Msg.MultipleObjectUpdate, w.toByteArray(), true)
    }

    /** Safe maximum message body size for `MultipleObjectUpdate` batches so UDP packets stay under the 1200-byte SL MTU. */
    const val MAX_MULTI_UPDATE_BODY_BYTES = 1100

    /** Single object transform entry for [multipleObjectUpdateBatch]. */
    data class ObjectTransformUpdate(
        val localId: Long,
        val position: Vec3? = null,
        val rotationXyz: Vec3? = null,
        val scale: Vec3? = null,
    )

    /**
     * Encode multiple object transform updates into one or more MTU-safe `MultipleObjectUpdate`
     * (Medium 2) packets, chunking `ObjectData` blocks under [maxBodyBytes] (default 1100 bytes)
     * and the 255-block `u8` count ceiling.
     */
    fun multipleObjectUpdateBatch(
        agentId: UUID,
        sessionId: UUID,
        updates: List<ObjectTransformUpdate>,
        maxBodyBytes: Int = MAX_MULTI_UPDATE_BODY_BYTES,
    ): List<Outgoing> {
        val encodedEntries = ArrayList<Pair<Long, Pair<Int, ByteArray>>>(updates.size)
        for (update in updates) {
            var type = 0
            val data = WireWriter()
            if (update.position != null) {
                type = type or 0x01
                data.vec3(update.position.x, update.position.y, update.position.z)
            }
            if (update.rotationXyz != null) {
                type = type or 0x02
                data.quat(update.rotationXyz.x, update.rotationXyz.y, update.rotationXyz.z)
            }
            if (update.scale != null) {
                type = type or 0x04
                data.vec3(update.scale.x, update.scale.y, update.scale.z)
            }
            if (type == 0) continue
            encodedEntries += update.localId to (type to data.toByteArray())
        }
        if (encodedEntries.isEmpty()) return emptyList()

        val fixedHeaderBytes = 32 + 1 // AgentData (32) + ObjectData count u8 (1)
        val packets = mutableListOf<Outgoing>()
        val currentChunk = mutableListOf<Pair<Long, Pair<Int, ByteArray>>>()
        var currentBytes = fixedHeaderBytes

        fun flushChunk() {
            if (currentChunk.isEmpty()) return
            val w = agentData(agentId, sessionId).u8(currentChunk.size)
            for ((localId, typeAndPayload) in currentChunk) {
                w.u32(localId)
                    .u8(typeAndPayload.first)
                    .bin1(typeAndPayload.second)
            }
            packets += Outgoing(Msg.MultipleObjectUpdate, w.toByteArray(), true)
            currentChunk.clear()
            currentBytes = fixedHeaderBytes
        }

        for (entry in encodedEntries) {
            // ObjectLocalID (4) + Type (1) + Data length u8 (1) + payload bytes
            val entryBytes = 6 + entry.second.second.size
            if (currentChunk.isNotEmpty() && (currentChunk.size >= 255 || currentBytes + entryBytes > maxBodyBytes)) {
                flushChunk()
            }
            currentChunk += entry
            currentBytes += entryBytes
        }
        flushChunk()
        return packets
    }

    /** Bit flag OR'd into `AttachmentPt` / `AttachmentPoint` to stack instead of replacing existing attachments. */
    const val ATTACHMENT_ADD_FLAG = 0x80

    /** Safe maximum message body size for `RezMultipleAttachmentsFromInv` so UDP packets stay under the 1200-byte SL MTU. */
    const val MAX_MULTI_ATTACH_BODY_BYTES = 1100

    /** One attachment entry for `RezMultipleAttachmentsFromInv` (Low 396). */
    data class AttachmentRezItem(
        val itemId: UUID,
        val ownerId: UUID,
        val attachmentPt: Int = ATTACHMENT_ADD_FLAG,
        val itemFlags: Long = 0L,
        val groupMask: Long = 0L,
        val everyoneMask: Long = 0L,
        val nextOwnerMask: Long = 0L,
        val name: String = "",
        val description: String = "",
    )

    /**
     * Attach a single inventory object to an attachment point (`RezSingleAttachmentFromInv`, Low 395).
     * When [append] is true (or [ATTACHMENT_ADD_FLAG] is already set in [attachmentPt]), bit `0x80`
     * is set on `AttachmentPt` so the simulator appends without replacing existing attachments on that point.
     */
    fun rezSingleAttachmentFromInv(
        agentId: UUID,
        sessionId: UUID,
        itemId: UUID,
        ownerId: UUID = agentId,
        attachmentPt: Int = 0,
        append: Boolean = false,
        itemFlags: Int = 0,
        groupMask: Long = 0L,
        everyoneMask: Long = 0L,
        nextOwnerMask: Long = 0L,
        name: String = "",
        description: String = "",
    ): Outgoing {
        val wireAttachmentPt = (attachmentPt and 0xFF) or (if (append) 0x80 else 0)
        return Outgoing(
            Msg.RezSingleAttachmentFromInv,
            agentData(agentId, sessionId)
                .uuid(itemId)
                .uuid(ownerId)
                .u8(wireAttachmentPt)
                .u32(itemFlags.toLong() and 0xFFFFFFFFL) // ItemFlags
                .u32(groupMask and 0xFFFFFFFFL) // GroupMask
                .u32(everyoneMask and 0xFFFFFFFFL) // EveryoneMask
                .u32(nextOwnerMask and 0xFFFFFFFFL) // NextOwnerMask
                .str1(truncateUtf8Bytes(name, 254))
                .str1(truncateUtf8Bytes(description, 254))
                .toByteArray(),
            true,
        )
    }

    /**
     * Attach multiple inventory objects in a single packet (`RezMultipleAttachmentsFromInv`, Low 396).
     * Layout follows `message_template.msg`: `AgentData`, `HeaderData` (`CompoundMsgID`, `TotalObjects`,
     * `FirstDetachAll`), and variable `ObjectData` blocks.
     */
    fun rezMultipleAttachmentsFromInv(
        agentId: UUID,
        sessionId: UUID,
        items: List<AttachmentRezItem>,
        compoundMsgId: UUID = UUID.randomUUID(),
        totalObjects: Int = items.size,
        firstDetachAll: Boolean = false,
    ): Outgoing {
        require(items.size in 1..255) { "RezMultipleAttachmentsFromInv requires 1..255 items" }
        require(totalObjects in 1..255) { "TotalObjects must be in 1..255" }
        val w = agentData(agentId, sessionId)
            .uuid(compoundMsgId)
            .u8(totalObjects)
            .bool(firstDetachAll)
            .u8(items.size)
        for (item in items) {
            w.uuid(item.itemId)
                .uuid(item.ownerId)
                .u8(item.attachmentPt and 0xFF)
                .u32(item.itemFlags)
                .u32(item.groupMask)
                .u32(item.everyoneMask)
                .u32(item.nextOwnerMask)
                .str1(truncateUtf8Bytes(item.name, 254))
                .str1(truncateUtf8Bytes(item.description, 254))
        }
        return Outgoing(Msg.RezMultipleAttachmentsFromInv, w.toByteArray(), true)
    }

    /**
     * Chunk [items] into one or more MTU-safe `RezMultipleAttachmentsFromInv` (Low 396) packets.
     * Within each compound batch (up to 255 items), all packets share the same `CompoundMsgID`
     * and `TotalObjects`, and only the very first packet carries [firstDetachAll].
     */
    fun rezMultipleAttachmentsFromInvChunked(
        agentId: UUID,
        sessionId: UUID,
        items: List<AttachmentRezItem>,
        firstDetachAll: Boolean = false,
        maxBodyBytes: Int = MAX_MULTI_ATTACH_BODY_BYTES,
    ): List<Outgoing> {
        if (items.isEmpty()) return emptyList()
        val fixedHeaderBytes = 32 + 18 + 1 // AgentData (32) + HeaderData (18) + ObjectData count (1)
        val out = mutableListOf<Outgoing>()
        var isFirstPacketOverall = true
        for (batch in items.chunked(255)) {
            val compoundId = UUID.randomUUID()
            val totalObjects = batch.size
            val currentChunk = mutableListOf<AttachmentRezItem>()
            var currentBytes = fixedHeaderBytes
            for (item in batch) {
                val nameBytes = truncateUtf8Bytes(item.name, 254).toByteArray(Charsets.UTF_8).size
                val descBytes = truncateUtf8Bytes(item.description, 254).toByteArray(Charsets.UTF_8).size
                // ItemID(16) + OwnerID(16) + AttachmentPt(1) + 4*U32(16) + str1(1+name+1) + str1(1+desc+1)
                val itemBytes = 49 + (nameBytes + 2) + (descBytes + 2)
                if (currentChunk.isNotEmpty() && currentBytes + itemBytes > maxBodyBytes) {
                    out += rezMultipleAttachmentsFromInv(
                        agentId = agentId,
                        sessionId = sessionId,
                        items = currentChunk.toList(),
                        compoundMsgId = compoundId,
                        totalObjects = totalObjects,
                        firstDetachAll = isFirstPacketOverall && firstDetachAll,
                    )
                    isFirstPacketOverall = false
                    currentChunk.clear()
                    currentBytes = fixedHeaderBytes
                }
                currentChunk += item
                currentBytes += itemBytes
            }
            if (currentChunk.isNotEmpty()) {
                out += rezMultipleAttachmentsFromInv(
                    agentId = agentId,
                    sessionId = sessionId,
                    items = currentChunk.toList(),
                    compoundMsgId = compoundId,
                    totalObjects = totalObjects,
                    firstDetachAll = isFirstPacketOverall && firstDetachAll,
                )
                isFirstPacketOverall = false
            }
        }
        return out
    }

    /**
     * Attach one or more rezzed world objects to [attachmentPt] (`ObjectAttach`, Low 112).
     * Set bit [ATTACHMENT_ADD_FLAG] (`0x80`) on [attachmentPt] to stack without replacing.
     */
    fun objectAttach(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
        attachmentPt: Int = ATTACHMENT_ADD_FLAG,
        rotationX: Float = 0f,
        rotationY: Float = 0f,
        rotationZ: Float = 0f,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectAttach requires 1..255 localIds" }
        val w = agentData(agentId, sessionId)
            .u8(attachmentPt and 0xFF)
            .u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId).quat(rotationX, rotationY, rotationZ)
        }
        return Outgoing(Msg.ObjectAttach, w.toByteArray(), true)
    }

    /** Detach one or more worn scene objects by local ID (`ObjectDetach`, Low 113). */
    fun objectDetach(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectDetach requires 1..255 localIds" }
        val w = agentData(agentId, sessionId).u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId)
        }
        return Outgoing(Msg.ObjectDetach, w.toByteArray(), true)
    }

    /** Detach an attachment back into inventory (DetachAttachmentIntoInv, Low 397). */
    fun detachAttachmentIntoInv(agentId: UUID, itemId: UUID): Outgoing = Outgoing(
        Msg.DetachAttachmentIntoInv,
        WireWriter().uuid(agentId).uuid(itemId).toByteArray(),
        true,
    )

    /** Rez an inventory object into the world at [rayEnd] (RezObject, Low 293). */
    fun rezObject(
        agentId: UUID,
        sessionId: UUID,
        itemId: UUID,
        folderId: UUID,
        assetId: UUID = NULL_UUID,
        invType: Int = 6,
        assetType: Int = 6,
        rayStart: Vec3,
        rayEnd: Vec3,
        name: String,
        description: String = "",
        agentGroupId: UUID = NULL_UUID,
        itemGroupId: UUID = NULL_UUID,
        creatorId: UUID = agentId,
        ownerId: UUID = agentId,
        lastOwnerId: UUID = NULL_UUID,
        baseMask: Long = 0x7FFFFFFFL,
        ownerMask: Long = 0x7FFFFFFFL,
        groupMask: Long = 0L,
        everyoneMask: Long = 0L,
        nextOwnerMask: Long = 0x7FFFFFFFL,
        groupOwned: Boolean = false,
        flags: Int = 0,
        saleType: Int = 0,
        salePrice: Int = 0,
        creationDate: Int = 0,
        crc32: Long = 0L,
        bypassRaycast: Boolean = true,
        rezSelected: Boolean = false,
        removeItem: Boolean = false,
        rayTargetId: UUID = NULL_UUID,
        rayEndIsIntersection: Boolean = false,
        transactionId: UUID = UUID.randomUUID(),
    ): Outgoing {
        val effectiveCreatorId = if (creatorId == NULL_UUID) agentId else creatorId
        val effectiveOwnerId = if (ownerId == NULL_UUID) agentId else ownerId
        val effectiveCrc = InventoryItem.computeCrc32(
            itemId = itemId,
            parentId = folderId,
            creatorId = effectiveCreatorId,
            ownerId = effectiveOwnerId,
            lastOwnerId = lastOwnerId,
            groupId = itemGroupId,
            baseMask = baseMask,
            ownerMask = ownerMask,
            everyoneMask = everyoneMask,
            groupMask = groupMask,
            nextOwnerMask = nextOwnerMask,
            assetId = assetId,
            assetType = assetType,
            invType = invType,
            flags = flags,
            salePrice = salePrice,
            saleType = saleType,
            creationDate = creationDate,
        )
        return Outgoing(
            Msg.RezObject,
            agentData(agentId, sessionId)
                .uuid(agentGroupId)
                // RezData
                .uuid(NULL_UUID) // FromTaskID
                .u8(if (bypassRaycast) 1 else 0) // BypassRaycast
                .vec3(rayStart.x, rayStart.y, rayStart.z)
                .vec3(rayEnd.x, rayEnd.y, rayEnd.z)
                .uuid(rayTargetId) // RayTargetID
                .u8(if (rayEndIsIntersection) 1 else 0) // RayEndIsIntersection
                .u8(if (rezSelected) 1 else 0) // RezSelected
                .u8(if (removeItem) 1 else 0) // RemoveItem
                .u32(flags.toLong() and 0xFFFFFFFFL) // ItemFlags
                .u32(groupMask and 0xFFFFFFFFL) // GroupMask
                .u32(everyoneMask and 0xFFFFFFFFL) // EveryoneMask
                .u32(nextOwnerMask and 0xFFFFFFFFL) // NextOwnerMask
                // InventoryData
                .uuid(itemId)
                .uuid(folderId)
                .uuid(effectiveCreatorId) // CreatorID
                .uuid(effectiveOwnerId) // OwnerID
                .uuid(itemGroupId) // GroupID
                .u32(baseMask and 0xFFFFFFFFL) // BaseMask
                .u32(ownerMask and 0xFFFFFFFFL) // OwnerMask
                .u32(groupMask and 0xFFFFFFFFL) // GroupMask
                .u32(everyoneMask and 0xFFFFFFFFL) // EveryoneMask
                .u32(nextOwnerMask and 0xFFFFFFFFL) // NextOwnerMask
                .bool(groupOwned) // GroupOwned
                .uuid(transactionId) // TransactionID
                .u8(assetType and 0xFF) // Type
                .u8(invType and 0xFF) // InvType
                .u32(flags.toLong() and 0xFFFFFFFFL) // Flags
                .u8(saleType and 0xFF) // SaleType
                .s32(salePrice) // SalePrice
                .str1(truncateUtf8Bytes(name, 254))
                .str1(truncateUtf8Bytes(description, 254))
                .s32(creationDate) // CreationDate
                .u32(effectiveCrc) // CRC
                .toByteArray(),
            true,
        )
    }

    /** Reply to a ScriptQuestion permission prompt (ScriptAnswerYes, Low 132). */
    fun scriptAnswerYes(
        agentId: UUID,
        sessionId: UUID,
        taskId: UUID,
        itemId: UUID,
        questions: Int,
    ): Outgoing = Outgoing(
        Msg.ScriptAnswerYes,
        agentData(agentId, sessionId).uuid(taskId).uuid(itemId).s32(questions).toByteArray(),
        true,
    )

    /** Force the simulator to release all script-captured controls for this agent (ForceScriptControlRelease, Low 192). */
    fun forceScriptControlRelease(
        agentId: UUID,
        sessionId: UUID,
    ): Outgoing = Outgoing(
        Msg.ForceScriptControlRelease,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    /**
     * Revoke granted LSL runtime permissions from an object (`RevokePermissions`, Low 193, NotTrusted, Unencoded).
     *
     * Wire layout (`message_template.msg`):
     * - `AgentData`: `AgentID` (LLUUID), `SessionID` (LLUUID)
     * - `Data`: `ObjectID` (LLUUID), `ObjectPermissions` (U32 bitmask of [app.linkpoint.core.model.ScriptPermissionPrompt] flags)
     */
    fun revokePermissions(
        agentId: UUID,
        sessionId: UUID,
        objectId: UUID,
        objectPermissions: Int = app.linkpoint.core.model.ScriptPermissionPrompt.ALL_REVOCABLE_PERMISSIONS,
    ): Outgoing = Outgoing(
        Msg.RevokePermissions,
        agentData(agentId, sessionId)
            .uuid(objectId)
            .u32(objectPermissions.toLong() and 0xFFFFFFFFL)
            .toByteArray(),
        true,
    )

    /** Request the resident's mute list from the simulator (`MuteListRequest`, Low 262). */
    fun muteListRequest(
        agentId: UUID,
        sessionId: UUID,
        muteCrc: Long = 0L,
    ): Outgoing = Outgoing(
        Msg.MuteListRequest,
        agentData(agentId, sessionId).u32(muteCrc).toByteArray(),
        true,
    )

    /** Mute / block a resident or object (`UpdateMuteListEntry`, Low 263). muteType: 0 = by-name, 1 = resident, 2 = object, 3 = group. */
    fun updateMuteListEntry(
        agentId: UUID,
        sessionId: UUID,
        muteId: UUID,
        muteName: String,
        muteType: Int = 1,
        muteFlags: Long = 0L,
    ): Outgoing = Outgoing(
        Msg.UpdateMuteListEntry,
        agentData(agentId, sessionId).uuid(muteId).str1(truncateUtf8Bytes(muteName, 254)).s32(muteType).u32(muteFlags).toByteArray(),
        true,
    )

    /** Remove a mute/block entry (`RemoveMuteListEntry`, Low 264). */
    fun removeMuteListEntry(
        agentId: UUID,
        sessionId: UUID,
        muteId: UUID,
        muteName: String,
    ): Outgoing = Outgoing(
        Msg.RemoveMuteListEntry,
        agentData(agentId, sessionId).uuid(muteId).str1(truncateUtf8Bytes(muteName, 254)).toByteArray(),
        true,
    )

    /** Announce an updated mute list Xfer filename (`MuteListUpdate`, Low 318). */
    fun muteListUpdate(agentId: UUID, filename: String): Outgoing = Outgoing(
        Msg.MuteListUpdate,
        WireWriter().uuid(agentId).str1(truncateUtf8Bytes(filename, 254)).toByteArray(),
        true,
    )

    /** Confirm the viewer's cached mute list CRC matches (`UseCachedMuteList`, Low 319). */
    fun useCachedMuteList(agentId: UUID): Outgoing = Outgoing(
        Msg.UseCachedMuteList,
        WireWriter().uuid(agentId).toByteArray(),
        true,
    )

    /** Request a file or vfile over the Second Life Xfer system (`RequestXfer`, Low 156). */
    fun requestXfer(
        xferId: Long,
        filename: String,
        filePath: Int = XFER_FILE_PATH_CACHE,
        deleteOnCompletion: Boolean = true,
        useBigPackets: Boolean = false,
        vFileId: UUID = NULL_UUID,
        vFileType: Int = -1,
    ): Outgoing = Outgoing(
        Msg.RequestXfer,
        WireWriter()
            .u64(xferId)
            .str1(truncateUtf8Bytes(filename, 254))
            .u8(filePath)
            .bool(deleteOnCompletion)
            .bool(useBigPackets)
            .uuid(vFileId)
            .s16(vFileType)
            .toByteArray(),
        true,
    )

    /** Acknowledge an Xfer data packet (`ConfirmXferPacket`, High 19). */
    fun confirmXferPacket(xferId: Long, packet: Long): Outgoing = Outgoing(
        Msg.ConfirmXferPacket,
        WireWriter().u64(xferId).u32(packet and 0x0FFFFFFFL).toByteArray(),
        false,
    )

    /** Abort an in-flight Xfer (`AbortXfer`, Low 157). */
    fun abortXfer(xferId: Long, result: Int): Outgoing = Outgoing(
        Msg.AbortXfer,
        WireWriter().u64(xferId).s32(result).toByteArray(),
        true,
    )

    /** Build a `SendXferPacket` (High 18) frame; when [packetNum] == 0 and [totalSizePrefix] != null, prefixes S32 size. */
    fun sendXferPacket(
        xferId: Long,
        packetNum: Int,
        payload: ByteArray,
        isLast: Boolean,
        totalSizePrefix: Int? = if (packetNum == 0) payload.size else null,
    ): Outgoing {
        val wirePacket = (packetNum.toLong() and 0x0FFFFFFFL) or (if (isLast) XFER_EOF_FLAG else 0L)
        val data = if (totalSizePrefix != null) {
            WireWriter().s32(totalSizePrefix).bytes(payload).toByteArray()
        } else {
            payload
        }
        return Outgoing(
            Msg.SendXferPacket,
            WireWriter().u64(xferId).u32(wirePacket).bin2(data).toByteArray(),
            false,
        )
    }

    fun avatarPropertiesRequest(agentId: UUID, sessionId: UUID, avatarId: UUID) = Outgoing(Msg.AvatarPropertiesRequest, agentData(agentId, sessionId).uuid(avatarId).toByteArray(), true)

    /** Offer a teleport to [targetId]: the simulator turns it into a lure instant message for them. */
    fun startLure(agentId: UUID, sessionId: UUID, targetId: UUID, message: String) = Outgoing(Msg.StartLure, agentData(agentId, sessionId).u8(0).str1(truncateUtf8Bytes(message, 254)).u8(1).uuid(targetId).toByteArray(), true)

    fun teleportLureRequest(agentId: UUID, sessionId: UUID, lureId: UUID, flags: Long = 0) = Outgoing(Msg.TeleportLureRequest, agentData(agentId, sessionId).uuid(lureId).u32(flags).toByteArray(), true)

    fun acceptFriendship(agentId: UUID, sessionId: UUID, transactionId: UUID, callingCardFolder: UUID) = Outgoing(Msg.AcceptFriendship, agentData(agentId, sessionId).uuid(transactionId).u8(1).uuid(callingCardFolder).toByteArray(), true)

    fun declineFriendship(agentId: UUID, sessionId: UUID, transactionId: UUID) = Outgoing(Msg.DeclineFriendship, agentData(agentId, sessionId).uuid(transactionId).toByteArray(), true)

    /** Terminate a friendship (`TerminateFriendship`, Low 300). */
    fun terminateFriendship(agentId: UUID, sessionId: UUID, exFriendId: UUID): Outgoing = Outgoing(
        Msg.TerminateFriendship,
        agentData(agentId, sessionId).uuid(exFriendId).toByteArray(),
        true,
    )

    /** Grant or revoke online/map/modify rights for a friend (`GrantUserRights`, Low 320). */
    fun grantUserRights(agentId: UUID, sessionId: UUID, friendId: UUID, rightsMask: Int): Outgoing = Outgoing(
        Msg.GrantUserRights,
        agentData(agentId, sessionId).u8(1).uuid(friendId).s32(rightsMask).toByteArray(),
        true,
    )

    /** Query a friend's global map coordinates (`FindAgent`, Low 256, NotTrusted, Unencoded). */
    fun findAgent(hunterId: UUID, preyId: UUID): Outgoing = Outgoing(
        Msg.FindAgent,
        WireWriter()
            .uuid(hunterId)
            .uuid(preyId)
            .u32(0L) // SpaceIP (IPADDR, filled in by simulator)
            .u8(1) // LocationBlock count
            .f64(0.0) // GlobalX
            .f64(0.0) // GlobalY
            .toByteArray(),
        reliable = true,
        zeroCoded = false,
    )

    /** Set the resident's Home start location (`SetStartLocationRequest`, Low 324). */
    fun setStartLocationRequest(
        agentId: UUID,
        sessionId: UUID,
        simName: String,
        position: Vec3,
        lookAt: Vec3 = Vec3(1f, 0f, 0f),
        locationId: Long = 1L,
    ): Outgoing = Outgoing(
        Msg.SetStartLocationRequest,
        agentData(agentId, sessionId)
            .str1(truncateUtf8Bytes(simName, 254))
            .u32(locationId)
            .vec3(position.x, position.y, position.z)
            .vec3(lookAt.x, lookAt.y, lookAt.z)
            .toByteArray(),
        true,
    )

    /** Create an inventory item (`CreateInventoryItem`, Low 305) — e.g. Landmark (`assetType = 3, invType = 3`). */
    fun createInventoryItem(
        agentId: UUID,
        sessionId: UUID,
        folderId: UUID,
        transactionId: UUID = UUID.randomUUID(),
        callbackId: Long = 0L,
        nextOwnerMask: Long = 0x0008E000L,
        assetType: Int = 3,
        invType: Int = 3,
        wearableType: Int = 0,
        name: String,
        description: String = "",
    ): Outgoing = Outgoing(
        Msg.CreateInventoryItem,
        agentData(agentId, sessionId)
            .u32(callbackId)
            .uuid(folderId)
            .uuid(transactionId)
            .u32(nextOwnerMask)
            .u8(assetType and 0xFF)
            .u8(invType and 0xFF)
            .u8(wearableType and 0xFF)
            .str1(truncateUtf8Bytes(name, 254))
            .str1(truncateUtf8Bytes(description, 254))
            .toByteArray(),
        true,
    )

    /**
     * Legacy UDP `AssetUploadRequest` (Low 333) for OpenSim or regions without `UpdateAgentInventory`.
     * Encodes `AssetBlock { TransactionID, Type (S8), Tempfile, StoreLocal, AssetData (Variable 2) }`.
     */
    fun assetUploadRequest(
        transactionId: UUID,
        assetType: Int,
        assetData: ByteArray,
        tempfile: Boolean = false,
        storeLocal: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.AssetUploadRequest,
        WireWriter()
            .uuid(transactionId)
            .u8(assetType and 0xFF)
            .bool(tempfile)
            .bool(storeLocal)
            .bin2(assetData)
            .toByteArray(),
        true,
    )

    const val TRANSFER_CHANNEL_ASSET = 2
    const val TRANSFER_SOURCE_ASSET = 2
    const val TRANSFER_SOURCE_SIM_INV_ITEM = 3
    const val TRANSFER_STATUS_OK = 0
    const val TRANSFER_STATUS_DONE = 1
    const val TRANSFER_STATUS_SKIP = 2
    const val TRANSFER_STATUS_ABORT = 3
    const val TRANSFER_STATUS_ERROR = -1
    const val TRANSFER_STATUS_UNKNOWN_SOURCE = -2
    const val TRANSFER_STATUS_INSUFFICIENT_PERMISSIONS = -3

    /**
     * UDP `TransferRequest` (Low 153, NotTrusted, Zerocoded).
     * Encodes `TransferInfo { TransferID, ChannelType (S32), SourceType (S32), Priority (F32), Params (Variable 2) }`.
     */
    fun transferRequest(
        transferId: UUID,
        channelType: Int = TRANSFER_CHANNEL_ASSET,
        sourceType: Int = TRANSFER_SOURCE_ASSET,
        priority: Float = 100.0f,
        params: ByteArray,
    ): Outgoing = Outgoing(
        Msg.TransferRequest,
        WireWriter()
            .uuid(transferId)
            .s32(channelType)
            .s32(sourceType)
            .f32(priority)
            .bin2(params)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /**
     * Convenience `TransferRequest` for fetching an asset by UUID and Second Life `AssetType`
     * (`LLTST_ASSET = 2`, `Params = AssetID (LLUUID) + AssetType (S32)`).
     */
    fun transferAssetRequest(
        transferId: UUID,
        assetId: UUID,
        assetType: Int,
        priority: Float = 100.0f,
    ): Outgoing = transferRequest(
        transferId = transferId,
        channelType = TRANSFER_CHANNEL_ASSET,
        sourceType = TRANSFER_SOURCE_ASSET,
        priority = priority,
        params = WireWriter().uuid(assetId).s32(assetType).toByteArray(),
    )

    /**
     * Convenience `TransferRequest` for fetching an inventory or task-inventory asset via the
     * simulator (`LLTST_SIM_INV_ITEM = 3`).
     *
     * Encodes `LLTransferSourceParamsInvItem` (100 bytes):
     * `AgentID (LLUUID) + SessionID (LLUUID) + OwnerID (LLUUID) + TaskID (LLUUID) +
     * ItemID (LLUUID) + AssetID (LLUUID) + AssetType (S32)`.
     */
    fun transferSimInvItemRequest(
        transferId: UUID,
        agentId: UUID,
        sessionId: UUID,
        ownerId: UUID,
        taskId: UUID,
        itemId: UUID,
        assetId: UUID = UUID(0L, 0L),
        assetType: Int,
        priority: Float = 100.0f,
    ): Outgoing = transferRequest(
        transferId = transferId,
        channelType = TRANSFER_CHANNEL_ASSET,
        sourceType = TRANSFER_SOURCE_SIM_INV_ITEM,
        priority = priority,
        params = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(ownerId)
            .uuid(taskId)
            .uuid(itemId)
            .uuid(assetId)
            .s32(assetType)
            .toByteArray(),
    )

    /**
     * UDP `TransferAbort` (Low 155, NotTrusted, Zerocoded).
     * Encodes `TransferInfo { TransferID, ChannelType (S32) }`.
     */
    fun transferAbort(
        transferId: UUID,
        channelType: Int = TRANSFER_CHANNEL_ASSET,
    ): Outgoing = Outgoing(
        Msg.TransferAbort,
        WireWriter()
            .uuid(transferId)
            .s32(channelType)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Server-side `TransferInfo` (Low 154, Trusted, Zerocoded) builder (used in tests). */
    fun transferInfo(
        transferId: UUID,
        channelType: Int = TRANSFER_CHANNEL_ASSET,
        targetType: Int = 0,
        status: Int = TRANSFER_STATUS_OK,
        size: Int,
        params: ByteArray = ByteArray(0),
    ): Outgoing = Outgoing(
        Msg.TransferInfo,
        WireWriter()
            .uuid(transferId)
            .s32(channelType)
            .s32(targetType)
            .s32(status)
            .s32(size)
            .bin2(params)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Server-side `TransferPacket` (High 17, Trusted, Unencoded) builder (used in tests). */
    fun transferPacket(
        transferId: UUID,
        channelType: Int = TRANSFER_CHANNEL_ASSET,
        packet: Int,
        status: Int,
        data: ByteArray,
    ): Outgoing = Outgoing(
        Msg.TransferPacket,
        WireWriter()
            .uuid(transferId)
            .s32(channelType)
            .s32(packet)
            .s32(status)
            .bin2(data)
            .toByteArray(),
        reliable = true,
    )

    /**
     * UDP `RequestImage` (High 8, NotTrusted, Unencoded).
     * Encodes `AgentData { AgentID, SessionID }` + `RequestImage[1] { Image, DiscardLevel (S8), DownloadPriority (F32), Packet (U32), Type (U8) }`.
     */
    fun requestImage(
        agentId: UUID,
        sessionId: UUID,
        imageId: UUID,
        discardLevel: Int = 0,
        downloadPriority: Float = 1_013_000.0f,
        packet: Long = 0L,
        type: Int = 0,
    ): Outgoing = Outgoing(
        Msg.RequestImage,
        agentData(agentId, sessionId)
            .u8(1)
            .uuid(imageId)
            .u8(discardLevel and 0xFF)
            .f32(downloadPriority)
            .u32(packet)
            .u8(type and 0xFF)
            .toByteArray(),
        reliable = true,
    )

    /** Server-side `ImageData` (High 9, Trusted, Unencoded) builder (used in tests). */
    fun imageData(
        imageId: UUID,
        codec: Int = 2,
        size: Long,
        packets: Int,
        data: ByteArray,
    ): Outgoing = Outgoing(
        Msg.ImageData,
        WireWriter()
            .uuid(imageId)
            .u8(codec and 0xFF)
            .u32(size)
            .u16(packets)
            .bin2(data)
            .toByteArray(),
        reliable = true,
    )

    /** Server-side `ImagePacket` (High 10, Trusted, Unencoded) builder (used in tests). */
    fun imagePacket(
        imageId: UUID,
        packet: Int,
        data: ByteArray,
    ): Outgoing = Outgoing(
        Msg.ImagePacket,
        WireWriter()
            .uuid(imageId)
            .u16(packet)
            .bin2(data)
            .toByteArray(),
        reliable = true,
    )

    /** Server-side `ImageNotInDatabase` (Low 86, Trusted, Unencoded) builder (used in tests). */
    fun imageNotInDatabase(imageId: UUID): Outgoing = Outgoing(
        Msg.ImageNotInDatabase,
        WireWriter().uuid(imageId).toByteArray(),
        reliable = true,
    )

    fun uuidNameRequest(ids: List<UUID>): Outgoing {
        require(ids.size in 1..255) { "1..255 ids per request" }
        val w = WireWriter().u8(ids.size)
        ids.forEach { w.uuid(it) }
        return Outgoing(Msg.UUIDNameRequest, w.toByteArray(), true)
    }

    fun uuidGroupNameRequest(ids: List<UUID>): Outgoing {
        require(ids.size in 1..255) { "1..255 ids per request" }
        val w = WireWriter().u8(ids.size)
        ids.forEach { w.uuid(it) }
        return Outgoing(Msg.UUIDGroupNameRequest, w.toByteArray(), true)
    }

    fun agentDataUpdateRequest(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(Msg.AgentDataUpdateRequest, agentData(agentId, sessionId).toByteArray(), true)

    fun moneyBalanceRequest(agentId: UUID, sessionId: UUID) = Outgoing(Msg.MoneyBalanceRequest, agentData(agentId, sessionId).uuid(NULL_UUID).toByteArray(), true)

    fun mapNameRequest(agentId: UUID, sessionId: UUID, name: String) = Outgoing(Msg.MapNameRequest, agentData(agentId, sessionId).u32(0).u32(0).bool(false).str1(name).toByteArray(), true)

    fun mapBlockRequest(
        agentId: UUID,
        sessionId: UUID,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
        flags: Long = 0L,
        estateId: Long = 0L,
        godlike: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.MapBlockRequest,
        agentData(agentId, sessionId)
            .u32(flags)
            .u32(estateId)
            .bool(godlike)
            .u16(minX.coerceIn(0, 65535))
            .u16(maxX.coerceIn(0, 65535))
            .u16(minY.coerceIn(0, 65535))
            .u16(maxY.coerceIn(0, 65535))
            .toByteArray(),
        true,
    )

    /** Request world-map items (agents, telehubs, infohubs, events, classifieds) for a region (`MapItemRequest`, Low 410). */
    fun mapItemRequest(
        agentId: UUID,
        sessionId: UUID,
        itemType: Int,
        regionHandle: Long,
        flags: Long = 0L,
        estateId: Long = 0L,
        godlike: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.MapItemRequest,
        agentData(agentId, sessionId)
            .u32(flags)
            .u32(estateId)
            .bool(godlike)
            .u32(itemType.toLong() and 0xFFFFFFFFL)
            .u64(regionHandle)
            .toByteArray(),
        true,
    )

    fun parcelInfoRequest(agentId: UUID, sessionId: UUID, parcelId: UUID): Outgoing = Outgoing(
        Msg.ParcelInfoRequest,
        agentData(agentId, sessionId).uuid(parcelId).toByteArray(),
        true,
    )

    fun eventInfoRequest(agentId: UUID, sessionId: UUID, eventId: Long): Outgoing = Outgoing(
        Msg.EventInfoRequest,
        agentData(agentId, sessionId).u32(eventId).toByteArray(),
        true,
    )

    fun teleportLocationRequest(agentId: UUID, sessionId: UUID, regionHandle: Long, x: Float, y: Float, z: Float) = Outgoing(
        Msg.TeleportLocationRequest,
        agentData(agentId, sessionId).u64(regionHandle).vec3(x, y, z).vec3(0f, 1f, 0f).toByteArray(),
        true,
    )

    /** Teleport to the home location (a null landmark means "home"). */
    fun teleportHome(agentId: UUID, sessionId: UUID) = Outgoing(Msg.TeleportLandmarkRequest, agentData(agentId, sessionId).uuid(NULL_UUID).toByteArray(), true)

    /** Teleport to a specific landmark asset UUID. */
    fun teleportLandmark(agentId: UUID, sessionId: UUID, landmarkAssetId: UUID) = Outgoing(Msg.TeleportLandmarkRequest, agentData(agentId, sessionId).uuid(landmarkAssetId).toByteArray(), true)

    // ---- Gestures (ActivateGestures Low 316, DeactivateGestures Low 317) ----

    fun activateGestures(agentId: UUID, sessionId: UUID, gestures: List<Pair<UUID, UUID>>): Outgoing {
        val w = agentData(agentId, sessionId).u32(0).u8(gestures.size.coerceAtMost(255))
        for ((itemId, assetId) in gestures.take(255)) {
            w.uuid(itemId).uuid(assetId).u32(0)
        }
        return Outgoing(Msg.ActivateGestures, w.toByteArray(), true)
    }

    fun deactivateGestures(agentId: UUID, sessionId: UUID, itemIds: List<UUID>): Outgoing {
        val w = agentData(agentId, sessionId).u32(0).u8(itemIds.size.coerceAtMost(255))
        for (itemId in itemIds.take(255)) {
            w.uuid(itemId).u32(0)
        }
        return Outgoing(Msg.DeactivateGestures, w.toByteArray(), true)
    }

    /** Start or stop an avatar animation (`AgentAnimation`, High 5). */
    fun agentAnimation(agentId: UUID, sessionId: UUID, animId: UUID, start: Boolean = true): Outgoing = agentAnimations(agentId, sessionId, listOf(animId to start))

    /** Atomically start and/or stop multiple avatar animations (`AgentAnimation`, High 5). */
    fun agentAnimations(agentId: UUID, sessionId: UUID, updates: List<Pair<UUID, Boolean>>): Outgoing {
        val batch = updates.take(255)
        val w = agentData(agentId, sessionId).u8(batch.size)
        for ((animId, start) in batch) {
            w.uuid(animId).bool(start)
        }
        w.u8(0) // PhysicalAvatarEventList
        return Outgoing(Msg.AgentAnimation, w.toByteArray(), true)
    }

    /** Trigger a 3D sound at [position] (`SoundTrigger`, High 29). */
    fun soundTrigger(
        soundId: UUID,
        ownerId: UUID,
        objectId: UUID,
        parentId: UUID,
        regionHandle: Long,
        position: Vec3,
        gain: Float = 1.0f,
    ): Outgoing = Outgoing(
        Msg.SoundTrigger,
        WireWriter()
            .uuid(soundId).uuid(ownerId).uuid(objectId).uuid(parentId)
            .u64(regionHandle).vec3(position.x, position.y, position.z).f32(gain)
            .toByteArray(),
        false,
    )

    /**
     * Submit an in-world abuse/complaint report over UDP (`UserReport`, Low 133, NotTrusted,
     * Zerocoded in `message_template.msg`). Used when `SendUserReportWithScreenshot` is absent or
     * when no screenshot is attached.
     */
    fun userReport(
        agentId: UUID,
        sessionId: UUID,
        reportType: Int,
        category: Int,
        position: Vec3,
        checkFlags: Int = 0,
        screenshotId: UUID = NULL_UUID,
        objectId: UUID = NULL_UUID,
        abuserId: UUID = NULL_UUID,
        abuseRegionName: String = "",
        abuseRegionId: UUID = NULL_UUID,
        summary: String,
        details: String = "",
        versionString: String = "",
    ): Outgoing = Outgoing(
        Msg.UserReport,
        agentData(agentId, sessionId)
            .u8(reportType and 0xFF)
            .u8(category and 0xFF)
            .vec3(position.x, position.y, position.z)
            .u8(checkFlags and 0xFF)
            .uuid(screenshotId)
            .uuid(objectId)
            .uuid(abuserId)
            .str1(truncateUtf8Bytes(abuseRegionName, 254))
            .uuid(abuseRegionId)
            .str1(truncateUtf8Bytes(summary, 254))
            .str2(truncateUtf8Bytes(details, 65534))
            .str1(truncateUtf8Bytes(versionString, 254))
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    // ---- Grid Directory Search (Dir*Query Low 33..42) ----

    /** Directory query flag requesting group-owned parcels in `PlacesQuery` (Low 29). */
    const val DFQ_GROUP_OWNED: Long = 0x10L

    /**
     * Query parcels owned by an agent or group (`PlacesQuery`, Low 29, Zerocoded).
     * When [queryFlags] includes [DFQ_GROUP_OWNED], pass the target group UUID as [queryId]
     * and a unique correlation UUID as [transactionId].
     */
    fun placesQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        transactionId: UUID = UUID.randomUUID(),
        queryText: String = "",
        queryFlags: Long = DFQ_GROUP_OWNED,
        category: Int = -1,
        simName: String = "",
    ): Outgoing = Outgoing(
        Msg.PlacesQuery,
        agentData(agentId, sessionId)
            .uuid(queryId)
            .uuid(transactionId)
            .str1(queryText.take(254))
            .u32(queryFlags)
            .u8(category and 0xFF)
            .str1(simName.take(254))
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    fun dirPlacesQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryText: String,
        queryFlags: Long = 0x00000401L,
        category: Int = -1,
        simName: String = "",
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirPlacesQuery,
        agentData(agentId, sessionId)
            .uuid(queryId).str1(queryText.take(254)).u32(queryFlags).u8(category and 0xFF)
            .str1(simName.take(254)).s32(queryStart).toByteArray(),
        true,
    )

    fun dirPeopleQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryText: String,
        queryFlags: Long = 0x00000001L,
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirPeopleQuery,
        agentData(agentId, sessionId)
            .uuid(queryId).str1(queryText.take(254)).u32(queryFlags).s32(queryStart).toByteArray(),
        true,
    )

    fun dirEventsQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryText: String,
        queryFlags: Long = 0x00000401L,
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirEventsQuery,
        agentData(agentId, sessionId)
            .uuid(queryId).str1(queryText.take(254)).u32(queryFlags).s32(queryStart).toByteArray(),
        true,
    )

    fun dirGroupsQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryText: String,
        queryFlags: Long = 0x00000401L,
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirGroupsQuery,
        agentData(agentId, sessionId)
            .uuid(queryId).str1(queryText.take(254)).u32(queryFlags).s32(queryStart).toByteArray(),
        true,
    )

    fun dirClassifiedQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryText: String,
        queryFlags: Long = 0x0000000EL,
        category: Long = 0L,
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirClassifiedQuery,
        agentData(agentId, sessionId)
            .uuid(queryId).str1(queryText.take(254)).u32(queryFlags).u32(category).s32(queryStart).toByteArray(),
        true,
    )

    /**
     * Land Sales directory search (`DirLandQuery`, Low 48, NotTrusted, Zerocoded in `message_template.msg`).
     * Encodes `AgentData` (`AgentID`, `SessionID`) and `QueryData` (`QueryID`, `QueryFlags`,
     * `SearchType`, `Price`, `Area`, `QueryStart`).
     */
    fun dirLandQuery(
        agentId: UUID,
        sessionId: UUID,
        queryId: UUID,
        queryFlags: Long = 0x03018000L,
        searchType: Long = 0xFFFFFFFFL,
        price: Int = 0,
        area: Int = 0,
        queryStart: Int = 0,
    ) = Outgoing(
        Msg.DirLandQuery,
        agentData(agentId, sessionId)
            .uuid(queryId)
            .u32(queryFlags)
            .u32(searchType)
            .s32(price)
            .s32(area)
            .s32(queryStart)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    // ---- Land / Parcel Management & Terraform ----

    fun parcelPropertiesUpdate(
        agentId: UUID,
        sessionId: UUID,
        localId: Int,
        updateFlags: Long,
        parcelFlags: Long,
        salePrice: Int,
        name: String,
        description: String,
        musicUrl: String,
        mediaUrl: String,
        mediaId: UUID = NULL_UUID,
        mediaAutoScale: Boolean = true,
        groupId: UUID = NULL_UUID,
        passPrice: Int = 0,
        passHours: Float = 0f,
        landingType: Int = 0,
        userLocation: Vec3 = Vec3.ZERO,
        userLookAt: Vec3 = Vec3(1f, 0f, 0f),
        authBuyerId: UUID = NULL_UUID,
        category: Int = 0,
        snapshotId: UUID = NULL_UUID,
    ) = Outgoing(
        Msg.ParcelPropertiesUpdate,
        agentData(agentId, sessionId)
            .s32(localId)
            .u32(updateFlags)
            .u32(parcelFlags)
            .s32(salePrice)
            .str1(name.take(63))
            .str1(description.take(254))
            .str1(musicUrl.take(254))
            .str1(mediaUrl.take(254))
            .uuid(mediaId)
            .u8(if (mediaAutoScale) 1 else 0)
            .uuid(groupId)
            .s32(passPrice)
            .f32(passHours)
            .u8(category and 0xFF) // Category
            .uuid(authBuyerId) // AuthBuyerID
            .uuid(snapshotId) // SnapshotID
            .vec3(userLocation.x, userLocation.y, userLocation.z) // UserLocation
            .vec3(userLookAt.x, userLookAt.y, userLookAt.z) // UserLookAt
            .u8(landingType)
            .toByteArray(),
        true,
    )

    /** Request per-owner prim counts for a parcel (`ParcelObjectOwnersRequest`, Low 56). */
    fun parcelObjectOwnersRequest(agentId: UUID, sessionId: UUID, localId: Int) = Outgoing(
        Msg.ParcelObjectOwnersRequest,
        agentData(agentId, sessionId).s32(localId).toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Set parcel auto-return timer in minutes (`ParcelSetOtherCleanTime`, Low 200; 0 disables). */
    fun parcelSetOtherCleanTime(agentId: UUID, sessionId: UUID, localId: Int, otherCleanTime: Int) = Outgoing(
        Msg.ParcelSetOtherCleanTime,
        agentData(agentId, sessionId).s32(localId).s32(otherCleanTime.coerceAtLeast(0)).toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Request parcel Allowed (flags=1) or Banned (flags=2) residents list. */
    fun parcelAccessListRequest(agentId: UUID, sessionId: UUID, localId: Int, flags: Long, sequenceId: Int = 1) = Outgoing(
        Msg.ParcelAccessListRequest,
        agentData(agentId, sessionId).s32(sequenceId).u32(flags).s32(localId).toByteArray(),
        true,
    )

    /** Replace parcel Allowed (flags=1) or Banned (flags=2) residents list. */
    fun parcelAccessListUpdate(
        agentId: UUID,
        sessionId: UUID,
        localId: Int,
        flags: Long,
        entries: List<ParcelAccessEntry>,
    ): Outgoing {
        val w = agentData(agentId, sessionId)
            .u32(flags).s32(localId).uuid(UUID.randomUUID()).s32(1).s32(1)
            .u8(entries.size.coerceAtMost(255))
        for (e in entries.take(255)) {
            w.uuid(e.agentId).s32(e.time).u32(e.flags)
        }
        return Outgoing(Msg.ParcelAccessListUpdate, w.toByteArray(), true)
    }

    /** Return objects on parcel: returnType 2 = Owner, 4 = Group, 8 = Other/Non-owner, 16 = Selected list. */
    fun parcelReturnObjects(
        agentId: UUID,
        sessionId: UUID,
        localId: Int,
        returnType: Long,
        ownerIds: List<UUID> = emptyList(),
        taskIds: List<UUID> = emptyList(),
    ): Outgoing {
        val w = agentData(agentId, sessionId).s32(localId).u32(returnType)
        w.u8(ownerIds.size.coerceAtMost(255))
        for (id in ownerIds.take(255)) w.uuid(id)
        w.u8(taskIds.size.coerceAtMost(255))
        for (id in taskIds.take(255)) w.uuid(id)
        return Outgoing(Msg.ParcelReturnObjects, w.toByteArray(), true)
    }

    /** Apply a terraform brush stroke around [west]..[east], [south]..[north] (`ModifyLand`, Low 124). */
    fun modifyLand(
        agentId: UUID,
        sessionId: UUID,
        localId: Int,
        action: Int,
        brushSize: Int,
        seconds: Float,
        height: Float,
        west: Float,
        south: Float,
        east: Float,
        north: Float,
    ) = Outgoing(
        Msg.ModifyLand,
        agentData(agentId, sessionId)
            .u8(action).u8(brushSize.coerceIn(0, 2)).f32(seconds).f32(height)
            .u8(1).s32(localId).f32(west).f32(south).f32(east).f32(north)
            .u8(1).f32((brushSize + 1) * 2f)
            .toByteArray(),
        true,
    )

    // ---- Inventory Folder & Item Management ----

    fun createInventoryFolder(agentId: UUID, sessionId: UUID, folderId: UUID, parentId: UUID, name: String, type: Int = -1) = Outgoing(
        Msg.CreateInventoryFolder,
        agentData(agentId, sessionId).uuid(folderId).uuid(parentId).u8(type and 0xFF).str1(truncateUtf8Bytes(name, 63)).toByteArray(),
        true,
    )

    fun updateInventoryFolder(agentId: UUID, sessionId: UUID, folderId: UUID, parentId: UUID, name: String, type: Int = -1) = Outgoing(
        Msg.UpdateInventoryFolder,
        agentData(agentId, sessionId).u8(1).uuid(folderId).uuid(parentId).u8(type and 0xFF).str1(truncateUtf8Bytes(name, 63)).toByteArray(),
        true,
    )

    fun moveInventoryFolder(agentId: UUID, sessionId: UUID, folderId: UUID, newParentId: UUID) = Outgoing(
        Msg.MoveInventoryFolder,
        agentData(agentId, sessionId).bool(true).u8(1).uuid(folderId).uuid(newParentId).toByteArray(),
        true,
    )

    fun removeInventoryFolder(agentId: UUID, sessionId: UUID, folderId: UUID) = Outgoing(
        Msg.RemoveInventoryFolder,
        agentData(agentId, sessionId).u8(1).uuid(folderId).toByteArray(),
        true,
    )

    fun moveInventoryItem(agentId: UUID, sessionId: UUID, itemId: UUID, newFolderId: UUID, newName: String = "") = Outgoing(
        Msg.MoveInventoryItem,
        agentData(agentId, sessionId).bool(true).u8(1).uuid(itemId).uuid(newFolderId).str1(truncateUtf8Bytes(newName, 63)).toByteArray(),
        true,
    )

    /**
     * Update an inventory item's metadata, permissions, and sale info (`UpdateInventoryItem`, Low 266).
     * Encodes the exact `LLInventoryItem` wire block including its unsigned 32-bit CRC.
     */
    fun updateInventoryItem(
        agentId: UUID,
        sessionId: UUID,
        item: InventoryItem,
        transactionId: UUID = NULL_UUID,
        callbackId: Long = 0L,
    ): Outgoing {
        val crc = item.computeCrc32()
        return Outgoing(
            Msg.UpdateInventoryItem,
            agentData(agentId, sessionId)
                .uuid(transactionId)
                .u8(1)
                .uuid(item.id)
                .uuid(item.parentId)
                .u32(callbackId)
                .uuid(item.creatorId)
                .uuid(item.ownerId)
                .uuid(item.groupId)
                .u32(item.baseMask)
                .u32(item.ownerMask)
                .u32(item.groupMask)
                .u32(item.everyoneMask)
                .u32(item.nextOwnerMask)
                .bool(item.groupOwned)
                .uuid(transactionId)
                .u8(item.assetType and 0xFF)
                .u8(item.invType and 0xFF)
                .u32(item.flags.toLong() and 0xFFFFFFFFL)
                .u8(item.saleType and 0xFF)
                .s32(item.salePrice)
                .str1(truncateUtf8Bytes(item.name, 63))
                .str1(truncateUtf8Bytes(item.description, 127))
                .s32(item.creationDate)
                .u32(crc)
                .toByteArray(),
            true,
        )
    }

    /**
     * Copy an embedded item from a notecard into an inventory folder (`CopyInventoryFromNotecard`, Low 265).
     * For agent inventory notecards, [objectId] is [NULL_UUID]; for in-world object task notecards,
     * [objectId] is the task/prim UUID.
     */
    fun copyInventoryFromNotecard(
        agentId: UUID,
        sessionId: UUID,
        notecardItemId: UUID,
        itemId: UUID,
        folderId: UUID,
        objectId: UUID = NULL_UUID,
    ): Outgoing = Outgoing(
        Msg.CopyInventoryFromNotecard,
        agentData(agentId, sessionId)
            .uuid(notecardItemId)
            .uuid(objectId)
            .u8(1)
            .uuid(itemId)
            .uuid(folderId)
            .toByteArray(),
        true,
    )

    /** Copy an inventory item into [newFolderId] (`CopyInventoryItem`, Low 269). */
    fun copyInventoryItem(
        agentId: UUID,
        sessionId: UUID,
        oldItemId: UUID,
        newFolderId: UUID,
        newName: String = "",
        oldAgentId: UUID = agentId,
        callbackId: Long = 0L,
    ) = Outgoing(
        Msg.CopyInventoryItem,
        agentData(agentId, sessionId)
            .u8(1)
            .u32(callbackId)
            .uuid(oldAgentId)
            .uuid(oldItemId)
            .uuid(newFolderId)
            .str1(truncateUtf8Bytes(newName, 63))
            .toByteArray(),
        true,
    )

    fun removeInventoryItem(agentId: UUID, sessionId: UUID, itemId: UUID) = Outgoing(
        Msg.RemoveInventoryItem,
        agentData(agentId, sessionId).u8(1).uuid(itemId).toByteArray(),
        true,
    )

    fun purgeInventoryDescendents(agentId: UUID, sessionId: UUID, folderId: UUID) = Outgoing(
        Msg.PurgeInventoryDescendents,
        agentData(agentId, sessionId).uuid(folderId).toByteArray(),
        true,
    )

    /** Request folder children over UDP (`FetchInventoryDescendents`, Low 277). */
    fun fetchInventoryDescendents(
        agentId: UUID,
        sessionId: UUID,
        folderId: UUID,
        ownerId: UUID = agentId,
        sortOrder: Int = 1,
        fetchFolders: Boolean = true,
        fetchItems: Boolean = true,
    ) = Outgoing(
        Msg.FetchInventoryDescendents,
        agentData(agentId, sessionId)
            .uuid(folderId)
            .uuid(ownerId)
            .s32(sortOrder)
            .bool(fetchFolders)
            .bool(fetchItems)
            .toByteArray(),
        true,
    )

    /** Encode an `InventoryDescendents` (Low 278) reply with child folders and items. */
    fun inventoryDescendents(
        folderId: UUID,
        ownerId: UUID,
        version: Int,
        descendents: Int,
        folders: List<InventoryFolder>,
        items: List<InventoryItem>,
    ): Outgoing {
        val w = WireWriter()
            .uuid(folderId)
            .uuid(ownerId)
            .s32(version)
            .s32(descendents)
        val folderChunk = folders.take(255)
        w.u8(folderChunk.size)
        for (f in folderChunk) {
            w.uuid(f.id)
                .uuid(f.parentId ?: NULL_UUID)
                .u8(f.typeDefault and 0xFF)
                .str1(truncateUtf8Bytes(f.name, 63))
        }
        val itemChunk = items.take(255)
        w.u8(itemChunk.size)
        for (item in itemChunk) {
            w.uuid(item.id)
                .uuid(item.parentId)
                .uuid(item.creatorId)
                .uuid(item.ownerId)
                .uuid(item.groupId)
                .u32(item.baseMask)
                .u32(item.ownerMask)
                .u32(item.groupMask)
                .u32(item.everyoneMask)
                .u32(item.nextOwnerMask)
                .bool(item.groupOwned)
                .uuid(item.assetId ?: NULL_UUID)
                .u8(item.assetType and 0xFF)
                .u8(item.invType and 0xFF)
                .u32(item.flags.toLong() and 0xFFFFFFFFL)
                .u8(item.saleType and 0xFF)
                .s32(item.salePrice)
                .str1(truncateUtf8Bytes(item.name, 63))
                .str1(truncateUtf8Bytes(item.description, 127))
                .s32(item.creationDate)
                .u32(item.crc32)
        }
        return Outgoing(Msg.InventoryDescendents, w.toByteArray(), true)
    }

    // ---- Object Inspect, Rename, Buy ----

    fun objectBuy(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        saleType: Int,
        salePrice: Int,
        categoryId: UUID = NULL_UUID,
        groupId: UUID = NULL_UUID,
    ): Outgoing = Outgoing(
        Msg.ObjectBuy,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(categoryId)
            .u8(1)
            .u32(localId)
            .u8(saleType and 0xFF)
            .s32(salePrice)
            .toByteArray(),
        true,
    )

    fun objectName(agentId: UUID, sessionId: UUID, localId: Long, name: String): Outgoing = Outgoing(
        Msg.ObjectName,
        agentData(agentId, sessionId).u8(1).u32(localId).str1(name.take(63)).toByteArray(),
        true,
    )

    fun objectDescription(agentId: UUID, sessionId: UUID, localId: Long, description: String): Outgoing = Outgoing(
        Msg.ObjectDescription,
        agentData(agentId, sessionId).u8(1).u32(localId).str1(description.take(127)).toByteArray(),
        true,
    )

    // ---- Build Studio, Shape, Flags, TextureEntry, Task Inventory, & LSL Scripts ----

    fun objectShape(agentId: UUID, sessionId: UUID, localId: Long, params: PrimParams): Outgoing {
        val pathBegin = (params.pathBegin / 0.00002f).toInt().coerceIn(0, 50000)
        val pathEnd = (50000 - (params.pathEnd / 0.00002f).toInt()).coerceIn(0, 50000)
        val pathScaleX = (200 - (params.pathScaleX * 100f).toInt()).coerceIn(0, 200)
        val pathScaleY = (200 - (params.pathScaleY * 100f).toInt()).coerceIn(0, 200)
        val pathShearX = (params.shearX * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathShearY = (params.shearY * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTwist = (params.twist * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTwistBegin = (params.twistBegin * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathRadiusOffset = (params.radiusOffset * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTaperX = (params.taperX * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTaperY = (params.taperY * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathRevolutions = (((params.revolutions - 1f) / 0.015f).toInt()).coerceIn(0, 255)
        val pathSkew = (params.skew * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val profileBegin = (params.profileBegin / 0.00002f).toInt().coerceIn(0, 50000)
        val profileEnd = (50000 - (params.profileEnd / 0.00002f).toInt()).coerceIn(0, 50000)
        val profileHollow = (params.profileHollow / 0.00002f).toInt().coerceIn(0, 50000)

        return Outgoing(
            Msg.ObjectShape,
            agentData(agentId, sessionId)
                .u8(1)
                .u32(localId)
                .u8(params.pathCurve)
                .u8(params.profileCurve)
                .u16(pathBegin)
                .u16(pathEnd)
                .u8(pathScaleX)
                .u8(pathScaleY)
                .u8(pathShearX)
                .u8(pathShearY)
                .u8(pathTwist)
                .u8(pathTwistBegin)
                .u8(pathRadiusOffset)
                .u8(pathTaperX)
                .u8(pathTaperY)
                .u8(pathRevolutions)
                .u8(pathSkew)
                .u16(profileBegin)
                .u16(profileEnd)
                .u16(profileHollow)
                .toByteArray(),
            true,
        )
    }

    fun objectFlagUpdate(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        usePhysics: Boolean,
        isTemporary: Boolean,
        isPhantom: Boolean,
        castShadows: Boolean,
        extraPhysics: app.linkpoint.core.scene.ObjectPhysicsData? = null,
    ): Outgoing {
        val w = agentData(agentId, sessionId)
            .u32(localId)
            .bool(usePhysics)
            .bool(isTemporary)
            .bool(isPhantom)
            .bool(castShadows)
        if (extraPhysics == null) {
            w.u8(0) // ExtraPhysics block count
        } else {
            val clamped = extraPhysics.clamped()
            w.u8(1)
                .u8(clamped.physicsShapeType)
                .f32(clamped.density)
                .f32(clamped.friction)
                .f32(clamped.restitution)
                .f32(clamped.gravityMultiplier)
        }
        return Outgoing(Msg.ObjectFlagUpdate, w.toByteArray(), true)
    }

    /**
     * Update object click action (`ObjectClickAction`, Low 95, NotTrusted, Unencoded).
     * `AgentData { AgentID, SessionID }`, `ObjectData Variable { ObjectLocalID U32, ClickAction U8 }`.
     */
    fun objectClickAction(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
        clickAction: Int,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectClickAction requires between 1 and 255 localIds" }
        val w = agentData(agentId, sessionId).u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId).u8(clickAction and 0xFF)
        }
        return Outgoing(Msg.ObjectClickAction, w.toByteArray(), reliable = true, zeroCoded = false)
    }

    /**
     * Transfer object ownership or deed to a group (`ObjectOwner`, Low 100, NotTrusted, Zerocoded).
     * `AgentData { AgentID, SessionID }`, `HeaderData { Override BOOL, OwnerID LLUUID, GroupID LLUUID }`,
     * `ObjectData Variable { ObjectLocalID U32 }`.
     * When deeding to a group, [ownerId] is [NULL_UUID] and [groupId] is the target group UUID.
     */
    fun objectOwner(
        agentId: UUID,
        sessionId: UUID,
        ownerId: UUID,
        groupId: UUID,
        localIds: List<Long>,
        override: Boolean = false,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectOwner requires between 1 and 255 localIds" }
        val w = agentData(agentId, sessionId)
            .bool(override)
            .uuid(ownerId)
            .uuid(groupId)
            .u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId)
        }
        return Outgoing(Msg.ObjectOwner, w.toByteArray(), reliable = true, zeroCoded = true)
    }

    /**
     * Assign or clear an object's group (`ObjectGroup`, Low 101, NotTrusted, Zerocoded).
     * `AgentData { AgentID, SessionID, GroupID }`, `ObjectData Variable { ObjectLocalID U32 }`.
     */
    fun objectGroup(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        localIds: List<Long>,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectGroup requires between 1 and 255 localIds" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId)
        }
        return Outgoing(Msg.ObjectGroup, w.toByteArray(), reliable = true, zeroCoded = true)
    }

    fun objectImage(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        textureEntry: ByteArray,
        mediaUrl: String = "",
    ): Outgoing = Outgoing(
        Msg.ObjectImage,
        agentData(agentId, sessionId)
            .u8(1)
            .u32(localId)
            .str1(mediaUrl.take(254))
            .bin2(textureEntry)
            .toByteArray(),
        true,
    )

    fun objectDuplicate(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
        offset: Vec3,
        dupFlags: Long = 0L,
        groupId: UUID = NULL_UUID,
    ): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .vec3(offset.x, offset.y, offset.z)
            .u32(dupFlags)
            .u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectDuplicate, w.toByteArray(), true)
    }

    /** Link two or more prims into one linkset (`ObjectLink`, Low 115). The first ID in [localIds] becomes the root prim. */
    fun objectLink(agentId: UUID, sessionId: UUID, localIds: List<Long>): Outgoing {
        require(localIds.size in 2..255) { "ObjectLink requires between 2 and 255 localIds" }
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectLink, w.toByteArray(), true)
    }

    fun objectDelink(agentId: UUID, sessionId: UUID, localIds: List<Long>): Outgoing {
        require(localIds.size in 1..255)
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(Msg.ObjectDelink, w.toByteArray(), true)
    }

    /**
     * Update object permissions (`ObjectPermissions`, Low 105).
     * [field]: 0x01 Base, 0x02 Owner, 0x04 Group, 0x08 Everyone, 0x10 NextOwner.
     * [set]: true to grant bits in [mask], false to revoke bits in [mask].
     */
    fun objectPermissions(
        agentId: UUID,
        sessionId: UUID,
        localIds: List<Long>,
        field: Int,
        set: Boolean,
        mask: Long,
        override: Boolean = false,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectPermissions requires between 1 and 255 localIds" }
        val w = agentData(agentId, sessionId)
            .bool(override)
            .u8(localIds.size)
        for (localId in localIds) {
            w.u32(localId)
                .u8(field and 0xFF)
                .u8(if (set) 1 else 0)
                .u32(mask and 0xFFFFFFFFL)
        }
        return Outgoing(Msg.ObjectPermissions, w.toByteArray(), true)
    }

    fun objectSaleInfo(agentId: UUID, sessionId: UUID, localId: Long, saleType: Int, salePrice: Int): Outgoing = Outgoing(
        Msg.ObjectSaleInfo,
        agentData(agentId, sessionId)
            .u8(1)
            .u32(localId)
            .u8(saleType and 0xFF)
            .s32(salePrice)
            .toByteArray(),
        true,
    )

    fun requestTaskInventory(agentId: UUID, sessionId: UUID, localId: Long): Outgoing = Outgoing(
        Msg.RequestTaskInventory,
        agentData(agentId, sessionId).u32(localId).toByteArray(),
        true,
    )

    /** Rez a new LSL script inside an in-world prim (`RezScript`, Low 304). */
    fun rezScript(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        groupId: UUID = NULL_UUID,
        enabled: Boolean = true,
        itemId: UUID = NULL_UUID,
        folderId: UUID = NULL_UUID,
        name: String = "New Script",
        description: String = "",
        baseMask: Long = 0x7FFFFFFFL,
        ownerMask: Long = 0x7FFFFFFFL,
        groupMask: Long = 0L,
        everyoneMask: Long = 0L,
        nextOwnerMask: Long = 0x0008E000L,
        groupOwned: Boolean = false,
        creationDate: Int = (System.currentTimeMillis() / 1000L).toInt(),
    ): Outgoing {
        val crc = InventoryItem.computeCrc32(
            itemId = itemId,
            parentId = folderId,
            creatorId = agentId,
            ownerId = agentId,
            lastOwnerId = NULL_UUID,
            groupId = groupId,
            baseMask = baseMask,
            ownerMask = ownerMask,
            everyoneMask = everyoneMask,
            groupMask = groupMask,
            nextOwnerMask = nextOwnerMask,
            assetId = NULL_UUID,
            assetType = 10,
            invType = 10,
            flags = 0,
            salePrice = 0,
            saleType = 0,
            creationDate = creationDate,
        )
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            // UpdateBlock
            .u32(localId)
            .u8(if (enabled) 1 else 0)
            // InventoryBlock
            .uuid(itemId)
            .uuid(folderId)
            .uuid(agentId) // CreatorID
            .uuid(agentId) // OwnerID
            .uuid(groupId) // GroupID
            .u32(baseMask and 0xFFFFFFFFL)
            .u32(ownerMask and 0xFFFFFFFFL)
            .u32(groupMask and 0xFFFFFFFFL)
            .u32(everyoneMask and 0xFFFFFFFFL)
            .u32(nextOwnerMask and 0xFFFFFFFFL)
            .bool(groupOwned)
            .uuid(NULL_UUID) // TransactionID
            .u8(10) // Type = AT_LSL_TEXT (S8)
            .u8(10) // InvType = IT_LSL (S8)
            .u32(0L) // Flags
            .u8(0) // SaleType
            .s32(0) // SalePrice
            .str1(truncateUtf8Bytes(name, 254))
            .str1(truncateUtf8Bytes(description, 254))
            .s32(creationDate)
            .u32(crc)
        return Outgoing(Msg.RezScript, w.toByteArray(), true)
    }

    /** Copy/insert an agent inventory item into an in-world prim's contents (`UpdateTaskInventory`, Low 286). */
    fun updateTaskInventory(
        agentId: UUID,
        sessionId: UUID,
        localId: Long,
        item: InventoryItem,
        key: Int = 0,
    ): Outgoing {
        val effectiveCreator = if (item.creatorId == NULL_UUID) agentId else item.creatorId
        val effectiveOwner = if (item.ownerId == NULL_UUID) agentId else item.ownerId
        val crc = InventoryItem.computeCrc32(
            itemId = item.id,
            parentId = item.parentId,
            creatorId = effectiveCreator,
            ownerId = effectiveOwner,
            lastOwnerId = item.lastOwnerId,
            groupId = item.groupId,
            baseMask = item.baseMask,
            ownerMask = item.ownerMask,
            everyoneMask = item.everyoneMask,
            groupMask = item.groupMask,
            nextOwnerMask = item.nextOwnerMask,
            assetId = item.assetId ?: NULL_UUID,
            assetType = item.assetType,
            invType = item.invType,
            flags = item.flags,
            salePrice = item.salePrice,
            saleType = item.saleType,
            creationDate = item.creationDate,
        )
        val w = agentData(agentId, sessionId)
            // UpdateData
            .u32(localId)
            .u8(key and 0xFF)
            // InventoryData
            .uuid(item.id)
            .uuid(item.parentId)
            .uuid(effectiveCreator)
            .uuid(effectiveOwner)
            .uuid(item.groupId)
            .u32(item.baseMask and 0xFFFFFFFFL)
            .u32(item.ownerMask and 0xFFFFFFFFL)
            .u32(item.groupMask and 0xFFFFFFFFL)
            .u32(item.everyoneMask and 0xFFFFFFFFL)
            .u32(item.nextOwnerMask and 0xFFFFFFFFL)
            .bool(item.groupOwned)
            .uuid(NULL_UUID) // TransactionID (NULL_UUID for existing inventory items)
            .u8(item.assetType and 0xFF)
            .u8(item.invType and 0xFF)
            .u32(item.flags.toLong() and 0xFFFFFFFFL)
            .u8(item.saleType and 0xFF)
            .s32(item.salePrice)
            .str1(truncateUtf8Bytes(item.name, 254))
            .str1(truncateUtf8Bytes(item.description, 254))
            .s32(item.creationDate)
            .u32(crc)
        return Outgoing(Msg.UpdateTaskInventory, w.toByteArray(), true)
    }

    fun removeTaskInventory(agentId: UUID, sessionId: UUID, localId: Long, itemId: UUID): Outgoing = Outgoing(
        Msg.RemoveTaskInventory,
        agentData(agentId, sessionId).u32(localId).uuid(itemId).toByteArray(),
        true,
    )

    /** Copy/move an item from an in-world task's contents into an agent inventory folder (`MoveTaskInventory`, Low 288). */
    fun moveTaskInventory(agentId: UUID, sessionId: UUID, folderId: UUID, localId: Long, itemId: UUID): Outgoing = Outgoing(
        Msg.MoveTaskInventory,
        agentData(agentId, sessionId).uuid(folderId).u32(localId).uuid(itemId).toByteArray(),
        true,
    )

    fun getScriptRunning(agentId: UUID, sessionId: UUID, objectId: UUID, itemId: UUID): Outgoing = Outgoing(
        Msg.GetScriptRunning,
        agentData(agentId, sessionId).uuid(objectId).uuid(itemId).toByteArray(),
        true,
    )

    fun setScriptRunning(agentId: UUID, sessionId: UUID, objectId: UUID, itemId: UUID, running: Boolean): Outgoing = Outgoing(
        Msg.SetScriptRunning,
        agentData(agentId, sessionId).uuid(objectId).uuid(itemId).bool(running).toByteArray(),
        true,
    )

    fun scriptReset(agentId: UUID, sessionId: UUID, objectId: UUID, itemId: UUID): Outgoing = Outgoing(
        Msg.ScriptReset,
        agentData(agentId, sessionId).uuid(objectId).uuid(itemId).toByteArray(),
        true,
    )

    // ---- Avatar Appearance & Wearables ----

    private val DEFAULT_AVATAR_BOUNDING_SIZE = Vec3(0.45f, 0.6f, 1.75f)

    fun agentSetAppearance(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        size: Vec3? = null,
        visualParams: ByteArray,
        textureEntry: ByteArray = ByteArray(0),
        wearableData: List<Pair<Int, UUID>> = emptyList(),
        hoverZ: Float = 0f,
    ): Outgoing {
        val candidateSize = size ?: VisualParams.computeAvatarSize(visualParams)
        val resolvedSize = if (
            candidateSize.x.isFinite() && candidateSize.x > 0.01f &&
            candidateSize.y.isFinite() && candidateSize.y > 0.01f &&
            candidateSize.z.isFinite() && candidateSize.z > 0.01f
        ) {
            candidateSize
        } else {
            DEFAULT_AVATAR_BOUNDING_SIZE
        }
        val safeHoverZ = if (hoverZ.isFinite()) hoverZ.coerceIn(-2.0f, 2.0f) else 0f
        val wearableList = wearableData.take(255)
        val count = visualParams.size.coerceAtMost(255)
        val w = agentData(agentId, sessionId)
            .u32(serialNum)
            .vec3(resolvedSize.x, resolvedSize.y, resolvedSize.z)
            .u8(wearableList.size)
        for ((textureIndex, cacheId) in wearableList) {
            w.uuid(cacheId).u8(textureIndex and 0xFF)
        }
        w.bin2(textureEntry)
            .u8(count)
        for (i in 0 until count) {
            w.u8(visualParams[i].toInt() and 0xFF)
        }
        w.vec3(0f, 0f, safeHoverZ)
        return Outgoing(Msg.AgentSetAppearance, w.toByteArray(), true, zeroCoded = true)
    }

    /** `RebakeAvatarTextures` (Low 87, Trusted, Unencoded): server-to-client request to rebake a texture UUID (also used in tests). */
    fun rebakeAvatarTextures(textureId: UUID): Outgoing = Outgoing(
        Msg.RebakeAvatarTextures,
        WireWriter().uuid(textureId).toByteArray(),
        true,
    )

    fun agentIsNowWearing(
        agentId: UUID,
        sessionId: UUID,
        wearables: List<Pair<UUID, Int>>,
        includeAllSlots: Boolean = false,
    ): Outgoing {
        val list = if (includeAllSlots) {
            val byType = LinkedHashMap<Int, MutableList<UUID>>()
            for ((itemId, wearableType) in wearables) {
                byType.getOrPut(wearableType) { ArrayList() }.add(itemId)
            }
            val standardSlots = WearableType.entries.sortedBy { it.code }.flatMap { type ->
                val items = byType[type.code]
                if (items.isNullOrEmpty()) {
                    listOf(NULL_UUID to type.code)
                } else {
                    items.map { it to type.code }
                }
            }
            val extraSlots = byType.entries
                .filter { (code, _) -> WearableType.fromCode(code) == null }
                .flatMap { (code, items) -> items.map { it to code } }
            (standardSlots + extraSlots).take(255)
        } else {
            wearables.take(255)
        }
        val w = agentData(agentId, sessionId).u8(list.size)
        for ((itemId, wearableType) in list) {
            w.uuid(itemId).u8(wearableType and 0xFF)
        }
        return Outgoing(Msg.AgentIsNowWearing, w.toByteArray(), true)
    }

    fun linkInventoryItem(
        agentId: UUID,
        sessionId: UUID,
        folderId: UUID,
        oldItemId: UUID,
        assetType: Int,
        invType: Int,
        name: String,
        description: String = "",
        callbackId: Long = 0L,
        transactionId: UUID = UUID.randomUUID(),
    ): Outgoing = Outgoing(
        Msg.LinkInventoryItem,
        agentData(agentId, sessionId)
            .u32(callbackId)
            .uuid(folderId)
            .uuid(transactionId)
            .uuid(oldItemId)
            .u8(assetType and 0xFF)
            .u8(invType and 0xFF)
            .str1(truncateUtf8Bytes(name, 254))
            .str1(truncateUtf8Bytes(description, 254))
            .toByteArray(),
        true,
    )

    fun agentWearablesRequest(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(
        Msg.AgentWearablesRequest,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    /**
     * Simulator-only `AgentWearablesUpdate` (Low 382, Trusted, Zerocoded): kept for simulator-side
     * test mocks; clients must transmit `AgentIsNowWearing` (Low 383) instead.
     */
    fun agentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        wearables: List<WornWearable>,
    ): Outgoing {
        val list = wearables.take(255)
        val w = agentData(agentId, sessionId)
            .u32(serialNum)
            .u8(list.size)
        for (entry in list) {
            w.uuid(entry.itemId)
                .uuid(entry.assetId)
                .u8(entry.wearableType.code and 0xFF)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
    }
    fun agentCachedTexture(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Int,
        wearables: List<Pair<Int, UUID>>,
    ): Outgoing {
        val list = wearables.take(255)
        val w = agentData(agentId, sessionId).s32(serialNum).u8(list.size)
        for ((wearableIdx, textureId) in list) {
            w.uuid(textureId).u8(wearableIdx and 0xFF)
        }
        return Outgoing(Msg.AgentCachedTexture, w.toByteArray(), true)
    }

    /** `AgentCachedTextureResponse` (Low 385, Trusted, Zerocoded): server-to-client reply with cached bake UUIDs (also used in tests). */
    fun agentCachedTextureResponse(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Int,
        wearables: List<Incoming.CachedTextureEntry>,
    ): Outgoing {
        val list = wearables.take(255)
        val w = agentData(agentId, sessionId).s32(serialNum).u8(list.size)
        for (entry in list) {
            w.uuid(entry.textureId)
                .u8(entry.textureIndex and 0xFF)
                .str1(entry.hostName.take(254))
        }
        return Outgoing(Msg.AgentCachedTextureResponse, w.toByteArray(), true)
    }

    // ---- Profile Updates, Picks, Classifieds, Private Notes, Estate & Parcel Actions ----

    fun genericMessage(
        agentId: UUID,
        sessionId: UUID,
        method: String,
        params: List<String> = emptyList(),
        invoice: UUID = NULL_UUID,
        transactionId: UUID = UUID.randomUUID(),
    ): Outgoing {
        val w = agentData(agentId, sessionId)
            .uuid(transactionId)
            .str1(method.take(254))
            .uuid(invoice)
            .u8(params.size.coerceAtMost(255))
        for (p in params.take(255)) {
            w.str1(p.take(254))
        }
        return Outgoing(Msg.GenericMessage, w.toByteArray(), true)
    }

    fun avatarPropertiesUpdate(
        agentId: UUID,
        sessionId: UUID,
        imageId: UUID,
        flImageId: UUID = NULL_UUID,
        aboutText: String,
        flAboutText: String = "",
        allowPublish: Boolean = true,
        maturePublish: Boolean = false,
        profileUrl: String = "",
    ): Outgoing = Outgoing(
        Msg.AvatarPropertiesUpdate,
        agentData(agentId, sessionId)
            .uuid(imageId)
            .uuid(flImageId)
            .str2(aboutText.take(4096))
            .str1(flAboutText.take(254))
            .bool(allowPublish)
            .bool(maturePublish)
            .str1(profileUrl.take(254))
            .toByteArray(),
        true,
    )

    fun avatarNotesUpdate(
        agentId: UUID,
        sessionId: UUID,
        targetId: UUID,
        notes: String,
    ): Outgoing = Outgoing(
        Msg.AvatarNotesUpdate,
        agentData(agentId, sessionId)
            .uuid(targetId)
            .str2(notes.take(4096))
            .toByteArray(),
        true,
    )

    fun pickInfoUpdate(
        agentId: UUID,
        sessionId: UUID,
        pickId: UUID,
        creatorId: UUID,
        topPick: Boolean = false,
        parcelId: UUID = NULL_UUID,
        name: String,
        desc: String,
        snapshotId: UUID = NULL_UUID,
        posGlobalX: Double,
        posGlobalY: Double,
        posGlobalZ: Double,
        sortOrder: Int = 0,
        enabled: Boolean = true,
    ): Outgoing = Outgoing(
        Msg.PickInfoUpdate,
        agentData(agentId, sessionId)
            .uuid(pickId)
            .uuid(creatorId)
            .bool(topPick)
            .uuid(parcelId)
            .str1(name.take(254))
            .str2(desc.take(4096))
            .uuid(snapshotId)
            .vec3d(posGlobalX, posGlobalY, posGlobalZ)
            .s32(sortOrder)
            .bool(enabled)
            .toByteArray(),
        true,
    )

    fun pickDelete(agentId: UUID, sessionId: UUID, pickId: UUID): Outgoing = Outgoing(
        Msg.PickDelete,
        agentData(agentId, sessionId).uuid(pickId).toByteArray(),
        true,
    )

    fun classifiedInfoRequest(agentId: UUID, sessionId: UUID, classifiedId: UUID): Outgoing = Outgoing(
        Msg.ClassifiedInfoRequest,
        agentData(agentId, sessionId).uuid(classifiedId).toByteArray(),
        true,
    )

    fun classifiedInfoUpdate(
        agentId: UUID,
        sessionId: UUID,
        classifiedId: UUID,
        category: Long = 1L,
        name: String,
        desc: String,
        parcelId: UUID = NULL_UUID,
        parentEstate: Long = 0L,
        snapshotId: UUID = NULL_UUID,
        posGlobalX: Double,
        posGlobalY: Double,
        posGlobalZ: Double,
        classifiedFlags: Int = 0,
        priceForListing: Int = 50,
    ): Outgoing = Outgoing(
        Msg.ClassifiedInfoUpdate,
        agentData(agentId, sessionId)
            .uuid(classifiedId)
            .u32(category)
            .str1(name.take(254))
            .str2(desc.take(4096))
            .uuid(parcelId)
            .u32(parentEstate)
            .uuid(snapshotId)
            .vec3d(posGlobalX, posGlobalY, posGlobalZ)
            .u8(classifiedFlags and 0xFF)
            .s32(priceForListing)
            .toByteArray(),
        true,
    )

    fun classifiedDelete(agentId: UUID, sessionId: UUID, classifiedId: UUID): Outgoing = Outgoing(
        Msg.ClassifiedDelete,
        agentData(agentId, sessionId).uuid(classifiedId).toByteArray(),
        true,
    )

    fun parcelDeedToGroup(agentId: UUID, sessionId: UUID, groupId: UUID, localId: Int): Outgoing = Outgoing(
        Msg.ParcelDeedToGroup,
        agentData(agentId, sessionId).uuid(groupId).s32(localId).toByteArray(),
        true,
    )

    fun parcelBuy(
        agentId: UUID,
        sessionId: UUID,
        localId: Int,
        price: Int,
        area: Int,
        groupId: UUID = NULL_UUID,
        finalBuy: Boolean = true,
        isGroupOwned: Boolean = false,
        removeContribution: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.ParcelBuy,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .bool(finalBuy)
            .bool(isGroupOwned)
            .bool(removeContribution)
            .s32(localId)
            .s32(area)
            .s32(price)
            .toByteArray(),
        true,
    )

    fun parcelBuyPass(agentId: UUID, sessionId: UUID, localId: Int): Outgoing = Outgoing(
        Msg.ParcelBuyPass,
        agentData(agentId, sessionId).s32(localId).toByteArray(),
        true,
    )

    fun parcelReclaim(agentId: UUID, sessionId: UUID, localId: Int): Outgoing = Outgoing(
        Msg.ParcelReclaim,
        agentData(agentId, sessionId).s32(localId).toByteArray(),
        true,
    )

    /** Permanently abandon/release an owned parcel (`ParcelRelease`, Low 212). */
    fun parcelRelease(agentId: UUID, sessionId: UUID, localId: Int): Outgoing = Outgoing(
        Msg.ParcelRelease,
        agentData(agentId, sessionId).s32(localId).toByteArray(),
        true,
    )

    /**
     * Request parcel properties for a region rectangle (`ParcelPropertiesRequest`, Medium 11).
     * Bounds are snapped to the 4m parcel grid (`0f..256f`).
     */
    fun parcelPropertiesRequest(
        agentId: UUID,
        sessionId: UUID,
        sequenceId: Int,
        west: Float,
        south: Float,
        east: Float,
        north: Float,
        snapSelection: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.ParcelPropertiesRequest,
        agentData(agentId, sessionId)
            .s32(sequenceId)
            .f32(ParcelSelectionBounds.snapCoordinate(west))
            .f32(ParcelSelectionBounds.snapCoordinate(south))
            .f32(ParcelSelectionBounds.snapCoordinate(east))
            .f32(ParcelSelectionBounds.snapCoordinate(north))
            .bool(snapSelection)
            .toByteArray(),
        true,
    )

    /**
     * Subdivide an owned parcel along a 4m-aligned rectangle (`ParcelDivide`, Low 211).
     * Bounds are snapped to the 4m parcel grid (`0f..256f`).
     */
    fun parcelDivide(
        agentId: UUID,
        sessionId: UUID,
        west: Float,
        south: Float,
        east: Float,
        north: Float,
    ): Outgoing = Outgoing(
        Msg.ParcelDivide,
        agentData(agentId, sessionId)
            .f32(ParcelSelectionBounds.snapCoordinate(west))
            .f32(ParcelSelectionBounds.snapCoordinate(south))
            .f32(ParcelSelectionBounds.snapCoordinate(east))
            .f32(ParcelSelectionBounds.snapCoordinate(north))
            .toByteArray(),
        true,
    )

    /**
     * Join adjacent same-owner parcels spanning a 4m-aligned rectangle (`ParcelJoin`, Low 210).
     * Bounds are snapped to the 4m parcel grid (`0f..256f`).
     */
    fun parcelJoin(
        agentId: UUID,
        sessionId: UUID,
        west: Float,
        south: Float,
        east: Float,
        north: Float,
    ): Outgoing = Outgoing(
        Msg.ParcelJoin,
        agentData(agentId, sessionId)
            .f32(ParcelSelectionBounds.snapCoordinate(west))
            .f32(ParcelSelectionBounds.snapCoordinate(south))
            .f32(ParcelSelectionBounds.snapCoordinate(east))
            .f32(ParcelSelectionBounds.snapCoordinate(north))
            .toByteArray(),
        true,
    )

    fun requestRegionInfo(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(
        Msg.RequestRegionInfo,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    fun estateCovenantRequest(agentId: UUID, sessionId: UUID): Outgoing = Outgoing(
        Msg.EstateCovenantRequest,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    /** Request Top Scripts (`0`) or Top Colliders (`1`) report (`LandStatRequest`, Low 421). */
    fun landStatRequest(
        agentId: UUID,
        sessionId: UUID,
        reportType: LandStatReportType,
        requestFlags: Long = LandStatRequestFlags.NONE,
        filter: String = "",
        parcelLocalId: Int = 0,
    ): Outgoing = Outgoing(
        Msg.LandStatRequest,
        agentData(agentId, sessionId)
            .u32(reportType.code)
            .u32(requestFlags)
            .str1(filter.take(254))
            .s32(parcelLocalId)
            .toByteArray(),
        true,
    )

    fun estateOwnerMessage(
        agentId: UUID,
        sessionId: UUID,
        method: String,
        params: List<String> = emptyList(),
        invoice: UUID = NULL_UUID,
        transactionId: UUID = UUID.randomUUID(),
    ): Outgoing {
        val w = agentData(agentId, sessionId)
            .uuid(transactionId)
            .str1(method.take(254))
            .uuid(invoice)
            .u8(params.size.coerceAtMost(255))
        for (p in params.take(255)) {
            w.str1(p.take(254))
        }
        return Outgoing(Msg.EstateOwnerMessage, w.toByteArray(), true)
    }

    // ---- Groups (Active Tag, Profile, Notices, Leave) ----

    fun activateGroup(agentId: UUID, sessionId: UUID, groupId: UUID): Outgoing = Outgoing(
        Msg.ActivateGroup,
        agentData(agentId, sessionId).uuid(groupId).toByteArray(),
        true,
    )

    fun groupProfileRequest(agentId: UUID, sessionId: UUID, groupId: UUID): Outgoing = Outgoing(
        Msg.GroupProfileRequest,
        agentData(agentId, sessionId).uuid(groupId).toByteArray(),
        true,
    )

    fun groupNoticesListRequest(agentId: UUID, sessionId: UUID, groupId: UUID): Outgoing = Outgoing(
        Msg.GroupNoticesListRequest,
        agentData(agentId, sessionId).uuid(groupId).toByteArray(),
        true,
    )

    fun groupNoticeRequest(agentId: UUID, sessionId: UUID, noticeId: UUID): Outgoing = Outgoing(
        Msg.GroupNoticeRequest,
        agentData(agentId, sessionId).uuid(noticeId).toByteArray(),
        true,
    )

    fun joinGroupRequest(agentId: UUID, sessionId: UUID, groupId: UUID): Outgoing = Outgoing(
        Msg.JoinGroupRequest,
        agentData(agentId, sessionId).uuid(groupId).toByteArray(),
        true,
    )

    fun leaveGroupRequest(agentId: UUID, sessionId: UUID, groupId: UUID): Outgoing = Outgoing(
        Msg.LeaveGroupRequest,
        agentData(agentId, sessionId).uuid(groupId).toByteArray(),
        true,
    )

    /** Update the resident's square-meter land tier contribution to [groupId] (`SetGroupContribution`, Low 369). */
    fun setGroupContribution(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        contribution: Int,
    ): Outgoing = Outgoing(
        Msg.SetGroupContribution,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .s32(contribution.coerceAtLeast(0))
            .toByteArray(),
        reliable = true,
        zeroCoded = false,
    )

    /** Request weekly group L$ planning summary (`GroupAccountSummaryRequest`, Low 353). */
    fun groupAccountSummaryRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        Msg.GroupAccountSummaryRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .s32(intervalDays)
            .s32(currentInterval)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Request itemized group L$ accounting details (`GroupAccountDetailsRequest`, Low 355). */
    fun groupAccountDetailsRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        Msg.GroupAccountDetailsRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .s32(intervalDays)
            .s32(currentInterval)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Request group L$ sales and payout transactions (`GroupAccountTransactionsRequest`, Low 357). */
    fun groupAccountTransactionsRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        Msg.GroupAccountTransactionsRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .s32(intervalDays)
            .s32(currentInterval)
            .toByteArray(),
        reliable = true,
        zeroCoded = true,
    )

    /** Update whether the resident receives group notices and lists this group in their profile (`SetGroupAcceptNotices`, Low 370). */
    fun setGroupAcceptNotices(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        acceptNotices: Boolean,
        listInProfile: Boolean,
    ): Outgoing = Outgoing(
        Msg.SetGroupAcceptNotices,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .bool(acceptNotices)
            .bool(listInProfile)
            .toByteArray(),
        true,
    )

    /** Request the list of role titles available to this resident in [groupId] (`GroupTitlesRequest`, Low 375). */
    fun groupTitlesRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
    ): Outgoing = Outgoing(
        Msg.GroupTitlesRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .toByteArray(),
        true,
    )

    /** Switch the resident's active role title within [groupId] (`GroupTitleUpdate`, Low 377). */
    fun groupTitleUpdate(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        titleRoleId: UUID,
    ): Outgoing = Outgoing(
        Msg.GroupTitleUpdate,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(titleRoleId)
            .toByteArray(),
        true,
    )

    /** Request the member roster of [groupId] (`GroupMembersRequest`, Low 366). */
    fun groupMembersRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
    ): Outgoing = Outgoing(
        Msg.GroupMembersRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .toByteArray(),
        true,
    )

    /** Request the role definitions of [groupId] (`GroupRoleDataRequest`, Low 371). */
    fun groupRoleDataRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
    ): Outgoing = Outgoing(
        Msg.GroupRoleDataRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .toByteArray(),
        true,
    )

    /** Invite one or more residents to [groupId] with assigned role IDs (`InviteGroupRequest`, Low 349). */
    fun inviteGroupRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        invites: List<Pair<UUID, UUID>>,
    ): Outgoing {
        require(invites.size in 1..255) { "Invite count must be between 1 and 255" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(invites.size)
        invites.forEach { (inviteeId, roleId) ->
            w.uuid(inviteeId).uuid(roleId)
        }
        return Outgoing(Msg.InviteGroupRequest, w.toByteArray(), true)
    }

    /** Eject one or more members from [groupId] (`EjectGroupMemberRequest`, Low 345). */
    fun ejectGroupMemberRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        ejecteeIds: List<UUID>,
    ): Outgoing {
        require(ejecteeIds.size in 1..255) { "Eject count must be between 1 and 255" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(ejecteeIds.size)
        ejecteeIds.forEach { w.uuid(it) }
        return Outgoing(Msg.EjectGroupMemberRequest, w.toByteArray(), true)
    }

    /** Create a new group (`CreateGroupRequest`, Low 339). */
    fun createGroupRequest(
        agentId: UUID,
        sessionId: UUID,
        name: String,
        charter: String = "",
        showInList: Boolean = true,
        insigniaId: UUID = NULL_UUID,
        membershipFee: Int = 0,
        openEnrollment: Boolean = false,
        allowPublish: Boolean = true,
        maturePublish: Boolean = false,
    ): Outgoing {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Group name must not be empty" }
        return Outgoing(
            Msg.CreateGroupRequest,
            agentData(agentId, sessionId)
                .str1(cleanName.take(254))
                .str2(charter.take(1024))
                .bool(showInList)
                .uuid(insigniaId)
                .s32(membershipFee.coerceAtLeast(0))
                .bool(openEnrollment)
                .bool(allowPublish)
                .bool(maturePublish)
                .toByteArray(),
            true,
        )
    }

    /** Update group charter, insignia, fee, and enrollment flags (`UpdateGroupInfo`, Low 341). */
    fun updateGroupInfo(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        charter: String,
        showInList: Boolean,
        insigniaId: UUID = NULL_UUID,
        membershipFee: Int = 0,
        openEnrollment: Boolean = false,
        allowPublish: Boolean = true,
        maturePublish: Boolean = false,
    ): Outgoing = Outgoing(
        Msg.UpdateGroupInfo,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .str2(charter.take(1024))
            .bool(showInList)
            .uuid(insigniaId)
            .s32(membershipFee.coerceAtLeast(0))
            .bool(openEnrollment)
            .bool(allowPublish)
            .bool(maturePublish)
            .toByteArray(),
        true,
    )

    /** Add or remove members from group roles (`GroupRoleChanges`, Low 342). */
    fun groupRoleChanges(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        changes: List<GroupRoleChange>,
    ): Outgoing {
        require(changes.size in 1..255) { "Role change count must be between 1 and 255" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(changes.size)
        changes.forEach { change ->
            w.uuid(change.roleId)
                .uuid(change.memberId)
                .u32(if (change.add) 0L else 1L)
        }
        return Outgoing(Msg.GroupRoleChanges, w.toByteArray(), true)
    }

    /** Request the role-to-member mappings of [groupId] (`GroupRoleMembersRequest`, Low 373). */
    fun groupRoleMembersRequest(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        requestId: UUID = UUID.randomUUID(),
    ): Outgoing = Outgoing(
        Msg.GroupRoleMembersRequest,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(requestId)
            .toByteArray(),
        true,
    )

    /** Create, update, or delete one or more roles in [groupId] (`GroupRoleUpdate`, Low 378). */
    fun groupRoleUpdate(
        agentId: UUID,
        sessionId: UUID,
        groupId: UUID,
        actions: List<GroupRoleUpdateAction>,
    ): Outgoing {
        require(actions.size in 1..255) { "Role update action count must be between 1 and 255" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .u8(actions.size)
        actions.forEach { action ->
            w.uuid(action.roleId)
                .str1(action.name.take(254))
                .str1(action.description.take(254))
                .str1(action.title.take(254))
                .u64(action.powers)
                .u8(action.updateType.code)
        }
        return Outgoing(Msg.GroupRoleUpdate, w.toByteArray(), true)
    }

    fun logoutRequest(agentId: UUID, sessionId: UUID) = Outgoing(Msg.LogoutRequest, agentData(agentId, sessionId).toByteArray(), true)

    /** Pause simulator world/object updates while backgrounded (`AgentPause`, Low 78). */
    fun agentPause(agentId: UUID, sessionId: UUID, serialNum: Int) = Outgoing(Msg.AgentPause, agentData(agentId, sessionId).u32(serialNum.toLong() and 0xFFFFFFFFL).toByteArray(), true)

    /** Resume simulator world/object updates when returning to foreground (`AgentResume`, Low 79). */
    fun agentResume(agentId: UUID, sessionId: UUID, serialNum: Int) = Outgoing(Msg.AgentResume, agentData(agentId, sessionId).u32(serialNum.toLong() and 0xFFFFFFFFL).toByteArray(), true)

    fun startPingCheck(pingId: Int, oldestUnacked: Int = 0) = Outgoing(Msg.StartPingCheck, WireWriter().u8(pingId and 0xFF).u32(oldestUnacked.toLong() and 0xFFFFFFFFL).toByteArray(), false)

    fun completePingCheck(pingId: Int) = Outgoing(Msg.CompletePingCheck, WireWriter().u8(pingId).toByteArray(), false)

    fun packetAck(sequences: List<Int>): Outgoing {
        require(sequences.size in 1..255)
        val w = WireWriter().u8(sequences.size)
        sequences.forEach { w.u32(it.toLong() and 0xFFFFFFFFL) }
        return Outgoing(Msg.PacketAck, w.toByteArray(), false)
    }

    /** Decode a received message. Returns null for a start-ping/ack that the circuit handles itself. */
    fun parse(id: Int, body: ByteArray): Incoming = try {
        parseOrThrow(id, body)
    } catch (e: IllegalArgumentException) {
        Incoming.Unhandled(id)
    }

    private fun parseOrThrow(id: Int, body: ByteArray): Incoming {
        val r = WireReader(body)
        return when (id) {
            Msg.ChatFromSimulator -> Incoming.ChatFromSimulator(
                r.str1(),
                r.uuid(),
                r.uuid(),
                r.u8(),
                r.u8(),
                r.u8(),
                r.vec3(),
                r.str2(),
            )

            Msg.ImprovedInstantMessage -> {
                val sender = r.uuid()
                r.uuid() // AgentData: the sender's agent id, then session id
                Incoming.InstantMessage(
                    fromGroup = r.bool(), toAgentId = r.uuid(),
                    regionId = r.run {
                        u32()
                        uuid()
                    },
                    position = r.vec3(), offline = r.u8(), dialog = r.u8(), sessionId = r.uuid(),
                    timestamp = r.u32(), fromName = r.str1(), message = r.str2(), binaryBucket = r.bin2(),
                    fromAgentId = sender,
                )
            }

            Msg.RegionHandshake -> {
                val flags = r.u32()
                val access = r.u8()
                val name = r.str1()
                val simOwner = r.uuid().takeIf { it != NULL_UUID }
                val isEstateManager = r.bool()
                val water = r.f32()
                // The terrain block is optional for our purposes: a short message still names the region.
                try {
                    val _ = r.f32()
                    val _ = r.uuid() // billable factor, cache id
                    repeat(4) { val _ = r.uuid() } // terrain base textures (unused)
                    val detail = List(4) { r.uuid() }
                    val starts = floatArrayOf(r.f32(), r.f32(), r.f32(), r.f32())
                    val ranges = floatArrayOf(r.f32(), r.f32(), r.f32(), r.f32())
                    var regionId: UUID? = null
                    var regionFlagsExtended = 0L
                    var materialIds: List<UUID?> = emptyList()
                    var materialTransforms: List<TextureTransform> = emptyList()
                    try {
                        if (r.remaining >= 16) {
                            // RegionInfo2 (Single): RegionID
                            regionId = r.uuid().takeIf { it != NULL_UUID }
                        }
                        if (r.remaining >= 8) {
                            // RegionInfo3 (Single): CPUClassID, CPURatio, ColoName, ProductSKU, ProductName
                            val _ = r.s32()
                            val _ = r.s32()
                            val _ = r.str1()
                            val _ = r.str1()
                            val _ = r.str1()
                        }
                        if (r.remaining >= 1) {
                            // RegionInfo4 (Variable): RegionFlagsExtended, RegionProtocols
                            val info4Count = r.u8()
                            repeat(info4Count) { idx ->
                                val extFlags = r.u64()
                                val _ = r.u64()
                                if (idx == 0) regionFlagsExtended = extFlags
                            }
                        }
                        if (r.remaining >= 1) {
                            // Optional trailing PBR terrain block (Variable): 4 material UUIDs + optional 4 TextureTransforms.
                            val pbrCount = r.u8()
                            if (pbrCount > 0 && r.remaining >= 64) {
                                materialIds = List(4) { r.uuid().takeIf { id -> id != NULL_UUID } }
                                if (r.remaining >= 80) {
                                    materialTransforms = List(4) {
                                        val offsetU = r.f32().takeIf { it.isFinite() } ?: 0f
                                        val offsetV = r.f32().takeIf { it.isFinite() } ?: 0f
                                        val scaleU = r.f32().takeIf { it.isFinite() } ?: 1f
                                        val scaleV = r.f32().takeIf { it.isFinite() } ?: 1f
                                        val rotation = r.f32().takeIf { it.isFinite() } ?: 0f
                                        TextureTransform(
                                            offsetU = offsetU,
                                            offsetV = offsetV,
                                            scaleU = scaleU,
                                            scaleV = scaleV,
                                            rotation = rotation,
                                        )
                                    }
                                }
                            }
                        }
                    } catch (_: IllegalArgumentException) {
                        // Trailing RegionInfo2-4 / PBR blocks are optional; preserve parsed RegionInfo fields.
                    }
                    Incoming.RegionHandshake(
                        regionName = name,
                        simAccess = access,
                        regionFlags = flags,
                        waterHeight = water,
                        regionId = regionId,
                        terrainDetail = detail,
                        terrainStartHeights = starts,
                        terrainHeightRanges = ranges,
                        simOwner = simOwner,
                        isEstateManager = isEstateManager,
                        terrainMaterialIds = materialIds,
                        terrainMaterialTransforms = materialTransforms,
                        regionFlagsExtended = regionFlagsExtended,
                    )
                } catch (_: IllegalArgumentException) {
                    Incoming.RegionHandshake(name, access, flags, water, null, simOwner = simOwner, isEstateManager = isEstateManager)
                }
            }

            Msg.AgentMovementComplete -> {
                r.uuid()
                r.uuid()
                Incoming.AgentMovementComplete(r.vec3(), r.vec3(), r.u64())
            }

            Msg.OnlineNotification, Msg.OfflineNotification -> {
                val n = r.u8()
                Incoming.OnlineStatus(List(n) { r.uuid() }, id == Msg.OnlineNotification)
            }

            Msg.FindAgent -> {
                val hunterId = r.uuid()
                val preyId = r.uuid()
                r.bytes(4) // SpaceIP (IPADDR)
                val count = if (r.remaining > 0) r.u8() else 0
                var globalX = 0.0
                var globalY = 0.0
                if (count > 0) {
                    globalX = r.f64()
                    globalY = r.f64()
                }
                Incoming.FindAgent(hunterId, preyId, globalX, globalY)
            }

            Msg.UUIDNameReply -> {
                val n = r.u8()
                Incoming.UuidNames(List(n) { Triple(r.uuid(), r.str1(), r.str1()) })
            }

            Msg.UUIDGroupNameReply -> {
                val n = r.u8()
                Incoming.UuidGroupNames(List(n) { r.uuid() to r.str1() })
            }

            Msg.AgentGroupDataUpdate -> {
                val agent = r.uuid()
                val n = r.u8()
                val groups = ArrayList<GroupInfo>(n)
                repeat(n) {
                    val gid = r.uuid()
                    val powers = r.u64() // GroupPowers
                    val acceptNotices = r.bool()
                    r.uuid() // GroupInsigniaID
                    val contribution = r.s32()
                    val name = r.str1()
                    if (gid != NULL_UUID) {
                        groups += GroupInfo(
                            id = gid,
                            name = name,
                            acceptNotices = acceptNotices,
                            powers = powers,
                            contribution = contribution,
                        )
                    }
                }
                Incoming.AgentGroupData(agent, groups)
            }

            Msg.CoarseLocationUpdate -> {
                val n = r.u8()
                val locs = List(n) { intArrayOf(r.u8(), r.u8(), r.u8()) }
                val you = r.s16()
                r.s16()
                val count = r.u8()
                Incoming.CoarseLocations(locs, you, List(count) { r.uuid() })
            }

            Msg.MoneyBalanceReply -> {
                r.uuid() // AgentID
                val txId = r.uuid()
                val ok = r.bool()
                val bal = r.s32()
                r.s32()
                r.s32()
                val desc = r.str1()
                if (r.remaining >= 43) {
                    val txType = r.s32()
                    val sourceId = r.uuid()
                    r.bool() // IsSourceGroup
                    val destId = r.uuid()
                    r.bool() // IsDestGroup
                    val amt = r.s32()
                    val itemDesc = r.str1()
                    Incoming.MoneyBalance(bal, ok, desc, txId, txType, sourceId, destId, amt, itemDesc)
                } else {
                    Incoming.MoneyBalance(bal, ok, desc, txId)
                }
            }

            Msg.PayPriceReply -> {
                val objectId = r.uuid()
                val defaultPrice = r.s32()
                val buttonCount = if (r.remaining >= 1) r.u8() else 0
                val buttons = ArrayList<Int>(buttonCount)
                repeat(buttonCount) {
                    if (r.remaining >= 4) buttons += r.s32()
                }
                Incoming.PayPriceReply(objectId, defaultPrice, buttons)
            }

            Msg.ObjectPropertiesFamily -> {
                val reqFlags = r.u32()
                val objectId = r.uuid()
                val ownerId = r.uuid()
                val groupId = r.uuid()
                val baseMask = r.u32()
                val ownerMask = r.u32()
                val groupMask = r.u32()
                val everyoneMask = r.u32()
                val nextOwnerMask = r.u32()
                r.s32() // OwnershipCost
                val saleType = r.u8()
                val salePrice = r.s32()
                r.u32() // Category
                val lastOwnerId = r.uuid()
                val name = r.str1()
                val desc = r.str1()
                Incoming.ObjectPropertiesFamily(
                    requestFlags = reqFlags,
                    objectId = objectId,
                    ownerId = ownerId,
                    groupId = groupId,
                    name = name,
                    description = desc,
                    baseMask = baseMask,
                    ownerMask = ownerMask,
                    groupMask = groupMask,
                    everyoneMask = everyoneMask,
                    nextOwnerMask = nextOwnerMask,
                    saleType = saleType,
                    salePrice = salePrice,
                    lastOwnerId = lastOwnerId,
                )
            }

            Msg.TeleportStart -> Incoming.TeleportStart(r.u32())

            Msg.TeleportProgress -> {
                r.uuid()
                Incoming.TeleportProgress(r.u32(), r.str1())
            }

            Msg.TeleportFinish -> {
                r.uuid() // AgentID
                r.u32() // LocationID
                val ip = r.ipv4()
                val port = r.port()
                val handle = r.u64()
                val seed = r.str2()
                val simAccess = r.u8()
                val flags = r.u32()
                Incoming.TeleportFinish(ip, port, handle, seed, simAccess, flags)
            }

            Msg.TeleportFailed -> {
                r.uuid()
                val rawReason = r.str1().trim()
                val alertMessage = if (r.remaining > 0) {
                    val alertCount = r.u8()
                    var firstMessage = ""
                    repeat(alertCount) {
                        if (r.remaining > 0) {
                            val msg = r.str1().trim()
                            if (r.remaining > 0) {
                                val _ = r.str1() // ExtraParams
                            }
                            if (firstMessage.isEmpty() && msg.isNotEmpty()) {
                                firstMessage = msg
                            }
                        }
                    }
                    firstMessage
                } else {
                    ""
                }
                Incoming.TeleportFailed(rawReason.ifEmpty { alertMessage })
            }

            Msg.TeleportLocal -> {
                r.uuid()
                r.u32()
                Incoming.TeleportLocal(r.vec3(), r.vec3(), r.u32())
            }

            Msg.CrossedRegion -> {
                r.uuid()
                r.uuid()
                val ip = r.ipv4()
                val port = r.port()
                val handle = r.u64()
                val seed = r.str2()
                val pos = r.vec3()
                val lookAt = r.vec3()
                Incoming.CrossedRegion(ip, port, handle, seed, pos, lookAt)
            }

            Msg.AvatarSitResponse -> {
                val targetId = r.uuid()
                val autoPilot = r.bool()
                val sp = r.vec3()
                val sr = r.vec3()
                val eye = r.vec3()
                val at = r.vec3()
                val forceMouselook = r.bool()
                Incoming.AvatarSitResponse(
                    targetId = targetId,
                    autoPilot = autoPilot,
                    sitPosition = Vec3(sp[0], sp[1], sp[2]),
                    sitRotation = Quat.fromPacked(sr[0], sr[1], sr[2]),
                    cameraEyeOffset = Vec3(eye[0], eye[1], eye[2]),
                    cameraAtOffset = Vec3(at[0], at[1], at[2]),
                    forceMouselook = forceMouselook,
                )
            }

            Msg.SoundTrigger -> Incoming.SoundTrigger(r.uuid(), r.uuid(), r.uuid(), r.uuid(), r.u64(), r.vec3(), r.f32())

            Msg.AttachedSound -> Incoming.AttachedSound(r.uuid(), r.uuid(), r.uuid(), r.f32(), r.u8())

            Msg.AttachedSoundGainChange -> Incoming.AttachedSoundGainChange(r.uuid(), r.f32())

            Msg.PreloadSound -> Incoming.PreloadSound(List(r.u8()) { Triple(r.uuid(), r.uuid(), r.uuid()) })

            Msg.ParcelMediaUpdate -> {
                val url = r.str1()
                val id = r.uuid()
                val auto = r.u8() != 0
                // The extended block is missing from older simulators.
                if (r.remaining >= 2) {
                    Incoming.ParcelMediaUpdate(url, id, auto, r.str1(), r.str1(), r.s32(), r.s32(), r.u8() != 0)
                } else {
                    Incoming.ParcelMediaUpdate(url, id, auto, "", "", 0, 0, false)
                }
            }

            Msg.ParcelMediaCommandMessage -> Incoming.ParcelMediaCommand(r.u32(), r.u32(), r.f32())

            Msg.ParcelOverlay -> {
                val sequenceId = if (r.remaining >= 4) r.s32() else 0
                val declaredLen = if (r.remaining >= 2) r.u16() else 0
                val safeLen = declaredLen.coerceIn(0, minOf(r.remaining, MAX_PARCEL_OVERLAY_CHUNK_BYTES))
                val data = if (safeLen > 0) r.bytes(safeLen) else ByteArray(0)
                Incoming.ParcelOverlay(sequenceId = sequenceId, data = data)
            }

            Msg.ScriptDialog -> {
                // Data block, then the variable Buttons block (one Variable 1 label each).
                val objectId = r.uuid()
                val first = r.str1()
                val last = r.str1()
                val objectName = r.str1()
                val message = r.str2()
                val channel = r.s32()
                val imageId = r.uuid()
                val buttons = List(r.u8()) { r.str1() }
                // Newer templates append an OwnerData block (one owner id per entry, in
                // practice one). Older simulators end after the buttons; both are accepted.
                val ownerId = if (r.remaining > 0) {
                    val n = r.u8()
                    if (n > 0) r.uuid().also { repeat(n - 1) { r.uuid() } } else null
                } else {
                    null
                }
                Incoming.ScriptDialog(objectId, first, last, objectName, message, channel, imageId, buttons, ownerId)
            }

            Msg.ScriptQuestion -> Incoming.ScriptQuestion(
                taskId = r.uuid(),
                itemId = r.uuid(),
                objectName = r.str1(),
                objectOwner = r.str1(),
                questions = r.s32(),
            )

            Msg.ScriptControlChange -> {
                val count = r.u8()
                Incoming.ScriptControlChange(
                    entries = List(count) {
                        Incoming.ScriptControlChangeEntry(
                            takeControls = r.u8() != 0,
                            controls = r.u32(),
                            passToAgent = r.u8() != 0,
                        )
                    },
                )
            }

            Msg.SimulatorViewerTime -> Incoming.SimulatorViewerTime(
                // Single TimeInfo block, no AgentData (message_template.msg:3440-3453).
                r.u64(),
                r.u32(),
                r.u32(),
                r.vec3(),
                r.f32(),
                r.vec3(),
            )

            Msg.SimStats -> {
                val regionX = r.u32()
                val regionY = r.u32()
                val regionFlags = r.u32()
                val objectCapacity = r.u32()
                val statCount = if (r.remaining > 0) r.u8() else 0
                val stats = LinkedHashMap<Int, Float>(statCount)
                repeat(statCount) {
                    if (r.remaining >= 8) {
                        val statId = r.u32().toInt()
                        val statValue = r.f32()
                        if (statValue.isFinite()) {
                            stats[statId] = statValue
                        }
                    }
                }
                Incoming.SimStats(
                    regionX = regionX,
                    regionY = regionY,
                    regionFlags = regionFlags,
                    objectCapacity = objectCapacity,
                    stats = stats,
                )
            }

            Msg.MapBlockReply -> {
                r.uuid()
                r.u32()
                val n = r.u8()
                Incoming.MapBlocks(
                    List(n) {
                        MapBlockInfo(r.u16(), r.u16(), r.str1(), r.u8(), r.u32(), r.u8(), r.u8(), r.uuid())
                    },
                )
            }

            Msg.MapItemReply -> {
                r.uuid() // AgentID
                val flags = r.u32()
                val itemType = r.u32().toInt()
                val n = r.u8()
                Incoming.MapItems(
                    flags = flags,
                    itemType = itemType,
                    items = List(n) {
                        MapItemInfo(
                            itemType = itemType,
                            globalX = r.u32(),
                            globalY = r.u32(),
                            id = r.uuid(),
                            extra = r.s32(),
                            extra2 = r.s32(),
                            name = r.str1(),
                        )
                    },
                )
            }

            Msg.KickUser -> {
                r.bytes(6)
                r.uuid()
                r.uuid()
                Incoming.KickUser(r.str2())
            }

            Msg.AvatarPropertiesReply -> {
                r.uuid()
                val avatar = r.uuid()
                val image = r.uuid()
                val flImage = r.uuid()
                val partner = r.uuid()
                val about = r.str2()
                val flAbout = r.str1()
                val born = r.str1()
                val url = r.str1()
                r.bin1()
                Incoming.AvatarProperties(avatar, image, partner, about, born, url, r.u32(), flImage, flAbout)
            }

            Msg.AvatarGroupsReply -> {
                r.uuid() // AgentID
                val avatar = r.uuid()
                val count = r.u8()
                val entries = ArrayList<AvatarGroupEntry>(count)
                repeat(count) {
                    val powers = r.u64()
                    val acceptNotices = r.bool()
                    val groupTitle = r.str1()
                    val groupId = r.uuid()
                    val groupName = r.str1()
                    val insignia = r.uuid()
                    if (groupId != NULL_UUID) {
                        entries += AvatarGroupEntry(
                            groupId = groupId,
                            groupName = groupName,
                            groupTitle = groupTitle,
                            insigniaId = insignia.takeUnless { it == NULL_UUID },
                            groupPowers = powers,
                            acceptNotices = acceptNotices,
                        )
                    }
                }
                val listInProfile = if (r.remaining >= 1) r.bool() else true
                Incoming.AvatarGroupsReply(avatar, entries, listInProfile)
            }

            Msg.AvatarAppearance -> {
                val avatar = r.uuid()
                val isTrial = r.bool()
                val te = r.bin2()
                val paramCount = if (r.remaining >= 1) r.u8() else 0
                val actualParams = minOf(paramCount, r.remaining)
                val params = ByteArray(actualParams) { r.u8().toByte() }
                var appVer = 0
                var cofVer = 0
                if (r.remaining >= 1) {
                    val dataCount = r.u8()
                    for (i in 0 until dataCount) {
                        if (r.remaining < 9) break
                        val v = r.u8()
                        val c = r.s32()
                        r.u32()
                        if (i == 0) {
                            appVer = v
                            cofVer = c
                        }
                    }
                }
                var hover = Vec3.ZERO
                if (r.remaining >= 1) {
                    val hoverCount = r.u8()
                    for (i in 0 until hoverCount) {
                        if (r.remaining < 12) break
                        val h = r.vec3()
                        if (i == 0) hover = Vec3(h[0], h[1], h[2])
                    }
                }
                val attachments = ArrayList<Pair<UUID, Int>>()
                if (r.remaining >= 1) {
                    val attachCount = r.u8()
                    for (i in 0 until attachCount) {
                        if (r.remaining < 17) break
                        val id = r.uuid()
                        val point = r.u8()
                        attachments += id to point
                    }
                }
                Incoming.AvatarAppearance(avatar, isTrial, te, params, appVer, cofVer, hover, attachments)
            }

            Msg.AvatarAnimation -> {
                val avatar = r.uuid()
                val n = r.u8()
                val anims = ArrayList<UUID>(n)
                val animSeqs = ArrayList<Pair<UUID, Int>>(n)
                repeat(n) {
                    val animId = r.uuid()
                    val seqId = r.s32() // AnimSequenceID
                    anims += animId
                    animSeqs += animId to seqId
                }
                val sources = ArrayList<UUID>()
                if (r.remaining >= 1) {
                    val sourceCount = r.u8()
                    for (i in 0 until sourceCount) {
                        if (r.remaining < 16) break
                        sources += r.uuid()
                    }
                }
                Incoming.AvatarAnimation(avatar, anims, sources, animSeqs)
            }

            Msg.ObjectAnimation -> {
                val objectId = r.uuid()
                val n = r.u8()
                val anims = ArrayList<UUID>(n)
                val animSeqs = ArrayList<Pair<UUID, Int>>(n)
                repeat(n) {
                    if (r.remaining < 20) return@repeat
                    val animId = r.uuid()
                    val seqId = r.s32() // AnimSequenceID
                    anims += animId
                    animSeqs += animId to seqId
                }
                Incoming.ObjectAnimation(objectId, anims, animSeqs)
            }

            Msg.LayerData -> {
                val t = r.u8()
                Incoming.TerrainLayer(t, r.bin2())
            }

            Msg.GenericStreamingMessage -> Incoming.GenericStreaming(r.u16(), r.bin2())

            Msg.PlacesReply -> {
                r.uuid() // AgentID
                val queryId = r.uuid()
                val transactionId = r.uuid()
                val n = if (r.remaining >= 1) r.u8() else 0
                val parcels = ArrayList<GroupParcelInfo>(n)
                var hasMore = false
                repeat(n) {
                    if (r.remaining < 16) return@repeat
                    val ownerId = r.uuid()
                    val name = r.str1()
                    val desc = r.str1()
                    val actualArea = r.s32()
                    val billableArea = r.s32()
                    val flags = r.u8()
                    val globalX = r.f32()
                    val globalY = r.f32()
                    val globalZ = r.f32()
                    val simName = r.str1()
                    val snapshotId = r.uuid()
                    val dwell = r.f32()
                    val price = r.s32()
                    if (ownerId == NULL_UUID && name.isBlank() && actualArea == 0) {
                        if (parcels.isNotEmpty()) hasMore = true
                    } else {
                        parcels += GroupParcelInfo(
                            ownerId = ownerId,
                            name = name,
                            description = desc,
                            actualArea = actualArea,
                            billableArea = billableArea,
                            flags = flags,
                            globalX = globalX,
                            globalY = globalY,
                            globalZ = globalZ,
                            simName = simName,
                            snapshotId = snapshotId,
                            dwell = dwell,
                            price = price,
                        )
                    }
                }
                Incoming.PlacesReply(
                    queryId = queryId,
                    transactionId = transactionId,
                    parcels = parcels,
                    hasMore = hasMore,
                )
            }

            Msg.DirPlacesReply -> {
                r.uuid() // AgentID
                val qCount = r.u8()
                var qid = NULL_UUID
                repeat(qCount) { i ->
                    val id0 = r.uuid()
                    if (i == 0) qid = id0
                }
                val n = r.u8()
                val out = ArrayList<DirPlaceResult>(n)
                var hasMore = false
                repeat(n) {
                    val pid = r.uuid()
                    val name = r.str1()
                    val forSale = r.bool()
                    val auction = r.bool()
                    val dwell = r.f32()
                    if (pid != NULL_UUID && name.isNotBlank()) {
                        out += DirPlaceResult(pid, name, forSale, auction, dwell)
                    } else if (pid == NULL_UUID && out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirPlacesReply(qid, out, hasMore)
            }

            Msg.DirLandReply -> {
                r.uuid() // AgentID
                val qid = r.uuid()
                val n = r.u8()
                val out = ArrayList<DirLandResult>(n)
                var hasMore = false
                repeat(n) {
                    val pid = r.uuid()
                    val name = r.str1()
                    val auction = r.bool()
                    val forSale = r.bool()
                    val salePrice = r.s32()
                    val actualArea = r.s32()
                    if (pid != NULL_UUID && name.isNotBlank()) {
                        out += DirLandResult(pid, name, auction, forSale, salePrice, actualArea)
                    } else if (pid == NULL_UUID && out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirLandReply(qid, out, hasMore)
            }

            Msg.DirPeopleReply -> {
                r.uuid() // AgentID
                val qid = r.uuid()
                val n = r.u8()
                val out = ArrayList<DirPeopleResult>(n)
                var hasMore = false
                repeat(n) {
                    val aid = r.uuid()
                    val first = r.str1()
                    val last = r.str1()
                    r.str1() // Group
                    val online = r.bool()
                    r.s32() // Reputation
                    if (aid != NULL_UUID) {
                        out += DirPeopleResult(aid, first, last, online)
                    } else if (out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirPeopleReply(qid, out, hasMore)
            }

            Msg.DirEventsReply -> {
                r.uuid() // AgentID
                val qid = r.uuid()
                val n = r.u8()
                val out = ArrayList<DirEventResult>(n)
                var hasMore = false
                repeat(n) {
                    val owner = r.uuid()
                    val name = r.str1()
                    val eventId = r.u32()
                    val date = r.str1()
                    val unixTime = r.u32()
                    val flags = r.u32()
                    if (name.isNotBlank()) {
                        out += DirEventResult(owner, name, eventId, date, unixTime, flags)
                    } else if (owner == NULL_UUID && eventId == 0L && out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirEventsReply(qid, out, hasMore)
            }

            Msg.DirGroupsReply -> {
                r.uuid() // AgentID
                val qid = r.uuid()
                val n = r.u8()
                val out = ArrayList<DirGroupResult>(n)
                var hasMore = false
                repeat(n) {
                    val gid = r.uuid()
                    val gname = r.str1()
                    val members = r.s32()
                    val order = r.f32()
                    if (gid != NULL_UUID && gname.isNotBlank()) {
                        out += DirGroupResult(gid, gname, members, order)
                    } else if (gid == NULL_UUID && out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirGroupsReply(qid, out, hasMore)
            }

            Msg.DirClassifiedReply -> {
                r.uuid() // AgentID
                val qid = r.uuid()
                val n = r.u8()
                val out = ArrayList<DirClassifiedResult>(n)
                var hasMore = false
                repeat(n) {
                    val cid = r.uuid()
                    val name = r.str1()
                    r.u8() // ClassifiedFlags
                    val created = r.u32()
                    val expires = r.u32()
                    val price = r.s32()
                    if (cid != NULL_UUID && name.isNotBlank()) {
                        out += DirClassifiedResult(cid, name, created, expires, price)
                    } else if (cid == NULL_UUID && out.isNotEmpty()) {
                        hasMore = true
                    }
                }
                Incoming.DirClassifiedReply(qid, out, hasMore)
            }

            Msg.ParcelAccessListReply -> {
                r.uuid() // AgentID
                r.s32() // SequenceID
                val flags = r.u32()
                val localId = r.s32()
                val n = r.u8()
                val entries = List(n) { ParcelAccessEntry(r.uuid(), r.s32(), r.u32()) }
                Incoming.ParcelAccessListReply(localId, flags, entries)
            }

            Msg.ParcelObjectOwnersReply -> {
                val n = if (r.remaining >= 1) r.u8() else 0
                val owners = ArrayList<ParcelObjectOwner>(n)
                repeat(n) {
                    if (r.remaining < 22) return@repeat
                    val ownerId = r.uuid()
                    val isGroupOwned = r.bool()
                    val count = r.s32()
                    val onlineStatus = r.bool()
                    owners += ParcelObjectOwner(
                        ownerId = ownerId,
                        isGroupOwned = isGroupOwned,
                        count = count,
                        onlineStatus = onlineStatus,
                    )
                }
                // DataExtended block (TimeStamp U32 per owner) is optional; OpenSim grids may omit it.
                if (r.remaining >= 1) {
                    val extCount = r.u8()
                    for (i in 0 until extCount) {
                        if (r.remaining < 4) break
                        val ts = r.u32()
                        if (i < owners.size) {
                            owners[i] = owners[i].copy(timestamp = ts)
                        }
                    }
                }
                Incoming.ParcelObjectOwnersReply(owners)
            }

            Msg.MuteListUpdate -> Incoming.MuteListUpdate(r.uuid(), r.str1())

            Msg.UseCachedMuteList -> Incoming.UseCachedMuteList(r.uuid())

            Msg.GenericMessage -> {
                val aid = r.uuid()
                val sid = r.uuid()
                val tid = r.uuid()
                val method = r.str1()
                val invoice = r.uuid()
                val paramCount = r.u8()
                val params = List(paramCount) { r.str1() }
                Incoming.GenericMessage(aid, sid, tid, method, invoice, params)
            }

            Msg.RequestXfer -> Incoming.RequestXfer(
                xferId = r.u64(),
                filename = r.str1(),
                filePath = r.u8(),
                deleteOnCompletion = r.bool(),
                useBigPackets = r.bool(),
                vFileId = r.uuid(),
                vFileType = r.s16(),
            )

            Msg.ConfirmXferPacket -> Incoming.ConfirmXferPacket(
                xferId = r.u64(),
                packet = r.u32(),
            )

            Msg.SendXferPacket -> Incoming.SendXferPacket(r.u64(), r.u32(), r.bin2())

            Msg.AbortXfer -> Incoming.AbortXfer(r.u64(), r.s32())

            Msg.ObjectProperties -> {
                val n = r.u8()
                val items = ArrayList<ObjectInspectInfo>(n)
                repeat(n) {
                    val objectId = r.uuid()
                    val creatorId = r.uuid().takeIf { it != NULL_UUID }
                    val ownerId = r.uuid().takeIf { it != NULL_UUID }
                    val groupId = r.uuid().takeIf { it != NULL_UUID }
                    r.u64() // CreationDate
                    val baseMask = r.u32()
                    val ownerMask = r.u32()
                    val groupMask = r.u32()
                    val everyoneMask = r.u32()
                    val nextOwnerMask = r.u32()
                    r.s32() // OwnershipCost
                    val saleType = r.u8()
                    val salePrice = r.s32()
                    r.u8()
                    r.u8()
                    r.u8() // AggregatePerms, AggregatePermTextures, AggregatePermTexturesOwner
                    r.u32() // Category
                    r.s16() // InventorySerial
                    r.uuid()
                    r.uuid()
                    r.uuid() // ItemID, FolderID, FromTaskID
                    val lastOwnerId = r.uuid().takeIf { it != NULL_UUID }
                    val name = r.str1()
                    val description = r.str1()
                    val touchName = r.str1()
                    val sitName = r.str1()
                    r.bin1() // TextureID
                    if (objectId != NULL_UUID) {
                        items += ObjectInspectInfo(
                            objectId = objectId,
                            creatorId = creatorId,
                            ownerId = ownerId,
                            groupId = groupId,
                            lastOwnerId = lastOwnerId,
                            baseMask = baseMask,
                            ownerMask = ownerMask,
                            groupMask = groupMask,
                            everyoneMask = everyoneMask,
                            nextOwnerMask = nextOwnerMask,
                            saleType = saleType,
                            salePrice = salePrice,
                            name = name,
                            description = description,
                            touchName = touchName,
                            sitName = sitName,
                        )
                    }
                }
                Incoming.ObjectProperties(items)
            }

            Msg.GroupProfileReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val name = r.str1()
                val charter = r.str2()
                val showInList = r.bool() // ShowInList
                val memberTitle = r.str1()
                val powersMask = r.u64() // PowersMask
                val insigniaId = r.uuid()
                val founderId = r.uuid()
                val membershipFee = r.s32()
                val openEnrollment = r.bool()
                val money = r.s32()
                val memberCount = r.s32()
                val roleCount = r.s32()
                val allowPublish = r.bool()
                val maturePublish = r.bool()
                val ownerRole = if (r.remaining >= 16) r.uuid() else NULL_UUID // OwnerRole (optional on older OpenSim)
                Incoming.GroupProfileReply(
                    GroupProfile(
                        groupId = gid,
                        name = name,
                        charter = charter,
                        memberTitle = memberTitle,
                        founderId = founderId,
                        insigniaId = insigniaId,
                        membershipFee = membershipFee,
                        openEnrollment = openEnrollment,
                        memberCount = memberCount,
                        roleCount = roleCount,
                        showInList = showInList,
                        powersMask = powersMask,
                        ownerRole = ownerRole,
                        allowPublish = allowPublish,
                        maturePublish = maturePublish,
                        money = money,
                    ),
                )
            }

            Msg.GroupAccountSummaryReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val requestId = r.uuid()
                val intervalDays = r.s32()
                val currentInterval = r.s32()
                val startDate = r.str1()
                val balance = r.s32()
                val totalCredits = r.s32()
                val totalDebits = r.s32()
                val objectTaxCurrent = r.s32()
                val lightTaxCurrent = r.s32()
                val landTaxCurrent = r.s32()
                val groupTaxCurrent = r.s32()
                val parcelDirFeeCurrent = r.s32()
                val objectTaxEstimate = r.s32()
                val lightTaxEstimate = r.s32()
                val landTaxEstimate = r.s32()
                val groupTaxEstimate = r.s32()
                val parcelDirFeeEstimate = r.s32()
                val nonExemptMembers = r.s32()
                val lastTaxDate = if (r.remaining >= 1) r.str1() else ""
                val taxDate = if (r.remaining >= 1) r.str1() else ""
                Incoming.GroupAccountSummaryReply(
                    GroupAccountSummary(
                        groupId = gid,
                        requestId = requestId,
                        intervalDays = intervalDays,
                        currentInterval = currentInterval,
                        startDate = startDate,
                        balance = balance,
                        totalCredits = totalCredits,
                        totalDebits = totalDebits,
                        objectTaxCurrent = objectTaxCurrent,
                        lightTaxCurrent = lightTaxCurrent,
                        landTaxCurrent = landTaxCurrent,
                        groupTaxCurrent = groupTaxCurrent,
                        parcelDirFeeCurrent = parcelDirFeeCurrent,
                        objectTaxEstimate = objectTaxEstimate,
                        lightTaxEstimate = lightTaxEstimate,
                        landTaxEstimate = landTaxEstimate,
                        groupTaxEstimate = groupTaxEstimate,
                        parcelDirFeeEstimate = parcelDirFeeEstimate,
                        nonExemptMembers = nonExemptMembers,
                        lastTaxDate = lastTaxDate,
                        taxDate = taxDate,
                    ),
                )
            }

            Msg.GroupAccountDetailsReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val requestId = r.uuid()
                val intervalDays = r.s32()
                val currentInterval = r.s32()
                val startDate = r.str1()
                val n = if (r.remaining >= 1) r.u8() else 0
                val items = ArrayList<GroupAccountDetailEntry>(n)
                repeat(n) {
                    if (r.remaining < 5) return@repeat
                    val description = r.str1()
                    val amount = r.s32()
                    if (description.isNotBlank() || amount != 0) {
                        items += GroupAccountDetailEntry(description = description, amount = amount)
                    }
                }
                Incoming.GroupAccountDetailsReply(
                    GroupAccountDetails(
                        groupId = gid,
                        requestId = requestId,
                        intervalDays = intervalDays,
                        currentInterval = currentInterval,
                        startDate = startDate,
                        items = items,
                    ),
                )
            }

            Msg.GroupAccountTransactionsReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val requestId = r.uuid()
                val intervalDays = r.s32()
                val currentInterval = r.s32()
                val startDate = r.str1()
                val n = if (r.remaining >= 1) r.u8() else 0
                val items = ArrayList<GroupAccountTransaction>(n)
                repeat(n) {
                    if (r.remaining < 10) return@repeat
                    val time = r.str1()
                    val user = r.str1()
                    val type = r.s32()
                    val item = r.str1()
                    val amount = r.s32()
                    if (time.isNotBlank() || user.isNotBlank() || item.isNotBlank() || amount != 0) {
                        items += GroupAccountTransaction(
                            time = time,
                            user = user,
                            type = type,
                            item = item,
                            amount = amount,
                        )
                    }
                }
                Incoming.GroupAccountTransactionsReply(
                    GroupAccountTransactions(
                        groupId = gid,
                        requestId = requestId,
                        intervalDays = intervalDays,
                        currentInterval = currentInterval,
                        startDate = startDate,
                        items = items,
                    ),
                )
            }

            Msg.GroupNoticesListReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val n = r.u8()
                val notices = List(n) {
                    GroupNoticeSummary(
                        groupId = gid,
                        noticeId = r.uuid(),
                        timestamp = r.u32(),
                        fromName = r.str2(),
                        subject = r.str2(),
                        hasAttachment = r.bool(),
                        assetType = r.u8(),
                    )
                }
                Incoming.GroupNoticesListReply(gid, notices)
            }

            Msg.JoinGroupReply -> {
                r.uuid() // AgentID
                Incoming.JoinGroupReply(groupId = r.uuid(), success = r.bool())
            }

            Msg.LeaveGroupReply -> {
                r.uuid() // AgentID
                Incoming.LeaveGroupReply(groupId = r.uuid(), success = r.bool())
            }

            Msg.GroupTitlesReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val reqId = r.uuid()
                val n = r.u8()
                val titles = List(n) {
                    val title = r.str1()
                    val roleId = r.uuid()
                    val selected = r.bool()
                    GroupTitle(roleId = roleId, title = title, selected = selected)
                }
                Incoming.GroupTitlesReply(groupId = gid, requestId = reqId, titles = titles)
            }

            Msg.GroupMembersReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val reqId = r.uuid()
                val totalCount = r.s32().coerceAtLeast(0)
                val n = r.u8()
                val members = ArrayList<GroupMember>(n)
                repeat(n) {
                    val memberId = r.uuid()
                    val contribution = r.s32()
                    val onlineStatus = r.str1()
                    val agentPowers = r.u64()
                    val title = r.str1()
                    val isOwner = r.bool()
                    if (memberId != NULL_UUID) {
                        members += GroupMember(
                            agentId = memberId,
                            contribution = contribution,
                            onlineStatus = onlineStatus,
                            agentPowers = agentPowers,
                            title = title,
                            isOwner = isOwner,
                        )
                    }
                }
                Incoming.GroupMembersReply(
                    groupId = gid,
                    requestId = reqId,
                    totalMemberCount = totalCount,
                    members = members,
                )
            }

            Msg.GroupRoleDataReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val reqId = r.uuid()
                val totalCount = r.s32().coerceAtLeast(0)
                val n = r.u8()
                val roles = List(n) {
                    val roleId = r.uuid()
                    val name = r.str1()
                    val title = r.str1()
                    val description = r.str1()
                    val powers = r.u64()
                    val memberCount = r.u32().toInt().coerceAtLeast(0)
                    GroupRoleData(
                        roleId = roleId,
                        name = name,
                        title = title,
                        description = description,
                        powers = powers,
                        memberCount = memberCount,
                    )
                }
                Incoming.GroupRoleDataReply(
                    groupId = gid,
                    requestId = reqId,
                    totalRoleCount = totalCount,
                    roles = roles,
                )
            }

            Msg.GroupRoleMembersReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val reqId = r.uuid()
                val totalPairs = r.u32().toInt().coerceAtLeast(0)
                val n = r.u8()
                val pairs = ArrayList<GroupRoleMemberPair>(n)
                repeat(n) {
                    val roleId = r.uuid()
                    val memberId = r.uuid()
                    if (memberId != NULL_UUID) {
                        val _ = pairs.add(GroupRoleMemberPair(roleId = roleId, memberId = memberId))
                    }
                }
                Incoming.GroupRoleMembersReply(
                    groupId = gid,
                    requestId = reqId,
                    totalPairs = totalPairs,
                    pairs = pairs,
                )
            }

            Msg.CreateGroupReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val success = r.bool()
                val message = r.str1()
                Incoming.CreateGroupReply(
                    groupId = gid,
                    success = success,
                    message = message,
                )
            }

            Msg.EjectGroupMemberReply -> {
                r.uuid() // AgentID
                val gid = r.uuid()
                val success = r.bool()
                Incoming.EjectGroupMemberReply(groupId = gid, success = success)
            }

            Msg.ParcelInfoReply -> {
                r.uuid() // AgentID
                val parcelId = r.uuid()
                val ownerId = r.uuid()
                val name = r.str1()
                val desc = r.str1()
                val actualArea = r.s32()
                val billableArea = r.s32()
                val flags = r.u8()
                val globalX = r.f32()
                val globalY = r.f32()
                val globalZ = r.f32()
                val simName = r.str1()
                val snapshotId = r.uuid()
                val dwell = r.f32()
                val salePrice = r.s32()
                val auctionId = r.s32()
                Incoming.ParcelInfoReply(
                    ParcelDirectoryInfo(
                        parcelId = parcelId,
                        ownerId = ownerId,
                        name = name,
                        description = desc,
                        actualArea = actualArea,
                        billableArea = billableArea,
                        flags = flags,
                        globalX = globalX,
                        globalY = globalY,
                        globalZ = globalZ,
                        simName = simName,
                        snapshotId = snapshotId,
                        dwell = dwell,
                        salePrice = salePrice,
                        auctionId = auctionId,
                    ),
                )
            }

            Msg.EventInfoReply -> {
                r.uuid() // AgentID
                val eventId = r.u32()
                val creator = r.str1()
                val name = r.str1()
                val category = r.str1()
                val desc = r.str2()
                val date = r.str1()
                val dateUtc = r.u32()
                val duration = r.u32()
                val cover = r.u32()
                val amount = r.u32()
                val simName = r.str1()
                val globalPos = r.vec3d()
                val eventFlags = r.u32()
                Incoming.EventInfoReply(
                    EventDirectoryInfo(
                        eventId = eventId,
                        creator = creator,
                        name = name,
                        category = category,
                        description = desc,
                        date = date,
                        dateUtc = dateUtc,
                        durationMinutes = duration,
                        cover = cover,
                        amount = amount,
                        simName = simName,
                        globalX = globalPos[0],
                        globalY = globalPos[1],
                        globalZ = globalPos[2],
                        eventFlags = eventFlags,
                    ),
                )
            }

            Msg.ReplyTaskInventory -> Incoming.ReplyTaskInventory(
                taskId = r.uuid(),
                serial = r.s16(),
                filename = r.str1(),
            )

            Msg.InventoryDescendents -> {
                val folderId = r.uuid()
                val ownerId = r.uuid()
                val version = r.s32()
                val descendents = r.s32()
                val folderCount = r.u8()
                val folders = buildList(folderCount) {
                    repeat(folderCount) {
                        val childId = r.uuid()
                        val parentId = r.uuid()
                        val type = r.s8()
                        val name = r.str1()
                        if (childId != NULL_UUID) {
                            add(
                                InventoryFolder(
                                    id = childId,
                                    parentId = parentId.takeIf { it != NULL_UUID } ?: folderId,
                                    name = name,
                                    typeDefault = type,
                                    version = 0,
                                ),
                            )
                        }
                    }
                }
                val itemCount = r.u8()
                val items = buildList(itemCount) {
                    repeat(itemCount) {
                        val itemId = r.uuid()
                        val itemFolderId = r.uuid()
                        val creatorId = r.uuid()
                        val itemOwnerId = r.uuid()
                        val groupId = r.uuid()
                        val baseMask = r.u32()
                        val ownerMask = r.u32()
                        val groupMask = r.u32()
                        val everyoneMask = r.u32()
                        val nextOwnerMask = r.u32()
                        val groupOwned = r.bool()
                        val assetId = r.uuid().takeIf { it != NULL_UUID }
                        val assetType = r.s8()
                        val invType = r.s8()
                        val flags = r.u32().toInt()
                        val saleType = r.u8()
                        val salePrice = r.s32()
                        val name = r.str1()
                        val description = r.str1()
                        val creationDate = r.s32()
                        val crc = r.u32()
                        if (itemId != NULL_UUID) {
                            add(
                                InventoryItem(
                                    id = itemId,
                                    parentId = itemFolderId.takeIf { it != NULL_UUID } ?: folderId,
                                    name = name,
                                    assetType = assetType,
                                    invType = invType,
                                    description = description,
                                    assetId = assetId,
                                    flags = flags,
                                    creatorId = creatorId,
                                    ownerId = itemOwnerId,
                                    groupId = groupId,
                                    groupOwned = groupOwned,
                                    baseMask = baseMask,
                                    ownerMask = ownerMask,
                                    groupMask = groupMask,
                                    everyoneMask = everyoneMask,
                                    nextOwnerMask = nextOwnerMask,
                                    saleType = saleType,
                                    salePrice = salePrice,
                                    creationDate = creationDate,
                                    crc32 = crc,
                                ),
                            )
                        }
                    }
                }
                Incoming.InventoryDescendents(
                    folderId = folderId,
                    ownerId = ownerId,
                    version = version,
                    descendents = descendents,
                    folders = folders,
                    items = items,
                )
            }

            Msg.UpdateCreateInventoryItem -> {
                val agentId = r.uuid()
                val simApproved = r.bool()
                val transactionId = r.uuid()
                val count = if (r.remaining >= 1) r.u8() else 0
                val (items, callbackIds) = readInventoryItemBlocks(r, count, callbackBeforeFolder = false)
                Incoming.UpdateCreateInventoryItem(
                    agentId = agentId,
                    simApproved = simApproved,
                    transactionId = transactionId,
                    items = items,
                    callbackIds = callbackIds,
                )
            }

            Msg.BulkUpdateInventory -> {
                val agentId = r.uuid()
                val transactionId = r.uuid()
                val folderCount = if (r.remaining >= 1) r.u8() else 0
                val folders = ArrayList<InventoryFolder>(folderCount)
                var foldersTruncated = false
                for (i in 0 until folderCount) {
                    if (r.remaining <= 0) {
                        foldersTruncated = true
                        break
                    }
                    try {
                        val folderId = r.uuid()
                        val parentId = r.uuid()
                        val type = r.s8()
                        val name = r.str1()
                        folders += InventoryFolder(
                            id = folderId,
                            parentId = parentId.takeIf { it != NULL_UUID },
                            name = name,
                            typeDefault = type,
                            version = 0,
                        )
                    } catch (_: IllegalArgumentException) {
                        foldersTruncated = true
                        break
                    }
                }
                val itemCount = if (!foldersTruncated && r.remaining >= 1) r.u8() else 0
                val (items, callbackIds) = readInventoryItemBlocks(r, itemCount, callbackBeforeFolder = true)
                Incoming.BulkUpdateInventory(
                    agentId = agentId,
                    transactionId = transactionId,
                    folders = folders,
                    items = items,
                    callbackIds = callbackIds,
                )
            }

            Msg.RemoveInventoryItem -> {
                val agentId = r.uuid()
                r.uuid() // SessionID
                val count = if (r.remaining >= 1) r.u8() else 0
                val itemIds = ArrayList<UUID>(count)
                for (i in 0 until count) {
                    if (r.remaining < 16) break
                    itemIds += r.uuid()
                }
                Incoming.RemoveInventoryItem(
                    agentId = agentId,
                    itemIds = itemIds,
                )
            }

            Msg.DeRezAck -> Incoming.DeRezAck(
                transactionId = r.uuid(),
                success = r.bool(),
            )

            // ScriptRunningReply (Low 245): fixed SL UDP wire layout (ObjectID, ItemID, Running, Mono).
            // SLua scripts report Mono=false on the wire; ViewerSession preserves SLUA target state.
            Msg.ScriptRunningReply -> Incoming.ScriptRunningReply(
                objectId = r.uuid(),
                itemId = r.uuid(),
                running = r.bool(),
                mono = r.bool(),
            )

            Msg.AvatarNotesReply -> {
                r.uuid() // AgentID
                Incoming.AvatarNotesReply(targetId = r.uuid(), notes = r.str2())
            }

            Msg.AvatarPicksReply -> {
                r.uuid() // AgentID
                val targetId = r.uuid()
                val n = r.u8()
                Incoming.AvatarPicksReply(
                    targetId = targetId,
                    picks = List(n) { AvatarPickSummary(r.uuid(), r.str1()) },
                )
            }

            Msg.PickInfoReply -> {
                r.uuid() // AgentID
                val pickId = r.uuid()
                val creatorId = r.uuid()
                val topPick = r.bool()
                val parcelId = r.uuid()
                val name = r.str1()
                val desc = r.str2()
                val snapshotId = r.uuid()
                val userName = r.str1()
                val originalName = r.str1()
                val simName = r.str1()
                val pos = r.vec3d()
                val sortOrder = r.s32()
                val enabled = r.bool()
                Incoming.PickInfoReply(
                    AvatarPickDetail(
                        pickId = pickId,
                        creatorId = creatorId,
                        topPick = topPick,
                        parcelId = parcelId,
                        name = name,
                        description = desc,
                        snapshotId = snapshotId,
                        userName = userName,
                        originalName = originalName,
                        simName = simName,
                        posGlobalX = pos[0],
                        posGlobalY = pos[1],
                        posGlobalZ = pos[2],
                        sortOrder = sortOrder,
                        enabled = enabled,
                    ),
                )
            }

            Msg.AvatarClassifiedReply -> {
                r.uuid() // AgentID
                val targetId = r.uuid()
                val n = r.u8()
                Incoming.AvatarClassifiedReply(
                    targetId = targetId,
                    classifieds = List(n) { AvatarClassifiedSummary(r.uuid(), r.str1()) },
                )
            }

            Msg.ClassifiedInfoReply -> {
                r.uuid() // AgentID
                val classifiedId = r.uuid()
                val creatorId = r.uuid()
                val creationDate = r.u32()
                val expirationDate = r.u32()
                val category = r.u32().toInt()
                val name = r.str1()
                val desc = r.str2()
                val parcelId = r.uuid()
                val parentEstate = r.u32()
                val snapshotId = r.uuid()
                val simName = r.str1()
                val pos = r.vec3d()
                val parcelName = r.str1()
                val flags = r.u8()
                val priceForListing = r.s32()
                Incoming.ClassifiedInfoReply(
                    AvatarClassifiedDetail(
                        classifiedId = classifiedId,
                        creatorId = creatorId,
                        creationDate = creationDate,
                        expirationDate = expirationDate,
                        category = category,
                        name = name,
                        description = desc,
                        parcelId = parcelId,
                        parentEstate = parentEstate,
                        snapshotId = snapshotId,
                        simName = simName,
                        posGlobalX = pos[0],
                        posGlobalY = pos[1],
                        posGlobalZ = pos[2],
                        parcelName = parcelName,
                        flags = flags,
                        priceForListing = priceForListing,
                    ),
                )
            }

            Msg.RegionInfo -> {
                val _ = r.uuid() // AgentID
                val _ = r.uuid() // SessionID
                val simName = r.str1()
                val estateId = r.u32()
                val parentEstateId = r.u32()
                val regionFlags = r.u32()
                val simAccess = r.u8()
                val maxAgents = r.u8()
                val billableFactor = r.f32()
                val objectBonusFactor = r.f32()
                val waterHeight = r.f32()
                val terrainRaiseLimit = r.f32()
                val terrainLowerLimit = r.f32()
                val pricePerMeter = r.s32()
                val redirectGridX = r.s32()
                val redirectGridY = r.s32()
                val useEstateSun = r.bool()
                val sunHour = r.f32()
                var productSku = ""
                var productName = ""
                var maxAgents32 = 0
                var hardMaxAgents = 0
                var hardMaxObjects = 0
                var regionFlagsExtended = 0L
                try {
                    if (r.remaining >= 2) {
                        productSku = r.str1()
                        productName = r.str1()
                        if (r.remaining >= 12) {
                            maxAgents32 = r.u32().toInt().coerceAtLeast(0)
                            hardMaxAgents = r.u32().toInt().coerceAtLeast(0)
                            hardMaxObjects = r.u32().toInt().coerceAtLeast(0)
                        }
                    }
                    if (r.remaining >= 1) {
                        val info3Count = r.u8()
                        repeat(info3Count) { idx ->
                            if (r.remaining >= 8) {
                                val ext = r.u64()
                                if (idx == 0) regionFlagsExtended = ext
                            }
                        }
                    }
                } catch (_: IllegalArgumentException) {
                    // RegionInfo2 / RegionInfo3 trailing blocks are optional on older OpenSim simulators.
                }
                Incoming.RegionInfo(
                    simName = simName,
                    estateId = estateId,
                    parentEstateId = parentEstateId,
                    regionFlags = regionFlags,
                    simAccess = simAccess,
                    maxAgents = maxAgents,
                    billableFactor = billableFactor,
                    objectBonusFactor = objectBonusFactor,
                    waterHeight = waterHeight,
                    terrainRaiseLimit = terrainRaiseLimit,
                    terrainLowerLimit = terrainLowerLimit,
                    pricePerMeter = pricePerMeter,
                    redirectGridX = redirectGridX,
                    redirectGridY = redirectGridY,
                    useEstateSun = useEstateSun,
                    sunHour = sunHour,
                    productSku = productSku,
                    productName = productName,
                    maxAgents32 = maxAgents32,
                    hardMaxAgents = hardMaxAgents,
                    hardMaxObjects = hardMaxObjects,
                    regionFlagsExtended = regionFlagsExtended,
                )
            }

            Msg.EstateOwnerMessage -> {
                val agentId = r.uuid()
                val sessionId = r.uuid()
                val transactionId = r.uuid()
                val method = r.str1()
                val invoice = r.uuid()
                val count = if (r.remaining >= 1) r.u8() else 0
                val params = ArrayList<String>(count)
                for (i in 0 until count) {
                    if (r.remaining < 1) break
                    params += r.str1()
                }
                Incoming.EstateOwnerMessage(
                    agentId = agentId,
                    sessionId = sessionId,
                    transactionId = transactionId,
                    method = method,
                    invoice = invoice,
                    params = params,
                    reply = decodeEstateOwnerReply(method, params),
                )
            }

            Msg.EstateCovenantReply -> Incoming.EstateCovenantReply(
                EstateCovenantInfo(
                    covenantId = r.uuid(),
                    timestamp = r.u32(),
                    estateName = r.str1(),
                    estateOwnerId = r.uuid(),
                ),
            )

            Msg.LandStatReply -> {
                val reportType = LandStatReportType.fromCode(r.u32())
                val requestFlags = r.u32()
                val totalObjectCount = r.u32().toInt().coerceAtLeast(0)
                val count = if (r.remaining >= 1) r.u8() else 0
                val rawEntries = ArrayList<LandStatEntry>(count)
                for (i in 0 until count) {
                    if (r.remaining < 36) break
                    val taskLocalId = r.u32()
                    val taskId = r.uuid()
                    val locX = r.f32()
                    val locY = r.f32()
                    val locZ = r.f32()
                    val score = r.f32()
                    val taskName = r.str1()
                    val ownerName = r.str1()
                    rawEntries += LandStatEntry(
                        taskLocalId = taskLocalId,
                        taskId = taskId,
                        locationX = locX,
                        locationY = locY,
                        locationZ = locZ,
                        score = score,
                        taskName = taskName,
                        ownerName = ownerName,
                    )
                }
                val entries = if (r.remaining >= 1) {
                    val extCount = r.u8()
                    val merged = ArrayList(rawEntries)
                    for (i in 0 until extCount) {
                        if (r.remaining < 12) break
                        val timeStamp = r.f32()
                        val monoScore = r.f32()
                        val publicUrls = r.s32()
                        if (i < merged.size) {
                            merged[i] = merged[i].copy(
                                timeStamp = timeStamp,
                                monoScore = monoScore,
                                publicUrls = publicUrls,
                            )
                        }
                    }
                    merged
                } else {
                    rawEntries
                }
                Incoming.LandStatReply(
                    reportType = reportType,
                    requestFlags = requestFlags,
                    totalObjectCount = totalObjectCount,
                    entries = entries,
                )
            }

            Msg.TerminateFriendship -> {
                val aid = r.uuid()
                if (r.remaining >= 32) r.uuid() // SessionID
                val exId = r.uuid()
                Incoming.TerminateFriendship(aid, exId)
            }

            Msg.ChangeUserRights -> {
                val aid = r.uuid()
                val n = r.u8()
                val list = List(n) { r.uuid() to r.s32() }
                Incoming.ChangeUserRights(aid, list)
            }

            Msg.AgentWearablesUpdate -> {
                val aid = r.uuid()
                val sid = r.uuid()
                val serial = r.u32()
                val count = if (r.remaining >= 1) r.u8() else 0
                val wearables = ArrayList<WornWearable>(count)
                for (i in 0 until count) {
                    if (r.remaining < 33) break
                    val itemId = r.uuid()
                    val assetId = r.uuid()
                    val typeCode = r.u8()
                    val wType = WearableType.fromCode(typeCode)
                    if (wType != null) {
                        wearables.add(WornWearable(wearableType = wType, itemId = itemId, assetId = assetId))
                    }
                }
                Incoming.AgentWearablesUpdate(aid, sid, serial, wearables)
            }

            Msg.AssetUploadComplete -> Incoming.AssetUploadComplete(
                assetId = r.uuid(),
                assetType = r.s8(),
                success = r.bool(),
            )

            Msg.TransferInfo -> Incoming.TransferInfo(
                transferId = r.uuid(),
                channelType = r.s32(),
                targetType = r.s32(),
                status = r.s32(),
                size = r.s32(),
                params = r.bin2(),
            )

            Msg.TransferPacket -> Incoming.TransferPacket(
                transferId = r.uuid(),
                channelType = r.s32(),
                packet = r.s32(),
                status = r.s32(),
                data = r.bin2(),
            )

            Msg.TransferAbort -> Incoming.TransferAbort(
                transferId = r.uuid(),
                channelType = r.s32(),
            )

            Msg.ImageData -> Incoming.ImageData(
                imageId = r.uuid(),
                codec = r.u8(),
                size = r.u32(),
                packets = r.u16(),
                data = r.bin2(),
            )

            Msg.ImagePacket -> Incoming.ImagePacket(
                imageId = r.uuid(),
                packet = r.u16(),
                data = r.bin2(),
            )

            Msg.ImageNotInDatabase -> Incoming.ImageNotInDatabase(
                imageId = r.uuid(),
            )

            Msg.RebakeAvatarTextures -> {
                Incoming.RebakeAvatarTextures(textureId = r.uuid())
            }

            Msg.AgentCachedTextureResponse -> {
                val aid = r.uuid()
                val sid = r.uuid()
                val serial = r.s32()
                val count = if (r.remaining >= 1) r.u8() else 0
                val entries = ArrayList<Incoming.CachedTextureEntry>(count)
                for (i in 0 until count) {
                    if (r.remaining < 17) break
                    val textureId = r.uuid()
                    val textureIndex = r.u8()
                    val hostName = if (r.remaining >= 1) runCatching { r.str1() }.getOrDefault("") else ""
                    entries.add(Incoming.CachedTextureEntry(textureIndex = textureIndex, textureId = textureId, hostName = hostName))
                }
                Incoming.AgentCachedTextureResponse(aid, sid, serial, entries)
            }

            Msg.AlertMessage -> {
                val message = r.str1()
                val extras = ArrayList<Pair<String, String>>()
                if (r.remaining > 0) {
                    val count = r.u8()
                    repeat(count) {
                        if (r.remaining > 0) {
                            val k = r.str1()
                            val v = if (r.remaining > 0) r.str1() else ""
                            extras += k to v
                        }
                    }
                }
                Incoming.AlertMessage(message = message, extraParams = extras)
            }

            Msg.AgentAlertMessage -> Incoming.AgentAlertMessage(
                agentId = r.uuid(),
                modal = r.bool(),
                message = r.str1(),
            )

            Msg.MeanCollisionAlert -> {
                if (r.remaining < 1) {
                    Incoming.MeanCollisionAlert(emptyList())
                } else {
                    val count = r.u8()
                    val entries = ArrayList<MeanCollisionEntry>(minOf(count, r.remaining / 25))
                    for (i in 0 until count) {
                        if (r.remaining < 25) break
                        val perpetratorId = r.uuid()
                        val timeSeconds = r.u32()
                        val rawMag = r.f32()
                        val magnitude = if (rawMag.isFinite()) rawMag else 0f
                        val rawType = r.u8()
                        entries += MeanCollisionEntry(
                            perpetratorId = perpetratorId,
                            timeSeconds = timeSeconds,
                            magnitude = magnitude,
                            type = MeanCollisionType.fromCode(rawType),
                            rawType = rawType,
                        )
                    }
                    Incoming.MeanCollisionAlert(entries)
                }
            }

            Msg.LoadURL -> Incoming.LoadURL(
                objectName = r.str1(),
                objectId = r.uuid(),
                ownerId = r.uuid(),
                ownerIsGroup = r.bool(),
                message = r.str1(),
                url = r.str1(),
            )

            Msg.ScriptTeleportRequest -> {
                val objectName = r.str1()
                val simName = r.str1()
                if (r.remaining < 24) {
                    Incoming.Unhandled(id)
                } else {
                    Incoming.ScriptTeleportRequest(
                        objectName = objectName,
                        simName = simName,
                        simPosition = r.vec3(),
                        lookAt = r.vec3(),
                    )
                }
            }

            Msg.SetFollowCamProperties -> {
                if (r.remaining < 17) {
                    Incoming.Unhandled(id)
                } else {
                    val objectId = r.uuid()
                    val count = r.u8()
                    if (r.remaining < count * 8) {
                        Incoming.Unhandled(id)
                    } else {
                        val properties = ArrayList<Incoming.FollowCamProperty>(count)
                        for (i in 0 until count) {
                            val propType = r.s32()
                            val rawValue = r.f32()
                            if (rawValue.isFinite()) {
                                properties += Incoming.FollowCamProperty(type = propType, value = rawValue)
                            }
                        }
                        Incoming.SetFollowCamProperties(objectId = objectId, properties = properties)
                    }
                }
            }

            Msg.ClearFollowCamProperties -> {
                if (r.remaining < 16) {
                    Incoming.Unhandled(id)
                } else {
                    Incoming.ClearFollowCamProperties(objectId = r.uuid())
                }
            }

            Msg.CameraConstraint -> {
                if (r.remaining < 16) {
                    Incoming.Unhandled(id)
                } else {
                    val v = r.vec4()
                    if (v[0].isFinite() && v[1].isFinite() && v[2].isFinite() && v[3].isFinite()) {
                        Incoming.CameraConstraint(Vec4(v[0], v[1], v[2], v[3]))
                    } else {
                        Incoming.Unhandled(id)
                    }
                }
            }

            Msg.LogoutReply -> Incoming.LogoutReply

            else -> Incoming.Unhandled(id)
        }
    }

    private fun readInventoryItemBlocks(
        r: WireReader,
        count: Int,
        callbackBeforeFolder: Boolean,
    ): Pair<List<InventoryItem>, List<Long>> {
        val items = ArrayList<InventoryItem>(count)
        val callbackIds = ArrayList<Long>(count)
        for (i in 0 until count) {
            if (r.remaining <= 0) break
            try {
                val itemId = r.uuid()
                val folderId: UUID
                val callbackId: Long
                if (callbackBeforeFolder) {
                    callbackId = r.u32() // CallbackID precedes FolderID in BulkUpdateInventory.ItemData
                    folderId = r.uuid()
                } else {
                    folderId = r.uuid()
                    callbackId = r.u32()
                }
                val creatorId = r.uuid()
                val ownerId = r.uuid()
                val groupId = r.uuid()
                val baseMask = r.u32()
                val ownerMask = r.u32()
                val groupMask = r.u32()
                val everyoneMask = r.u32()
                val nextOwnerMask = r.u32()
                val groupOwned = r.bool()
                val assetId = r.uuid().takeIf { it != NULL_UUID }
                val assetType = r.s8()
                val invType = r.s8()
                val flags = r.u32().toInt()
                val saleType = r.u8()
                val salePrice = r.s32()
                val name = r.str1()
                val description = r.str1()
                val creationDate = r.s32()
                val crc = r.u32()
                items += InventoryItem(
                    id = itemId,
                    parentId = folderId,
                    name = name,
                    assetType = assetType,
                    invType = invType,
                    description = description,
                    assetId = assetId,
                    flags = flags,
                    creatorId = creatorId,
                    ownerId = ownerId,
                    groupId = groupId,
                    groupOwned = groupOwned,
                    baseMask = baseMask,
                    ownerMask = ownerMask,
                    groupMask = groupMask,
                    everyoneMask = everyoneMask,
                    nextOwnerMask = nextOwnerMask,
                    saleType = saleType,
                    salePrice = salePrice,
                    creationDate = creationDate,
                    crc32 = crc,
                )
                callbackIds += callbackId
            } catch (_: IllegalArgumentException) {
                // Tolerate truncated trailing item blocks without crashing the UDP loop.
                break
            }
        }
        return items to callbackIds
    }

    /**
     * Extract the prompt text and target URL from an `IM_GOTO_URL` (`dialog = 28`) instant message.
     * Official simulators place the NUL-terminated URL in `binaryBucket` and the prompt in `message`;
     * if `binaryBucket` is empty, falls back to extracting a URL from `message`.
     */
    fun parseGotoUrlPayload(message: String, binaryBucket: ByteArray): Pair<String, String> {
        val bucketUrl = binaryBucket.toString(Charsets.UTF_8).trimEnd('\u0000').trim()
        if (bucketUrl.isNotEmpty()) {
            return message.trim() to bucketUrl
        }
        val urlRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        val match = urlRegex.find(message)
        if (match != null) {
            val extracted = match.value.trimEnd('.', ',', ';', ')')
            val prompt = message.removeRange(match.range).trim()
            return prompt to extracted
        }
        return message.trim() to ""
    }

    /** Encodes a `SimStats` (Low 140) UDP packet for simulator telemetry or tests. */
    fun simStats(
        regionX: Long = 0L,
        regionY: Long = 0L,
        regionFlags: Long = 0L,
        objectCapacity: Long = 15_000L,
        stats: Map<Int, Float>,
    ): Outgoing {
        val entries = stats.entries.take(255)
        val w = WireWriter()
            .u32(regionX)
            .u32(regionY)
            .u32(regionFlags)
            .u32(objectCapacity)
            .u8(entries.size)
        for ((statId, statValue) in entries) {
            w.u32(statId.toLong() and 0xFFFF_FFFFL)
            w.f32(statValue)
        }
        return Outgoing(Msg.SimStats, w.toByteArray(), reliable = false)
    }

    /**
     * Decodes the payload of an incoming `EstateOwnerMessage` (Low 260) reply into a typed
     * [EstateOwnerReply] for `estateupdateinfo`, `setaccess`, `setmanagers`, `setallowedgroups`,
     * and `setbanned`.
     */
    fun decodeEstateOwnerReply(method: String, params: List<String>): EstateOwnerReply {
        fun parseUuidOrNull(raw: String?): UUID? {
            if (raw.isNullOrBlank()) return null
            return try {
                UUID.fromString(raw.trim()).takeIf { it != NULL_UUID }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        fun extractUuids(values: List<String>): List<UUID> = values.mapNotNull(::parseUuidOrNull).distinct()

        return when (method.lowercase()) {
            "estateupdateinfo" -> {
                val estateName = params.getOrNull(0).orEmpty()
                val estateOwnerId = parseUuidOrNull(params.getOrNull(1))
                val estateId = params.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                val estateFlags = params.getOrNull(3)?.trim()?.toLongOrNull() ?: 0L
                val rawSun = params.getOrNull(4)?.trim()?.toFloatOrNull() ?: 0f
                val sunHour = if (rawSun > 24f) rawSun / 1024f else rawSun
                val parentEstateId = params.getOrNull(5)?.trim()?.toLongOrNull() ?: 0L
                val covenantId = parseUuidOrNull(params.getOrNull(6))
                val covenantTimestamp = params.getOrNull(7)?.trim()?.toLongOrNull() ?: 0L
                val abuseEmail = params.getOrNull(9).orEmpty()
                EstateOwnerReply.EstateUpdateInfo(
                    estateName = estateName,
                    estateOwnerId = estateOwnerId,
                    estateId = estateId,
                    estateFlags = estateFlags,
                    sunHour = sunHour,
                    parentEstateId = parentEstateId,
                    covenantId = covenantId,
                    covenantTimestamp = covenantTimestamp,
                    abuseEmail = abuseEmail,
                )
            }

            "setaccess" -> {
                val estateId = params.getOrNull(0)?.trim()?.toLongOrNull() ?: 0L
                val flags = params.getOrNull(1)?.trim()?.toIntOrNull()
                val numAllowed = params.getOrNull(2)?.trim()?.toIntOrNull()
                val numGroups = params.getOrNull(3)?.trim()?.toIntOrNull()
                val numBanned = params.getOrNull(4)?.trim()?.toIntOrNull()
                val numManagers = params.getOrNull(5)?.trim()?.toIntOrNull()
                if (params.size >= 6 && flags != null && numAllowed != null && numGroups != null && numBanned != null && numManagers != null) {
                    val uuids = extractUuids(params.drop(6))
                    val hasAllowed = (flags and EstateAccessListFlags.ALLOWED_AGENTS) != 0
                    val hasGroups = (flags and EstateAccessListFlags.ALLOWED_GROUPS) != 0
                    val hasBanned = (flags and EstateAccessListFlags.BANNED_AGENTS) != 0
                    val hasManagers = (flags and EstateAccessListFlags.MANAGERS) != 0
                    val setBits = listOf(hasAllowed, hasGroups, hasBanned, hasManagers).count { it }
                    if (setBits == 1) {
                        EstateOwnerReply.SetAccess(
                            estateId = estateId,
                            flags = flags,
                            allowedAgents = if (hasAllowed) uuids else null,
                            allowedGroups = if (hasGroups) uuids else null,
                            bannedAgents = if (hasBanned) uuids else null,
                            managers = if (hasManagers) uuids else null,
                        )
                    } else if (setBits > 1) {
                        var cursor = 0
                        fun takeSlice(enabled: Boolean, count: Int): List<UUID>? {
                            if (!enabled) return null
                            val end = (cursor + count.coerceAtLeast(0)).coerceAtMost(uuids.size)
                            val slice = uuids.subList(cursor, end).toList()
                            cursor = end
                            return slice
                        }
                        EstateOwnerReply.SetAccess(
                            estateId = estateId,
                            flags = flags,
                            allowedAgents = takeSlice(hasAllowed, numAllowed),
                            allowedGroups = takeSlice(hasGroups, numGroups),
                            bannedAgents = takeSlice(hasBanned, numBanned),
                            managers = takeSlice(hasManagers, numManagers),
                        )
                    } else {
                        EstateOwnerReply.SetAccess(
                            estateId = estateId,
                            flags = flags,
                            allowedAgents = uuids,
                        )
                    }
                } else {
                    EstateOwnerReply.SetAccess(
                        estateId = estateId,
                        flags = flags ?: EstateAccessListFlags.ALLOWED_AGENTS,
                        allowedAgents = extractUuids(params),
                    )
                }
            }

            "setmanagers" -> EstateOwnerReply.SetManagers(
                estateId = params.getOrNull(0)?.trim()?.toLongOrNull(),
                managers = extractUuids(params),
            )

            "setallowedgroups" -> EstateOwnerReply.SetAllowedGroups(
                estateId = params.getOrNull(0)?.trim()?.toLongOrNull(),
                allowedGroups = extractUuids(params),
            )

            "setbanned" -> EstateOwnerReply.SetBanned(
                estateId = params.getOrNull(0)?.trim()?.toLongOrNull(),
                bannedAgents = extractUuids(params),
            )

            else -> EstateOwnerReply.Unknown(method = method, params = params)
        }
    }
}
