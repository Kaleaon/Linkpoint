package app.linkpoint.viewer.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.viewer.R
import app.linkpoint.viewer.audio.InventorySoundPreviewController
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

/**
 * Audio-aware [clickable] modifier that reads [LocalUiAudioFeedback] and dispatches [sound]
 * (defaulting to [UiInteractionSound.BUTTON_TAP]) before invoking [onClick] when [enabled] is
 * `true`. Pass `sound = null` to keep an interaction quiet (for example when re-selecting an
 * already active tab).
 */
@Composable
fun Modifier.audioClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    sound: UiInteractionSound? = UiInteractionSound.BUTTON_TAP,
    onClick: () -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    return this.clickable(
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = {
            if (sound != null) {
                performUiAudio(sound)
            }
            onClick()
        },
    )
}

/**
 * Audio-aware [clickable] modifier overload accepting explicit [interactionSource] and
 * [indication] (for controls with custom ripples, focus rings, or suppressed indications).
 */
@Composable
fun Modifier.audioClickable(
    interactionSource: MutableInteractionSource?,
    indication: Indication?,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    sound: UiInteractionSound? = UiInteractionSound.BUTTON_TAP,
    onClick: () -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    return this.clickable(
        interactionSource = interactionSource,
        indication = indication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = {
            if (sound != null) {
                performUiAudio(sound)
            }
            onClick()
        },
    )
}

/**
 * Audio-aware [combinedClickable] modifier that reads [LocalUiAudioFeedback] and dispatches
 * [sound] on click/double-click and [longClickSound] (defaulting to [sound]) on long-click when
 * [enabled] is `true`. Preserves `onLongClick = null` so drag-and-drop gestures are not
 * intercepted when no long-click handler is provided.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.audioCombinedClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    hapticFeedbackEnabled: Boolean = true,
    sound: UiInteractionSound? = UiInteractionSound.BUTTON_TAP,
    longClickSound: UiInteractionSound? = sound,
    onClick: () -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    return this.combinedClickable(
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onLongClickLabel = onLongClickLabel,
        onLongClick = onLongClick?.let { handler ->
            {
                if (longClickSound != null) {
                    performUiAudio(longClickSound)
                }
                handler()
            }
        },
        onDoubleClick = onDoubleClick?.let { handler ->
            {
                if (sound != null) {
                    performUiAudio(sound)
                }
                handler()
            }
        },
        hapticFeedbackEnabled = hapticFeedbackEnabled,
        onClick = {
            if (sound != null) {
                performUiAudio(sound)
            }
            onClick()
        },
    )
}

/**
 * Audio-aware [toggleable] modifier that reads [LocalUiAudioFeedback] and dispatches
 * [LinkpointUiAudio.performToggle] (`TOGGLE_ON` / `TOGGLE_OFF`) by default, or the cue returned
 * by [sound] when overridden, before invoking [onValueChange] when [enabled] is `true`.
 */
@Composable
fun Modifier.audioToggleable(
    value: Boolean,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    sound: ((Boolean) -> UiInteractionSound?)? = null,
    onValueChange: (Boolean) -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    val base = if (onClickLabel != null) {
        this.semantics {
            onClick(label = onClickLabel, action = null)
        }
    } else {
        this
    }
    return base.toggleable(
        value = value,
        enabled = enabled,
        role = role,
        onValueChange = { nextValue ->
            if (sound != null) {
                sound(nextValue)?.let(performUiAudio)
            } else {
                LinkpointUiAudio.performToggle(performUiAudio, nextValue)
            }
            onValueChange(nextValue)
        },
    )
}

/**
 * Audio-aware [selectable] modifier that reads [LocalUiAudioFeedback] and dispatches [sound]
 * (defaulting to [UiInteractionSound.SELECTION_TICK]) before invoking [onClick] when [enabled] is
 * `true`. When [suppressWhenSelected] is `true` (the default), tapping an already selected item
 * stays quiet.
 */
@Composable
fun Modifier.audioSelectable(
    selected: Boolean,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    sound: UiInteractionSound? = UiInteractionSound.SELECTION_TICK,
    suppressWhenSelected: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    val base = if (onClickLabel != null) {
        this.semantics {
            onClick(label = onClickLabel, action = null)
        }
    } else {
        this
    }
    return base.selectable(
        selected = selected,
        enabled = enabled,
        role = role,
        onClick = {
            if (sound != null && (!suppressWhenSelected || !selected)) {
                performUiAudio(sound)
            }
            onClick()
        },
    )
}

/**
 * Audio-aware [selectable] modifier overload accepting explicit [interactionSource] and
 * [indication] (for controls with custom ripples or focus rings such as shell tabs).
 */
@Composable
fun Modifier.audioSelectable(
    selected: Boolean,
    interactionSource: MutableInteractionSource?,
    indication: Indication?,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    sound: UiInteractionSound? = UiInteractionSound.SELECTION_TICK,
    suppressWhenSelected: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val performUiAudio = LocalUiAudioFeedback.current
    val base = if (onClickLabel != null) {
        this.semantics {
            onClick(label = onClickLabel, action = null)
        }
    } else {
        this
    }
    return base.selectable(
        selected = selected,
        interactionSource = interactionSource,
        indication = indication,
        enabled = enabled,
        role = role,
        onClick = {
            if (sound != null && (!suppressWhenSelected || !selected)) {
                performUiAudio(sound)
            }
            onClick()
        },
    )
}

/**
 * Indicates that an enclosing modal, sheet, or overlay host is actively emitting
 * [UiInteractionSound.DRAWER_OPEN] / [UiInteractionSound.DRAWER_CLOSE] transition audio, so
 * nested [ThemedToolPanel] close buttons suppress their default [UiInteractionSound.BUTTON_TAP].
 */
val LocalModalTransitionAudioActive = staticCompositionLocalOf { false }

/**
 * Optional one-shot close-cue trigger exposed by an enclosing modal, sheet, or overlay host so
 * nested close buttons (such as [ThemedToolPanel]'s X button inside an untitled
 * [ThemedBottomSheet]) emit [UiInteractionSound.DRAWER_CLOSE] once before invoking their close
 * callback without double-firing if the host's dismiss handler also runs.
 */
val LocalModalTransitionCloseAudio = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Per-overlay-lifecycle coordinator tracking one-shot [UiInteractionSound.DRAWER_OPEN] and
 * [UiInteractionSound.DRAWER_CLOSE] transition cues.
 *
 * - Emits [UiInteractionSound.DRAWER_OPEN] at most once per overlay lifecycle (preserving
 *   [openCueEmitted] across configuration changes when created via
 *   [rememberModalTransitionAudioController]).
 * - Emits [UiInteractionSound.DRAWER_CLOSE] at most once on user-initiated dismissal when
 *   [canDismiss] is `true`. Programmatic removal from composition never emits a close cue.
 */
class ModalTransitionAudioController(
    private val performAudio: (UiInteractionSound) -> Unit,
    initialEnabled: Boolean = true,
    initialCanDismiss: Boolean = true,
    initialOpenEmitted: Boolean = false,
) {
    var enabled: Boolean = initialEnabled
    var canDismiss: Boolean = initialCanDismiss

    var openCueEmitted: Boolean = initialOpenEmitted
        private set

    var closeCueEmitted: Boolean = false
        private set

    fun emitOpenOnce() {
        if (enabled && !openCueEmitted) {
            openCueEmitted = true
            performAudio(UiInteractionSound.DRAWER_OPEN)
        }
    }

    fun emitCloseOnce() {
        if (enabled && canDismiss && !closeCueEmitted) {
            closeCueEmitted = true
            performAudio(UiInteractionSound.DRAWER_CLOSE)
        }
    }

    /**
     * Emits [UiInteractionSound.DRAWER_CLOSE] at most once when [enabled] is `true`, even if
     * backdrop/Back dismissal is guarded by [canDismiss] (used by explicit header close actions).
     */
    fun emitCloseOnceUnconditionally() {
        if (enabled && !closeCueEmitted) {
            closeCueEmitted = true
            performAudio(UiInteractionSound.DRAWER_CLOSE)
        }
    }

    fun reset() {
        openCueEmitted = false
        closeCueEmitted = false
    }
}

/**
 * Remembers a [ModalTransitionAudioController] scoped to [lifecycleKey], preserving
 * [ModalTransitionAudioController.openCueEmitted] across configuration changes via
 * [rememberSaveable] and optionally emitting [UiInteractionSound.DRAWER_OPEN] once on entry.
 */
@Composable
fun rememberModalTransitionAudioController(
    playTransitionSound: Boolean = true,
    canDismiss: Boolean = true,
    lifecycleKey: Any? = Unit,
    autoEmitOpen: Boolean = true,
): ModalTransitionAudioController {
    val performUiAudio = rememberUiAudioPerformer()
    val currentPerformUiAudio by rememberUpdatedState(performUiAudio)
    var savedOpenEmitted by rememberSaveable(lifecycleKey) { mutableStateOf(false) }
    val controller = remember(lifecycleKey) {
        ModalTransitionAudioController(
            performAudio = { cue -> currentPerformUiAudio(cue) },
            initialEnabled = playTransitionSound,
            initialCanDismiss = canDismiss,
            initialOpenEmitted = savedOpenEmitted,
        )
    }
    controller.enabled = playTransitionSound
    controller.canDismiss = canDismiss
    if (autoEmitOpen) {
        LaunchedEffect(lifecycleKey, playTransitionSound) {
            if (playTransitionSound && !controller.openCueEmitted) {
                controller.emitOpenOnce()
                savedOpenEmitted = controller.openCueEmitted
            }
        }
    }
    return controller
}

/**
 * Exposes [LocalModalTransitionAudioActive] and [LocalModalTransitionCloseAudio] from a host's
 * [ModalTransitionAudioController] to all nested overlay content.
 */
@Composable
fun ProvideModalTransitionAudioScope(
    controller: ModalTransitionAudioController,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalModalTransitionAudioActive provides controller.enabled,
        LocalModalTransitionCloseAudio provides if (controller.enabled) controller::emitCloseOnce else null,
        content = content,
    )
}

/**
 * Binds [previewController] to the current composition and [LocalLifecycleOwner] so any active
 * local sound preview is stopped (releasing `tonePreviewFocus` in
 * [app.linkpoint.viewer.audio.AppAudioFocusCoordinator]) whenever the host pauses
 * ([Lifecycle.Event.ON_PAUSE]) or the composable leaves composition (`onDispose`).
 *
 * Attach at the screen or sheet root — never inside a `LazyColumn` item — so scrolling does not
 * interrupt playback while navigating away or pausing stops it immediately.
 */
@Composable
fun ScopedSoundPreviewEffect(
    previewController: InventorySoundPreviewController,
    enabled: Boolean = true,
) {
    if (!enabled) return
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(previewController, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                previewController.stop()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            previewController.stop()
        }
    }
}
