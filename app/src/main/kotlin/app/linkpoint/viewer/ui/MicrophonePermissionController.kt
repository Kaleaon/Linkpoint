package app.linkpoint.viewer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VideocamOff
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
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
 * `RECORD_AUDIO` has been permanently denied on Android 10–17.
 */
enum class MicrophonePermissionReason {
    VOICE,
    DICTATION,
    SOUND_UPLOAD,
}

/**
 * Context-specific explanation shown in the camera permission recovery dialog when
 * `CAMERA` has been permanently denied on Android 10–17.
 */
enum class CameraPermissionReason {
    TEXTURE_CAPTURE,
    POSE_CAPTURE,
}

internal enum class RuntimePermissionAction {
    GRANTED,
    REQUEST_RUNTIME_PERMISSION,
    SHOW_SETTINGS_RECOVERY,
}

internal typealias MicrophonePermissionAction = RuntimePermissionAction

private data class PendingPermissionRequest(
    val onGranted: () -> Unit,
    val onDenied: () -> Unit,
)

internal data class RuntimePermissionRecoveryConfig(
    val icon: ImageVector,
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
    val dialogTag: String,
    val openSettingsTag: String,
    val dismissTag: String,
)

internal fun microphoneRecoveryConfig(
    reason: MicrophonePermissionReason,
): RuntimePermissionRecoveryConfig = RuntimePermissionRecoveryConfig(
    icon = Icons.Filled.MicOff,
    titleRes = when (reason) {
        MicrophonePermissionReason.VOICE -> R.string.mic_permission_recovery_voice_title
        MicrophonePermissionReason.DICTATION -> R.string.mic_permission_recovery_dictation_title
        MicrophonePermissionReason.SOUND_UPLOAD -> R.string.mic_permission_recovery_sound_upload_title
    },
    bodyRes = when (reason) {
        MicrophonePermissionReason.VOICE -> R.string.mic_permission_recovery_voice_body
        MicrophonePermissionReason.DICTATION -> R.string.mic_permission_recovery_dictation_body
        MicrophonePermissionReason.SOUND_UPLOAD -> R.string.mic_permission_recovery_sound_upload_body
    },
    dialogTag = "mic_permission_recovery_dialog",
    openSettingsTag = "mic_permission_open_settings_button",
    dismissTag = "mic_permission_dismiss_button",
)

internal fun cameraRecoveryConfig(
    reason: CameraPermissionReason,
): RuntimePermissionRecoveryConfig = RuntimePermissionRecoveryConfig(
    icon = Icons.Filled.VideocamOff,
    titleRes = when (reason) {
        CameraPermissionReason.TEXTURE_CAPTURE -> R.string.camera_permission_recovery_texture_title
        CameraPermissionReason.POSE_CAPTURE -> R.string.camera_permission_recovery_pose_title
    },
    bodyRes = when (reason) {
        CameraPermissionReason.TEXTURE_CAPTURE -> R.string.camera_permission_recovery_texture_body
        CameraPermissionReason.POSE_CAPTURE -> R.string.camera_permission_recovery_pose_body
    },
    dialogTag = "camera_permission_recovery_dialog",
    openSettingsTag = "camera_permission_open_settings_button",
    dismissTag = "camera_permission_dismiss_button",
)

/**
 * Pure decision helper determining whether a runtime permission (`CAMERA`, `RECORD_AUDIO`, etc.)
 * is already granted, eligible for the standard runtime permission prompt, or permanently denied
 * (requiring Android App Settings).
 */
internal fun resolveRuntimePermissionAction(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): RuntimePermissionAction = when {
    isGranted -> RuntimePermissionAction.GRANTED
    !alreadyRequested || shouldShowRationale -> RuntimePermissionAction.REQUEST_RUNTIME_PERMISSION
    else -> RuntimePermissionAction.SHOW_SETTINGS_RECOVERY
}

/**
 * Returns `true` when a runtime permission is permanently denied (not granted, previously
 * requested, and Android will no longer display the runtime permission prompt).
 */
internal fun isRuntimePermissionPermanentlyDenied(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): Boolean = resolveRuntimePermissionAction(
    isGranted = isGranted,
    alreadyRequested = alreadyRequested,
    shouldShowRationale = shouldShowRationale,
) == RuntimePermissionAction.SHOW_SETTINGS_RECOVERY

/**
 * Backward-compatible alias for [resolveRuntimePermissionAction].
 */
internal fun resolveMicrophonePermissionAction(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): MicrophonePermissionAction = resolveRuntimePermissionAction(
    isGranted = isGranted,
    alreadyRequested = alreadyRequested,
    shouldShowRationale = shouldShowRationale,
)

/**
 * Backward-compatible alias for [isRuntimePermissionPermanentlyDenied].
 */
internal fun isMicrophonePermissionPermanentlyDenied(
    isGranted: Boolean,
    alreadyRequested: Boolean,
    shouldShowRationale: Boolean,
): Boolean = isRuntimePermissionPermanentlyDenied(
    isGranted = isGranted,
    alreadyRequested = alreadyRequested,
    shouldShowRationale = shouldShowRationale,
)

internal fun hasRuntimePermission(
    context: Context,
    permission: String,
): Boolean = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun shouldShowRuntimePermissionRationale(
    context: Context,
    permission: String,
): Boolean {
    val activity = context.findActivity() ?: return false
    return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

internal fun hasRecordAudioPermission(context: Context): Boolean = hasRuntimePermission(
    context = context,
    permission = Manifest.permission.RECORD_AUDIO,
)

internal fun shouldShowRecordAudioRationale(context: Context): Boolean = shouldShowRuntimePermissionRationale(
    context = context,
    permission = Manifest.permission.RECORD_AUDIO,
)

internal fun hasCameraPermission(context: Context): Boolean = hasRuntimePermission(
    context = context,
    permission = Manifest.permission.CAMERA,
)

internal fun shouldShowCameraRationale(context: Context): Boolean = shouldShowRuntimePermissionRationale(
    context = context,
    permission = Manifest.permission.CAMERA,
)

internal fun hasCameraHardware(context: Context): Boolean = context.packageManager.hasSystemFeature(
    PackageManager.FEATURE_CAMERA_ANY,
)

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
 * Shared runtime permission requester returned by [rememberRuntimePermissionRequester],
 * [rememberMicrophonePermissionRequester], and [rememberCameraPermissionRequester].
 */
class RuntimePermissionRequester internal constructor(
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

typealias MicrophonePermissionRequester = RuntimePermissionRequester
typealias CameraPermissionRequester = RuntimePermissionRequester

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
    return rememberRuntimePermissionRequester(
        recoveryConfig = microphoneRecoveryConfig(reason),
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
): MicrophonePermissionRequester = rememberRuntimePermissionRequester(
    recoveryConfig = microphoneRecoveryConfig(reason),
    hasRequestedPermission = hasRequestedPermission,
    markPermissionRequested = markPermissionRequested,
    checkPermission = checkPermission,
    shouldShowRationale = shouldShowRationale,
    launchPermissionRequest = launchPermissionRequest,
    openSettings = openSettings,
)

/**
 * Creates a shared Compose controller for `CAMERA` requests backed by [ViewerHost]'s persisted
 * camera permission request flag.
 */
@Composable
fun rememberCameraPermissionRequester(
    host: ViewerHost,
    reason: CameraPermissionReason,
): CameraPermissionRequester = rememberCameraPermissionRequester(
    reason = reason,
    hasRequestedPermission = { host.hasRequestedCameraPermission() },
    markPermissionRequested = { host.markCameraPermissionRequested() },
)

/**
 * Creates a shared Compose controller for `CAMERA` requests using explicit persistence callbacks
 * (for composables like `PoseCaptureDialog` that may be composed standalone without a [ViewerHost]).
 */
@Composable
fun rememberCameraPermissionRequester(
    reason: CameraPermissionReason,
    hasRequestedPermission: () -> Boolean,
    markPermissionRequested: () -> Unit,
    checkPermissionOverride: (() -> Boolean)? = null,
): CameraPermissionRequester {
    val context = LocalContext.current
    var onResultCallback by remember { mutableStateOf<(Boolean) -> Unit>({}) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        onResultCallback(granted)
    }
    return rememberRuntimePermissionRequester(
        recoveryConfig = cameraRecoveryConfig(reason),
        hasRequestedPermission = hasRequestedPermission,
        markPermissionRequested = markPermissionRequested,
        checkPermission = checkPermissionOverride ?: { hasCameraPermission(context) },
        shouldShowRationale = { shouldShowCameraRationale(context) },
        launchPermissionRequest = { onResult ->
            onResultCallback = onResult
            permissionLauncher.launch(Manifest.permission.CAMERA)
        },
        openSettings = { launchAppDetailsSettings(context) },
    )
}

@Composable
internal fun rememberCameraPermissionRequester(
    reason: CameraPermissionReason,
    hasRequestedPermission: () -> Boolean,
    markPermissionRequested: () -> Unit,
    checkPermission: () -> Boolean,
    shouldShowRationale: () -> Boolean,
    launchPermissionRequest: ((Boolean) -> Unit) -> Unit,
    openSettings: () -> Boolean,
): CameraPermissionRequester = rememberRuntimePermissionRequester(
    recoveryConfig = cameraRecoveryConfig(reason),
    hasRequestedPermission = hasRequestedPermission,
    markPermissionRequested = markPermissionRequested,
    checkPermission = checkPermission,
    shouldShowRationale = shouldShowRationale,
    launchPermissionRequest = launchPermissionRequest,
    openSettings = openSettings,
)

@Composable
internal fun rememberRuntimePermissionRequester(
    recoveryConfig: RuntimePermissionRecoveryConfig,
    hasRequestedPermission: () -> Boolean,
    markPermissionRequested: () -> Unit,
    checkPermission: () -> Boolean,
    shouldShowRationale: () -> Boolean,
    launchPermissionRequest: ((Boolean) -> Unit) -> Unit,
    openSettings: () -> Boolean,
): RuntimePermissionRequester {
    var pendingRequest by remember { mutableStateOf<PendingPermissionRequest?>(null) }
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
        val permanentlyDenied = isRuntimePermissionPermanentlyDenied(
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
        RuntimePermissionRecoveryDialog(
            config = recoveryConfig,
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
        RuntimePermissionRequester(
            checkPermission = { currentCheckPermission() },
            requestPermission = { onGranted, onDenied ->
                val action = resolveRuntimePermissionAction(
                    isGranted = currentCheckPermission(),
                    alreadyRequested = currentHasRequestedPermission(),
                    shouldShowRationale = currentShouldShowRationale(),
                )
                when (action) {
                    RuntimePermissionAction.GRANTED -> {
                        pendingRequest = null
                        showRecoveryDialog = false
                        awaitingSettingsResume = false
                        onGranted()
                    }

                    RuntimePermissionAction.REQUEST_RUNTIME_PERMISSION -> {
                        pendingRequest = PendingPermissionRequest(
                            onGranted = onGranted,
                            onDenied = onDenied,
                        )
                        showRecoveryDialog = false
                        awaitingSettingsResume = false
                        currentMarkPermissionRequested()
                        currentLaunchPermissionRequest(::handlePermissionResult)
                    }

                    RuntimePermissionAction.SHOW_SETTINGS_RECOVERY -> {
                        pendingRequest = PendingPermissionRequest(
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
internal fun RuntimePermissionRecoveryDialog(
    config: RuntimePermissionRecoveryConfig,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    ThemedAlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = config.icon,
                contentDescription = null,
            )
        },
        title = {
            Text(text = stringResource(config.titleRes))
        },
        text = {
            Text(text = stringResource(config.bodyRes))
        },
        confirmButton = {
            ThemedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .defaultMinSize(minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT)
                    .testTag(config.openSettingsTag),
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
                    .testTag(config.dismissTag),
            ) {
                Text(text = stringResource(R.string.mic_permission_recovery_cancel))
            }
        },
        modifier = Modifier.testTag(config.dialogTag),
    )
}

@Composable
internal fun MicrophonePermissionRecoveryDialog(
    reason: MicrophonePermissionReason,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    RuntimePermissionRecoveryDialog(
        config = microphoneRecoveryConfig(reason),
        onOpenSettings = onOpenSettings,
        onDismiss = onDismiss,
    )
}
