package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import app.linkpoint.viewer.ui.qr.ScannedLocalRegionConfirmDialog
import app.linkpoint.viewer.ui.qr.rememberQrScannerLauncher
import kotlinx.coroutines.launch

@Composable
internal fun AddCustomGridDialog(
    onDismiss: () -> Unit,
    onAddGrid: suspend (rawUri: String, nickname: String) -> Unit,
    initialUri: String = "",
    initialLabel: String = "",
    onApplyScannedInviteCode: (String) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var uriText by rememberSaveable(initialUri) { mutableStateOf(initialUri) }
    var nicknameText by rememberSaveable(initialLabel) { mutableStateOf(initialLabel) }
    var probing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingLocalRegionConfirm by remember { mutableStateOf<PairingPayload.LocalRegion?>(null) }

    val launchGridQrScanner = rememberQrScannerLauncher(
        onPayloadScanned = { payload ->
            when (payload) {
                is PairingPayload.LocalRegion -> {
                    errorMessage = null
                    pendingLocalRegionConfirm = payload
                }

                else -> {
                    errorMessage = context.getString(R.string.qr_scan_error_unrecognized)
                }
            }
        },
        onScanError = { message ->
            errorMessage = message
        },
    )

    pendingLocalRegionConfirm?.let { scanned ->
        ScannedLocalRegionConfirmDialog(
            payload = scanned,
            onConfirm = {
                uriText = scanned.loginUrl
                nicknameText = scanned.label ?: "Local Region"
                onApplyScannedInviteCode(scanned.inviteCode)
                errorMessage = null
                pendingLocalRegionConfirm = null
            },
            onDismiss = { pendingLocalRegionConfirm = null },
        )
    }

    ThemedDialog(
        title = stringResource(R.string.shell_login_add_custom_grid_2),
        onDismissRequest = { if (!probing) onDismiss() },
        confirmButton = {
            ThemedButton(
                enabled = !probing && uriText.isNotBlank(),
                onClick = {
                    probing = true
                    errorMessage = null
                    scope.launch {
                        try {
                            onAddGrid(uriText, nicknameText)
                        } catch (e: IllegalArgumentException) {
                            errorMessage = e.message ?: context.getString(R.string.shell_login_invalid_uri_error)
                        } catch (e: Exception) {
                            errorMessage = e.message ?: context.getString(R.string.shell_login_add_grid_failed_error)
                        } finally {
                            probing = false
                        }
                    }
                },
                modifier = Modifier.testTag("custom_grid_confirm"),
            ) {
                Text(stringResource(R.string.shell_login_add_grid))
            }
        },
        dismissButton = {
            ThemedButton(
                enabled = !probing,
                onClick = onDismiss,
                modifier = Modifier.testTag("custom_grid_cancel"),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
    ) {
        Text(
            stringResource(R.string.shell_login_enter_an_opensim_login_uri),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedButton(
            onClick = launchGridQrScanner,
            enabled = !probing,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("custom_grid_scan_qr_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.QrCodeScanner,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.qr_action_scan))
        }
        ThemedTextField(
            value = uriText,
            onValueChange = {
                uriText = it
                errorMessage = null
            },
            label = { Text(stringResource(R.string.shell_login_login_uri)) },
            placeholder = { Text(stringResource(R.string.shell_login_http_grid_example_org_8002)) },
            singleLine = true,
            enabled = !probing,
            isError = errorMessage != null,
            supportingText = errorMessage?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier
                            .testTag("custom_grid_error")
                            .linkpointAssertiveAlert(),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .linkpointFieldError(errorMessage)
                .testTag("custom_grid_uri_input"),
        )
        ThemedTextField(
            value = nicknameText,
            onValueChange = { nicknameText = it },
            label = { Text(stringResource(R.string.shell_login_grid_label_optional)) },
            singleLine = true,
            enabled = !probing,
            modifier = Modifier.fillMaxWidth().testTag("custom_grid_label_input"),
        )
        if (probing) {
            val checkingLabel = stringResource(R.string.shell_login_checking_grid_info)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.linkpointPoliteStatus(checkingLabel, mergeDescendants = true),
            ) {
                CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                Text(checkingLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
