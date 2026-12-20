package app.linkpoint.viewer.ui

import android.content.ClipData
import android.media.AudioDeviceInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceEvent
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.HeadTrackingStatus
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.hudChipActiveBorderColor
import app.linkpoint.viewer.ui.components.hudChipActiveCueThickness
import app.linkpoint.viewer.ui.components.hudChipBorderColor
import app.linkpoint.viewer.ui.components.hudChipColors
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.voice.VoiceAudioRoute
import app.linkpoint.viewer.voice.VoiceAudioRouteKind
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import app.linkpoint.viewer.voice.VoiceCaptionError
import app.linkpoint.viewer.voice.VoiceCaptionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun shouldUseDirectHoldToTalkPill(
    voiceState: VoiceSessionState,
    pttEnabled: Boolean,
    pttToggleMode: Boolean,
    listenOnly: Boolean,
    moderatorMuted: Boolean,
    audioFocusSuspended: Boolean = false,
): Boolean = voiceState == VoiceSessionState.CONNECTED &&
    pttEnabled &&
    !pttToggleMode &&
    !listenOnly &&
    !moderatorMuted &&
    !audioFocusSuspended

/**
 * Compact theme-adapted WebRTC voice pill for the 3D HUD cockpit.
 * Requests `RECORD_AUDIO` gracefully on first join; falls back to listen-only if denied.
 */
@Composable
fun VoiceCockpitPill(
    host: ViewerHost,
    onOpenControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val voice = host.session.voice
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val voiceFailedFallback = stringResource(R.string.social_voice_status_failed)
    val busySwitchingLabel = stringResource(R.string.voice_action_busy_switching)
    val channelActionState by host.voiceActionCoordinator.channelState.collectAsState()
    val channelBusy = channelActionState.isBusy
    val voiceState by voice.state.collectAsState()
    val participants by voice.participants.collectAsState()
    val micMuted by voice.microphoneMuted.collectAsState()
    val audioFocusSuspended by voice.audioFocusSuspended.collectAsState()
    val listenOnly by voice.listenOnly.collectAsState()
    val moderatorMuted by voice.moderatorMuted.collectAsState()
    val pttEnabled by voice.pttEnabled.collectAsState()
    val pttToggleMode by voice.pttToggleMode.collectAsState()
    val pttActive by voice.pttActive.collectAsState()
    val activeCallLabel by host.session.activeVoiceChannelLabel.collectAsState()
    val cs = MaterialTheme.colorScheme
    val isAudioFocusSuspended = voiceState == VoiceSessionState.CONNECTED && audioFocusSuspended

    fun joinVoice(listenOnlyJoin: Boolean) {
        if (!host.session.isConnected()) return
        if (listenOnlyJoin) {
            voice.setMicrophoneMuted(true)
        } else if (!pttEnabled) {
            voice.setMicrophoneMuted(false)
        }
        val _ = host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = busySwitchingLabel,
            formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
        ) {
            host.session.switchToSpatialVoiceResult()
        }
    }

    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )

    fun rejoinWithMicrophone() {
        if (!host.session.isConnected()) return
        val _ = host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = busySwitchingLabel,
            formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
        ) {
            voice.rejoinActiveWithMicrophoneResult()
        }
    }

    val activeSpeakers = participants.values.count { it.speaking }
    val channelError = (channelActionState.feedback as? AsyncActionFeedback.Error)?.message
    val label = when {
        channelBusy -> stringResource(R.string.social_voice_pill_joining)

        voiceState == VoiceSessionState.IDLE || voiceState == VoiceSessionState.CLOSED -> stringResource(R.string.social_voice_pill_idle)

        voiceState == VoiceSessionState.CONNECTING -> stringResource(R.string.social_voice_pill_joining)

        voiceState == VoiceSessionState.CLOSING -> stringResource(R.string.social_voice_pill_leaving)

        voiceState == VoiceSessionState.FAILED || channelError != null -> stringResource(R.string.social_voice_pill_error)

        else -> when {
            audioFocusSuspended -> stringResource(R.string.social_voice_pill_audio_paused)
            !activeCallLabel.isNullOrBlank() -> activeCallLabel.orEmpty()
            moderatorMuted -> stringResource(R.string.social_voice_pill_mod_muted)
            listenOnly -> stringResource(R.string.social_voice_pill_listen_only)
            pttEnabled && !pttActive -> stringResource(R.string.social_voice_pill_ptt)
            activeSpeakers > 0 -> stringResource(R.string.social_voice_pill_live_count, activeSpeakers)
            micMuted -> stringResource(R.string.social_voice_pill_muted)
            else -> stringResource(R.string.social_voice_pill_live)
        }
    }
    val icon = when (voiceState) {
        VoiceSessionState.CONNECTED -> when {
            audioFocusSuspended -> Icons.AutoMirrored.Filled.VolumeOff
            !activeCallLabel.isNullOrBlank() -> Icons.Filled.Call
            micMuted || listenOnly || moderatorMuted -> Icons.Filled.MicOff
            else -> Icons.Filled.Mic
        }

        VoiceSessionState.CONNECTING -> Icons.Filled.GraphicEq

        else -> Icons.Filled.RecordVoiceOver
    }

    val directHoldToTalk = shouldUseDirectHoldToTalkPill(
        voiceState = voiceState,
        pttEnabled = pttEnabled,
        pttToggleMode = pttToggleMode,
        listenOnly = listenOnly,
        moderatorMuted = moderatorMuted,
        audioFocusSuspended = audioFocusSuspended,
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (directHoldToTalk) {
            val pack = LocalLinkpointLayout.current
            val lp = LocalLinkpoint.current
            val resolvedLook = LocalLinkpointLook.current
            val holdIdleLabel = stringResource(R.string.social_voice_pill_ptt)
            val holdToTalkLabel = stringResource(R.string.social_voice_ptt_hold_to_talk)
            val holdTransmittingLabel = stringResource(R.string.social_voice_ptt_transmitting)
            val holdLabel = if (pttActive) holdTransmittingLabel else holdIdleLabel
            val holdContentDescription = if (pttActive) {
                holdTransmittingLabel
            } else {
                "$holdIdleLabel, $holdToTalkLabel"
            }
            val holdStateDescription = stringResource(
                if (pttActive) {
                    R.string.social_voice_ptt_state_transmitting
                } else {
                    R.string.social_voice_ptt_state_idle
                },
            )
            val (fg, baseBg) = hudChipColors(
                active = pttActive,
                accent = cs.primary,
                navChrome = pack.navChrome,
                colorScheme = cs,
                extra = lp,
            )
            val containerColor = if (pttActive) {
                baseBg
            } else {
                resolvedLook.chipInactiveContainer.copy(alpha = 0.88f)
            }
            val border = if (pttActive) {
                BorderStroke(
                    width = hudChipActiveCueThickness(pack.navChrome),
                    color = hudChipActiveBorderColor(
                        accent = cs.primary,
                        navChrome = pack.navChrome,
                        colorScheme = cs,
                        extra = lp,
                    ),
                )
            } else {
                BorderStroke(
                    width = resolvedLook.controlBorderWidth.coerceAtLeast(0.75.dp),
                    color = hudChipBorderColor(
                        active = false,
                        accent = cs.primary,
                        navChrome = pack.navChrome,
                        colorScheme = cs,
                    ),
                )
            }
            val displayLabel = if (pack.uppercaseHeaders) holdLabel.uppercase() else holdLabel
            ThemedHoldActionButton(
                active = pttActive,
                onHoldStart = { voice.setUserPttState(true) },
                onHoldEnd = { voice.setUserPttState(false) },
                onAccessibleActivate = { voice.toggleUserPttState() },
                contentDescription = holdContentDescription,
                stateDescription = holdStateDescription,
                shape = resolvedLook.chipShape,
                containerColor = containerColor,
                contentColor = fg,
                border = border,
                pointerInputKey = voice,
                modifier = Modifier.testTag("voice_cockpit_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(
                        imageVector = if (pttActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = displayLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (pttActive || pack.navChrome == NavChrome.LCARS_SPLIT_FRAME) {
                                FontWeight.Bold
                            } else {
                                FontWeight.SemiBold
                            },
                            letterSpacing = if (pack.uppercaseHeaders) 0.9.sp else 0.sp,
                        ),
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            val pausedStateDesc = stringResource(R.string.social_voice_audio_paused_state)
            val pausedResumeCd = stringResource(R.string.social_voice_resume_audio_cd)
            val pillClickNeedsNetwork = voiceState != VoiceSessionState.CONNECTED || listenOnly
            val pillEnabled = (isConnected || voiceState == VoiceSessionState.CONNECTED || voiceState == VoiceSessionState.CONNECTING) &&
                (!channelBusy || !pillClickNeedsNetwork)
            if (channelError != null) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .linkpointPoliteStatus(channelError)
                        .testTag("voice_cockpit_error_status"),
                )
            }
            ThemedHudChip(
                label = label,
                icon = icon,
                enabled = pillEnabled,
                checked = voiceState == VoiceSessionState.CONNECTED && !audioFocusSuspended,
                contentDescription = if (isAudioFocusSuspended) pausedResumeCd else null,
                stateDescription = when {
                    channelBusy -> stringResource(R.string.social_voice_state_connecting)

                    channelError != null -> channelError

                    voiceState == VoiceSessionState.CONNECTED -> when {
                        audioFocusSuspended -> pausedStateDesc
                        micMuted -> stringResource(R.string.social_voice_state_connected_muted)
                        else -> stringResource(R.string.social_voice_state_connected_live)
                    }

                    voiceState == VoiceSessionState.CONNECTING -> stringResource(R.string.social_voice_state_connecting)

                    voiceState == VoiceSessionState.FAILED -> stringResource(R.string.social_voice_state_failed)

                    else -> stringResource(R.string.social_voice_state_disconnected)
                },
                accent = when {
                    voiceState == VoiceSessionState.FAILED || channelError != null -> cs.error
                    isAudioFocusSuspended -> cs.tertiary
                    else -> cs.primary
                },
                onClick = {
                    when (voiceState) {
                        VoiceSessionState.CONNECTED -> {
                            when {
                                audioFocusSuspended -> {
                                    val _ = voice.resumeAudioFocus()
                                }

                                listenOnly -> {
                                    micPermRequester.request(
                                        onGranted = {
                                            val currentState = voice.state.value
                                            if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                                                rejoinWithMicrophone()
                                            } else {
                                                joinVoice(listenOnlyJoin = false)
                                            }
                                        },
                                        onDenied = {
                                            val currentState = voice.state.value
                                            if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                                                voice.setMicrophoneMuted(true)
                                            } else {
                                                joinVoice(listenOnlyJoin = true)
                                            }
                                        },
                                    )
                                }

                                moderatorMuted -> Unit

                                pttEnabled -> {
                                    if (pttToggleMode) {
                                        voice.toggleUserPttState()
                                    } else {
                                        onOpenControls()
                                    }
                                }

                                else -> voice.setMicrophoneMuted(!micMuted)
                            }
                        }

                        VoiceSessionState.CONNECTING -> Unit

                        else -> {
                            micPermRequester.request(
                                onGranted = {
                                    val currentState = voice.state.value
                                    if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                                        rejoinWithMicrophone()
                                    } else {
                                        joinVoice(listenOnlyJoin = false)
                                    }
                                },
                                onDenied = {
                                    val currentState = voice.state.value
                                    if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                                        voice.setMicrophoneMuted(true)
                                    } else {
                                        joinVoice(listenOnlyJoin = true)
                                    }
                                },
                            )
                        }
                    }
                },
                modifier = Modifier.testTag("voice_cockpit_pill"),
            )
        }
        if (voiceState == VoiceSessionState.CONNECTED || voiceState == VoiceSessionState.FAILED) {
            ThemedHudChip(
                label = stringResource(R.string.social_voice_pill_mixer),
                icon = Icons.Filled.Tune,
                onClick = onOpenControls,
                modifier = Modifier.testTag("voice_mixer_open"),
            )
        }
    }
}

/**
 * Accessible incoming multiagent voice call banner shown in ChatScreen and VoiceControlsSheet.
 */
@Composable
fun IncomingVoiceCallBanner(
    call: IncomingVoiceCall,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
    isRinging: Boolean = false,
    onSilence: (() -> Unit)? = null,
    busy: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val title = if (call.isGroupCall) {
        stringResource(R.string.social_voice_incoming_group_call_title)
    } else {
        stringResource(R.string.social_voice_incoming_call_title)
    }
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_incoming_call_banner"),
    ) {
        Column(
            modifier = Modifier.padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                modifier = Modifier.linkpointPoliteStatus(),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(LocalLinkpointLook.current.badgeShape)
                        .background(cs.subtleContainerTint(ContainerTone.PRIMARY)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Call,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = call.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (call.fromName.isNotBlank() && call.fromName != call.label) {
                        Text(
                            text = stringResource(R.string.social_voice_incoming_call_from, call.fromName),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (isRinging) {
                        Text(
                            text = stringResource(R.string.social_voice_incoming_ringing_status),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val densityTokens = LocalLinkpointLook.current.densityTokens
            val actionButtonPadding = PaddingValues(
                horizontal = INCOMING_CALL_ACTION_HORIZONTAL_PADDING,
                vertical = densityTokens.controlVerticalPadding,
            )
            IncomingCallActionLayout(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = densityTokens.listSpacing,
                verticalSpacing = densityTokens.listSpacing,
            ) {
                ThemedButton(
                    onClick = onAccept,
                    enabled = !busy,
                    variant = ThemedButtonVariant.PRIMARY,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primaryContainer,
                        contentColor = cs.onPrimaryContainer,
                    ),
                    contentPadding = actionButtonPadding,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_incoming_accept_button"),
                ) {
                    Icon(Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.social_voice_call_accept), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ThemedButton(
                    onClick = onDecline,
                    enabled = !busy,
                    variant = ThemedButtonVariant.OUTLINED,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                    contentPadding = actionButtonPadding,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_incoming_decline_button"),
                ) {
                    Icon(Icons.Filled.CallEnd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.social_voice_call_decline), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (isRinging && onSilence != null) {
                    ThemedButton(
                        onClick = onSilence,
                        variant = ThemedButtonVariant.TONAL,
                        contentPadding = actionButtonPadding,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("voice_incoming_silence_button"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.social_voice_call_silence),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private val INCOMING_CALL_ACTION_HORIZONTAL_PADDING = 12.dp
private val INCOMING_CALL_ACTION_FIT_SLACK = 2.dp
private val INCOMING_CALL_ACTION_CHROME_WIDTH = 48.dp // 2 * 12dp horizontal padding + 18dp icon + 6dp spacer
private val INCOMING_CALL_ACTION_MIN_LABEL_WIDTH_AT_1X = 64.dp

/**
 * Responsive action container for [IncomingVoiceCallBanner] that keeps all actions on a single
 * equal-width row when every label fits without truncation, wraps `Silence` onto a balanced
 * second row while keeping `Accept` and `Decline` side by side on compact phones, and reflows
 * buttons onto separate full-width rows at extreme font scales (such as 2.0x).
 *
 * Implemented with standard [Layout] (never `BoxWithConstraints`) so `IntrinsicSize.Min` theme
 * containers such as LCARS `PanelSpineContainer` can measure safely.
 */
@Composable
private fun IncomingCallActionLayout(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    Layout(
        content = content,
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        }

        val hGap = horizontalSpacing.roundToPx()
        val vGap = verticalSpacing.roundToPx()
        val fitSlackPx = INCOMING_CALL_ACTION_FIT_SLACK.roundToPx()
        val effectiveFontScale = fontScale.coerceAtLeast(1f)
        val minButtonWidthPx = (
            INCOMING_CALL_ACTION_CHROME_WIDTH + INCOMING_CALL_ACTION_MIN_LABEL_WIDTH_AT_1X * effectiveFontScale
            ).roundToPx()
        val hasBoundedWidth = constraints.hasBoundedWidth
        val availableWidth = constraints.maxWidth
        val requiredWidths = measurables.map { measurable ->
            maxOf(measurable.maxIntrinsicWidth(Constraints.Infinity) + fitSlackPx, minButtonWidthPx)
        }

        fun fitsEvenly(indices: List<Int>): Boolean {
            if (!hasBoundedWidth || indices.size <= 1) return true
            val totalGaps = hGap * (indices.size - 1)
            val slotWidth = (availableWidth - totalGaps) / indices.size
            if (slotWidth <= 0) return false
            return indices.all { index -> requiredWidths[index] <= slotWidth }
        }

        val rows: List<List<Int>> = when {
            !hasBoundedWidth -> listOf(measurables.indices.toList())

            measurables.size == 3 -> when {
                fitsEvenly(listOf(0, 1, 2)) -> listOf(listOf(0, 1, 2))
                fitsEvenly(listOf(0, 1)) -> listOf(listOf(0, 1), listOf(2))
                else -> listOf(listOf(0), listOf(1), listOf(2))
            }

            measurables.size == 2 -> when {
                fitsEvenly(listOf(0, 1)) -> listOf(listOf(0, 1))
                else -> listOf(listOf(0), listOf(1))
            }

            else -> buildList {
                var current = mutableListOf<Int>()
                for (i in measurables.indices) {
                    val candidate = current + i
                    if (current.isNotEmpty() && !fitsEvenly(candidate)) {
                        add(current)
                        current = mutableListOf(i)
                    } else {
                        current += i
                    }
                }
                if (current.isNotEmpty()) add(current)
            }
        }

        val measuredRows = rows.map { row ->
            val totalGaps = hGap * (row.size - 1)
            val baseSlotWidth = if (hasBoundedWidth) {
                (availableWidth - totalGaps).coerceAtLeast(0) / row.size
            } else {
                0
            }
            val remainder = if (hasBoundedWidth) {
                (availableWidth - totalGaps).coerceAtLeast(0) % row.size
            } else {
                0
            }
            row.mapIndexed { position, childIndex ->
                val childConstraints = if (hasBoundedWidth) {
                    val width = baseSlotWidth + if (position < remainder) 1 else 0
                    Constraints(
                        minWidth = width,
                        maxWidth = width,
                        minHeight = 0,
                        maxHeight = Constraints.Infinity,
                    )
                } else {
                    constraints.copy(minWidth = 0, minHeight = 0)
                }
                measurables[childIndex].measure(childConstraints)
            }
        }

        val rowHeights = measuredRows.map { row -> row.maxOfOrNull { it.height } ?: 0 }
        val totalHeight = (rowHeights.sum() + vGap * (measuredRows.size - 1))
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        val totalWidth = if (hasBoundedWidth) {
            availableWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        } else {
            val widestRow = measuredRows.maxOfOrNull { row ->
                row.sumOf { it.width } + hGap * (row.size - 1)
            } ?: 0
            widestRow.coerceIn(constraints.minWidth, constraints.maxWidth)
        }

        layout(totalWidth, totalHeight) {
            var y = 0
            measuredRows.forEachIndexed { rowIndex, row ->
                val rowHeight = rowHeights[rowIndex]
                var x = 0
                row.forEach { placeable ->
                    val yOffset = (rowHeight - placeable.height) / 2
                    placeable.placeRelative(x = x, y = y + yOffset)
                    x += placeable.width + hGap
                }
                y += rowHeight + vGap
            }
        }
    }
}

/**
 * Accessible banner shown in [VoiceControlsSheet] when platform audio focus is suspended
 * (for example after another app takes audio focus), offering one-tap audio recovery
 * without altering microphone mute, listen-only, or moderator-mute state.
 */
@Composable
internal fun VoiceAudioFocusSuspendedBanner(
    onResumeAudio: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val resumeCd = stringResource(R.string.social_voice_resume_audio_cd)
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.6f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_audio_focus_suspended_banner"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.linkpointPoliteStatus(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = null,
                    tint = cs.tertiary,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.social_voice_audio_paused_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.social_voice_audio_paused_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            ThemedButton(
                onClick = onResumeAudio,
                variant = ThemedButtonVariant.PRIMARY,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.tertiaryContainer,
                    contentColor = cs.onTertiaryContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = resumeCd }
                    .testTag("voice_resume_audio_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.social_voice_action_resume_audio),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun VoiceChannelSwitcherSection(
    state: VoiceSessionState,
    isConnected: Boolean,
    isSpatialChannel: Boolean,
    activeCallLabel: String?,
    activeMultiagentCall: app.linkpoint.core.voice.ActiveVoiceCall?,
    busy: Boolean,
    onSwitchToSpatial: () -> Unit,
    onSwitchToActiveCall: () -> Unit,
    onLeaveVoice: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING || activeMultiagentCall != null) {
        ThemedFlowActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            ThemedHudChip(
                label = stringResource(R.string.social_voice_channel_nearby_spatial),
                icon = Icons.Filled.RecordVoiceOver,
                selected = state == VoiceSessionState.CONNECTED && isSpatialChannel,
                enabled = isConnected && !busy,
                role = Role.Tab,
                onClick = onSwitchToSpatial,
                modifier = Modifier.testTag("voice_channel_spatial_chip"),
            )
            if (activeMultiagentCall != null) {
                ThemedHudChip(
                    label = activeCallLabel?.takeIf { !isSpatialChannel } ?: activeMultiagentCall.label,
                    icon = Icons.Filled.Call,
                    selected = state == VoiceSessionState.CONNECTED && !isSpatialChannel,
                    enabled = isConnected && !busy,
                    role = Role.Tab,
                    onClick = onSwitchToActiveCall,
                    modifier = Modifier.testTag("voice_channel_call_chip"),
                )
            }
            if (state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING) {
                ThemedHudChip(
                    label = stringResource(R.string.social_voice_action_leave),
                    icon = Icons.Filled.CallEnd,
                    accent = cs.error,
                    enabled = !busy,
                    onClick = onLeaveVoice,
                    modifier = Modifier.testTag("voice_leave_button"),
                )
            }
        }
    } else {
        ThemedHudChip(
            label = stringResource(R.string.social_voice_action_join_spatial),
            icon = Icons.Filled.RecordVoiceOver,
            active = true,
            enabled = isConnected && !busy,
            onClick = onSwitchToSpatial,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("voice_join_button"),
        )
    }
}

@Composable
internal fun VoiceSpatialModerationSection(
    busy: Boolean,
    feedback: AsyncActionFeedback,
    onMuteAll: () -> Unit,
    onUnmuteAll: () -> Unit,
    onDismissFeedback: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    ThemedSectionTitle(stringResource(R.string.social_voice_moderation_title))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_spatial_moderation_bar"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedHudChip(
            label = stringResource(R.string.social_voice_moderation_mute_all),
            icon = Icons.Filled.MicOff,
            accent = cs.error,
            enabled = !busy,
            onClick = onMuteAll,
            modifier = Modifier
                .weight(1f)
                .testTag("voice_moderate_mute_all"),
        )
        ThemedHudChip(
            label = stringResource(R.string.social_voice_moderation_unmute_all),
            icon = Icons.Filled.Mic,
            enabled = !busy,
            onClick = onUnmuteAll,
            modifier = Modifier
                .weight(1f)
                .testTag("voice_moderate_unmute_all"),
        )
    }
    LinkpointInlineStatusBanner(
        feedback = feedback,
        onDismiss = onDismissFeedback,
        testTag = "voice_moderation_feedback_banner",
    )
}

@Composable
private fun VoiceIncomingCallSection(
    host: ViewerHost,
    scope: CoroutineScope,
    incomingCall: IncomingVoiceCall?,
    isRinging: Boolean,
    callActionState: VoiceActionGroupState,
    runWithMicPermission: (onReady: () -> Unit) -> Unit,
) {
    val ctx = LocalContext.current
    val busyCallingLabel = stringResource(R.string.voice_action_busy_calling)
    val acceptCallFailedMsg = stringResource(R.string.voice_call_accept_failed)
    val declineCallFailedMsg = stringResource(R.string.voice_call_decline_failed)
    if (incomingCall != null) {
        IncomingVoiceCallBanner(
            call = incomingCall,
            onAccept = {
                host.silenceIncomingCallRingtone()
                runWithMicPermission {
                    val _ = host.voiceActionCoordinator.tryLaunch(
                        scope = scope,
                        group = VoiceActionGroup.CALL_SIGNALING,
                        runningLabel = busyCallingLabel,
                        scopeKey = "incoming",
                        formatFailure = { formatVoiceFailure(ctx, it, acceptCallFailedMsg, isCallAction = true) },
                    ) {
                        host.session.acceptVoiceCallResult(incomingCall)
                    }
                }
            },
            onDecline = {
                host.silenceIncomingCallRingtone()
                val _ = host.voiceActionCoordinator.tryLaunch(
                    scope = scope,
                    group = VoiceActionGroup.CALL_SIGNALING,
                    runningLabel = busyCallingLabel,
                    scopeKey = "incoming",
                    formatFailure = { formatVoiceFailure(ctx, it, declineCallFailedMsg, isCallAction = true) },
                ) {
                    host.session.declineVoiceCallResult(incomingCall)
                }
            },
            isRinging = isRinging,
            onSilence = { host.silenceIncomingCallRingtone() },
            busy = callActionState.isBusy,
        )
    }
    LinkpointInlineStatusBanner(
        feedback = callActionState.feedbackForScope("incoming"),
        onDismiss = { host.voiceActionCoordinator.dismiss(VoiceActionGroup.CALL_SIGNALING, "incoming") },
        testTag = "voice_incoming_call_feedback_banner",
    )
}

/**
 * Full WebRTC Voice Controls & Participant Mixer sheet styled with [ThemedToolPanel].
 * Can be shown as an overlay in `WorldScreen` or embedded inside `SoundScreen`.
 */
@Composable
fun VoiceControlsSheet(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    embeddedInSheet: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val voice = host.session.voice
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val voiceFailedFallback = stringResource(R.string.social_voice_status_failed)
    val busySwitchingLabel = stringResource(R.string.voice_action_busy_switching)
    val busyModeratingLabel = stringResource(R.string.voice_action_busy_moderating)
    val speakerModFailedMsg = stringResource(R.string.voice_moderation_speaker_failed)
    val muteAllFailedMsg = speakerModFailedMsg
    val unmuteAllFailedMsg = speakerModFailedMsg
    val callActionState by host.voiceActionCoordinator.callState.collectAsState()
    val channelActionState by host.voiceActionCoordinator.channelState.collectAsState()
    val moderationActionState by host.voiceActionCoordinator.moderationState.collectAsState()
    val state by voice.state.collectAsState()
    val availability by voice.availability.collectAsState()
    val failure by voice.failure.collectAsState()
    val participants by voice.participants.collectAsState()
    val peerVolumes by voice.peerVolumes.collectAsState()
    val isSpatialChannel by voice.isSpatialChannel.collectAsState()
    val processing by host.session.voiceProcessingSettings.collectAsState()
    val micMuted by voice.microphoneMuted.collectAsState()
    val audioFocusSuspended by voice.audioFocusSuspended.collectAsState()
    val listenOnly by voice.listenOnly.collectAsState()
    val moderatorMuted by voice.moderatorMuted.collectAsState()
    val pttEnabled by voice.pttEnabled.collectAsState()
    val pttToggleMode by voice.pttToggleMode.collectAsState()
    val pttActive by voice.pttActive.collectAsState()
    val activeCallLabel by host.session.activeVoiceChannelLabel.collectAsState()
    val activeMultiagentCall by host.session.activeMultiagentCall.collectAsState()
    val incomingCall by host.session.incomingVoiceCall.collectAsState()
    val isIncomingCallRinging by host.isIncomingCallRinging.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val region by host.session.region.collectAsState()
    val groups by host.session.groups.collectAsState()
    val captionState by host.voiceLiveCaptions.state.collectAsState()
    val audioRouting by host.voiceAudioRoutingState.collectAsState()
    val headTrackingStatus by host.headTrackingStatus.collectAsState()
    val audioSettings by host.audioSettings.collectAsState()
    val clipboard = LocalClipboard.current
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(host) {
        host.refreshVoiceAudioRoutes()
    }

    var captionFeedback by remember { mutableStateOf<String?>(null) }
    val copiedNotice = stringResource(R.string.social_voice_captions_copied)
    val savedNotice = stringResource(R.string.social_voice_captions_saved)
    val saveFailedNotice = stringResource(R.string.social_voice_captions_save_failed)
    val saveTranscriptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            val content = captionState.formatTranscript()
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    SafDocumentWriter.writeText(
                        context = ctx,
                        uri = uri,
                        content = content,
                    ).isSuccess
                }
                captionFeedback = if (saved) savedNotice else saveFailedNotice
            }
        }
    }

    var moderatorSelfMutedNotice by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(voice) {
        voice.events.collect { event ->
            if (event is VoiceEvent.SelfModeratorMuted) {
                moderatorSelfMutedNotice = event.muted
            }
        }
    }

    val canModerateSpatial = remember(availability, isSpatialChannel, state, parcel, region, groups) {
        isSpatialChannel && host.session.isSpatialVoiceModerator()
    }

    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )

    fun runWithMicPermission(action: () -> Unit) {
        if (micPermRequester.hasPermission()) {
            action()
        } else {
            micPermRequester.request(
                onGranted = {
                    if (!pttEnabled) {
                        voice.setMicrophoneMuted(false)
                    }
                    action()
                },
                onDenied = {
                    voice.setMicrophoneMuted(true)
                    action()
                },
            )
        }
    }

    val audioPausedSuffix = stringResource(R.string.social_voice_status_suffix_audio_paused)
    val listenOnlySuffix = stringResource(R.string.social_voice_status_suffix_listen_only)
    val modMutedSuffix = stringResource(R.string.social_voice_status_suffix_mod_muted)
    val statusSubtitle = when (state) {
        VoiceSessionState.CONNECTED -> buildString {
            append(
                when {
                    !isSpatialChannel && activeMultiagentCall?.isGroupCall == true ->
                        pluralStringResource(R.plurals.social_voice_status_group_connected, participants.size, participants.size)

                    !isSpatialChannel ->
                        pluralStringResource(R.plurals.social_voice_status_call_connected, participants.size, participants.size)

                    else ->
                        pluralStringResource(R.plurals.social_voice_status_spatial_connected, participants.size, participants.size)
                },
            )
            if (audioFocusSuspended) append(audioPausedSuffix)
            if (listenOnly) append(listenOnlySuffix)
            if (moderatorMuted) append(modMutedSuffix)
        }

        VoiceSessionState.CONNECTING -> stringResource(R.string.social_voice_status_connecting)

        VoiceSessionState.FAILED -> failure ?: stringResource(R.string.social_voice_status_failed)

        else -> when (val av = availability) {
            is VoiceAvailability.WebRtc -> stringResource(R.string.social_voice_status_ready_webrtc)
            is VoiceAvailability.Unavailable -> stringResource(R.string.social_voice_status_unavailable, av.reason)
            VoiceAvailability.Unknown -> stringResource(R.string.social_voice_status_ready_spatial)
        }
    }

    ThemedToolPanel(
        title = stringResource(R.string.social_voice_title),
        subtitle = statusSubtitle,
        accentColor = if (state == VoiceSessionState.CONNECTED) cs.primary else cs.secondary,
        onClose = onClose,
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("voice_controls_sheet"),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "voice_reconnecting_banner")
        }

        VoiceIncomingCallSection(
            host = host,
            scope = scope,
            incomingCall = incomingCall,
            isRinging = isIncomingCallRinging,
            callActionState = callActionState,
            runWithMicPermission = ::runWithMicPermission,
        )

        // Channel Switcher Row (Nearby Spatial / Active Multiagent Call / Leave)
        VoiceChannelSwitcherSection(
            state = state,
            isConnected = isConnected,
            isSpatialChannel = isSpatialChannel,
            activeCallLabel = activeCallLabel,
            activeMultiagentCall = activeMultiagentCall,
            busy = channelActionState.isBusy,
            onSwitchToSpatial = {
                if (!host.session.isConnected()) return@VoiceChannelSwitcherSection
                runWithMicPermission {
                    val _ = host.voiceActionCoordinator.tryLaunch(
                        scope = scope,
                        group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                        runningLabel = busySwitchingLabel,
                        formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
                    ) {
                        host.session.switchToSpatialVoiceResult()
                    }
                }
            },
            onSwitchToActiveCall = {
                if (!host.session.isConnected()) return@VoiceChannelSwitcherSection
                runWithMicPermission {
                    val _ = host.voiceActionCoordinator.tryLaunch(
                        scope = scope,
                        group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                        runningLabel = busySwitchingLabel,
                        formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback, isCallAction = true) },
                    ) {
                        host.session.switchToActiveCallResult()
                    }
                }
            },
            onLeaveVoice = {
                val _ = host.voiceActionCoordinator.tryLaunch(
                    scope = scope,
                    group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                    runningLabel = busySwitchingLabel,
                    formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
                ) {
                    host.session.leaveVoiceResult()
                }
            },
        )
        LinkpointInlineStatusBanner(
            feedback = channelActionState.feedback,
            onDismiss = { host.voiceActionCoordinator.dismiss(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN) },
            testTag = "voice_channel_feedback_banner",
        )

        // Suspended Audio Focus Banner & One-Tap Resume Control
        if (state == VoiceSessionState.CONNECTED && audioFocusSuspended) {
            VoiceAudioFocusSuspendedBanner(
                onResumeAudio = {
                    val _ = voice.resumeAudioFocus()
                },
            )
        }

        // Primary Talk / PTT Bar (when connected or connecting)
        if (state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING) {
            if (pttEnabled && !pttToggleMode) {
                val holdLabel = if (pttActive) {
                    stringResource(R.string.social_voice_ptt_transmitting)
                } else {
                    stringResource(R.string.social_voice_ptt_hold_to_talk)
                }
                val holdStateDesc = stringResource(
                    if (pttActive) {
                        R.string.social_voice_ptt_state_transmitting
                    } else {
                        R.string.social_voice_ptt_state_idle
                    },
                )
                ThemedHoldActionButton(
                    active = pttActive,
                    onHoldStart = { voice.setUserPttState(true) },
                    onHoldEnd = { voice.setUserPttState(false) },
                    onAccessibleActivate = { voice.toggleUserPttState() },
                    contentDescription = holdLabel,
                    stateDescription = holdStateDesc,
                    shape = LocalLinkpointLook.current.chipShape,
                    containerColor = if (pttActive) cs.primary else cs.primaryContainer,
                    contentColor = if (pttActive) cs.onPrimary else cs.onPrimaryContainer,
                    border = if (pttActive) BorderStroke(2.dp, cs.onPrimary.copy(alpha = 0.35f)) else null,
                    pointerInputKey = voice,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_ptt_hold_button"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (pttActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = holdLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            } else if (pttEnabled) {
                val toggleLabel = if (pttActive) {
                    stringResource(R.string.social_voice_ptt_tap_to_mute)
                } else {
                    stringResource(R.string.social_voice_ptt_tap_to_talk)
                }
                ThemedButton(
                    onClick = { voice.toggleUserPttState() },
                    variant = ThemedButtonVariant.PRIMARY,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (pttActive) cs.primary else cs.primaryContainer,
                        contentColor = if (pttActive) cs.onPrimary else cs.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_ptt_toggle_button"),
                ) {
                    Icon(
                        imageVector = if (pttActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(toggleLabel)
                }
            } else {
                ThemedButton(
                    onClick = {
                        when {
                            listenOnly -> {
                                micPermRequester.request(
                                    onGranted = {
                                        val _ = host.voiceActionCoordinator.tryLaunch(
                                            scope = scope,
                                            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
                                            runningLabel = busySwitchingLabel,
                                            formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
                                        ) {
                                            voice.rejoinActiveWithMicrophoneResult()
                                        }
                                    },
                                    onDenied = {
                                        voice.setMicrophoneMuted(true)
                                    },
                                )
                            }

                            moderatorMuted -> Unit

                            else -> voice.setMicrophoneMuted(!micMuted)
                        }
                    },
                    enabled = !listenOnly || !channelActionState.isBusy,
                    variant = ThemedButtonVariant.PRIMARY,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (micMuted || listenOnly || moderatorMuted) cs.surfaceContainerHighest else cs.primaryContainer,
                        contentColor = if (micMuted || listenOnly || moderatorMuted) cs.onSurface else cs.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_toggle_mic_button"),
                ) {
                    Icon(
                        imageVector = if (micMuted || listenOnly || moderatorMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            listenOnly -> stringResource(R.string.social_voice_action_enable_mic)
                            moderatorMuted -> stringResource(R.string.social_voice_pill_mod_muted)
                            micMuted -> stringResource(R.string.social_voice_action_unmute_mic)
                            else -> stringResource(R.string.social_voice_action_mute_mic)
                        },
                    )
                }
            }
        }

        // Audio Output Route Picker & Shared Head-Tracking Status Card
        VoiceAudioOutputAndHeadTrackingSection(
            routingState = audioRouting,
            headTrackingStatus = headTrackingStatus,
            headTrackedSpatialAudioEnabled = audioSettings.headTrackedSpatialAudio,
            onSelectRoute = { deviceType ->
                val _ = host.selectVoiceAudioRoute(deviceType)
            },
            onRecenterHeadTracking = { host.recenterHeadTracking() },
        )

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

        // Push-to-Talk switch & Hold/Toggle mode selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.social_voice_ptt_label),
                checked = pttEnabled,
                onCheckedChange = { host.setVoicePttEnabled(it) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("voice_ptt_switch"),
            )
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedChip(
                    selected = !pttToggleMode,
                    onClick = { host.setVoicePttToggleMode(false) },
                    label = { Text(stringResource(R.string.social_voice_ptt_mode_hold)) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_ptt_mode_hold_chip"),
                )
                ThemedChip(
                    selected = pttToggleMode,
                    onClick = { host.setVoicePttToggleMode(true) },
                    label = { Text(stringResource(R.string.social_voice_ptt_mode_toggle)) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_ptt_mode_toggle_chip"),
                )
            }
        }

        // Opt-in on-device live captions (API 33+ with on-device SpeechRecognizer; hidden when unsupported)
        VoiceLiveCaptionsMixerSection(
            state = captionState,
            feedbackMessage = captionFeedback,
            onToggleEnabled = {
                captionFeedback = null
                host.setVoiceLiveCaptionsEnabled(it)
            },
            onCopyTranscript = {
                val transcript = captionState.formatTranscript()
                scope.launch {
                    val _ = runCatching {
                        clipboard.setClipEntry(
                            ClipEntry(ClipData.newPlainText("voice_transcript", transcript)),
                        )
                    }
                    captionFeedback = copiedNotice
                }
            },
            onSaveTranscript = { val _ = saveTranscriptLauncher.safeLaunch("linkpoint-voice-transcript.txt") { captionFeedback = ctx.getString(R.string.picker_file_unavailable) } },
            onClearTranscript = {
                captionFeedback = null
                host.voiceLiveCaptions.clearTranscript()
            },
        )

        val selfModNotice = moderatorSelfMutedNotice
        if (selfModNotice != null) {
            Text(
                text = if (selfModNotice) {
                    stringResource(R.string.social_voice_moderator_muted_self)
                } else {
                    stringResource(R.string.social_voice_moderator_unmuted_self)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (selfModNotice) cs.error else cs.primary,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("voice_moderator_self_notice"),
            )
        }

        if (state == VoiceSessionState.CONNECTING || state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CLOSING) {
            Text(
                text = statusSubtitle,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }

        if (!failure.isNullOrBlank()) {
            Text(
                text = failure.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("voice_failure_message"),
            )
        }

        // Spatial-only Moderation controls (strictly hidden during multiagent calls and for non-moderators)
        if (canModerateSpatial && isSpatialChannel) {
            VoiceSpatialModerationSection(
                busy = moderationActionState.isBusy,
                feedback = moderationActionState.feedback,
                onMuteAll = {
                    val _ = host.voiceActionCoordinator.tryLaunch(
                        scope = scope,
                        group = VoiceActionGroup.MODERATION,
                        runningLabel = busyModeratingLabel,
                        formatFailure = { formatVoiceFailure(ctx, it, muteAllFailedMsg) },
                    ) {
                        voice.moderateMuteAllResult()
                    }
                },
                onUnmuteAll = {
                    val _ = host.voiceActionCoordinator.tryLaunch(
                        scope = scope,
                        group = VoiceActionGroup.MODERATION,
                        runningLabel = busyModeratingLabel,
                        formatFailure = { formatVoiceFailure(ctx, it, unmuteAllFailedMsg) },
                    ) {
                        voice.moderateUnmuteAllResult()
                    }
                },
                onDismissFeedback = {
                    host.voiceActionCoordinator.dismiss(VoiceActionGroup.MODERATION)
                },
            )
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        ThemedSectionTitle(stringResource(R.string.social_voice_active_speakers_header, participants.size))

        if (participants.isEmpty()) {
            Text(
                text = if (state == VoiceSessionState.CONNECTED) {
                    stringResource(R.string.social_voice_no_speakers_connected)
                } else {
                    stringResource(R.string.social_voice_no_speakers_idle)
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                participants.values.sortedByDescending { it.speaking }.forEach { p ->
                    key(p.agentId) {
                        val savedVolume = remember(p.agentId, p.gain, peerVolumes) {
                            voice.peerVolumeFor(p)
                        }
                        val showModeratorAction = canModerateSpatial && isSpatialChannel && p.agentId != host.session.selfId
                        ParticipantMixerRow(
                            participant = p,
                            displayName = host.session.knownName(p.agentId) ?: p.agentId.toString().take(8),
                            volume = savedVolume,
                            onVolumeChange = { vol -> voice.setPeerVolume(p.agentId, vol) },
                            onToggleMute = { muted -> voice.setPeerMuted(p.agentId, muted) },
                            canModerate = showModeratorAction,
                            moderationBusy = moderationActionState.isBusy,
                            onModeratorToggleMute = if (showModeratorAction) {
                                { shouldMute ->
                                    val _ = host.voiceActionCoordinator.tryLaunch(
                                        scope = scope,
                                        group = VoiceActionGroup.MODERATION,
                                        runningLabel = busyModeratingLabel,
                                        formatFailure = { formatVoiceFailure(ctx, it, speakerModFailedMsg) },
                                    ) {
                                        if (shouldMute) {
                                            voice.moderateMuteResult(p.agentId)
                                        } else {
                                            voice.moderateUnmuteResult(p.agentId)
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        ThemedSectionTitle(stringResource(R.string.social_voice_audio_processing_title))

        ThemedSwitchRow(
            title = stringResource(R.string.social_voice_aec_title),
            checked = processing.echoCancellation,
            onCheckedChange = { host.updateVoiceProcessingSettings(processing.copy(echoCancellation = it)) },
            modifier = Modifier.testTag("voice_aec_toggle"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.social_voice_agc_title),
            checked = processing.automaticGainControl,
            onCheckedChange = { host.updateVoiceProcessingSettings(processing.copy(automaticGainControl = it)) },
            modifier = Modifier.testTag("voice_agc_toggle"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.social_voice_noise_suppression), style = MaterialTheme.typography.labelMedium)
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) {
                for ((lvl, lblRes) in listOf(
                    VoiceProcessingSettings.NS_NONE to R.string.social_voice_ns_off,
                    VoiceProcessingSettings.NS_LOW to R.string.social_voice_ns_low,
                    VoiceProcessingSettings.NS_MODERATE to R.string.social_voice_ns_med,
                    VoiceProcessingSettings.NS_HIGH to R.string.social_voice_ns_high,
                    VoiceProcessingSettings.NS_VERY_HIGH to R.string.social_voice_ns_max,
                )) {
                    ThemedChip(
                        selected = processing.noiseSuppressionLevel == lvl,
                        onClick = { host.updateVoiceProcessingSettings(processing.copy(noiseSuppressionLevel = lvl)) },
                        label = { Text(stringResource(lblRes)) },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ParticipantMixerRow(
    participant: VoiceParticipant,
    displayName: String,
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    canModerate: Boolean = false,
    moderationBusy: Boolean = false,
    onModeratorToggleMute: ((Boolean) -> Unit)? = null,
) {
    var muted by remember(participant.agentId, participant.muted) { mutableStateOf(participant.muted) }
    val cs = MaterialTheme.colorScheme
    val initials = remember(displayName) {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "?"
        }
    }
    val levelDesc = stringResource(R.string.social_voice_speaker_audio_level_cd, displayName)
    val muteDesc = if (muted) {
        stringResource(R.string.social_voice_speaker_unmute_cd, displayName)
    } else {
        stringResource(R.string.social_voice_speaker_mute_cd, displayName)
    }
    val volumeLabel = stringResource(R.string.social_voice_speaker_volume_label, displayName)

    val participantState = when {
        muted -> stringResource(R.string.social_voice_badge_muted)
        participant.speaking -> stringResource(R.string.social_voice_badge_speaking)
        else -> stringResource(R.string.social_voice_badge_silent)
    }

    Surface(
        color = cs.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(
            width = 1.dp,
            color = if (participant.speaking) cs.primary.copy(alpha = 0.5f) else cs.outlineVariant.copy(alpha = 0.4f),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val initialsBadgeShape = LocalLinkpointLook.current.badgeShape
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(initialsBadgeShape)
                        .background(
                            if (participant.speaking) {
                                cs.subtleContainerTint(ContainerTone.PRIMARY)
                            } else {
                                cs.surfaceContainerHigh
                            },
                        )
                        .border(
                            width = if (participant.speaking) 2.dp else 1.dp,
                            color = if (participant.speaking) cs.primary else cs.outlineVariant,
                            shape = initialsBadgeShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (participant.speaking) cs.primary else cs.onSurfaceVariant,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(
                            mergeDescendants = true,
                            properties = AccessibleControlsDefaults.buildStatusSemantics(
                                label = displayName,
                                state = participantState,
                            ),
                        ),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (participant.speaking) FontWeight.Medium else FontWeight.Normal,
                            color = when {
                                participant.speaking -> cs.primary
                                muted -> cs.onSurfaceVariant
                                else -> cs.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (participant.speaking) {
                            val speakingLabel = stringResource(R.string.social_voice_badge_speaking)
                            ThemedStatusBadge(
                                label = speakingLabel,
                                icon = Icons.Filled.GraphicEq,
                                tone = StatusBadgeTone.PRIMARY,
                                stateDescriptionText = speakingLabel,
                            )
                        } else if (muted) {
                            val mutedLabel = stringResource(R.string.social_voice_badge_muted)
                            ThemedStatusBadge(
                                label = mutedLabel,
                                icon = Icons.AutoMirrored.Filled.VolumeOff,
                                tone = StatusBadgeTone.ERROR,
                                stateDescriptionText = mutedLabel,
                            )
                        }
                    }
                    ThemedLinearTrack(
                        progress = participant.level.coerceIn(0f, 1f),
                        fillColor = if (participant.speaking) cs.primary else cs.outlineVariant,
                        height = 6.dp,
                        contentDescription = levelDesc,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                ThemedEntityIconButton(
                    icon = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    actionLabel = muteDesc,
                    entityName = displayName,
                    onClick = {
                        muted = !muted
                        onToggleMute(muted)
                    },
                    tint = if (muted) cs.error else cs.onSurface,
                )
                if (canModerate && onModeratorToggleMute != null) {
                    val modCd = if (participant.muted) {
                        stringResource(R.string.social_voice_moderation_unmute_speaker_cd, displayName)
                    } else {
                        stringResource(R.string.social_voice_moderation_mute_speaker_cd, displayName)
                    }
                    ThemedEntityIconButton(
                        icon = Icons.Filled.Gavel,
                        actionLabel = modCd,
                        entityName = displayName,
                        onClick = { onModeratorToggleMute(!participant.muted) },
                        enabled = !moderationBusy,
                        modifier = Modifier.testTag("voice_moderate_speaker_${participant.agentId}"),
                        tint = if (participant.muted) cs.error else cs.onSurfaceVariant,
                        iconSize = 18.dp,
                    )
                }
            }
            ThemedLabeledSlider(
                label = volumeLabel,
                value = volume.coerceIn(0f, 1f),
                onValueChange = onVolumeChange,
                valueRange = 0f..1f,
                unit = SliderValueUnit.PERCENT,
                showHeader = false,
            )
        }
    }
}

internal enum class ChatVoiceMode {
    MUTED,
    SPEAKING,
    PTT_READY,
}

internal fun resolveChatVoiceMode(
    pttEnabled: Boolean,
    micMuted: Boolean,
    listenOnly: Boolean,
    moderatorMuted: Boolean,
): ChatVoiceMode = when {
    listenOnly || moderatorMuted -> ChatVoiceMode.MUTED
    pttEnabled -> ChatVoiceMode.PTT_READY
    !micMuted -> ChatVoiceMode.SPEAKING
    else -> ChatVoiceMode.MUTED
}

internal fun nextChatVoiceMode(current: ChatVoiceMode): ChatVoiceMode = when (current) {
    ChatVoiceMode.MUTED -> ChatVoiceMode.SPEAKING
    ChatVoiceMode.SPEAKING -> ChatVoiceMode.PTT_READY
    ChatVoiceMode.PTT_READY -> ChatVoiceMode.MUTED
}

internal fun shouldUseChatBarHoldToTalk(
    pttEnabled: Boolean,
    pttToggleMode: Boolean,
    listenOnly: Boolean,
    moderatorMuted: Boolean,
): Boolean = pttEnabled && !pttToggleMode && !listenOnly && !moderatorMuted

internal fun resolveChatVoiceChannelLabel(
    voiceState: VoiceSessionState,
    activeCallLabel: String?,
    activeSubView: String,
    regionName: String?,
    imTargetName: String?,
    groupTargetName: String?,
    spatialLabel: String,
    directLabel: String,
    groupLabel: String,
): String {
    if (voiceState == VoiceSessionState.CONNECTED && !activeCallLabel.isNullOrBlank()) {
        return activeCallLabel
    }
    return when (activeSubView) {
        "local" -> {
            val suffix = regionName?.trim()?.takeIf { it.isNotEmpty() }
            if (suffix != null) "$spatialLabel · $suffix" else spatialLabel
        }

        "im" -> {
            val suffix = imTargetName?.trim()?.takeIf { it.isNotEmpty() }
            if (suffix != null) "$directLabel · $suffix" else directLabel
        }

        else -> {
            val suffix = groupTargetName?.trim()?.takeIf { it.isNotEmpty() }
            if (suffix != null) "$groupLabel · $suffix" else groupLabel
        }
    }
}

internal fun isChatVoiceSpeaking(
    voiceState: VoiceSessionState,
    micMuted: Boolean,
    listenOnly: Boolean,
    moderatorMuted: Boolean,
    pttEnabled: Boolean,
    pttActive: Boolean,
    participants: Map<UUID, VoiceParticipant>,
): Boolean {
    if (participants.values.any { it.speaking }) return true
    if (listenOnly || moderatorMuted) return false
    if (pttEnabled) return pttActive
    return voiceState == VoiceSessionState.CONNECTED && !micMuted
}

private val VOICE_METER_IDLE_FRACTIONS = listOf(0.28f, 0.42f, 0.56f, 0.36f, 0.24f)
private val VOICE_METER_ACTIVE_STATIC_FRACTIONS = listOf(0.46f, 0.78f, 1.0f, 0.64f, 0.38f)
private val VOICE_METER_BAR_DURATIONS_MS = listOf(310, 260, 340, 290, 370)
private val VOICE_METER_BAR_MINS = listOf(0.25f, 0.35f, 0.4f, 0.3f, 0.2f)
private val VOICE_METER_BAR_MAXS = listOf(0.85f, 1.0f, 0.95f, 0.9f, 0.75f)

/**
 * 5-bar speaking activity meter for [ChatVoiceBar].
 * Animates bar heights when [isSpeaking] is true and [reducedMotion] is false; switches to
 * static bars when [reducedMotion] is true or the channel is quiet.
 */
@Composable
fun VoiceActivityMeter(
    isSpeaking: Boolean,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false,
) {
    val effectiveReducedMotion = reducedMotion || rememberReducedMotionEnabled()
    val cs = MaterialTheme.colorScheme
    val maxBarHeight = 14.dp
    val fractions: List<Float> = if (isSpeaking && !effectiveReducedMotion) {
        val transition = rememberInfiniteTransition(label = "chat_voice_activity_meter")
        List(5) { index ->
            val animated by transition.animateFloat(
                initialValue = VOICE_METER_BAR_MINS[index],
                targetValue = VOICE_METER_BAR_MAXS[index],
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = VOICE_METER_BAR_DURATIONS_MS[index],
                        easing = LinearEasing,
                    ),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "chat_voice_meter_bar_$index",
            )
            animated
        }
    } else if (isSpeaking) {
        VOICE_METER_ACTIVE_STATIC_FRACTIONS
    } else {
        VOICE_METER_IDLE_FRACTIONS
    }
    val meterStateDesc = stringResource(
        if (isSpeaking) {
            R.string.social_voice_chat_bar_meter_active
        } else {
            R.string.social_voice_chat_bar_meter_idle
        },
    )

    Row(
        modifier = modifier
            .height(maxBarHeight)
            .semantics { stateDescription = meterStateDesc }
            .testTag("chat_voice_activity_meter"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        fractions.forEachIndexed { index, fraction ->
            val barColor = if (isSpeaking) {
                cs.primary
            } else if (index < 3) {
                cs.primary.copy(alpha = 0.45f)
            } else {
                cs.outlineVariant
            }
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(maxBarHeight * fraction.coerceIn(0.18f, 1f))
                    .clip(CircleShape)
                    .background(barColor),
            )
        }
    }
}

/**
 * Persistent channel-aware voice bar mounted above the message feed in [ChatScreen].
 *
 * Keeps voice mode cycling (`MUTED`, `SPEAKING`, `PTT READY`), speaking activity meter,
 * inline `HOLD TO TALK` / `MUTE` / `UNMUTE` controls, and one-tap access to [VoiceControlsSheet]
 * visible across Local, IM, and Group sub-views on both compact phones and split cockpit panes.
 */
@Composable
fun ChatVoiceBar(
    host: ViewerHost,
    activeSubView: String,
    onOpenControls: () -> Unit,
    modifier: Modifier = Modifier,
    activeImName: String? = null,
    activeGroupName: String? = null,
) {
    val scope = rememberCoroutineScope()
    val voice = host.session.voice
    val voiceState by voice.state.collectAsState()
    val participants by voice.participants.collectAsState()
    val micMuted by voice.microphoneMuted.collectAsState()
    val listenOnly by voice.listenOnly.collectAsState()
    val moderatorMuted by voice.moderatorMuted.collectAsState()
    val pttEnabled by voice.pttEnabled.collectAsState()
    val pttToggleMode by voice.pttToggleMode.collectAsState()
    val pttActive by voice.pttActive.collectAsState()
    val activeCallLabel by host.session.activeVoiceChannelLabel.collectAsState()
    val region by host.session.region.collectAsState()
    val imTarget by host.imTarget.collectAsState()
    val conferenceTarget by host.conferenceTarget.collectAsState()
    val groupTarget by host.groupTarget.collectAsState()
    val reducedMotion = rememberReducedMotionEnabled()

    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val pack = LocalLinkpointLayout.current
    val performUiAudio = rememberUiAudioPerformer()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val ctx = LocalContext.current
    val voiceFailedFallback = stringResource(R.string.social_voice_status_failed)
    val channelActionState by host.voiceActionCoordinator.channelState.collectAsState()
    val channelBusy = channelActionState.isBusy
    val busySwitchingLabel = stringResource(R.string.voice_action_busy_switching)

    fun joinSpatialIfIdle(listenOnlyJoin: Boolean) {
        if (!host.session.isConnected()) return
        if (listenOnlyJoin) {
            voice.setMicrophoneMuted(true)
        } else if (!pttEnabled) {
            voice.setMicrophoneMuted(false)
        }
        val _ = host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = busySwitchingLabel,
            formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
        ) {
            host.session.switchToSpatialVoiceResult()
        }
    }

    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )

    fun launchMicRejoin() {
        val _ = host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN,
            runningLabel = busySwitchingLabel,
            formatFailure = { formatVoiceFailure(ctx, it, voiceFailedFallback) },
        ) {
            voice.rejoinActiveWithMicrophoneResult()
        }
    }

    fun requestMicAndEnableSpeaking() {
        val isActiveChannel = voiceState == VoiceSessionState.CONNECTED || voiceState == VoiceSessionState.CONNECTING
        when {
            listenOnly -> {
                if (!host.session.isConnected()) return
                micPermRequester.request(
                    onGranted = {
                        val currentState = voice.state.value
                        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                            launchMicRejoin()
                        } else {
                            host.setVoicePttEnabled(false)
                            voice.setMicrophoneMuted(false)
                            joinSpatialIfIdle(listenOnlyJoin = false)
                        }
                    },
                    onDenied = {
                        val currentState = voice.state.value
                        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                            voice.setMicrophoneMuted(true)
                        } else {
                            joinSpatialIfIdle(listenOnlyJoin = true)
                        }
                    },
                )
            }

            isActiveChannel -> {
                host.setVoicePttEnabled(false)
                voice.setMicrophoneMuted(false)
            }

            else -> {
                if (!host.session.isConnected()) return
                micPermRequester.request(
                    onGranted = {
                        val currentState = voice.state.value
                        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                            launchMicRejoin()
                        } else {
                            host.setVoicePttEnabled(false)
                            voice.setMicrophoneMuted(false)
                            joinSpatialIfIdle(listenOnlyJoin = false)
                        }
                    },
                    onDenied = {
                        val currentState = voice.state.value
                        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
                            voice.setMicrophoneMuted(true)
                        } else {
                            joinSpatialIfIdle(listenOnlyJoin = true)
                        }
                    },
                )
            }
        }
    }

    val mode = resolveChatVoiceMode(
        pttEnabled = pttEnabled,
        micMuted = micMuted,
        listenOnly = listenOnly,
        moderatorMuted = moderatorMuted,
    )
    val channelLabel = resolveChatVoiceChannelLabel(
        voiceState = voiceState,
        activeCallLabel = activeCallLabel,
        activeSubView = activeSubView,
        regionName = region?.name,
        imTargetName = activeImName ?: imTarget?.second ?: conferenceTarget?.second,
        groupTargetName = activeGroupName ?: groupTarget?.second,
        spatialLabel = stringResource(R.string.social_voice_chat_bar_channel_spatial),
        directLabel = stringResource(R.string.social_voice_chat_bar_channel_direct),
        groupLabel = stringResource(R.string.social_voice_chat_bar_channel_group),
    )
    val isSpeaking = isChatVoiceSpeaking(
        voiceState = voiceState,
        micMuted = micMuted,
        listenOnly = listenOnly,
        moderatorMuted = moderatorMuted,
        pttEnabled = pttEnabled,
        pttActive = pttActive,
        participants = participants,
    )
    val useHoldToTalk = shouldUseChatBarHoldToTalk(
        pttEnabled = pttEnabled,
        pttToggleMode = pttToggleMode,
        listenOnly = listenOnly,
        moderatorMuted = moderatorMuted,
    )

    val rawModeLabel = when {
        moderatorMuted -> stringResource(R.string.social_voice_pill_mod_muted)
        listenOnly -> stringResource(R.string.social_voice_pill_listen_only)
        mode == ChatVoiceMode.PTT_READY -> stringResource(R.string.social_voice_chat_bar_mode_ptt_ready)
        mode == ChatVoiceMode.SPEAKING -> stringResource(R.string.social_voice_chat_bar_mode_speaking)
        else -> stringResource(R.string.social_voice_chat_bar_mode_muted)
    }
    val modeLabel = rawModeLabel.uppercase()
    val modeContentColor = when {
        moderatorMuted -> cs.error
        listenOnly -> cs.onSurfaceVariant
        mode == ChatVoiceMode.PTT_READY -> cs.secondary
        mode == ChatVoiceMode.SPEAKING -> cs.primary
        else -> cs.onSurfaceVariant
    }
    val modeContainerColor = when {
        moderatorMuted -> cs.subtleContainerTint(ContainerTone.ERROR)
        mode == ChatVoiceMode.SPEAKING -> cs.subtleContainerTint(ContainerTone.PRIMARY)
        else -> cs.surfaceContainerHigh
    }
    val modeBorderColor = when {
        moderatorMuted -> cs.error.copy(alpha = 0.6f)
        mode == ChatVoiceMode.PTT_READY -> cs.secondary.copy(alpha = 0.45f)
        mode == ChatVoiceMode.SPEAKING -> cs.primary.copy(alpha = 0.5f)
        else -> cs.outlineVariant.copy(alpha = 0.6f)
    }
    val modeIcon = when {
        moderatorMuted || listenOnly || mode == ChatVoiceMode.MUTED -> Icons.Filled.MicOff
        else -> Icons.Filled.Mic
    }
    val modeCd = stringResource(R.string.social_voice_chat_bar_mode_cd, rawModeLabel)

    val channelCd = stringResource(R.string.social_voice_chat_bar_channel_cd, channelLabel)
    val channelStateDesc = when (voiceState) {
        VoiceSessionState.CONNECTED -> when {
            moderatorMuted -> stringResource(R.string.social_voice_pill_mod_muted)
            listenOnly -> stringResource(R.string.social_voice_pill_listen_only)
            isSpeaking -> stringResource(R.string.social_voice_chat_bar_meter_active)
            else -> stringResource(R.string.social_voice_pill_live)
        }

        VoiceSessionState.CONNECTING -> stringResource(R.string.social_voice_pill_joining)

        VoiceSessionState.FAILED -> stringResource(R.string.social_voice_pill_error)

        else -> rawModeLabel
    }

    Surface(
        color = cs.surfaceContainer,
        shape = look.cardShape,
        border = BorderStroke(
            width = look.controlBorderWidth.coerceAtLeast(1.dp),
            color = cs.outlineVariant.copy(alpha = 0.7f),
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_voice_bar"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Left: 3-state mode cycle control (MUTED -> SPEAKING -> PTT READY -> MUTED)
                val modeActionNeedsNetwork = listenOnly || (voiceState != VoiceSessionState.CONNECTED && voiceState != VoiceSessionState.CONNECTING)
                Surface(
                    color = modeContainerColor,
                    contentColor = modeContentColor,
                    shape = look.chipShape,
                    border = BorderStroke(
                        width = look.controlBorderWidth.coerceAtLeast(0.75.dp),
                        color = modeBorderColor,
                    ),
                    modifier = Modifier
                        .defaultMinSize(
                            minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                            minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                        )
                        .clip(look.chipShape)
                        .audioClickable(
                            enabled = !moderatorMuted &&
                                (!channelBusy || !modeActionNeedsNetwork) &&
                                (isConnected || voiceState == VoiceSessionState.CONNECTED || voiceState == VoiceSessionState.CONNECTING),
                            role = Role.Button,
                            sound = null,
                            onClick = {
                                when {
                                    moderatorMuted -> Unit

                                    listenOnly -> {
                                        performUiAudio(UiInteractionSound.SELECTION_TICK)
                                        requestMicAndEnableSpeaking()
                                    }

                                    else -> {
                                        performUiAudio(UiInteractionSound.SELECTION_TICK)
                                        when (nextChatVoiceMode(mode)) {
                                            ChatVoiceMode.SPEAKING -> requestMicAndEnableSpeaking()

                                            ChatVoiceMode.PTT_READY -> host.setVoicePttEnabled(true)

                                            ChatVoiceMode.MUTED -> {
                                                host.setVoicePttEnabled(false)
                                                voice.setMicrophoneMuted(true)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = modeCd
                            stateDescription = rawModeLabel
                        }
                        .testTag("chat_voice_mode_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = modeIcon,
                            contentDescription = null,
                            tint = modeContentColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = if (pack.uppercaseHeaders) 0.7.sp else 0.4.sp,
                            ),
                            color = modeContentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Center: Channel label + 5-bar activity meter (opens VoiceControlsSheet on tap)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                        .clip(look.chipShape)
                        .audioClickable(
                            role = Role.Button,
                            onClick = onOpenControls,
                        )
                        .semantics {
                            contentDescription = channelCd
                            stateDescription = channelStateDesc
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                        .testTag("chat_voice_channel_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Text(
                        text = channelLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    VoiceActivityMeter(
                        isSpeaking = isSpeaking,
                        reducedMotion = reducedMotion,
                    )
                }

                // Right: Inline HOLD TO TALK (in PTT hold mode) or MUTE / UNMUTE
                if (useHoldToTalk) {
                    val holdIdleLabel = stringResource(R.string.social_voice_ptt_hold_to_talk)
                    val holdActiveLabel = stringResource(R.string.social_voice_ptt_transmitting)
                    val holdLabel = if (pttActive) holdActiveLabel else holdIdleLabel
                    val holdStateDesc = stringResource(
                        if (pttActive) {
                            R.string.social_voice_ptt_state_transmitting
                        } else {
                            R.string.social_voice_ptt_state_idle
                        },
                    )
                    val holdContainerColor = if (pttActive) cs.secondaryContainer else cs.primaryContainer
                    val holdContentColor = if (pttActive) cs.onSecondaryContainer else cs.onPrimaryContainer
                    ThemedHoldActionButton(
                        active = pttActive,
                        onHoldStart = { voice.setUserPttState(true) },
                        onHoldEnd = { voice.setUserPttState(false) },
                        onAccessibleActivate = { voice.toggleUserPttState() },
                        contentDescription = holdLabel,
                        stateDescription = holdStateDesc,
                        shape = look.chipShape,
                        containerColor = holdContainerColor,
                        contentColor = holdContentColor,
                        pointerInputKey = voice,
                        modifier = Modifier.testTag("chat_voice_hold_to_talk_button"),
                    ) {
                        Text(
                            text = holdLabel.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = if (pack.uppercaseHeaders) 0.7.sp else 0.4.sp,
                            ),
                            color = holdContentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                } else {
                    val effectiveMuted = when {
                        moderatorMuted || listenOnly -> true
                        pttEnabled -> !pttActive
                        else -> micMuted
                    }
                    val rawActionLabel = when {
                        moderatorMuted -> stringResource(R.string.social_voice_chat_bar_mode_muted)
                        effectiveMuted -> stringResource(R.string.social_voice_chat_bar_action_unmute)
                        else -> stringResource(R.string.social_voice_chat_bar_action_mute)
                    }
                    val actionStateDesc = if (effectiveMuted) {
                        stringResource(R.string.social_voice_chat_bar_mode_muted)
                    } else {
                        stringResource(R.string.social_voice_chat_bar_mode_speaking)
                    }
                    val actionContainerColor = when {
                        moderatorMuted -> cs.surfaceContainerHighest
                        effectiveMuted -> cs.primaryContainer
                        else -> cs.surfaceContainerHighest
                    }
                    val actionContentColor = when {
                        moderatorMuted -> cs.onSurfaceVariant
                        effectiveMuted -> cs.onPrimaryContainer
                        else -> cs.onSurface
                    }
                    val muteActionNeedsNetwork = listenOnly || (voiceState != VoiceSessionState.CONNECTED && voiceState != VoiceSessionState.CONNECTING)
                    Surface(
                        color = actionContainerColor,
                        contentColor = actionContentColor,
                        shape = look.chipShape,
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                            )
                            .clip(look.chipShape)
                            .audioClickable(
                                enabled = !moderatorMuted && (!channelBusy || !muteActionNeedsNetwork),
                                role = Role.Button,
                                sound = null,
                                onClick = {
                                    if (!moderatorMuted) {
                                        val nextMuted = !effectiveMuted
                                        LinkpointUiAudio.performToggle(performUiAudio, !nextMuted)
                                        when {
                                            listenOnly -> requestMicAndEnableSpeaking()
                                            pttEnabled -> voice.toggleUserPttState()
                                            micMuted -> requestMicAndEnableSpeaking()
                                            else -> voice.setMicrophoneMuted(true)
                                        }
                                    }
                                },
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = rawActionLabel
                                stateDescription = actionStateDesc
                            }
                            .testTag("chat_voice_mute_button"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = rawActionLabel.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = if (pack.uppercaseHeaders) 0.7.sp else 0.4.sp,
                                ),
                                color = actionContentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            LinkpointInlineStatusBanner(
                feedback = channelActionState.feedback,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                onDismiss = { host.voiceActionCoordinator.dismiss(VoiceActionGroup.CHANNEL_SWITCH_OR_REJOIN) },
                testTag = "chat_voice_bar_feedback_banner",
            )
        }
    }
}

@Composable
internal fun VoiceLiveCaptionsMixerSection(
    state: VoiceCaptionState,
    feedbackMessage: String?,
    onToggleEnabled: (Boolean) -> Unit,
    onCopyTranscript: () -> Unit,
    onSaveTranscript: () -> Unit,
    onClearTranscript: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.supported) return
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedSwitchRow(
            title = stringResource(R.string.social_voice_captions_title),
            summary = stringResource(R.string.social_voice_captions_subtitle),
            checked = state.enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.testTag("voice_live_captions_switch"),
        )
        if (state.hasTranscript) {
            ThemedFlowActionRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.social_voice_captions_copy_action),
                    icon = Icons.Filled.ContentCopy,
                    onClick = onCopyTranscript,
                    modifier = Modifier.testTag("voice_mixer_captions_copy_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.social_voice_captions_save_action),
                    icon = Icons.Filled.Save,
                    onClick = onSaveTranscript,
                    modifier = Modifier.testTag("voice_mixer_captions_save_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.social_voice_captions_clear_action),
                    icon = Icons.Filled.DeleteSweep,
                    onClick = onClearTranscript,
                    modifier = Modifier.testTag("voice_mixer_captions_clear_button"),
                )
            }
        }
        if (!feedbackMessage.isNullOrBlank()) {
            Text(
                text = feedbackMessage,
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("voice_mixer_captions_feedback"),
            )
        }
    }
}

/**
 * Compact, draggable 2-line live captions overlay anchored above `WorldChatBar`.
 * Displays speaker-attributed finalized and partial captions with quick copy, save, and hide actions.
 */
@Composable
fun VoiceLiveCaptionOverlay(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val captionState by host.voiceLiveCaptions.state.collectAsState()
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    val copiedNotice = stringResource(R.string.social_voice_captions_copied)
    val savedNotice = stringResource(R.string.social_voice_captions_saved)
    val saveFailedNotice = stringResource(R.string.social_voice_captions_save_failed)
    val pickerUnavailableNotice = stringResource(R.string.picker_file_unavailable)

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            val content = captionState.formatTranscript()
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    SafDocumentWriter.writeText(
                        context = ctx,
                        uri = uri,
                        content = content,
                    ).isSuccess
                }
                feedbackMessage = if (saved) savedNotice else saveFailedNotice
            }
        }
    }

    VoiceLiveCaptionOverlayContent(
        state = captionState,
        onCopyTranscript = {
            val transcript = captionState.formatTranscript()
            if (transcript.isNotBlank()) {
                scope.launch {
                    val _ = runCatching {
                        clipboard.setClipEntry(
                            ClipEntry(ClipData.newPlainText("voice_transcript", transcript)),
                        )
                    }
                    feedbackMessage = copiedNotice
                }
            }
        },
        onSaveTranscript = {
            if (captionState.hasTranscript) {
                val _ = saveLauncher.safeLaunch("linkpoint-voice-transcript.txt") {
                    feedbackMessage = pickerUnavailableNotice
                }
            }
        },
        onHideCaptions = {
            feedbackMessage = null
            host.setVoiceLiveCaptionsEnabled(false)
        },
        feedbackMessage = feedbackMessage,
        modifier = modifier,
    )
}

internal enum class VoiceCaptionPositionDetent(val offsetDp: Float) {
    DEFAULT(0f),
    MIDDLE(-130f),
    TOP(-260f),
    BOTTOM(24f),
}

internal const val VOICE_CAPTION_MIN_OFFSET_DP = -260f
internal const val VOICE_CAPTION_MAX_OFFSET_DP = 24f
internal const val VOICE_CAPTION_KEY_STEP_DP = 48f

internal fun nextVoiceCaptionDetentOffsetPx(
    currentOffsetPx: Float,
    detentsPx: FloatArray,
    minOffsetPx: Float,
    maxOffsetPx: Float,
): Float {
    if (detentsPx.isEmpty()) return currentOffsetPx.coerceIn(minOffsetPx, maxOffsetPx)
    var nearestIndex = 0
    var nearestDistance = Float.MAX_VALUE
    for (i in detentsPx.indices) {
        val distance = abs(detentsPx[i] - currentOffsetPx)
        if (distance < nearestDistance) {
            nearestDistance = distance
            nearestIndex = i
        }
    }
    val nextIndex = (nearestIndex + 1) % detentsPx.size
    return detentsPx[nextIndex].coerceIn(minOffsetPx, maxOffsetPx)
}

internal fun stepVoiceCaptionOffsetPx(
    currentOffsetPx: Float,
    deltaPx: Float,
    minOffsetPx: Float,
    maxOffsetPx: Float,
): Float = (currentOffsetPx + deltaPx).coerceIn(minOffsetPx, maxOffsetPx)

internal fun nearestVoiceCaptionDetent(
    currentOffsetPx: Float,
    detentsPx: FloatArray,
): VoiceCaptionPositionDetent {
    val entries = VoiceCaptionPositionDetent.entries
    var nearestIndex = 0
    var nearestDistance = Float.MAX_VALUE
    for (i in entries.indices) {
        val distance = abs(detentsPx[i] - currentOffsetPx)
        if (distance < nearestDistance) {
            nearestDistance = distance
            nearestIndex = i
        }
    }
    return entries[nearestIndex]
}

@Composable
internal fun VoiceLiveCaptionOverlayContent(
    state: VoiceCaptionState,
    onCopyTranscript: () -> Unit,
    onSaveTranscript: () -> Unit,
    onHideCaptions: () -> Unit,
    modifier: Modifier = Modifier,
    feedbackMessage: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val minOffsetPx = with(density) { VOICE_CAPTION_MIN_OFFSET_DP.dp.toPx() }
    val maxOffsetPx = with(density) { VOICE_CAPTION_MAX_OFFSET_DP.dp.toPx() }
    val stepPx = with(density) { VOICE_CAPTION_KEY_STEP_DP.dp.toPx() }
    val detentsPx = remember(density) {
        FloatArray(VoiceCaptionPositionDetent.entries.size) { index ->
            with(density) { VoiceCaptionPositionDetent.entries[index].offsetDp.dp.toPx() }
        }
    }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val dragState = rememberDraggableState { delta ->
        dragOffsetY = stepVoiceCaptionOffsetPx(dragOffsetY, delta, minOffsetPx, maxOffsetPx)
    }

    val cyclePosition: () -> Unit = {
        dragOffsetY = nextVoiceCaptionDetentOffsetPx(
            currentOffsetPx = dragOffsetY,
            detentsPx = detentsPx,
            minOffsetPx = minOffsetPx,
            maxOffsetPx = maxOffsetPx,
        )
    }
    val moveUp: () -> Unit = {
        dragOffsetY = stepVoiceCaptionOffsetPx(dragOffsetY, -stepPx, minOffsetPx, maxOffsetPx)
    }
    val moveDown: () -> Unit = {
        dragOffsetY = stepVoiceCaptionOffsetPx(dragOffsetY, stepPx, minOffsetPx, maxOffsetPx)
    }
    val resetPosition: () -> Unit = {
        dragOffsetY = 0f.coerceIn(minOffsetPx, maxOffsetPx)
    }
    val handlePositionKeyEvent: (KeyEvent) -> Boolean = { keyEvent ->
        if (keyEvent.type != KeyEventType.KeyDown) {
            false
        } else {
            when (keyEvent.key) {
                Key.DirectionUp -> {
                    moveUp()
                    true
                }

                Key.DirectionDown -> {
                    moveDown()
                    true
                }

                Key.MoveHome -> {
                    resetPosition()
                    true
                }

                else -> false
            }
        }
    }

    val dragCd = stringResource(R.string.social_voice_captions_drag_cd)
    val cyclePosCd = stringResource(R.string.social_voice_captions_cycle_position_cd)
    val moveUpLabel = stringResource(R.string.social_voice_captions_move_up)
    val moveDownLabel = stringResource(R.string.social_voice_captions_move_down)
    val resetPosLabel = stringResource(R.string.social_voice_captions_reset_position)
    val positionStateLabel = when (nearestVoiceCaptionDetent(dragOffsetY, detentsPx)) {
        VoiceCaptionPositionDetent.DEFAULT -> stringResource(R.string.social_voice_captions_position_default)
        VoiceCaptionPositionDetent.MIDDLE -> stringResource(R.string.social_voice_captions_position_middle)
        VoiceCaptionPositionDetent.TOP -> stringResource(R.string.social_voice_captions_position_top)
        VoiceCaptionPositionDetent.BOTTOM -> stringResource(R.string.social_voice_captions_position_bottom)
    }
    val copyCd = stringResource(R.string.social_voice_captions_copy_cd)
    val saveCd = stringResource(R.string.social_voice_captions_save_cd)
    val hideCd = stringResource(R.string.social_voice_captions_hide_cd)
    val lines = remember(state.segments, state.partialSegment) { state.visibleLines(maxLines = 2) }

    Surface(
        color = cs.surfaceContainerHigh.copy(alpha = 0.92f),
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
        shadowElevation = 4.dp,
        modifier = modifier
            .fillMaxWidth()
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .draggable(
                orientation = Orientation.Vertical,
                state = dragState,
            )
            .onPreviewKeyEvent(handlePositionKeyEvent)
            .semantics {
                contentDescription = dragCd
                stateDescription = positionStateLabel
                customActions = listOf(
                    CustomAccessibilityAction(moveUpLabel) {
                        moveUp()
                        true
                    },
                    CustomAccessibilityAction(moveDownLabel) {
                        moveDown()
                        true
                    },
                    CustomAccessibilityAction(resetPosLabel) {
                        resetPosition()
                        true
                    },
                )
            }
            .testTag("voice_live_caption_overlay"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ThemedIconButton(
                    onClick = cyclePosition,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .onPreviewKeyEvent(handlePositionKeyEvent)
                        .semantics {
                            stateDescription = positionStateLabel
                        }
                        .testTag("voice_captions_position_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DragHandle,
                        contentDescription = cyclePosCd,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ClosedCaption,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = feedbackMessage?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.social_voice_captions_title),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (!feedbackMessage.isNullOrBlank()) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ThemedIconButton(
                    onClick = onCopyTranscript,
                    enabled = state.hasTranscript,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_captions_copy_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = copyCd,
                        tint = if (state.hasTranscript) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                ThemedIconButton(
                    onClick = onSaveTranscript,
                    enabled = state.hasTranscript,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_captions_save_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Save,
                        contentDescription = saveCd,
                        tint = if (state.hasTranscript) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                ThemedIconButton(
                    onClick = onHideCaptions,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_captions_hide_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = hideCd,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("voice_captions_lines"),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val error = state.error
                when {
                    error != null -> {
                        val errorRes = when (error) {
                            VoiceCaptionError.LANGUAGE_UNAVAILABLE ->
                                R.string.social_voice_captions_error_language_unavailable

                            VoiceCaptionError.RECOGNIZER_BUSY ->
                                R.string.social_voice_captions_error_recognizer_busy

                            VoiceCaptionError.AUDIO_INTERRUPTED ->
                                R.string.social_voice_captions_error_audio_interrupted

                            VoiceCaptionError.UNAVAILABLE ->
                                R.string.social_voice_captions_error_unavailable
                        }
                        Text(
                            text = stringResource(errorRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("voice_captions_error"),
                        )
                    }

                    lines.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.social_voice_captions_listening),
                            style = MaterialTheme.typography.bodySmall,
                            fontStyle = FontStyle.Italic,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    else -> {
                        for (line in lines) {
                            val formattedLine = buildAnnotatedString {
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.primary,
                                    ),
                                ) {
                                    append("${line.speakerName}: ")
                                }
                                withStyle(
                                    SpanStyle(
                                        fontStyle = if (line.isFinal) FontStyle.Normal else FontStyle.Italic,
                                        color = if (line.isFinal) cs.onSurface else cs.onSurfaceVariant,
                                    ),
                                ) {
                                    append(line.text)
                                }
                            }
                            Text(
                                text = formattedLine,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("voice_caption_line_${line.id}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VoiceAudioOutputAndHeadTrackingSection(
    routingState: VoiceAudioRoutingState,
    headTrackingStatus: HeadTrackingStatus,
    headTrackedSpatialAudioEnabled: Boolean,
    onSelectRoute: (Int) -> Unit,
    onRecenterHeadTracking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val routes = routingState.availableRoutes.ifEmpty {
        listOf(
            VoiceAudioRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, VoiceAudioRouteKind.SPEAKER),
            VoiceAudioRoute(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, VoiceAudioRouteKind.EARPIECE),
        )
    }
    val activeDeviceType = routingState.activeRoute?.deviceType
        ?: if (routingState.defaultHandheldSpeaker) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        }
    val isVoiceHeadTrackingActive = headTrackingStatus.supportedByOs &&
        headTrackedSpatialAudioEnabled &&
        routingState.isHeadsetActive &&
        headTrackingStatus.active

    val headTrackingStatusText = when {
        !headTrackingStatus.supportedByOs ->
            stringResource(R.string.social_voice_head_tracking_requires_android_13)

        !headTrackedSpatialAudioEnabled ->
            stringResource(R.string.social_voice_head_tracking_disabled)

        !routingState.isHeadsetActive ->
            stringResource(R.string.social_voice_head_tracking_paused_handheld)

        headTrackingStatus.active ->
            stringResource(R.string.social_voice_head_tracking_active)

        else ->
            stringResource(R.string.social_voice_head_tracking_no_sensor)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_audio_output_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.social_voice_audio_output_title),
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )

        ThemedFlowActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .testTag("voice_audio_output_row"),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            routes.forEach { route ->
                val label = when (route.kind) {
                    VoiceAudioRouteKind.SPEAKER ->
                        stringResource(R.string.social_voice_route_speaker)

                    VoiceAudioRouteKind.EARPIECE ->
                        stringResource(R.string.social_voice_route_earpiece)

                    VoiceAudioRouteKind.BLUETOOTH ->
                        route.productName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.social_voice_route_bluetooth)

                    VoiceAudioRouteKind.HEARING_AID ->
                        route.productName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.social_voice_route_hearing_aid)

                    VoiceAudioRouteKind.WIRED_HEADSET ->
                        route.productName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.social_voice_route_wired_headset)

                    VoiceAudioRouteKind.USB_HEADSET ->
                        route.productName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.social_voice_route_usb_headset)
                }
                val icon = when (route.kind) {
                    VoiceAudioRouteKind.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp

                    VoiceAudioRouteKind.EARPIECE -> Icons.Filled.Call

                    VoiceAudioRouteKind.BLUETOOTH -> Icons.Filled.BluetoothAudio

                    VoiceAudioRouteKind.HEARING_AID -> Icons.Filled.Hearing

                    VoiceAudioRouteKind.WIRED_HEADSET,
                    VoiceAudioRouteKind.USB_HEADSET,
                    -> Icons.Filled.Headset
                }
                ThemedHudChip(
                    label = label,
                    icon = icon,
                    selected = route.deviceType == activeDeviceType,
                    role = Role.RadioButton,
                    onClick = { onSelectRoute(route.deviceType) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_audio_route_chip_${route.kind.name.lowercase()}"),
                )
            }
        }

        Surface(
            shape = LocalLinkpointLook.current.cardShape,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("voice_head_tracking_card"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Hearing,
                    contentDescription = null,
                    tint = if (isVoiceHeadTrackingActive) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.social_voice_head_tracking_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = headTrackingStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isVoiceHeadTrackingActive) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("voice_head_tracking_status"),
                    )
                }
                ThemedButton(
                    onClick = onRecenterHeadTracking,
                    enabled = isVoiceHeadTrackingActive,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_head_tracking_recenter_button"),
                ) {
                    Text(
                        text = stringResource(R.string.social_voice_head_tracking_recenter),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
