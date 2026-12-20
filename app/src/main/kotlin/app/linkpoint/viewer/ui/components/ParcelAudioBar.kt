package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.ParcelAudioState
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.layout.LpLayoutModel
import app.linkpoint.viewer.layout.LpPackGeometry
import app.linkpoint.viewer.theme.LocalFocusRingShape
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.SurfaceTreatment
import app.linkpoint.viewer.ui.rememberShouldScrollCompactNavBar
import app.linkpoint.viewer.ui.resolveShellChromeElevation
import app.linkpoint.viewer.ui.resolveShellRuleWidth
import java.net.URI
import kotlin.math.roundToInt

/** Status pill state shown in [ParcelAudioBar]. */
enum class ParcelAudioBadge {
    LIVE,
    BUFFERING,
    PAUSED,
    STOPPED,
    ERROR,
}

/** Primary transport action for [ParcelAudioBar]. */
enum class ParcelAudioPrimaryAction {
    PLAY,
    PAUSE,
    RETRY,
    ALLOW_METERED,
}

/**
 * Pure, JVM-testable state-derivation helpers for [ParcelAudioBar].
 */
object ParcelAudioBarLogic {
    /** Minimum viewport height at which the persistent bar stays visible while the soft keyboard is open. */
    val IME_VISIBLE_MIN_HEIGHT: Dp = 720.dp

    /**
     * True when a parcel/custom music stream is configured, active, held, or in an error state
     * worth surfacing. Declutter slice 1 (#2444): with no stream configured the bar is a permanent
     * "No parcel music stream configured" row duplicating the shell sound controls, so it stays
     * hidden until there is something to control or recover.
     */
    fun hasConfiguredStream(audioState: ParcelAudioState): Boolean =
        !audioState.activeMusicUrl.isNullOrBlank() ||
            !audioState.musicUrl.isNullOrBlank() ||
            audioState.customMusicUrl.isNotBlank() ||
            audioState.music == StreamStatus.ERROR ||
            audioState.meteredPaused ||
            audioState.isAnyStreamActive

    /**
     * Shows the persistent parcel audio bar only when a stream is configured/active/error (see
     * [hasConfiguredStream]), and hides it when the soft keyboard is visible on constrained
     * viewport heights so chat composers and text fields remain visible.
     */
    fun shouldShowParcelAudioBar(
        imeVisible: Boolean,
        availableHeightDp: Dp,
        audioState: ParcelAudioState,
    ): Boolean = hasConfiguredStream(audioState) &&
        (!imeVisible || availableHeightDp >= IME_VISIBLE_MIN_HEIGHT)

    /**
     * Derives the displayed stream title from [ParcelAudioState.nowPlayingBanner],
     * `musicMeta.station`, or the host name of `activeMusicUrl`, falling back to [fallbackLabel]
     * when no stream URL is configured.
     */
    fun resolveStreamTitle(
        audioState: ParcelAudioState,
        fallbackLabel: String,
    ): String {
        audioState.nowPlayingBanner?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        audioState.musicMeta.station?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val activeUrl = audioState.activeMusicUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fallbackLabel
        val host = runCatching { URI(activeUrl).host?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
        return host ?: activeUrl
    }

    /** Resolves the semantic status badge for the current parcel music state. */
    fun resolveStatusBadge(
        audioState: ParcelAudioState,
        audioSettings: AudioSettings,
    ): ParcelAudioBadge {
        if (audioState.music == StreamStatus.ERROR) return ParcelAudioBadge.ERROR
        if (audioState.meteredPaused) return ParcelAudioBadge.PAUSED
        val hasUrl = !audioState.activeMusicUrl.isNullOrBlank()
        if (!audioSettings.effectiveMusicOn) {
            return if (hasUrl) ParcelAudioBadge.PAUSED else ParcelAudioBadge.STOPPED
        }
        return when (audioState.music) {
            StreamStatus.PLAYING -> ParcelAudioBadge.LIVE
            StreamStatus.PREPARING -> ParcelAudioBadge.BUFFERING
            StreamStatus.PAUSED -> ParcelAudioBadge.PAUSED
            StreamStatus.IDLE -> ParcelAudioBadge.STOPPED
            StreamStatus.ERROR -> ParcelAudioBadge.ERROR
        }
    }

    /** Maps a [ParcelAudioBadge] to a contrast-verified [StatusBadgeTone]. */
    fun resolveBadgeTone(
        badge: ParcelAudioBadge,
        meteredPaused: Boolean,
    ): StatusBadgeTone = when (badge) {
        ParcelAudioBadge.LIVE -> StatusBadgeTone.POSITIVE
        ParcelAudioBadge.BUFFERING -> StatusBadgeTone.PRIMARY
        ParcelAudioBadge.PAUSED -> if (meteredPaused) StatusBadgeTone.WARNING else StatusBadgeTone.NEUTRAL
        ParcelAudioBadge.STOPPED -> StatusBadgeTone.NEUTRAL
        ParcelAudioBadge.ERROR -> StatusBadgeTone.ERROR
    }

    /** Resolves which transport action the primary button triggers on tap. */
    fun resolvePrimaryAction(
        audioState: ParcelAudioState,
        audioSettings: AudioSettings,
    ): ParcelAudioPrimaryAction = when {
        audioState.meteredPaused -> ParcelAudioPrimaryAction.ALLOW_METERED

        audioState.music == StreamStatus.ERROR -> ParcelAudioPrimaryAction.RETRY

        audioSettings.effectiveMusicOn &&
            (audioState.music == StreamStatus.PLAYING || audioState.music == StreamStatus.PREPARING) ->
            ParcelAudioPrimaryAction.PAUSE

        else -> ParcelAudioPrimaryAction.PLAY
    }

    /** True when the primary transport button has an actionable stream or recovery state. */
    fun isPrimaryActionEnabled(audioState: ParcelAudioState): Boolean = audioState.meteredPaused ||
        audioState.music == StreamStatus.ERROR ||
        !audioState.activeMusicUrl.isNullOrBlank()

    /** Formats a 0..1 volume float as a 0..100 integer percentage. */
    fun volumePercent(musicVolume: Float): Int = (musicVolume.coerceIn(0f, 1f) * 100f).roundToInt()
}

/**
 * Persistent, pack-tokenized parcel music bar mounted in the authenticated shell chrome.
 *
 * Wired directly to [ViewerHost.parcelAudio] and [ViewerHost.audioSettings] so playback, mute,
 * volume, metered-network recovery, and stream reconnect actions stay synchronized with
 * `SoundScreen`, `ParcelAdminScreen`, and the system `MediaStyle` notification.
 */
@Composable
fun ParcelAudioBar(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    compactOverride: Boolean? = null,
) {
    val audioState by host.parcelAudio.state.collectAsState()
    val audioSettings by host.audioSettings.collectAsState()
    val compact = compactOverride ?: rememberShouldScrollCompactNavBar()

    ParcelAudioBarContent(
        audioState = audioState,
        audioSettings = audioSettings,
        compact = compact,
        onPrimaryAction = {
            when (ParcelAudioBarLogic.resolvePrimaryAction(audioState, audioSettings)) {
                ParcelAudioPrimaryAction.ALLOW_METERED -> host.parcelAudio.allowPlaybackOnMeteredNetwork()

                ParcelAudioPrimaryAction.RETRY -> host.parcelAudio.reconnectMusic()

                ParcelAudioPrimaryAction.PAUSE -> host.parcelAudio.togglePlayPause()

                ParcelAudioPrimaryAction.PLAY -> {
                    if (!audioSettings.musicOn) {
                        host.setAudio { it.copy(musicOn = true) }
                    }
                    host.parcelAudio.togglePlayPause()
                }
            }
        },
        onToggleMusicMute = {
            host.setAudio { it.copy(musicOn = !it.musicOn) }
        },
        onVolumeChange = { nextVolume ->
            host.setAudio { it.copy(musicVolume = nextVolume.coerceIn(0f, 1f)) }
        },
        modifier = modifier,
    )
}

/**
 * Stateless presentation composable for [ParcelAudioBar], accepting explicit state and callbacks
 * for deterministic Robolectric Compose UI verification across all stream states and layouts.
 */
@Composable
fun ParcelAudioBarContent(
    audioState: ParcelAudioState,
    audioSettings: AudioSettings,
    compact: Boolean,
    onPrimaryAction: () -> Unit,
    onToggleMusicMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = !compact,
    packGeometry: LpPackGeometry = LpLayoutModel.geometryFor(LocalLinkpointLayout.current.key),
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val glassEnabled = LocalGlassEffectsEnabled.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()
    val densityTokens = look.densityTokens
    val ruleWidth = resolveShellRuleWidth(layout.borderWidth)
    val barElevation = resolveShellChromeElevation(look.shadowPolicy, look.cardElevation)
    val minTouchTarget = densityTokens.minTouchTarget
    val minRowHeight = packGeometry.toolbarHeightDp.dp.coerceAtLeast(minTouchTarget)
    val horizontalPadding = (densityTokens.controlHorizontalPadding * 0.5f).coerceIn(6.dp, 12.dp)
    val verticalPadding = (densityTokens.rowVerticalPadding * 0.5f).coerceIn(3.dp, 8.dp)
    val itemSpacing = (densityTokens.listSpacing * 0.75f).coerceIn(4.dp, 10.dp)

    var expanded by rememberSaveable(compact) { mutableStateOf(initialExpanded) }

    val noStreamFallback = stringResource(R.string.parcel_audio_no_stream)
    val title = remember(audioState, noStreamFallback) {
        ParcelAudioBarLogic.resolveStreamTitle(audioState, noStreamFallback)
    }
    val badge = ParcelAudioBarLogic.resolveStatusBadge(audioState, audioSettings)
    val badgeTone = ParcelAudioBarLogic.resolveBadgeTone(badge, audioState.meteredPaused)
    val badgeLabel = stringResource(
        when (badge) {
            ParcelAudioBadge.LIVE -> R.string.parcel_audio_bar_badge_live
            ParcelAudioBadge.BUFFERING -> R.string.parcel_audio_bar_badge_buffering
            ParcelAudioBadge.PAUSED -> R.string.parcel_audio_bar_badge_paused
            ParcelAudioBadge.STOPPED -> R.string.parcel_audio_bar_badge_stopped
            ParcelAudioBadge.ERROR -> R.string.parcel_audio_bar_badge_error
        },
    )

    val primaryAction = ParcelAudioBarLogic.resolvePrimaryAction(audioState, audioSettings)
    val primaryEnabled = ParcelAudioBarLogic.isPrimaryActionEnabled(audioState)
    val primaryIcon: ImageVector = when (primaryAction) {
        ParcelAudioPrimaryAction.PAUSE -> Icons.Filled.Pause

        ParcelAudioPrimaryAction.RETRY -> Icons.Filled.Refresh

        ParcelAudioPrimaryAction.PLAY,
        ParcelAudioPrimaryAction.ALLOW_METERED,
        -> Icons.Filled.PlayArrow
    }
    val primaryContentDescription = stringResource(
        when (primaryAction) {
            ParcelAudioPrimaryAction.PLAY -> R.string.parcel_audio_bar_play_cd
            ParcelAudioPrimaryAction.PAUSE -> R.string.parcel_audio_bar_pause_cd
            ParcelAudioPrimaryAction.RETRY -> R.string.parcel_audio_bar_retry_cd
            ParcelAudioPrimaryAction.ALLOW_METERED -> R.string.parcel_audio_bar_allow_metered_cd
        },
    )

    val musicMuted = !audioSettings.musicOn
    val muteContentDescription = stringResource(R.string.parcel_audio_bar_mute_cd)
    val muteStateDescription = stringResource(
        if (musicMuted) R.string.parcel_audio_bar_muted_state else R.string.parcel_audio_bar_unmuted_state,
    )

    val expandContentDescription = stringResource(
        if (expanded) R.string.parcel_audio_bar_collapse_cd else R.string.parcel_audio_bar_expand_cd,
    )
    val expandStateDescription = stringResource(
        if (expanded) R.string.parcel_audio_bar_expanded_state else R.string.parcel_audio_bar_collapsed_state,
    )

    val alertText: String? = when {
        audioState.music == StreamStatus.ERROR ->
            audioState.musicMessage?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.parcel_audio_bar_error_fallback)

        audioState.meteredPaused ->
            stringResource(R.string.sound_metered_audio_paused_notice)

        else -> null
    }
    val isErrorAlert = audioState.music == StreamStatus.ERROR

    val volumePercent = ParcelAudioBarLogic.volumePercent(audioSettings.musicVolume)
    val volumeLabel = stringResource(R.string.parcel_audio_volume_label)
    val hapticTracker = remember { SliderHapticTracker(initialValue = audioSettings.musicVolume, valueRange = 0f..1f, steps = 0) }
    SideEffect {
        hapticTracker.sync(audioSettings.musicVolume, 0f..1f, 0)
    }

    val baseContainerColor = cs.surfaceContainerLow
    val highlightColor = if (lp.isLight) cs.surfaceContainerLowest else lp.specularHighlight
    val useShaderBackdrop = glassEnabled &&
        (look.surfaceTreatment == SurfaceTreatment.GLOSS || look.surfaceTreatment == SurfaceTreatment.FROSTED)
    val surfaceTreatmentModifier = when {
        look.surfaceTreatment == SurfaceTreatment.BEVEL -> Modifier.bevel3DFrame(
            sunken = false,
            doubleBevel = false,
        )

        look.surfaceTreatment == SurfaceTreatment.GLOSS && glassEnabled -> Modifier.frutigerAeroGloss(
            base = baseContainerColor,
            accent = cs.primary,
            highlight = highlightColor,
            cornerRadius = 0.dp,
            glassEnabled = true,
        )

        look.surfaceTreatment == SurfaceTreatment.GLOSS -> Modifier.drawBehind {
            val sheenHeight = size.height * 0.48f
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to highlightColor.copy(alpha = if (lp.isLight) 0.18f else 0.10f),
                        1.0f to Color.Transparent,
                    ),
                    startY = 0f,
                    endY = sheenHeight,
                ),
                topLeft = Offset.Zero,
                size = Size(size.width, sheenHeight),
            )
            val edgePx = ruleWidth.toPx()
            drawRect(
                color = highlightColor.copy(alpha = if (lp.isLight) 0.36f else 0.20f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        look.surfaceTreatment == SurfaceTreatment.FROSTED && glassEnabled -> Modifier.liquidGlassSurface(
            tint = baseContainerColor.copy(alpha = 0.86f),
            accent = cs.primary,
            highlight = highlightColor,
            cornerRadius = 0.dp,
            isLight = lp.isLight,
            refractionStrength = 0.65f,
            glassEnabled = true,
            borderColor = cs.outlineVariant,
        )

        look.surfaceTreatment == SurfaceTreatment.FROSTED -> Modifier.drawBehind {
            val edgePx = ruleWidth.toPx()
            drawRect(
                color = highlightColor.copy(alpha = 0.16f),
                topLeft = Offset.Zero,
                size = Size(size.width, edgePx),
            )
        }

        else -> Modifier
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(surfaceTreatmentModifier)
            .testTag("parcel_audio_bar"),
        shape = RectangleShape,
        color = if (useShaderBackdrop) Color.Transparent else baseContainerColor,
        tonalElevation = barElevation,
        shadowElevation = barElevation,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minRowHeight)
                    .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            ) {
                if (!compact) {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = if (badge == ParcelAudioBadge.LIVE) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("parcel_audio_bar_title"),
                )
                ThemedStatusBadge(
                    label = badgeLabel,
                    tone = badgeTone,
                    modifier = Modifier.testTag("parcel_audio_bar_badge"),
                )
                ParcelAudioBarActionButton(
                    icon = primaryIcon,
                    contentDescriptionText = primaryContentDescription,
                    stateDescriptionText = badgeLabel,
                    enabled = primaryEnabled,
                    emphasized = primaryAction == ParcelAudioPrimaryAction.RETRY ||
                        primaryAction == ParcelAudioPrimaryAction.ALLOW_METERED ||
                        badge == ParcelAudioBadge.LIVE,
                    isError = primaryAction == ParcelAudioPrimaryAction.RETRY,
                    borderWidth = ruleWidth,
                    minTouchTarget = minTouchTarget,
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                        onPrimaryAction()
                    },
                    modifier = Modifier.testTag("parcel_audio_bar_primary_button"),
                )
                if (!compact) {
                    ParcelAudioMuteToggleButton(
                        muted = musicMuted,
                        contentDescriptionText = muteContentDescription,
                        stateDescriptionText = muteStateDescription,
                        borderWidth = ruleWidth,
                        minTouchTarget = minTouchTarget,
                        onToggle = {
                            LinkpointHaptics.performToggle(view, musicMuted, hapticsEnabled)
                            onToggleMusicMute()
                            LinkpointUiAudio.performToggle(performUiAudio, musicMuted)
                        },
                        modifier = Modifier.testTag("parcel_audio_bar_mute_button"),
                    )
                }
                ParcelAudioBarActionButton(
                    icon = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescriptionText = expandContentDescription,
                    stateDescriptionText = expandStateDescription,
                    enabled = true,
                    emphasized = false,
                    isError = false,
                    borderWidth = ruleWidth,
                    minTouchTarget = minTouchTarget,
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                        expanded = !expanded
                    },
                    modifier = Modifier.testTag("parcel_audio_bar_expand_toggle"),
                )
            }

            if (expanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = horizontalPadding, end = horizontalPadding + 4.dp, bottom = verticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(itemSpacing),
                ) {
                    if (compact) {
                        ParcelAudioMuteToggleButton(
                            muted = musicMuted,
                            contentDescriptionText = muteContentDescription,
                            stateDescriptionText = muteStateDescription,
                            borderWidth = ruleWidth,
                            minTouchTarget = minTouchTarget,
                            onToggle = {
                                LinkpointHaptics.performToggle(view, musicMuted, hapticsEnabled)
                                onToggleMusicMute()
                                LinkpointUiAudio.performToggle(performUiAudio, musicMuted)
                            },
                            modifier = Modifier.testTag("parcel_audio_bar_mute_button"),
                        )
                    }
                    SkinSlider(
                        value = audioSettings.musicVolume.coerceIn(0f, 1f),
                        onValueChange = { next ->
                            if (hapticTracker.onUserValueChange(next, 0f..1f, 0)) {
                                performHaptic(HapticEffect.SLIDER_STEP)
                                performUiAudio(UiInteractionSound.SLIDER_DETENT)
                            }
                            onVolumeChange(next)
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = minTouchTarget)
                            .semantics {
                                contentDescription = volumeLabel
                                stateDescription = "$volumePercent%"
                            }
                            .testTag("parcel_audio_bar_volume_slider"),
                    )
                    Text(
                        text = "$volumePercent%",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (audioSettings.effectiveMusicOn) cs.onSurface else cs.onSurfaceVariant,
                        modifier = Modifier.testTag("parcel_audio_bar_volume_percent"),
                    )
                }
            }

            if (alertText != null) {
                val alertContainerColor = if (isErrorAlert) cs.errorContainer else cs.secondaryContainer
                val alertContentColor = if (isErrorAlert) cs.onErrorContainer else cs.onSecondaryContainer
                Surface(
                    color = alertContainerColor,
                    shape = look.badgeShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = horizontalPadding, end = horizontalPadding, bottom = verticalPadding)
                        .linkpointPoliteStatus(mergeDescendants = true)
                        .testTag("parcel_audio_bar_alert"),
                ) {
                    Text(
                        text = alertText,
                        style = MaterialTheme.typography.labelSmall,
                        color = alertContentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = horizontalPadding + 2.dp, vertical = verticalPadding + 2.dp),
                    )
                }
            }

            HorizontalDivider(thickness = ruleWidth, color = cs.outlineVariant)
        }
    }
}

@Composable
private fun ParcelAudioBarActionButton(
    icon: ImageVector,
    contentDescriptionText: String,
    stateDescriptionText: String,
    enabled: Boolean,
    emphasized: Boolean,
    isError: Boolean,
    borderWidth: Dp,
    minTouchTarget: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val shape = LocalLinkpointLook.current.buttonShape
    val containerColor: Color = when {
        !enabled -> cs.surfaceContainer
        isError -> cs.errorContainer
        emphasized -> cs.primaryContainer
        else -> cs.surfaceContainerHigh
    }
    val borderColor: Color = when {
        !enabled -> cs.outlineVariant
        isError -> cs.error
        emphasized -> cs.primary
        else -> cs.outlineVariant
    }
    val iconTint: Color = when {
        !enabled -> cs.onSurfaceVariant
        isError -> cs.onErrorContainer
        emphasized -> cs.onPrimaryContainer
        else -> cs.onSurface
    }

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Box(
            modifier = modifier
                .defaultMinSize(
                    minWidth = minTouchTarget,
                    minHeight = minTouchTarget,
                )
                .minimumInteractiveComponentSize()
                .alpha(if (enabled) 1f else 0.5f)
                .clip(shape)
                .background(containerColor, shape)
                .border(BorderStroke(borderWidth, borderColor), shape)
                .audioClickable(
                    enabled = enabled,
                    role = Role.Button,
                    sound = null,
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = contentDescriptionText
                    stateDescription = stateDescriptionText
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ParcelAudioMuteToggleButton(
    muted: Boolean,
    contentDescriptionText: String,
    stateDescriptionText: String,
    borderWidth: Dp,
    minTouchTarget: Dp,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val shape = LocalLinkpointLook.current.buttonShape
    val colors = AccessibleControlsDefaults.resolveMasterAudioMuteColors(
        muted = muted,
        surface = cs.surface,
        surfaceContainer = cs.surfaceContainerHigh,
        primary = cs.primary,
        primaryContainer = cs.primaryContainer,
        onPrimaryContainer = cs.onPrimaryContainer,
        onSurfaceVariant = cs.onSurfaceVariant,
        error = cs.error,
        outlineVariant = cs.outlineVariant,
        tonalFloating = false,
    )

    CompositionLocalProvider(LocalFocusRingShape provides shape) {
        Box(
            modifier = modifier
                .defaultMinSize(
                    minWidth = minTouchTarget,
                    minHeight = minTouchTarget,
                )
                .minimumInteractiveComponentSize()
                .clip(shape)
                .background(colors.containerColor, shape)
                .border(BorderStroke(borderWidth, colors.borderColor), shape)
                .audioToggleable(
                    value = muted,
                    role = Role.Switch,
                    sound = { null },
                    onValueChange = { _ -> onToggle() },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = contentDescriptionText
                    stateDescription = stateDescriptionText
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = colors.iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
