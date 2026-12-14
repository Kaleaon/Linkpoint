package app.linkpoint.viewer.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.NavChrome

/**
 * Semantic UI interaction and layout transition audio cues dispatched via [LocalUiAudioFeedback].
 *
 * Mirrors [HapticEffect] for shared controls, layout shells, and in-world tool drawers,
 * synthesized procedurally in [app.linkpoint.viewer.audio.LocalUiSounds] without bundled assets.
 */
enum class UiInteractionSound {
    /** Standard button, action chip, or primary control tap. */
    BUTTON_TAP,

    /** Switch, checkbox, or mute control transitioned to ON / active. */
    TOGGLE_ON,

    /** Switch, checkbox, or mute control transitioned to OFF / inactive. */
    TOGGLE_OFF,

    /** Radio option, filter chip, or stateful HUD chip selected. */
    SELECTION_TICK,

    /** Discrete detent tick while scrubbing a stepped or continuous slider. */
    SLIDER_DETENT,

    /** Top-level tab or destination switch across any of the 21 layout shells. */
    TAB_SWITCH,

    /** In-world tool drawer opened or switched. */
    DRAWER_OPEN,

    /** In-world tool drawer dismissed. */
    DRAWER_CLOSE,

    /** Active layout pack changed in Appearance Studio or Quick Presets. */
    LAYOUT_SWITCH,
}

/**
 * Acoustic timbre profiles mapped across all 21 [NavChrome] layout packs, plus [NEUTRAL]
 * when "Layout-pack acoustic themes" is disabled.
 */
enum class UiAudioProfile(
    @param:StringRes val labelRes: Int,
) {
    RETRO_CONSOLE(R.string.sound_audio_profile_retro_console),
    TACTICAL_SCIFI(R.string.sound_audio_profile_tactical_scifi),
    GLASS_AND_AQUA(R.string.sound_audio_profile_glass_aqua),
    MINIMAL_EDITORIAL(R.string.sound_audio_profile_minimal_editorial),
    NEUTRAL(R.string.sound_audio_profile_neutral),
}

/**
 * Exhaustively maps all 21 [NavChrome] layout packs to one of four tonal profiles,
 * or returns [UiAudioProfile.NEUTRAL] when [packThemeEnabled] is `false`.
 */
fun resolveUiAudioProfile(
    navChrome: NavChrome,
    packThemeEnabled: Boolean = true,
): UiAudioProfile {
    if (!packThemeEnabled) return UiAudioProfile.NEUTRAL
    return when (navChrome) {
        NavChrome.PIP_BOY,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        -> UiAudioProfile.RETRO_CONSOLE

        NavChrome.LCARS_SPLIT_FRAME,
        NavChrome.STARGATE_COMMAND,
        NavChrome.ORBITAL_HUD,
        NavChrome.CYBERPUNK,
        -> UiAudioProfile.TACTICAL_SCIFI

        NavChrome.LIQUID_GLASS,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.PSP_XMB,
        NavChrome.BOTTOM_DOCK,
        NavChrome.SKEUOMORPH,
        NavChrome.M3_EXPRESSIVE,
        -> UiAudioProfile.GLASS_AND_AQUA

        NavChrome.SWISS_GRID,
        NavChrome.BOTTOM_EDITORIAL,
        NavChrome.LEFT_RAIL,
        NavChrome.TOP_PIVOT,
        NavChrome.COMPACT_DOCK,
        NavChrome.BRUTALIST,
        -> UiAudioProfile.MINIMAL_EDITORIAL
    }
}

/**
 * CompositionLocal providing the centralized, layout-pack-aware UI interaction audio dispatcher.
 * Defaults to a no-op lambda in previews and unit tests without a [app.linkpoint.viewer.ViewerHost].
 */
val LocalUiAudioFeedback = staticCompositionLocalOf<(UiInteractionSound) -> Unit> { {} }

/**
 * Returns the active UI audio feedback dispatcher from [LocalUiAudioFeedback].
 */
@Composable
fun rememberUiAudioPerformer(): (UiInteractionSound) -> Unit = LocalUiAudioFeedback.current

/**
 * Convenience helpers for dispatching semantic UI interaction cues.
 */
object LinkpointUiAudio {
    fun performToggle(
        performAudio: (UiInteractionSound) -> Unit,
        checked: Boolean,
    ) {
        performAudio(if (checked) UiInteractionSound.TOGGLE_ON else UiInteractionSound.TOGGLE_OFF)
    }
}
