package app.linkpoint.viewer.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedAlertDialog

/**
 * Root-level self-update UI: runs the throttled automatic check once per
 * composition (i.e. per launch) and pops the update dialog whenever
 * [UpdateController] reports one. All colours, shapes, and type come from
 * the active Linkpoint theme — nothing is hardcoded here.
 */
@Composable
fun UpdateGate(host: ViewerHost) {
    UpdateGate(controller = host.updates)
}

@Composable
internal fun UpdateGate(
    controller: UpdateController,
    runAutoCheck: Boolean = true,
) {
    val state by controller.state.collectAsState()

    if (runAutoCheck) {
        LaunchedEffect(Unit) { controller.checkAuto() }
    }

    when (val s = state) {
        is UpdateUiState.Available -> ThemedAlertDialog(
            onDismissRequest = { controller.dismiss() },
            title = { Text(stringResource(R.string.shell_update_available_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.shell_update_ready_to_install, s.release.tag),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val name = s.release.name
                    if (!name.isNullOrBlank() && name != s.release.tag) {
                        Text(name, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        stringResource(R.string.shell_update_available_body, s.currentVersionName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { controller.downloadAndInstall(s.release) },
                    modifier = Modifier.testTag("update_now_button"),
                ) { Text(stringResource(R.string.shell_update_now)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = { controller.skip(s.release) },
                        modifier = Modifier.testTag("update_skip_button"),
                    ) { Text(stringResource(R.string.shell_update_skip_version)) }
                    TextButton(
                        onClick = { controller.dismiss() },
                        modifier = Modifier.testTag("update_later_button"),
                    ) { Text(stringResource(R.string.shell_update_later)) }
                }
            },
            modifier = Modifier.testTag("update_available_dialog"),
        )

        is UpdateUiState.Downloading -> ThemedAlertDialog(
            onDismissRequest = { /* a download in flight is not dismissible */ },
            canDismiss = false,
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
            title = { Text(stringResource(R.string.shell_update_downloading_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.total > 0) {
                        LinearProgressIndicator(
                            progress = { s.fraction },
                            modifier = Modifier.fillMaxWidth().testTag("update_progress"),
                        )
                        Text(
                            stringResource(R.string.shell_update_downloading_progress, s.percent, s.release.tag),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            stringResource(R.string.shell_update_downloading_indeterminate, s.release.tag),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = {}, enabled = false) { Text(stringResource(R.string.shell_update_please_wait)) }
            },
            modifier = Modifier.testTag("update_downloading_dialog"),
        )

        is UpdateUiState.ReadyToInstall -> ThemedAlertDialog(
            onDismissRequest = { controller.dismiss() },
            title = { Text(stringResource(R.string.shell_update_ready_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.shell_update_ready_to_install, s.release.tag),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val name = s.release.name
                    if (!name.isNullOrBlank() && name != s.release.tag) {
                        Text(name, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        stringResource(R.string.shell_update_ready_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { controller.installReady() },
                    modifier = Modifier.testTag("update_ready_install_button"),
                ) { Text(stringResource(R.string.shell_update_install)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = { controller.skip(s.release) },
                        modifier = Modifier.testTag("update_ready_skip_button"),
                    ) { Text(stringResource(R.string.shell_update_skip_version)) }
                    TextButton(
                        onClick = { controller.dismiss() },
                        modifier = Modifier.testTag("update_ready_later_button"),
                    ) { Text(stringResource(R.string.shell_update_later)) }
                }
            },
            modifier = Modifier.testTag("update_ready_dialog"),
        )

        is UpdateUiState.NeedsInstallPermission -> ThemedAlertDialog(
            onDismissRequest = { controller.dismiss() },
            title = { Text(stringResource(R.string.shell_update_permission_title)) },
            text = {
                Text(
                    stringResource(R.string.shell_update_permission_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = { controller.openInstallSettings() },
                    modifier = Modifier.testTag("update_open_settings_button"),
                ) { Text(stringResource(R.string.shell_update_open_settings)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = { controller.retryInstall() },
                        modifier = Modifier.testTag("update_install_button"),
                    ) { Text(stringResource(R.string.shell_update_install)) }
                    TextButton(
                        onClick = { controller.dismiss() },
                        modifier = Modifier.testTag("update_permission_later_button"),
                    ) { Text(stringResource(R.string.shell_update_later)) }
                }
            },
            modifier = Modifier.testTag("update_permission_dialog"),
        )

        is UpdateUiState.Failed -> ThemedAlertDialog(
            onDismissRequest = { controller.dismiss() },
            title = { Text(stringResource(R.string.shell_update_failed_title)) },
            text = {
                Text(
                    s.message.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            },
            confirmButton = {
                Button(
                    onClick = { controller.retry() },
                    modifier = Modifier.testTag("update_retry_button"),
                ) { Text(stringResource(R.string.shell_update_retry)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { controller.dismiss() },
                    modifier = Modifier.testTag("update_dismiss_button"),
                ) { Text(stringResource(R.string.shell_update_dismiss)) }
            },
            modifier = Modifier.testTag("update_failed_dialog"),
        )

        else -> Unit // Idle / Checking / UpToDate: no popup; Settings shows inline status.
    }
}

/**
 * Settings-row controls for the manual path: a "Check for updates" button
 * (ignores the auto-check throttle) plus the inline up-to-date / checking
 * line. An available update surfaces through [UpdateGate]'s popup.
 */
@Composable
fun UpdateSettingsRow(host: ViewerHost) {
    val controller = host.updates
    val state by controller.state.collectAsState()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedButton(
            onClick = { controller.checkManual() },
            enabled = state !is UpdateUiState.Checking && state !is UpdateUiState.Downloading,
            modifier = Modifier.testTag("settings_check_updates"),
        ) { Text(stringResource(R.string.shell_update_check_for_updates)) }
        when (val s = state) {
            is UpdateUiState.Checking -> Text(
                stringResource(R.string.shell_update_checking),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            is UpdateUiState.UpToDate -> Text(
                stringResource(R.string.shell_update_up_to_date, s.versionName),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_up_to_date"),
            )

            else -> Unit
        }
    }
}
