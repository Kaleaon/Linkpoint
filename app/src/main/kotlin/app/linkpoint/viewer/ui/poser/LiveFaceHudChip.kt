package app.linkpoint.viewer.ui.poser

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.LiveFacialOverride
import app.linkpoint.core.scene.VoiceLipSyncMapper
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.world.WorldRenderEngine

/**
 * Resolves a brief localized status notice resource when live camera puppeteering is paused or
 * blocked by mobile guardrails, or `null` when no user-facing notice is needed.
 */
@StringRes
fun resolveLiveFacePauseNoticeRes(reason: LiveFacePauseReason): Int? = when (reason) {
    LiveFacePauseReason.SEVERE_THERMAL -> R.string.world_live_face_paused_thermal

    LiveFacePauseReason.BATTERY_SAVER -> R.string.world_live_face_paused_battery

    LiveFacePauseReason.PRIVACY_SHIELD -> R.string.world_live_face_paused_privacy

    LiveFacePauseReason.CAMERA_PERMISSION_DENIED -> R.string.world_live_face_camera_denied

    LiveFacePauseReason.CAMERA_ERROR -> R.string.world_live_face_camera_error

    LiveFacePauseReason.NONE,
    LiveFacePauseReason.FREEZE_FRAME,
    LiveFacePauseReason.BACKGROUNDED,
    LiveFacePauseReason.DISCONNECTED,
    -> null
}

/**
 * Bridges [LiveFacePuppeteerController], [VoiceLipSyncMapper], thermal/battery/Privacy Shield
 * guardrails, and [WorldRenderEngine] ephemeral facial overrides during live world play.
 *
 * Returns the live [LiveFacePuppeteerState] and a ready-to-bind HUD toggle callback that requests
 * `CAMERA` permission on demand.
 */
@Composable
fun rememberWorldLiveFacePuppeteerBinding(
    host: ViewerHost,
    renderer: WorldRenderEngine,
    freezeFrameEnabled: Boolean,
    isLifecycleResumed: Boolean,
    connectionState: ConnectionState,
    snackbarHost: SnackbarHostState?,
): Pair<LiveFacePuppeteerState, () -> Unit> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(context, lifecycleOwner) {
        LiveFacePuppeteerController(
            sessionFactory = CameraXLiveFaceSessionFactory(context, lifecycleOwner),
        )
    }
    val liveFaceState by controller.state.collectAsState()
    val liveFaceOverrides by controller.liveFaceOverrides.collectAsState()
    val voiceParticipants by host.session.voice.participants.collectAsState()
    val powerTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            controller.setEnabled(true)
        } else {
            controller.onCameraPermissionDenied()
        }
    }

    LaunchedEffect(
        controller,
        powerTelemetry.powerState,
        privacyShield,
        freezeFrameEnabled,
        isLifecycleResumed,
        connectionState,
    ) {
        controller.updateConditions(
            LiveFaceGuardrailConditions(
                powerState = powerTelemetry.powerState,
                privacyShield = privacyShield,
                freezeFrameEnabled = freezeFrameEnabled,
                inForeground = isLifecycleResumed,
                sessionConnected = connectionState == ConnectionState.CONNECTED,
            ),
        )
    }

    LaunchedEffect(renderer, liveFaceOverrides, freezeFrameEnabled) {
        if (!freezeFrameEnabled) {
            renderer.selfLiveFaceOverrides = liveFaceOverrides
        }
    }

    LaunchedEffect(renderer, voiceParticipants, freezeFrameEnabled) {
        if (!freezeFrameEnabled) {
            renderer.voiceLipSyncOverrides = VoiceLipSyncMapper.mapParticipants(voiceParticipants)
        }
    }

    val pauseNoticeRes = resolveLiveFacePauseNoticeRes(liveFaceState.pauseReason)
    LaunchedEffect(pauseNoticeRes, snackbarHost) {
        val resId = pauseNoticeRes ?: return@LaunchedEffect
        val message = context.getString(resId)
        controller.clearPauseNotice()
        if (snackbarHost != null) {
            val _ = snackbarHost.showSnackbar(message)
        }
    }

    DisposableEffect(controller, renderer) {
        onDispose {
            controller.release()
            renderer.selfLiveFaceOverrides = LiveFacialOverride.EMPTY
            renderer.voiceLipSyncOverrides = emptyMap()
        }
    }

    val onToggle: () -> Unit = remember(controller, context, cameraPermissionLauncher, liveFaceState.isStreaming) {
        {
            if (liveFaceState.isStreaming) {
                controller.setEnabled(false)
            } else {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    controller.setEnabled(true)
                } else {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }
        }
    }

    return liveFaceState to onToggle
}

/**
 * World HUD toggle chip and active camera indicator for on-device live facial puppeteering.
 */
@Composable
fun LiveFaceHudChip(
    state: LiveFacePuppeteerState,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val streaming = state.isStreaming
    val label = stringResource(
        if (streaming) {
            R.string.world_hud_live_face_on
        } else {
            R.string.world_hud_live_face
        },
    )
    val accessibilityLabel = stringResource(
        if (streaming) {
            R.string.world_hud_live_face_active_cd
        } else {
            R.string.world_hud_live_face_inactive_cd
        },
    )
    ThemedHudChip(
        label = label,
        icon = if (streaming) Icons.Filled.Videocam else Icons.Filled.Face,
        checked = streaming,
        active = streaming,
        accent = if (streaming) cs.error else cs.primary,
        playInteractionSound = false,
        onClick = onToggle,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .semantics { contentDescription = accessibilityLabel }
            .testTag("world_live_face_chip"),
    )
}
