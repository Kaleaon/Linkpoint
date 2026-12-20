package app.linkpoint.core.voice

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.ParcelFlags
import java.util.UUID

/**
 * Parcel/group voice moderation (design §14 U-62) — the signaling half.
 *
 * The official viewer's 26.2 moderation (release notes 26.2.0.23875064053,
 * Apr 3, 2026; beta 26.2.0.25386466510, May 14, 2026; project viewer
 * 26.1.0.20139269477, Dec 12, 2025) lets region owners / estate managers,
 * parcel owners, and group members holding 'Moderate Group Chat' mute
 * voices on their land. The wire is two paths, not one (survey sessions
 * 303/334 — do not conflate them):
 *
 *  (a) Moderation ACTIONS go over the `SpatialVoiceModerationRequest`
 *      capability: POST LLSD `{operand: "mute" | "unmute" | "mute_all" |
 *      "unmute_all", agent_id?}` (the `_all` forms omit `agent_id`),
 *      fire-and-forget — the viewer logs success/failure only
 *      (`llnearbyvoicemoderation.cpp` @ cf586871, full read:
 *      `requestMuteIndividual` :90-118, `requestMuteAll` :120-148).
 *      The cap URL comes from the TARGET avatar's region for individual
 *      mutes, from the moderator's own region for `_all`.
 *  (b) The SLData `"m"` / `"ug"` data-channel frames are the LOCAL user's
 *      personal mute/gain and the server's echo of moderator action —
 *      the inbound half already landed with U-10 (`SlData.Inbound.
 *      ModeratorMute` / `ModeratorGain`, folded into `VoiceParticipant`
 *      by `VoiceChannelSession.onInbound`).
 *
 * "Group" here means GROUP-OWNED PARCELS, not group voice calls: the
 * viewer has no moderator path for group / ad-hoc calls
 * (`isNearbyChatModerator` gates on a null session id, i.e. the spatial
 * channel only; zero `Moderator` hits in `llvoicechannel.h`).
 *
 * This file owns the pure parts: the flag/power constants, the parcel
 * moderation view, and the eligibility predicate
 * (`LLNearbyVoiceModeration::isNearbyChatModerator`,
 * `llnearbyvoicemoderation.cpp:197-224` @ cf586871). The POST lives in
 * [VoiceSignaling.moderate]; the self-muted event + mic cut live in
 * [VoiceChannelSession]. The shell owns the Conversations-floater menu.
 *
 * Trunk adaptation: linkpoint-base builds the parcel view from its
 * `ParcelInfo` (`ParcelView.from(parcel)`); the trunk's `ParcelInfo`
 * carries no parcel flags — the trunk decodes no `ParcelFlags` at all
 * yet — so the view is built from the raw `ParcelProperties` fields
 * instead ([ParcelView.fromFlags]). The session wires the eligibility
 * context (`ViewerSession.moderationContext`) once that decode lands
 * (U-62 follow-up); the predicate itself is complete and tested here.
 */
object VoiceModeration {

    // Parcel flags — canonical source in ParcelFlags (indra/llinventory/llparcelflags.h @ cf586871).
    /** Allow residents to use voice chat on this parcel. */
    const val PARCEL_FLAG_ALLOW_VOICE_CHAT: Int = ParcelFlags.ALLOW_VOICE_CHAT.toInt()

    /** This parcel uses the estate (region) voice channel, not its own. */
    const val PARCEL_FLAG_USE_ESTATE_VOICE_CHAN: Int = ParcelFlags.USE_ESTATE_VOICE_CHAN.toInt()

    // Group powers — indra/newview/roles_constants.h @ cf586871.

    /** "Can mute people's session" (the 2008 'Moderate Group Chat' ability); in GP_DEFAULT_OFFICER. */
    const val GP_SESSION_MODERATOR: Long = 1L shl 37

    /** The four moderation operands, exactly as the viewer POSTs them. */
    enum class Operand(val wire: String) {
        MUTE("mute"),
        UNMUTE("unmute"),
        MUTE_ALL("mute_all"),
        UNMUTE_ALL("unmute_all"),
    }

    /**
     * The parcel as the eligibility check sees it, derived from the
     * ParcelProperties `ParcelData` block (which carries `ParcelFlags`
     * U32, `GroupID` and `IsGroupOwned` on the wire — see the master
     * message template vectors). Null when the parcel's flags were never
     * received: the check has no input, so it must not guess.
     */
    data class ParcelView(
        val localId: Int,
        val ownerId: UUID?,
        val groupId: UUID?,
        val isGroupOwned: Boolean,
        /** `!flags.has(PF_USE_ESTATE_VOICE_CHAN)` — the parcel has its own voice channel. */
        val voiceRestricted: Boolean,
        /** `flags.has(PF_ALLOW_VOICE_CHAT)`. */
        val allowsVoice: Boolean,
    ) {
        companion object {
            /**
             * Build the view from the raw `ParcelProperties` fields.
             * [parcelFlags] is the `ParcelFlags` U32 (null when never
             * received — the view is then null, the check must not
             * guess). The trunk's `ParcelInfo` carries no flags yet, so
             * this takes the fields directly; when the trunk decodes
             * `ParcelFlags` into `ParcelInfo`, the session calls this
             * from that decode (U-62 follow-up).
             */
            fun fromFlags(
                localId: Int,
                parcelFlags: Int?,
                ownerId: UUID?,
                groupId: UUID?,
                isGroupOwned: Boolean,
            ): ParcelView? {
                val flags = parcelFlags?.toLong()?.and(0xFFFFFFFFL) ?: return null
                return ParcelView(
                    localId = localId,
                    ownerId = ownerId,
                    groupId = groupId,
                    isGroupOwned = isGroupOwned,
                    voiceRestricted = (flags and ParcelFlags.USE_ESTATE_VOICE_CHAN) == 0L,
                    allowsVoice = (flags and ParcelFlags.ALLOW_VOICE_CHAT) != 0L,
                )
            }
        }
    }

    /**
     * Everything `isNearbyChatModerator` reads, as values the session
     * supplies. `isGodlike` has no wire source in this core yet — the
     * login response does not carry a god level here, so the session
     * passes false until that parse lands (open pin O62.1); the
     * predicate itself is the viewer's shape, not a guess.
     */
    data class Context(
        /** SimulatorFeatures answered WebRTC (the `VoiceAvailability.WebRtc` gate). */
        val regionWebRtcEnabled: Boolean,
        /** The joined channel is the spatial (proximal) one — session id null, i.e. not a group / ad-hoc call. */
        val isSpatialChannel: Boolean,
        /** The voice session is CONNECTED (the viewer's `isActionAllowed("speak")` also requires being voice-connected). */
        val voiceConnected: Boolean,
        /** The current parcel, or null when no ParcelProperties has arrived yet. */
        val parcel: ParcelView?,
        val isGodlike: Boolean,
        /** From the RegionHandshake `IsEstateManager` flag. */
        val isEstateManager: Boolean,
        /** From the RegionHandshake `SimOwner` field (the region owner's id). */
        val regionOwnerId: UUID?,
        val localAgentId: UUID,
        /** Our powers in a group, by group id (the session reads them from its own group list). */
        val hasGroupPower: (groupId: UUID, power: Long) -> Boolean,
    )

    /**
     * Whether the local user may moderate nearby (spatial) voice right
     * now — the viewer's `isNearbyChatModerator()` in core terms
     * (`llnearbyvoicemoderation.cpp:197-224`):
     * WebRTC region, spatial channel, voice connected, parcel allows
     * voice; then restricted parcels go to the parcel owner
     * (`allowVoiceModeration`), everything else to the estate
     * (`canManageEstate`). With no parcel known yet the viewer falls
     * through to the estate branch (`isVoiceRestricted` is false
     * without a parcel), so this does the same — the speak gate is
     * still enforced by [Context.voiceConnected].
     */
    fun isNearbyChatModerator(ctx: Context): Boolean {
        if (!ctx.regionWebRtcEnabled) return false
        if (!ctx.isSpatialChannel) return false
        if (!ctx.voiceConnected) return false
        val parcel = ctx.parcel ?: return canManageEstate(ctx)
        if (!parcel.allowsVoice) return false
        if (parcel.voiceRestricted) return isParcelOwnedByAgent(parcel, ctx)
        return canManageEstate(ctx)
    }

    /**
     * `LLViewerParcelMgr::canManageEstate` (`llviewerregion.cpp:942-947`
     * @ cf586871): godlike, estate manager, or the region owner.
     */
    fun canManageEstate(ctx: Context): Boolean = ctx.isGodlike || ctx.isEstateManager ||
        (ctx.regionOwnerId != null && ctx.regionOwnerId == ctx.localAgentId)

    /**
     * `LLViewerParcelMgr::isParcelOwnedByAgent`
     * (`llviewerparcelmgr.cpp:2638-2669` @ cf586871): godlike, then the
     * parcel owner, then — for group-owned parcels, where the owner id
     * IS the group id — the `GP_SESSION_MODERATOR` power in that group.
     * Public land (no owner) is false for everyone but gods.
     */
    fun isParcelOwnedByAgent(parcel: ParcelView, ctx: Context): Boolean {
        if (ctx.isGodlike) return true
        val owner = parcel.ownerId ?: return false
        if (owner == ctx.localAgentId) return true
        if (owner == Llsd.NIL_UUID) return false
        return ctx.hasGroupPower(owner, GP_SESSION_MODERATOR)
    }
}
