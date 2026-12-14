package app.linkpoint.viewer.audio

import app.linkpoint.viewer.data.Prefs

/**
 * Full Second Life-style audio mixer settings: world master gain/mute (3D in-world object sounds
 * with Ears at Camera vs Avatar, parcel music stream, and parcel media) plus an independent local
 * UI & feedback sound bus.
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
) {
    val effectiveSoundOn: Boolean get() = !masterMuted && soundOn
    val effectiveSoundVolume: Float get() = if (effectiveSoundOn) (masterVolume * soundVolume).coerceIn(0f, 1f) else 0f

    val effectiveMusicOn: Boolean get() = !masterMuted && musicOn
    val effectiveMusicVolume: Float get() = if (effectiveMusicOn) (masterVolume * musicVolume).coerceIn(0f, 1f) else 0f

    val effectiveMediaOn: Boolean get() = !masterMuted && mediaOn
    val effectiveMediaVolume: Float get() = if (effectiveMediaOn) (masterVolume * mediaVolume).coerceIn(0f, 1f) else 0f

    val effectiveUiOn: Boolean get() = uiSoundsOn
    val effectiveUiVolume: Float get() = if (uiSoundsOn) uiSoundsVolume.coerceIn(0f, 1f) else 0f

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
        )
    }
}
