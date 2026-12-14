package app.linkpoint.viewer.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RecordVoiceOver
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceEvent
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceProcessingSettings
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHoldActionButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.hudChipActiveBorderColor
import app.linkpoint.viewer.ui.components.hudChipActiveCueThickness
import app.linkpoint.viewer.ui.components.hudChipBorderColor
import app.linkpoint.viewer.ui.components.hudChipColors
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun shouldUseDirectHoldToTalkPill(
    voiceState: VoiceSessionState,
    pttEnabled: Boolean,
    pttToggleMode: Boolean,
    listenOnly: Boolean,
    moderatorMuted: Boolean,
): Boolean = voiceState == VoiceSessionState.CONNECTED &&
    pttEnabled &&
    !pttToggleMode &&
    !listenOnly &&
    !moderatorMuted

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
    val voiceState by voice.state.collectAsState()
    val participants by voice.participants.collectAsState()
    val micMuted by voice.microphoneMuted.collectAsState()
    val listenOnly by voice.listenOnly.collectAsState()
    val moderatorMuted by voice.moderatorMuted.collectAsState()
    val pttEnabled by voice.pttEnabled.collectAsState()
    val pttToggleMode by voice.pttToggleMode.collectAsState()
    val pttActive by voice.pttActive.collectAsState()
    val activeCallLabel by host.session.activeVoiceChannelLabel.collectAsState()
    val cs = MaterialTheme.colorScheme

    fun joinVoice(listenOnlyJoin: Boolean) {
        if (listenOnlyJoin) {
            voice.setMicrophoneMuted(true)
        } else if (!pttEnabled) {
            voice.setMicrophoneMuted(false)
        }
        scope.launch {
            try {
                host.session.switchToSpatialVoice()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Failure state is reflected in voice.state/failure flows.
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val currentState = voice.state.value
        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
            if (granted) {
                scope.launch { val _ = runCatching { voice.rejoinActiveWithMicrophone() } }
            } else {
                voice.setMicrophoneMuted(true)
            }
        } else {
            joinVoice(listenOnlyJoin = !granted)
        }
    }

    val activeSpeakers = participants.values.count { it.speaking }
    val label = when (voiceState) {
        VoiceSessionState.IDLE, VoiceSessionState.CLOSED -> stringResource(R.string.social_voice_pill_idle)

        VoiceSessionState.CONNECTING -> stringResource(R.string.social_voice_pill_joining)

        VoiceSessionState.CLOSING -> stringResource(R.string.social_voice_pill_leaving)

        VoiceSessionState.FAILED -> stringResource(R.string.social_voice_pill_error)

        VoiceSessionState.CONNECTED -> when {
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
            ThemedHudChip(
                label = label,
                icon = icon,
                checked = voiceState == VoiceSessionState.CONNECTED,
                stateDescription = when (voiceState) {
                    VoiceSessionState.CONNECTED -> if (micMuted) "Connected, muted" else "Connected, live"
                    VoiceSessionState.CONNECTING -> "Connecting"
                    VoiceSessionState.FAILED -> "Failed"
                    else -> "Disconnected"
                },
                accent = if (voiceState == VoiceSessionState.FAILED) cs.error else cs.primary,
                onClick = {
                    when (voiceState) {
                        VoiceSessionState.CONNECTED -> {
                            when {
                                listenOnly -> {
                                    val hasMic = ContextCompat.checkSelfPermission(
                                        ctx,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (hasMic) {
                                        scope.launch {
                                            try {
                                                voice.rejoinActiveWithMicrophone()
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                            }
                                        }
                                    } else {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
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
                            val hasMic = ContextCompat.checkSelfPermission(
                                ctx,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                joinVoice(listenOnlyJoin = false)
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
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
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.linkpointPoliteStatus(),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer.copy(alpha = 0.25f)),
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onAccept,
                    variant = ThemedButtonVariant.PRIMARY,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primaryContainer,
                        contentColor = cs.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("voice_incoming_accept_button"),
                ) {
                    Icon(Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.social_voice_call_accept), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ThemedButton(
                    onClick = onDecline,
                    variant = ThemedButtonVariant.OUTLINED,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .weight(1f)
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
                        modifier = Modifier
                            .weight(1f)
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
    val state by voice.state.collectAsState()
    val availability by voice.availability.collectAsState()
    val failure by voice.failure.collectAsState()
    val participants by voice.participants.collectAsState()
    val peerVolumes by voice.peerVolumes.collectAsState()
    val isSpatialChannel by voice.isSpatialChannel.collectAsState()
    val processing by host.session.voiceProcessingSettings.collectAsState()
    val micMuted by voice.microphoneMuted.collectAsState()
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
    val cs = MaterialTheme.colorScheme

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

    var pendingActionAfterMicPerm by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val currentState = voice.state.value
        if (currentState == VoiceSessionState.CONNECTED || currentState == VoiceSessionState.CONNECTING) {
            pendingActionAfterMicPerm = null
            if (granted) {
                scope.launch {
                    try {
                        voice.rejoinActiveWithMicrophone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            } else {
                voice.setMicrophoneMuted(true)
            }
        } else {
            if (!granted) {
                voice.setMicrophoneMuted(true)
            } else if (!pttEnabled) {
                voice.setMicrophoneMuted(false)
            }
            val action = pendingActionAfterMicPerm
            pendingActionAfterMicPerm = null
            if (action != null) {
                action()
            } else {
                scope.launch {
                    try {
                        host.session.switchToSpatialVoice()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    fun runWithMicPermission(action: () -> Unit) {
        val hasMic = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            action()
        } else {
            pendingActionAfterMicPerm = action
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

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
        val pendingIncoming = incomingCall
        if (pendingIncoming != null) {
            IncomingVoiceCallBanner(
                call = pendingIncoming,
                onAccept = {
                    runWithMicPermission {
                        host.acceptIncomingVoiceCall(pendingIncoming.callId)
                    }
                },
                onDecline = {
                    host.rejectIncomingVoiceCall(pendingIncoming.callId)
                },
                isRinging = isIncomingCallRinging,
                onSilence = {
                    host.silenceIncomingCallRingtone()
                },
            )
        }

        // Channel Switcher Row (Nearby Spatial / Active Multiagent Call / Leave)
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
                    role = Role.Tab,
                    onClick = {
                        runWithMicPermission {
                            scope.launch {
                                try {
                                    host.session.switchToSpatialVoice()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("voice_channel_spatial_chip"),
                )
                val call = activeMultiagentCall
                if (call != null) {
                    ThemedHudChip(
                        label = activeCallLabel?.takeIf { !isSpatialChannel } ?: call.label,
                        icon = Icons.Filled.Call,
                        selected = state == VoiceSessionState.CONNECTED && !isSpatialChannel,
                        role = Role.Tab,
                        onClick = {
                            runWithMicPermission {
                                scope.launch {
                                    try {
                                        host.session.switchToActiveCall()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("voice_channel_call_chip"),
                    )
                }
                if (state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING) {
                    ThemedHudChip(
                        label = stringResource(R.string.social_voice_action_leave),
                        icon = Icons.Filled.CallEnd,
                        accent = cs.error,
                        onClick = {
                            scope.launch {
                                try {
                                    host.session.leaveVoice()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                }
                            }
                        },
                        modifier = Modifier.testTag("voice_leave_button"),
                    )
                }
            }
        } else {
            ThemedHudChip(
                label = stringResource(R.string.social_voice_action_join_spatial),
                icon = Icons.Filled.RecordVoiceOver,
                active = true,
                onClick = {
                    runWithMicPermission {
                        scope.launch {
                            try {
                                host.session.switchToSpatialVoice()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_join_button"),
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
                                val hasMic = ContextCompat.checkSelfPermission(
                                    ctx,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasMic) {
                                    scope.launch {
                                        try {
                                            voice.rejoinActiveWithMicrophone()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                        }
                                    }
                                } else {
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }

                            moderatorMuted -> Unit

                            else -> voice.setMicrophoneMuted(!micMuted)
                        }
                    },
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
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }

        // Spatial-only Moderation controls (strictly hidden during multiagent calls and for non-moderators)
        if (canModerateSpatial && isSpatialChannel) {
            var moderationFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
            val muteAllFailedMsg = stringResource(R.string.voice_moderation_mute_all_failed)
            val unmuteAllFailedMsg = stringResource(R.string.voice_moderation_unmute_all_failed)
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
                    onClick = {
                        moderationFeedback = AsyncActionFeedback.Idle
                        scope.launch {
                            try {
                                voice.moderateMuteAll()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                moderationFeedback = AsyncActionFeedback.Error(muteAllFailedMsg)
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("voice_moderate_mute_all"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.social_voice_moderation_unmute_all),
                    icon = Icons.Filled.Mic,
                    onClick = {
                        moderationFeedback = AsyncActionFeedback.Idle
                        scope.launch {
                            try {
                                voice.moderateUnmuteAll()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                moderationFeedback = AsyncActionFeedback.Error(unmuteAllFailedMsg)
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("voice_moderate_unmute_all"),
                )
            }
            LinkpointInlineStatusBanner(
                feedback = moderationFeedback,
                onDismiss = { moderationFeedback = AsyncActionFeedback.Idle },
                testTag = "voice_moderation_feedback_banner",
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
                            onModeratorToggleMute = if (showModeratorAction) {
                                { shouldMute ->
                                    scope.launch {
                                        try {
                                            if (shouldMute) {
                                                voice.moderateMute(p.agentId)
                                            } else {
                                                voice.moderateUnmute(p.agentId)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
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
        muted -> "Muted"
        participant.speaking -> "Speaking"
        else -> "Silent"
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
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (participant.speaking) {
                                cs.primaryContainer.copy(alpha = 0.25f)
                            } else {
                                cs.surfaceContainerHigh
                            },
                        )
                        .border(
                            width = if (participant.speaking) 2.dp else 1.dp,
                            color = if (participant.speaking) cs.primary else cs.outlineVariant,
                            shape = CircleShape,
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
                            ThemedStatusBadge(
                                label = "Speaking",
                                icon = Icons.Filled.GraphicEq,
                                tone = StatusBadgeTone.PRIMARY,
                                stateDescriptionText = "Speaking",
                            )
                        } else if (muted) {
                            ThemedStatusBadge(
                                label = "Muted",
                                icon = Icons.AutoMirrored.Filled.VolumeOff,
                                tone = StatusBadgeTone.ERROR,
                                stateDescriptionText = "Muted",
                            )
                        }
                    }
                    ThemedLinearTrack(
                        progress = participant.level.coerceIn(0f, 1f),
                        fillColor = if (participant.speaking) cs.primary else cs.outlineVariant,
                        height = 6.dp,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .semantics { contentDescription = levelDesc },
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
