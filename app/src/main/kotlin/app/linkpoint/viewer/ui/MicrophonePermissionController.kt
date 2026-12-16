package app.linkpoint.viewer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant

/**
 * Context-specific explanation shown in the microphone permission recovery dialog when
 * `RECORD_AUDIO` has been permanently denied on Android 11+.
 */
enum class MicrophonePermissionReason {
    VOICE,
    DICTATION,
}

internal enum class MicrophonePermissionAction {
    GRANTED,
    REQUEST_RUNTIME_PERMISSION,
    SHOW_SETTINGS_RECOVERY,
}

private data class PendingMicrophoneRequest(
    val onGranted: () -> Unit,
    val onDenied: () -> Unit,
)

/**
 * Pure decision helper determining whether `RECORD_AUDIO` is already granted, eligible for the
 * standard runtime permission prompt, or permanently denied (requiring Android App Settings).
 */
internal fun resolveMicrophonePermissionAction(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): MicrophonePermissionAction = when {
    isGranted -> MicrophonePermissionAction.GRANTED
    !alreadyRequested || shouldShowRationale -> MicrophonePermissionAction.REQUEST_RUNTIME_PERMISSION
    else -> MicrophonePermissionAction.SHOW_SETTINGS_RECOVERY
}

/**
 * Returns `true` when `RECORD_AUDIO` is permanently denied (not granted, previously requested,
 * and Android will no longer display the runtime permission prompt).
 */
internal fun isMicrophonePermissionPermanentlyDenied(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): Boolean = resolveMicrophonePermissionAction(
    isGranted = isGranted,
    alreadyRequested = alreadyRequested,
    shouldShowRationale = shouldShowRationale,
) == MicrophonePermissionAction.SHOW_SETTINGS_RECOVERY

internal fun hasRecordAudioPermission(context: Context): Boolean = ContextCompat.checkSelfPermission(
    context,
    Manifest.permission.RECORD_AUDIO,
) == PackageManager.PERMISSION_GRANTED

internal fun shouldShowRecordAudioRationale(context: Context): Boolean {
    val activity = context.findActivity() ?: return false
    return ActivityCompat.shouldShowRequestPermissionRationale(
        activity,
        Manifest.permission.RECORD_AUDIO,
    )
}

internal fun buildAppDetailsSettingsIntent(packageName: String): Intent = Intent(
    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    Uri.fromParts("package", packageName, null),
)

internal fun launchAppDetailsSettings(context: Context): Boolean = runCatching {
    val intent = buildAppDetailsSettingsIntent(context.packageName)
    val activity = context.findActivity()
    if (activity != null) {
        activity.startActivity(intent)
    } else {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}.isSuccess

/**
 * Shared microphone permission requester returned by [rememberMicrophonePermissionRequester].
 */
class MicrophonePermissionRequester internal constructor(
    private val checkPermission: () -> Boolean,
    private val requestPermission: (onGranted: () -> Unit, onDenied: () -> Unit) -> Unit,
) {
    fun hasPermission(): Boolean = checkPermission()

    fun request(
        onGranted: () -> Unit,
        onDenied: () -> Unit = {},
    ) {
        requestPermission(onGranted, onDenied)
    }
}

/**
 * Creates a shared Compose controller for `RECORD_AUDIO` requests that:
 * 1. Launches the runtime permission dialog on first request or single denial.
 * 2. Detects permanent denial before and after requests using [ViewerHost.hasRequestedMicrophonePermission]
 *    and [ActivityCompat.shouldShowRequestPermissionRationale] on the safely unwrapped host `Activity`.
 * 3. Displays a [ThemedAlertDialog] routing the user to Android App Settings.
 * 4. Observes [Lifecycle.Event.ON_RESUME] and resumes the pending continuation automatically if
 *    `RECORD_AUDIO` was granted in App Settings.
 */
@Composable
fun rememberMicrophonePermissionRequester(
    host: ViewerHost,
    reason: MicrophonePermissionReason,
): MicrophonePermissionRequester {
    val context = LocalContext.current
    var onResultCallback by remember { mutableStateOf<(Boolean) -> Unit>({}) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        onResultCallback(granted)
    }
    return rememberMicrophonePermissionRequester(
        reason = reason,
        hasRequestedPermission = { host.hasRequestedMicrophonePermission() },
        markPermissionRequested = { host.markMicrophonePermissionRequested() },
        checkPermission = { hasRecordAudioPermission(context) },
        shouldShowRationale = { shouldShowRecordAudioRationale(context) },
        launchPermissionRequest = { onResult ->
            onResultCallback = onResult
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        },
        openSettings = { launchAppDetailsSettings(context) },
    )
}

@Composable
internal fun rememberMicrophonePermissionRequester(
    reason: MicrophonePermissionReason,
    hasRequestedPermission: () -> Boolean,
    markPermissionRequested: () -> Unit,
    checkPermission: () -> Boolean,
    shouldShowRationale: () -> Boolean,
    launchPermissionRequest: ((Boolean) -> Unit) -> Unit,
    openSettings: () -> Boolean,
): MicrophonePermissionRequester {
    var pendingRequest by remember { mutableStateOf<PendingMicrophoneRequest?>(null) }
    var showRecoveryDialog by remember { mutableStateOf(false) }
    var awaitingSettingsResume by remember { mutableStateOf(false) }

    val currentHasRequestedPermission by rememberUpdatedState(hasRequestedPermission)
    val currentMarkPermissionRequested by rememberUpdatedState(markPermissionRequested)
    val currentCheckPermission by rememberUpdatedState(checkPermission)
    val currentShouldShowRationale by rememberUpdatedState(shouldShowRationale)
    val currentLaunchPermissionRequest by rememberUpdatedState(launchPermissionRequest)
    val currentOpenSettings by rememberUpdatedState(openSettings)

    fun handlePermissionResult(granted: Boolean) {
        currentMarkPermissionRequested()
        val request = pendingRequest
        if (granted) {
            pendingRequest = null
            showRecoveryDialog = false
            awaitingSettingsResume = false
            request?.onGranted?.invoke()
            return
        }
        val permanentlyDenied = isMicrophonePermissionPermanentlyDenied(
            isGranted = false,
            alreadyRequested = currentHasRequestedPermission(),
            shouldShowRationale = currentShouldShowRationale(),
        )
        if (permanentlyDenied) {
            showRecoveryDialog = true
        } else {
            pendingRequest = null
            showRecoveryDialog = false
            awaitingSettingsResume = false
            request?.onDenied?.invoke()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && awaitingSettingsResume) {
                awaitingSettingsResume = false
                val request = pendingRequest
                pendingRequest = null
                if (currentCheckPermission()) {
                    request?.onGranted?.invoke()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            pendingRequest = null
            awaitingSettingsResume = false
            showRecoveryDialog = false
        }
    }

    if (showRecoveryDialog) {
        MicrophonePermissionRecoveryDialog(
            reason = reason,
            onOpenSettings = {
                showRecoveryDialog = false
                awaitingSettingsResume = true
                val launched = currentOpenSettings()
                if (!launched) {
                    awaitingSettingsResume = false
                    val request = pendingRequest
                    pendingRequest = null
                    request?.onDenied?.invoke()
                }
            },
            onDismiss = {
                showRecoveryDialog = false
                awaitingSettingsResume = false
                val request = pendingRequest
                pendingRequest = null
                request?.onDenied?.invoke()
            },
        )
    }

    return remember {
        MicrophonePermissionRequester(
            checkPermission = { currentCheckPermission() },
            requestPermission = { onGranted, onDenied ->
                val action = resolveMicrophonePermissionAction(
                    isGranted = currentCheckPermission(),
                    alreadyRequested = currentHasRequestedPermission(),
                    shouldShowRationale = currentShouldShowRationale(),
                )
                when (action) {
                    MicrophonePermissionAction.GRANTED -> {
                        pendingRequest = null
                        showRecoveryDialog = false
                        awaitingSettingsResume = false
                        onGranted()
                    }

                    MicrophonePermissionAction.REQUEST_RUNTIME_PERMISSION -> {
                        pendingRequest = PendingMicrophoneRequest(
                            onGranted = onGranted,
                            onDenied = onDenied,
                        )
                        showRecoveryDialog = false
                        awaitingSettingsResume = false
                        currentMarkPermissionRequested()
                        currentLaunchPermissionRequest(::handlePermissionResult)
                    }

                    MicrophonePermissionAction.SHOW_SETTINGS_RECOVERY -> {
                        pendingRequest = PendingMicrophoneRequest(
                            onGranted = onGranted,
                            onDenied = onDenied,
                        )
                        awaitingSettingsResume = false
                        showRecoveryDialog = true
                    }
                }
            },
        )
    }
}

@Composable
internal fun MicrophonePermissionRecoveryDialog(
    reason: MicrophonePermissionReason,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val titleRes = when (reason) {
        MicrophonePermissionReason.VOICE -> R.string.mic_permission_recovery_voice_title
        MicrophonePermissionReason.DICTATION -> R.string.mic_permission_recovery_dictation_title
    }
    val bodyRes = when (reason) {
        MicrophonePermissionReason.VOICE -> R.string.mic_permission_recovery_voice_body
        MicrophonePermissionReason.DICTATION -> R.string.mic_permission_recovery_dictation_body
    }
    ThemedAlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.MicOff,
                contentDescription = null,
            )
        },
        title = {
            Text(text = stringResource(titleRes))
        },
        text = {
            Text(text = stringResource(bodyRes))
        },
        confirmButton = {
            ThemedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                    .testTag("mic_permission_open_settings_button"),
            ) {
                Text(text = stringResource(R.string.mic_permission_recovery_open_settings))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                    .testTag("mic_permission_dismiss_button"),
            ) {
                Text(text = stringResource(R.string.mic_permission_recovery_cancel))
            }
        },
        modifier = Modifier.testTag("mic_permission_recovery_dialog"),
    )
}
