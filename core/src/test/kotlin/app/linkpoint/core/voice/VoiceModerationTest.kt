package app.linkpoint.core.voice

import app.linkpoint.core.llsd.Llsd
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * The U-62 moderation eligibility predicate, the parcel-view builder,
 * and the voice-processing settings file format — all pure, no network.
 * Vectors follow `llnearbyvoicemoderation.cpp:197-224` @ cf586871 as
 * ported in [VoiceModeration].
 */
class VoiceModerationTest {

    private val self = UUID(1, 1)
    private val other = UUID(2, 2)
    private val group = UUID(3, 3)

    private fun parcel(
        ownerId: UUID? = self,
        restricted: Boolean = true,
        allowsVoice: Boolean = true,
    ): VoiceModeration.ParcelView {
        val flags = (if (allowsVoice) VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT else 0) or
            (if (restricted) 0 else VoiceModeration.PARCEL_FLAG_USE_ESTATE_VOICE_CHAN)
        return VoiceModeration.ParcelView.fromFlags(42, flags, ownerId, group, isGroupOwned = ownerId == group)!!
    }

    private fun ctx(
        parcel: VoiceModeration.ParcelView? = parcel(),
        regionWebRtcEnabled: Boolean = true,
        isSpatialChannel: Boolean = true,
        voiceConnected: Boolean = true,
        isGodlike: Boolean = false,
        isEstateManager: Boolean = false,
        regionOwnerId: UUID? = other,
        hasGroupPower: (UUID, Long) -> Boolean = { _, _ -> false },
    ) = VoiceModeration.Context(
        regionWebRtcEnabled = regionWebRtcEnabled,
        isSpatialChannel = isSpatialChannel,
        voiceConnected = voiceConnected,
        parcel = parcel,
        isGodlike = isGodlike,
        isEstateManager = isEstateManager,
        regionOwnerId = regionOwnerId,
        localAgentId = self,
        hasGroupPower = hasGroupPower,
    )

    @Test fun parcelOwnerMayModerateOwnRestrictedParcel() {
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx()))
    }

    @Test fun nonOwnerCannotModerateRestrictedParcel() {
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = parcel(ownerId = other))))
    }

    @Test fun groupPowerModeratesGroupOwnedParcel() {
        val groupParcel = parcel(ownerId = group)
        assertTrue(
            VoiceModeration.isNearbyChatModerator(
                ctx(parcel = groupParcel, hasGroupPower = { id, power ->
                    id == group && power == VoiceModeration.GP_SESSION_MODERATOR
                }),
            ),
        )
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = groupParcel)))
    }

    @Test fun estateBranchForUnrestrictedParcels() {
        val estateParcel = parcel(restricted = false)
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx(parcel = estateParcel, isEstateManager = true)))
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx(parcel = estateParcel, regionOwnerId = self)))
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx(parcel = estateParcel, isGodlike = true)))
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = estateParcel)))
    }

    @Test fun noParcelFallsThroughToEstate() {
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx(parcel = null, isEstateManager = true)))
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = null)))
    }

    @Test fun theThreeGatesBlock() {
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(regionWebRtcEnabled = false)))
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(isSpatialChannel = false)))
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(voiceConnected = false)))
    }

    @Test fun parcelWithoutVoiceBlocksEvenTheOwner() {
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = parcel(allowsVoice = false))))
    }

    @Test fun publicLandIsFalseForEveryoneButGods() {
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = parcel(ownerId = Llsd.NIL_UUID))))
        assertTrue(VoiceModeration.isNearbyChatModerator(ctx(parcel = parcel(ownerId = Llsd.NIL_UUID), isGodlike = true)))
        assertFalse(VoiceModeration.isNearbyChatModerator(ctx(parcel = parcel(ownerId = null))))
    }

    @Test fun fromFlagsReadsTheTwoBits() {
        val both = VoiceModeration.ParcelView.fromFlags(
            7,
            VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT or VoiceModeration.PARCEL_FLAG_USE_ESTATE_VOICE_CHAN,
            self,
            null,
            false,
        )!!
        assertTrue(both.allowsVoice)
        assertFalse(both.voiceRestricted)
        val voiceOnly = VoiceModeration.ParcelView.fromFlags(7, VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT, self, null, false)!!
        assertTrue(voiceOnly.allowsVoice)
        assertTrue(voiceOnly.voiceRestricted)
        assertNull(VoiceModeration.ParcelView.fromFlags(7, null, self, null, false))
    }

    @Test fun processingSettingsRoundTrip() {
        assertEquals(VoiceProcessingSettings.DEFAULT, VoiceProcessingSettings.parse(VoiceProcessingSettings.DEFAULT.serialize()))
        val custom = VoiceProcessingSettings(echoCancellation = false, automaticGainControl = false, noiseSuppressionLevel = 1)
        assertEquals(custom, VoiceProcessingSettings.parse(custom.serialize()))
    }

    @Test fun processingSettingsParseIsTolerant() {
        val parsed = VoiceProcessingSettings.parse(
            "# comment\n\nunknown_key=1\necho_cancellation=maybe\nnoise_suppression_level=9\n",
        )
        assertEquals(true, parsed.echoCancellation) // unparseable bool keeps the default
        assertEquals(VoiceProcessingSettings.NS_VERY_HIGH, parsed.noiseSuppressionLevel) // 9 clamps to 4
        assertEquals(VoiceProcessingSettings.NS_NONE, VoiceProcessingSettings.parse("noise_suppression_level=-1").noiseSuppressionLevel)
        assertEquals(false, VoiceProcessingSettings.parse("echo_cancellation=0\nautomatic_gain_control=false").echoCancellation)
        assertEquals(false, VoiceProcessingSettings.parse("automatic_gain_control=0").automaticGainControl)
    }
}
