package app.linkpoint.core.net

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Packet header flag bits of the Second Life UDP protocol. */
object PacketFlags {
    const val ZEROCODE = 0x80
    const val RELIABLE = 0x40
    const val RESENT = 0x20
    const val ACK = 0x10
}

/**
 * Wire message numbers, taken from the official message_template.msg. The frequency is part of the
 * number: High is 1 byte, Medium is 0xFF + 1 byte, Low is 0xFFFF + 2 bytes, Fixed is 0xFFFFFF + 1 byte.
 */
object Msg {
    private fun high(n: Int) = n

    private fun medium(n: Int) = 0xFF00 or n

    private fun low(n: Int) = (0xFFFF0000L or n.toLong()).toInt()

    private fun fixed(n: Int) = (0xFFFFFF00L or n.toLong()).toInt()

    val PacketAck = fixed(0xFB)
    val OpenCircuit = fixed(0xFC)
    val StartPingCheck = high(1)
    val CompletePingCheck = high(2)

    /** GenericStreamingMessage: High 31, Trusted, Unencoded (message_template.msg L5860–5877, pinned cf58687). Method U16 + Data Variable 2; only method 0x4175 (GLTF material override) is handled. */
    val GenericStreamingMessage = high(31)
    val AgentUpdate = high(4)
    val AgentAnimation = high(5)
    val AgentRequestSit = high(6)
    val AgentSit = high(7)

    /** RequestImage: High 8, NotTrusted, Unencoded (message_template.msg). Request texture J2K packets over UDP. */
    val RequestImage = high(8)

    /** ImageData: High 9, Trusted, Unencoded (message_template.msg). First packet of a UDP texture transfer with total size and packet count. */
    val ImageData = high(9)

    /** ImagePacket: High 10, Trusted, Unencoded (message_template.msg). Subsequent chunk of a UDP texture transfer. */
    val ImagePacket = high(10)
    val LayerData = high(11)
    val ObjectUpdate = high(12)
    val ObjectUpdateCompressed = high(13)
    val ObjectUpdateCached = high(14)
    val ImprovedTerseObjectUpdate = high(15)
    val KillObject = high(16)

    /** TransferPacket: High 17, Trusted, Unencoded (message_template.msg). Payload chunk for a UDP TransferRequest asset download. */
    val TransferPacket = high(17)
    val SendXferPacket = high(18)
    val ConfirmXferPacket = high(19)

    /** AvatarAnimation: High 20, Trusted, Zerocoded (message_template.msg). Active animation UUIDs for an avatar. */
    val AvatarAnimation = high(20)

    /** AvatarSitResponse: High 21, Trusted, Zerocoded (message_template.msg). Simulator approval/rejection and camera offsets for AgentRequestSit. */
    val AvatarSitResponse = high(21)

    /** CameraConstraint: High 22, Trusted, Zerocoded (message_template.msg). Simulator camera collide plane `(nx, ny, nz, d)`. */
    val CameraConstraint = high(22)
    val ParcelProperties = high(23)

    /** ParcelOverlay: High 24, Trusted, Zerocoded (message_template.msg). 4-quadrant 64x64 parcel ownership and boundary overlay grid. */
    val ParcelOverlay = high(24)
    val SoundTrigger = high(29)

    /** ObjectAnimation: High 30, Trusted, Unencoded (message_template.msg). Active animation UUIDs and sequence IDs for an Animesh object. */
    val ObjectAnimation = high(30)
    val ObjectAdd = medium(1)
    val MultipleObjectUpdate = medium(2)
    val RequestMultipleObjects = medium(3)
    val RequestObjectPropertiesFamily = medium(5)
    val CoarseLocationUpdate = medium(6)
    val CrossedRegion = medium(7)

    /** ObjectProperties: Medium 9, Trusted, Zerocoded (message_template.msg). Full per-prim metadata returned for selected objects. */
    val ObjectProperties = medium(9)

    /** ObjectPropertiesFamily: Medium 10, Trusted, Zerocoded (message_template.msg). Simulator reply with object name, description, owner, and group. */
    val ObjectPropertiesFamily = medium(10)

    /** ParcelPropertiesRequest: Medium 11, NotTrusted, Zerocoded (message_template.msg). Request parcel properties for a region rectangle. */
    val ParcelPropertiesRequest = medium(11)
    val AttachedSound = medium(13)
    val AttachedSoundGainChange = medium(14)
    val PreloadSound = medium(15)
    val UseCircuitCode = low(3)

    /** PlacesQuery: Low 29, NotTrusted, Zerocoded (message_template.msg). Query parcels owned by an agent or group. */
    val PlacesQuery = low(29)

    /** PlacesReply: Low 30, Trusted, Zerocoded (message_template.msg). Simulator reply listing matching parcels. */
    val PlacesReply = low(30)
    val DirPlacesQuery = low(33)
    val DirPlacesReply = low(35)
    val DirPeopleQuery = low(36)
    val DirPeopleReply = low(37)
    val DirEventsQuery = low(38)
    val DirEventsReply = low(39)
    val DirGroupsQuery = low(40)
    val DirGroupsReply = low(41)
    val DirClassifiedQuery = low(42)
    val DirClassifiedReply = low(43)
    val AvatarClassifiedReply = low(44)
    val ClassifiedInfoRequest = low(45)
    val ClassifiedInfoReply = low(46)
    val ClassifiedInfoUpdate = low(47)
    val ClassifiedDelete = low(48)

    /** DirLandQuery: Low 48, NotTrusted, Zerocoded (message_template.msg). Land sales directory search request. */
    val DirLandQuery = low(48)

    /** DirLandReply: Low 50, Trusted, Zerocoded (message_template.msg). Land sales directory search results. */
    val DirLandReply = low(50)
    val ParcelInfoRequest = low(54)
    val ParcelInfoReply = low(55)
    val ParcelObjectOwnersRequest = low(56)
    val ParcelObjectOwnersReply = low(57)
    val GroupNoticesListRequest = low(58)
    val GroupNoticesListReply = low(59)
    val GroupNoticeRequest = low(60)
    val TeleportRequest = low(62)
    val TeleportLocationRequest = low(63)
    val TeleportLocal = low(64)
    val TeleportLandmarkRequest = low(65)
    val TeleportProgress = low(66)
    val TeleportFinish = low(69)
    val StartLure = low(70)
    val TeleportLureRequest = low(71)
    val TeleportCancel = low(72)
    val TeleportStart = low(73)
    val TeleportFailed = low(74)

    /** AgentPause: Low 78, NotTrusted, Unencoded (message_template.msg). Pauses simulator world/object updates while backgrounded. */
    val AgentPause = low(78)

    /** AgentResume: Low 79, NotTrusted, Unencoded (message_template.msg). Resumes simulator world/object updates on foreground return. */
    val AgentResume = low(79)
    val ChatFromViewer = low(80)
    val AgentThrottle = low(81)
    val AgentSetAppearance = low(84)

    /** ImageNotInDatabase: Low 86, Trusted, Unencoded (message_template.msg). Simulator reply indicating a requested UDP image asset does not exist. */
    val ImageNotInDatabase = low(86)

    /** RebakeAvatarTextures: Low 87, Trusted, Unencoded (message_template.msg). Simulator request to rebake a specific baked texture UUID. */
    val RebakeAvatarTextures = low(87)
    val SetAlwaysRun = low(88)
    val ObjectDelete = low(89)
    val ObjectDuplicate = low(90)
    val ObjectFlagUpdate = low(94)

    /** ObjectClickAction: Low 95, NotTrusted, Unencoded (message_template.msg). Updates the default left-click action on selected objects. */
    val ObjectClickAction = low(95)
    val ObjectImage = low(96)
    val ObjectShape = low(98)
    val ObjectExtraParams = low(99)

    /** ObjectOwner: Low 100, NotTrusted, Zerocoded (message_template.msg). Transfers object ownership (including deeding to a group when OwnerID is null). */
    val ObjectOwner = low(100)

    /** ObjectGroup: Low 101, NotTrusted, Zerocoded (message_template.msg). Assigns or clears the group ID on selected objects. */
    val ObjectGroup = low(101)
    val ObjectBuy = low(102)
    val ObjectPermissions = low(105)
    val ObjectSaleInfo = low(106)
    val ObjectName = low(107)
    val ObjectDescription = low(108)
    val ObjectSelect = low(110)
    val ObjectDeselect = low(111)

    /** ObjectAttach: Low 112, NotTrusted, Zerocoded (message_template.msg). Attach rezzed world objects to the avatar. */
    val ObjectAttach = low(112)

    /** ObjectDetach: Low 113, NotTrusted, Unencoded (message_template.msg). Detach worn scene objects by local ID. */
    val ObjectDetach = low(113)
    val ObjectLink = low(115)
    val ObjectDelink = low(116)
    val ObjectGrab = low(117)
    val ObjectGrabUpdate = low(118)
    val ObjectDeGrab = low(119)
    val ModifyLand = low(124)

    /** ScriptAnswerYes: Low 132, NotTrusted, Unencoded (message_template.msg). Replies to a ScriptQuestion permission prompt. */
    val ScriptAnswerYes = low(132)

    /** UserReport: Low 133, NotTrusted, Zerocoded (message_template.msg). Submits an in-world abuse/complaint report over UDP. */
    val UserReport = low(133)

    /** AlertMessage: Low 134, Trusted, Unencoded (message_template.msg). Simulator broadcast or region alert. */
    val AlertMessage = low(134)

    /** AgentAlertMessage: Low 135, Trusted, Unencoded (message_template.msg). Targeted alert for a single agent with modal flag. */
    val AgentAlertMessage = low(135)

    /** MeanCollisionAlert: Low 136, Trusted, Zerocoded (message_template.msg). Reports avatar bumps, pushes, and object collisions. */
    val MeanCollisionAlert = low(136)
    val ChatFromSimulator = low(139)

    /** SimStats: Low 140, Trusted, Unencoded (message_template.msg). Periodic simulator FPS, time dilation, and workload metrics. */
    val SimStats = low(140)

    /** RequestRegionInfo: Low 141, NotTrusted, Unencoded (message_template.msg). Request full region and estate metadata. */
    val RequestRegionInfo = low(141)

    /** RegionInfo: Low 142, Trusted, Zerocoded (message_template.msg). Simulator reply with region flags, estate ID, agent limit, and object bonus. */
    val RegionInfo = low(142)
    val RegionHandshake = low(148)
    val RegionHandshakeReply = low(149)

    /** SimulatorViewerTimeMessage: Low 150, Trusted, Unencoded (scripts/messages/message_template.msg:3440-3453, pinned cf58687). A single TimeInfo block, no AgentData. */
    val SimulatorViewerTime = low(150)

    /** TransferRequest: Low 153, NotTrusted, Zerocoded (message_template.msg). Request an asset download over the UDP transfer channel. */
    val TransferRequest = low(153)

    /** TransferInfo: Low 154, Trusted, Zerocoded (message_template.msg). Transfer metadata (status, total size) for a UDP asset download. */
    val TransferInfo = low(154)

    /** TransferAbort: Low 155, NotTrusted, Zerocoded (message_template.msg). Abort an active UDP transfer. */
    val TransferAbort = low(155)
    val RequestXfer = low(156)
    val AbortXfer = low(157)

    /** AvatarAppearance: Low 158, Trusted, Zerocoded (message_template.msg). Baked TextureEntry, visual shape params, and hover offset for an avatar. */
    val AvatarAppearance = low(158)

    /** SetFollowCamProperties: Low 159, Trusted, Unencoded (message_template.msg). Scripted follow-camera property patch from an object. */
    val SetFollowCamProperties = low(159)

    /** ClearFollowCamProperties: Low 160, Trusted, Unencoded (message_template.msg). Clears scripted follow-camera overrides for an object. */
    val ClearFollowCamProperties = low(160)
    val RequestPayPrice = low(161)
    val PayPriceReply = low(162)
    val KickUser = low(163)
    val AvatarPropertiesRequest = low(169)
    val AvatarPropertiesReply = low(171)

    /** AvatarGroupsReply: Low 173, Trusted, Zerocoded (message_template.msg). Public groups shown on a resident profile. */
    val AvatarGroupsReply = low(173)
    val AvatarPropertiesUpdate = low(174)
    val AvatarNotesReply = low(176)
    val AvatarNotesUpdate = low(177)
    val AvatarPicksReply = low(178)
    val EventInfoRequest = low(179)
    val EventInfoReply = low(180)
    val PickInfoReply = low(184)
    val PickInfoUpdate = low(185)
    val PickDelete = low(186)
    val ScriptQuestion = low(188)

    /** ScriptControlChange: Low 189, Trusted, Unencoded (message_template.msg). Simulator notification of script-captured controls and pass-through behavior. */
    val ScriptControlChange = low(189)

    /** ForceScriptControlRelease: Low 192, NotTrusted, Unencoded (message_template.msg). Forces simulator to release all script-captured controls for this agent. */
    val ForceScriptControlRelease = low(192)

    /** RevokePermissions: Low 193, NotTrusted, Unencoded (message_template.msg). Revokes granted LSL runtime permissions from an object. */
    val RevokePermissions = low(193)

    /** LoadURL: Low 194, Trusted, Zerocoded (message_template.msg). An object script's llLoadURL web link prompt. */
    val LoadURL = low(194)

    /** ScriptTeleportRequest: Low 195, Trusted, Zerocoded (message_template.msg). An object script's llMapDestination world-map request. */
    val ScriptTeleportRequest = low(195)
    val ParcelPropertiesUpdate = low(198)
    val ParcelReturnObjects = low(199)
    val ParcelSetOtherCleanTime = low(200)
    val EstateCovenantRequest = low(203)
    val EstateCovenantReply = low(204)
    val ParcelBuyPass = low(206)
    val ParcelDeedToGroup = low(207)
    val ParcelReclaim = low(208)

    /** ParcelJoin: Low 210, NotTrusted, Zerocoded (message_template.msg). Merge adjacent same-owner parcels spanning a 4m-aligned rectangle. */
    val ParcelJoin = low(210)

    /** ParcelDivide: Low 211, NotTrusted, Zerocoded (message_template.msg). Subdivide an owned parcel along a 4m-aligned rectangle. */
    val ParcelDivide = low(211)

    /** ParcelRelease: Low 212, NotTrusted, Zerocoded (message_template.msg). Permanently abandons an owned parcel. */
    val ParcelRelease = low(212)
    val ParcelBuy = low(213)
    val ParcelAccessListRequest = low(215)
    val ParcelAccessListReply = low(216)
    val ParcelAccessListUpdate = low(217)
    val UUIDNameRequest = low(235)
    val UUIDNameReply = low(236)
    val UUIDGroupNameRequest = low(237)
    val UUIDGroupNameReply = low(238)
    val GetScriptRunning = low(243)
    val SetScriptRunning = low(244)
    val ScriptRunningReply = low(245)
    val ScriptReset = low(246)
    val CompleteAgentMovement = low(249)
    val AgentMovementComplete = low(250)
    val LogoutRequest = low(252)
    val LogoutReply = low(253)
    val ImprovedInstantMessage = low(254)
    val RetrieveInstantMessages = low(255)

    /** FindAgent: Low 256, NotTrusted, Unencoded (message_template.msg). Request/reply a friend's global X/Y map coordinates. */
    val FindAgent = low(256)
    val EstateOwnerMessage = low(260)
    val GenericMessage = low(261)
    val MuteListRequest = low(262)
    val UpdateMuteListEntry = low(263)
    val RemoveMuteListEntry = low(264)

    /** CopyInventoryFromNotecard: Low 265, NotTrusted, Zerocoded (message_template.msg). Copies embedded item(s) from a notecard into inventory. */
    val CopyInventoryFromNotecard = low(265)
    val UpdateInventoryItem = low(266)
    val UpdateCreateInventoryItem = low(267)
    val MoveInventoryItem = low(268)
    val CopyInventoryItem = low(269)
    val RemoveInventoryItem = low(270)
    val CreateInventoryFolder = low(273)
    val UpdateInventoryFolder = low(274)
    val MoveInventoryFolder = low(275)
    val RemoveInventoryFolder = low(276)

    /** FetchInventoryDescendents: Low 277, NotTrusted, Zerocoded (message_template.msg). Request folder children over UDP. */
    val FetchInventoryDescendents = low(277)

    /** InventoryDescendents: Low 278, Trusted, Zerocoded (message_template.msg). Reply with folder children over UDP. */
    val InventoryDescendents = low(278)
    val BulkUpdateInventory = low(281)
    val PurgeInventoryDescendents = low(285)
    val UpdateTaskInventory = low(286)
    val RemoveTaskInventory = low(287)
    val MoveTaskInventory = low(288)
    val RequestTaskInventory = low(289)
    val ReplyTaskInventory = low(290)
    val DeRezObject = low(291)
    val DeRezAck = low(292)
    val RezObject = low(293)
    val UpdateScriptTask = low(337)
    val AcceptFriendship = low(297)
    val DeclineFriendship = low(298)
    val TerminateFriendship = low(300)
    val RezScript = low(304)
    val CreateInventoryItem = low(305)
    val RegionHandleRequest = low(309)
    val MoneyTransferRequest = low(311)
    val MoneyBalanceRequest = low(313)
    val MoneyBalanceReply = low(314)
    val ActivateGestures = low(316)
    val DeactivateGestures = low(317)
    val MuteListUpdate = low(318)
    val UseCachedMuteList = low(319)
    val GrantUserRights = low(320)
    val ChangeUserRights = low(321)
    val OnlineNotification = low(322)
    val OfflineNotification = low(323)
    val SetStartLocationRequest = low(324)
    val AssetUploadRequest = low(333)
    val AssetUploadComplete = low(334)
    val CreateGroupRequest = low(339)
    val CreateGroupReply = low(340)
    val UpdateGroupInfo = low(341)
    val GroupRoleChanges = low(342)
    val JoinGroupRequest = low(343)
    val JoinGroupReply = low(344)
    val EjectGroupMemberRequest = low(345)
    val EjectGroupMemberReply = low(346)

    /** InviteGroupRequest (Low 349, NotTrusted, Unencoded): invite one or more agents to a group role. */
    val InviteGroupRequest = low(349)
    val GroupProfileRequest = low(351)
    val GroupProfileReply = low(352)

    /** GroupAccountSummaryRequest: Low 353, NotTrusted, Zerocoded (message_template.msg). Request weekly group L$ summary. */
    val GroupAccountSummaryRequest = low(353)

    /** GroupAccountSummaryReply: Low 354, Trusted, Zerocoded (message_template.msg). Weekly group L$ planning summary. */
    val GroupAccountSummaryReply = low(354)

    /** GroupAccountDetailsRequest: Low 355, NotTrusted, Zerocoded (message_template.msg). Request itemized group L$ details. */
    val GroupAccountDetailsRequest = low(355)

    /** GroupAccountDetailsReply: Low 356, Trusted, Zerocoded (message_template.msg). Itemized group L$ breakdown. */
    val GroupAccountDetailsReply = low(356)

    /** GroupAccountTransactionsRequest: Low 357, NotTrusted, Zerocoded (message_template.msg). Request group L$ sales/transactions log. */
    val GroupAccountTransactionsRequest = low(357)

    /** GroupAccountTransactionsReply: Low 358, Trusted, Zerocoded (message_template.msg). Group L$ sales/transactions log. */
    val GroupAccountTransactionsReply = low(358)
    val GroupMembersRequest = low(366)
    val GroupMembersReply = low(367)
    val ActivateGroup = low(368)

    /** SetGroupContribution: Low 369, NotTrusted, Unencoded (message_template.msg). Update resident's m² land tier donation to a group. */
    val SetGroupContribution = low(369)
    val SetGroupAcceptNotices = low(370)
    val GroupRoleDataRequest = low(371)
    val GroupRoleDataReply = low(372)
    val GroupRoleMembersRequest = low(373)
    val GroupRoleMembersReply = low(374)
    val GroupTitlesRequest = low(375)
    val GroupTitlesReply = low(376)
    val GroupTitleUpdate = low(377)
    val GroupRoleUpdate = low(378)
    val AgentWearablesRequest = low(381)
    val AgentWearablesUpdate = low(382)
    val AgentIsNowWearing = low(383)
    val AgentCachedTexture = low(384)

    /** AgentCachedTextureResponse: Low 385, Trusted, Zerocoded (message_template.msg). Simulator reply with cached baked texture UUIDs per bake index. */
    val AgentCachedTextureResponse = low(385)
    val AgentDataUpdateRequest = low(386)
    val AgentGroupDataUpdate = low(389)
    val LeaveGroupRequest = low(393)
    val LeaveGroupReply = low(394)
    val RezSingleAttachmentFromInv = low(395)

    /** RezMultipleAttachmentsFromInv: Low 396, NotTrusted, Zerocoded (message_template.msg). Batch attach inventory items. */
    val RezMultipleAttachmentsFromInv = low(396)
    val DetachAttachmentIntoInv = low(397)
    val MapBlockRequest = low(407)
    val MapNameRequest = low(408)
    val MapBlockReply = low(409)
    val MapItemRequest = low(410)
    val MapItemReply = low(411)
    val ParcelMediaCommandMessage = low(419)
    val ParcelMediaUpdate = low(420)

    /** LandStatRequest: Low 421, NotTrusted, Unencoded (message_template.msg). Request Top Scripts (0) or Top Colliders (1) report. */
    val LandStatRequest = low(421)

    /** LandStatReply: Low 422, Trusted, Unencoded (message_template.msg). Paginated Top Scripts / Top Colliders report rows. */
    val LandStatReply = low(422)
    val LinkInventoryItem = low(429)

    /** ScriptDialog: Low 190, Trusted, Zerocoded (message_template.msg). An object's llDialog / llTextBox prompt. Low 430 is LargeGenericMessage, not this. */
    val ScriptDialog = low(190)

    /** ScriptDialogReply: Low 191, NotTrusted, Zerocoded (message_template.msg). The viewer's answer to a [ScriptDialog]. Low 431 is ObjectBypassModUpdate, not this. */
    val ScriptDialogReply = low(191)

    /**
     * LargeGenericMessage: Low 430, NotTrusted, Unencoded, UDPDeprecated (message_template.msg).
     * Reserved so 430 can never be re-assigned to ScriptDialog (F393.1) — the trunk shipped
     * ScriptDialog on 430 (da6e1b062) and dialogs were silently broken on the real grid.
     * Unimplemented in the trunk.
     */
    val LargeGenericMessage = low(430)

    /**
     * ObjectBypassModUpdate: Low 431, NotTrusted, Zerocoded (message_template.msg).
     * Reserved so 431 can never be re-assigned to ScriptDialogReply (F393.1). Unimplemented.
     */
    val ObjectBypassModUpdate = low(431)
}

/** A decoded packet: header fields, the message number and the (zero-decoded) message body. */
class Packet(
    val flags: Int,
    val sequence: Int,
    val messageId: Int,
    val body: ByteArray,
    val acks: List<Int>,
) {
    val reliable: Boolean get() = flags and PacketFlags.RELIABLE != 0
}

object PacketCodec {
    private const val HEADER = 6

    fun encode(
        sequence: Int,
        flags: Int,
        messageId: Int,
        body: ByteArray,
        appendedAcks: List<Int> = emptyList(),
    ): ByteArray {
        val out = ByteArrayOutputStream(body.size + 16)
        var f = flags and PacketFlags.ZEROCODE.inv() and PacketFlags.ACK.inv()
        if (appendedAcks.isNotEmpty()) f = f or PacketFlags.ACK
        out.write(f)
        out.write(sequence ushr 24)
        out.write(sequence ushr 16)
        out.write(sequence ushr 8)
        out.write(sequence)
        out.write(0) // no extra header
        writeMessageNumber(out, messageId)
        out.write(body)
        if (appendedAcks.isNotEmpty()) {
            for (a in appendedAcks) {
                out.write(a ushr 24)
                out.write(a ushr 16)
                out.write(a ushr 8)
                out.write(a)
            }
            out.write(appendedAcks.size)
        }
        return out.toByteArray()
    }

    /** Encode with zero-coding (runs of zero bytes collapsed), as the simulator does for large messages. */
    fun encodeZeroCoded(
        sequence: Int,
        flags: Int,
        messageId: Int,
        body: ByteArray,
    ): ByteArray {
        val num = ByteArrayOutputStream().also { writeMessageNumber(it, messageId) }.toByteArray()
        val out = ByteArrayOutputStream()
        out.write((flags or PacketFlags.ZEROCODE) and PacketFlags.ACK.inv())
        out.write(sequence ushr 24)
        out.write(sequence ushr 16)
        out.write(sequence ushr 8)
        out.write(sequence)
        out.write(0)
        out.write(zeroEncode(num + body))
        return out.toByteArray()
    }

    fun decode(
        data: ByteArray,
        length: Int = data.size,
    ): Packet {
        require(length >= HEADER + 1) { "Packet too short" }
        val flags = data[0].toInt() and 0xFF
        val seq =
            ((data[1].toInt() and 0xFF) shl 24) or ((data[2].toInt() and 0xFF) shl 16) or
                ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val extra = data[5].toInt() and 0xFF
        var end = length
        val acks = ArrayList<Int>()
        if (flags and PacketFlags.ACK != 0) {
            val count = data[end - 1].toInt() and 0xFF
            end -= 1
            require(end - count * 4 >= HEADER + extra) { "Bad appended ack count" }
            for (i in 0 until count) {
                val at = end - (count - i) * 4
                acks.add(
                    ((data[at].toInt() and 0xFF) shl 24) or ((data[at + 1].toInt() and 0xFF) shl 16) or
                        ((data[at + 2].toInt() and 0xFF) shl 8) or (data[at + 3].toInt() and 0xFF),
                )
            }
            end -= count * 4
        }
        val start = HEADER + extra
        require(start < end) { "Packet has no message" }
        val payload =
            if (flags and PacketFlags.ZEROCODE !=
                0
            ) {
                zeroDecode(data, start, end)
            } else {
                data.copyOfRange(start, end)
            }
        val (id, used) = readMessageNumber(payload)
        return Packet(flags, seq, id, payload.copyOfRange(used, payload.size), acks)
    }

    private fun writeMessageNumber(
        out: ByteArrayOutputStream,
        id: Int,
    ) {
        when {
            (id ushr 8) == 0xFFFFFF -> {
                out.write(0xFF)
                out.write(0xFF)
                out.write(0xFF)
                out.write(id and 0xFF)
            }

            (id ushr 16) == 0xFFFF -> {
                out.write(0xFF)
                out.write(0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }

            (id ushr 8) == 0xFF -> {
                out.write(0xFF)
                out.write(id and 0xFF)
            }

            else -> {
                out.write(id and 0xFF)
            }
        }
    }

    private fun readMessageNumber(p: ByteArray): Pair<Int, Int> {
        fun b(i: Int): Int {
            require(i < p.size) { "Truncated message number" }
            return p[i].toInt() and 0xFF
        }
        val b0 = b(0)
        if (b0 != 0xFF) return b0 to 1
        val b1 = b(1)
        if (b1 != 0xFF) return (0xFF00 or b1) to 2
        val b2 = b(2)
        val b3 = b(3)
        return if (b2 == 0xFF) {
            ((0xFFFFFF00L or b3.toLong()).toInt() to 4)
        } else {
            ((0xFFFF0000L or ((b2 shl 8) or b3).toLong()).toInt() to 4)
        }
    }

    fun zeroDecode(
        src: ByteArray,
        from: Int,
        to: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream((to - from) * 2)
        var i = from
        while (i < to) {
            val b = src[i++]
            if (b.toInt() == 0) {
                // A zero is followed by a repeat count; a missing count means one zero.
                val n = if (i < to) src[i++].toInt() and 0xFF else 1
                repeat(n) { out.write(0) }
            } else {
                out.write(b.toInt())
            }
        }
        return out.toByteArray()
    }

    fun zeroEncode(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size)
        var i = 0
        while (i < src.size) {
            if (src[i].toInt() == 0) {
                var run = 0
                while (i < src.size && src[i].toInt() == 0 && run < 255) {
                    run++
                    i++
                }
                out.write(0)
                out.write(run)
            } else {
                out.write(src[i++].toInt())
            }
        }
        return out.toByteArray()
    }
}

/** Little-endian field writer for message bodies. */
class WireWriter {
    private val out = ByteArrayOutputStream()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }

    fun bool(v: Boolean) = u8(if (v) 1 else 0)

    fun u16(v: Int) = apply {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    fun s16(v: Int) = u16(v)

    fun u32(v: Long) = apply { for (s in 0..24 step 8) out.write(((v ushr s) and 0xFF).toInt()) }

    fun s32(v: Int) = u32(v.toLong() and 0xFFFFFFFFL)

    fun u64(v: Long) = apply { for (s in 0..56 step 8) out.write(((v ushr s) and 0xFF).toInt()) }

    fun f32(v: Float) = s32(v.toBits())

    fun f64(v: Double) = u64(v.toRawBits())

    fun uuid(v: UUID) = apply {
        // UUIDs travel as 16 raw bytes, most significant first.
        for (s in 56 downTo 0 step 8) out.write(((v.mostSignificantBits ushr s) and 0xFF).toInt())
        for (s in 56 downTo 0 step 8) out.write(((v.leastSignificantBits ushr s) and 0xFF).toInt())
    }

    fun vec3(
        x: Float,
        y: Float,
        z: Float,
    ) = apply {
        f32(x)
        f32(y)
        f32(z)
    }

    fun vec3d(
        x: Double,
        y: Double,
        z: Double,
    ) = apply {
        f64(x)
        f64(y)
        f64(z)
    }

    fun vec4(
        x: Float,
        y: Float,
        z: Float,
        w: Float,
    ) = apply {
        f32(x)
        f32(y)
        f32(z)
        f32(w)
    }

    /** A packed quaternion: x, y, z only; w is implied. */
    fun quat(
        x: Float,
        y: Float,
        z: Float,
    ) = vec3(x, y, z)

    fun bytes(b: ByteArray) = apply { out.write(b) }

    /** Variable field with a 1-byte length. Text is NUL-terminated, as the simulator expects. */
    fun str1(s: String) = apply {
        val b =
            s.toByteArray(Charsets.UTF_8) + 0
        require(b.size <= 255) { "Text too long" }
        u8(b.size)
        out.write(b)
    }

    fun str2(s: String) = apply {
        val b =
            s.toByteArray(Charsets.UTF_8) + 0
        require(b.size <= 65535) { "Text too long" }
        u16(b.size)
        out.write(b)
    }

    fun bin1(b: ByteArray) = apply {
        require(b.size <= 255)
        u8(b.size)
        out.write(b)
    }

    fun bin2(b: ByteArray) = apply {
        require(b.size <= 65535)
        u16(b.size)
        out.write(b)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Truncate [s] so its UTF-8 encoding is at most [maxBytes] bytes without splitting
 * any multi-byte UTF-8 code point or UTF-16 surrogate pair.
 */
fun truncateUtf8Bytes(s: String, maxBytes: Int = 254): String {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    if (s.isEmpty() || maxBytes == 0) return ""
    var bytes = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val cpBytes = when {
            cp <= 0x7F -> 1
            cp <= 0x7FF -> 2
            cp <= 0xFFFF -> 3
            else -> 4
        }
        if (bytes + cpBytes > maxBytes) break
        bytes += cpBytes
        i += Character.charCount(cp)
    }
    return if (i == s.length) s else s.substring(0, i)
}

/** Little-endian field reader for message bodies. Throws [IllegalArgumentException] on truncated data. */
class WireReader(
    bytes: ByteArray,
) {
    private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val remaining: Int get() = buf.remaining()

    private inline fun <T> guard(
        n: Int,
        f: () -> T,
    ): T {
        require(buf.remaining() >= n) { "Truncated message" }
        return f()
    }

    fun u8() = guard(1) { buf.get().toInt() and 0xFF }

    fun s8() = guard(1) { buf.get().toInt() }

    fun bool() = u8() != 0

    fun u16() = guard(2) { buf.short.toInt() and 0xFFFF }

    fun s16() = guard(2) { buf.short.toInt() }

    fun u32() = guard(4) { buf.int.toLong() and 0xFFFFFFFFL }

    fun s32() = guard(4) { buf.int }

    fun u64() = guard(8) { buf.long }

    fun f32() = guard(4) { buf.float }

    fun f64() = guard(8) { buf.double }

    fun uuid(): UUID = guard(16) {
        var msb = 0L
        var lsb = 0L
        repeat(8) { msb = (msb shl 8) or (buf.get().toLong() and 0xFF) }
        repeat(8) { lsb = (lsb shl 8) or (buf.get().toLong() and 0xFF) }
        UUID(msb, lsb)
    }

    fun vec3(): FloatArray = floatArrayOf(f32(), f32(), f32())

    fun vec3d(): DoubleArray = doubleArrayOf(f64(), f64(), f64())

    fun vec4(): FloatArray = floatArrayOf(f32(), f32(), f32(), f32())

    fun bytes(n: Int): ByteArray = guard(n) { ByteArray(n).also { buf.get(it) } }

    fun str1(): String = text(bytes(u8()))

    fun str2(): String = text(bytes(u16()))

    fun bin1(): ByteArray = bytes(u8())

    fun bin2(): ByteArray = bytes(u16())

    /** IPADDR fields are 4 bytes in network order. */
    fun ipv4(): String = bytes(4).joinToString(".") { (it.toInt() and 0xFF).toString() }

    /** IPPORT fields are 2 bytes in network order. */
    fun port(): Int {
        val b = bytes(2)
        return ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
    }

    private fun text(b: ByteArray): String {
        var end = b.size
        while (end > 0 && b[end - 1].toInt() == 0) end--
        return String(b, 0, end, Charsets.UTF_8)
    }
}

/** Bits of AgentUpdate.ControlFlags. */
object AgentControl {
    const val AT_POS = 0x1L
    const val AT_NEG = 0x2L
    const val LEFT_POS = 0x4L
    const val LEFT_NEG = 0x8L
    const val UP_POS = 0x10L
    const val UP_NEG = 0x20L
    const val PITCH_POS = 0x40L
    const val PITCH_NEG = 0x80L
    const val YAW_POS = 0x100L
    const val YAW_NEG = 0x200L
    const val FAST_AT = 0x400L
    const val FAST_LEFT = 0x800L
    const val FAST_UP = 0x1000L
    const val FLY = 0x2000L
    const val STOP = 0x4000L
    const val FINISH_ANIM = 0x8000L
    const val STAND_UP = 0x10000L
    const val SIT_ON_GROUND = 0x20000L
    const val MOUSELOOK = 0x40000L

    /** Brief forward nudge (1 << 19). Note: Always-Run is toggled via Msg.SetAlwaysRun (Low 88), not a ControlFlags bit. */
    const val NUDGE_AT_POS = 0x80000L
    const val NUDGE_AT_NEG = 0x100000L
    const val NUDGE_LEFT_POS = 0x200000L
    const val NUDGE_LEFT_NEG = 0x400000L
    const val NUDGE_UP_POS = 0x800000L
    const val NUDGE_UP_NEG = 0x1000000L
    const val TURN_LEFT = 0x2000000L
    const val TURN_RIGHT = 0x4000000L
    const val AWAY = 0x8000000L

    /** Primary fire / left mouse button down outside Mouselook (1 << 28). */
    const val LBUTTON_DOWN = 0x10000000L

    /** Primary fire / left mouse button up outside Mouselook (1 << 29). */
    const val LBUTTON_UP = 0x20000000L

    /** Primary fire / left mouse button down in Mouselook (1 << 30). */
    const val ML_LBUTTON_DOWN = 0x40000000L

    /** Primary fire / left mouse button up in Mouselook (1 << 31). */
    const val ML_LBUTTON_UP = 0x80000000L
}
