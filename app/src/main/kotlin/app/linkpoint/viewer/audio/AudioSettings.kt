package app.linkpoint.viewer.audio

import app.linkpoint.viewer.data.Prefs

/** Display mode for the peripheral 3D HUD sound and voice radar ring. */
enum class SoundRadarMode(val key: String) {
    OFF("off"),
    AUTO_WHEN_MUTED("auto_when_muted"),
    ALWAYS_ON("always_on"),
    ;

    companion object {
        fun fromKey(key: String?): SoundRadarMode = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: AUTO_WHEN_MUTED
    }
}

/** Logical channels that can be individually enabled or muted for commute spoken readout. */
enum class SpokenReadoutChannel {
    LOCAL_CHAT,
    PRIVATE_IM,
    GROUP_CHAT,
    RADAR_ALERTS,
    SCRIPT_DIALOGS,
}

/**
 * Full Second Life-style audio mixer settings: world master gain/mute (3D in-world object sounds
 * with Ears at Camera vs Avatar, parcel music stream, and parcel media) plus an independent local
 * UI & feedback sound bus and commute spoken readout bus.
 */
data class AudioSettings(
    val masterMuted: Boolean = false,
    val masterVolume: Float = 1.0f,
    val soundOn: Boolean = true,
    val soundVolume: Float = 0.8f,
    val musicOn: Boolean = true,
    val musicVolume: Float = 0.6f,
    val mediaOn: Boolean = true,
    val mediaVolume: Float = 0.75f,
    val uiSoundsOn: Boolean = true,
    val uiSoundsVolume: Float = 0.7f,
    val chatSoundsOn: Boolean = true,
    val imAndGroupSoundsOn: Boolean = true,
    val inventoryAndCommerceSoundsOn: Boolean = true,
    val worldEventSoundsOn: Boolean = true,
    val cameraAndUiSoundsOn: Boolean = true,
    val uiInteractionSoundsOn: Boolean = true,
    val uiPackAudioThemeEnabled: Boolean = true,
    val earsAtCamera: Boolean = true,
    val headTrackedSpatialAudio: Boolean = true,
    val soundRadarMode: SoundRadarMode = SoundRadarMode.AUTO_WHEN_MUTED,
    val spokenReadoutEnabled: Boolean = false,
    val spokenReadoutVolume: Float = 0.85f,
    val spokenReadoutRate: Float = 1.0f,
    val spokenReadoutHeadsetOnly: Boolean = true,
    val spokenReadoutLocalChat: Boolean = true,
    val spokenReadoutPrivateIm: Boolean = true,
    val spokenReadoutGroupChat: Boolean = false,
    val spokenReadoutRadarAlerts: Boolean = true,
    val spokenReadoutScriptDialogs: Boolean = true,
) {
    val effectiveSoundOn: Boolean get() = !masterMuted && soundOn
    val effectiveSoundVolume: Float get() = if (effectiveSoundOn) (masterVolume * soundVolume).coerceIn(0f, 1f) else 0f

    /** True when the peripheral 3D HUD sound/voice radar should be active for the current mute state. */
    val isSoundRadarActive: Boolean
        get() = when (soundRadarMode) {
            SoundRadarMode.OFF -> false
            SoundRadarMode.AUTO_WHEN_MUTED -> !effectiveSoundOn || effectiveSoundVolume <= 0f
            SoundRadarMode.ALWAYS_ON -> true
        }

    val effectiveMusicOn: Boolean get() = !masterMuted && musicOn
    val effectiveMusicVolume: Float get() = if (effectiveMusicOn) (masterVolume * musicVolume).coerceIn(0f, 1f) else 0f

    val effectiveMediaOn: Boolean get() = !masterMuted && mediaOn
    val effectiveMediaVolume: Float get() = if (effectiveMediaOn) (masterVolume * mediaVolume).coerceIn(0f, 1f) else 0f

    val effectiveUiOn: Boolean get() = uiSoundsOn
    val effectiveUiVolume: Float get() = if (uiSoundsOn) uiSoundsVolume.coerceIn(0f, 1f) else 0f

    val effectiveSpokenReadoutOn: Boolean get() = spokenReadoutEnabled
    val effectiveSpokenReadoutVolume: Float get() = if (effectiveSpokenReadoutOn) spokenReadoutVolume.coerceIn(0f, 1f) else 0f
    val effectiveSpokenReadoutRate: Float
        get() = spokenReadoutRate.coerceIn(MIN_SPOKEN_READOUT_RATE, MAX_SPOKEN_READOUT_RATE)

    fun isSpokenReadoutChannelEnabled(channel: SpokenReadoutChannel): Boolean = when (channel) {
        SpokenReadoutChannel.LOCAL_CHAT -> spokenReadoutLocalChat
        SpokenReadoutChannel.PRIVATE_IM -> spokenReadoutPrivateIm
        SpokenReadoutChannel.GROUP_CHAT -> spokenReadoutGroupChat
        SpokenReadoutChannel.RADAR_ALERTS -> spokenReadoutRadarAlerts
        SpokenReadoutChannel.SCRIPT_DIALOGS -> spokenReadoutScriptDialogs
    }

    fun withSpokenReadoutChannelEnabled(
        channel: SpokenReadoutChannel,
        enabled: Boolean,
    ): AudioSettings = when (channel) {
        SpokenReadoutChannel.LOCAL_CHAT -> copy(spokenReadoutLocalChat = enabled)
        SpokenReadoutChannel.PRIVATE_IM -> copy(spokenReadoutPrivateIm = enabled)
        SpokenReadoutChannel.GROUP_CHAT -> copy(spokenReadoutGroupChat = enabled)
        SpokenReadoutChannel.RADAR_ALERTS -> copy(spokenReadoutRadarAlerts = enabled)
        SpokenReadoutChannel.SCRIPT_DIALOGS -> copy(spokenReadoutScriptDialogs = enabled)
    }

    fun isCategoryEnabled(category: UiSoundCategory): Boolean = when (category) {
        UiSoundCategory.CHAT -> chatSoundsOn
        UiSoundCategory.IM_AND_GROUPS -> imAndGroupSoundsOn
        UiSoundCategory.INVENTORY_AND_COMMERCE -> inventoryAndCommerceSoundsOn
        UiSoundCategory.WORLD_EVENTS -> worldEventSoundsOn
        UiSoundCategory.CAMERA_AND_UI -> cameraAndUiSoundsOn
    }

    fun effectiveCategoryVolume(category: UiSoundCategory): Float = if (effectiveUiOn && isCategoryEnabled(category)) effectiveUiVolume else 0f

    fun withCategoryEnabled(category: UiSoundCategory, enabled: Boolean): AudioSettings = when (category) {
        UiSoundCategory.CHAT -> copy(chatSoundsOn = enabled)
        UiSoundCategory.IM_AND_GROUPS -> copy(imAndGroupSoundsOn = enabled)
        UiSoundCategory.INVENTORY_AND_COMMERCE -> copy(inventoryAndCommerceSoundsOn = enabled)
        UiSoundCategory.WORLD_EVENTS -> copy(worldEventSoundsOn = enabled)
        UiSoundCategory.CAMERA_AND_UI -> copy(cameraAndUiSoundsOn = enabled)
    }

    val effectiveUiInteractionOn: Boolean get() = effectiveUiOn && uiInteractionSoundsOn
    val effectiveUiInteractionVolume: Float
        get() = if (effectiveUiInteractionOn) effectiveUiVolume else 0f

    companion object {
        const val MIN_SPOKEN_READOUT_RATE: Float = 0.5f
        const val MAX_SPOKEN_READOUT_RATE: Float = 2.0f

        fun load(p: Prefs) = AudioSettings(
            masterMuted = p.masterMuted,
            masterVolume = p.masterVolume,
            soundOn = p.soundOn,
            soundVolume = p.soundVolume,
            musicOn = p.musicOn,
            musicVolume = p.musicVolume,
            mediaOn = p.mediaOn,
            mediaVolume = p.mediaVolume,
            uiSoundsOn = p.uiSoundsOn,
            uiSoundsVolume = p.uiSoundsVolume,
            chatSoundsOn = p.uiSoundsChatOn,
            imAndGroupSoundsOn = p.uiSoundsImAndGroupsOn,
            inventoryAndCommerceSoundsOn = p.uiSoundsInventoryAndCommerceOn,
            worldEventSoundsOn = p.uiSoundsWorldEventsOn,
            cameraAndUiSoundsOn = p.uiSoundsCameraAndUiOn,
            uiInteractionSoundsOn = p.uiInteractionSoundsOn,
            uiPackAudioThemeEnabled = p.uiPackAudioThemeEnabled,
            earsAtCamera = p.earsAtCamera,
            headTrackedSpatialAudio = p.headTrackedSpatialAudio,
            soundRadarMode = p.soundRadarMode,
            spokenReadoutEnabled = p.spokenReadoutEnabled,
            spokenReadoutVolume = p.spokenReadoutVolume,
            spokenReadoutRate = p.spokenReadoutRate,
            spokenReadoutHeadsetOnly = p.spokenReadoutHeadsetOnly,
            spokenReadoutLocalChat = p.spokenReadoutLocalChat,
            spokenReadoutPrivateIm = p.spokenReadoutPrivateIm,
            spokenReadoutGroupChat = p.spokenReadoutGroupChat,
            spokenReadoutRadarAlerts = p.spokenReadoutRadarAlerts,
            spokenReadoutScriptDialogs = p.spokenReadoutScriptDialogs,
        )
    }
}
