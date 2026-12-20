package app.linkpoint.viewer.ui.qr

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.nfc.NfcAdapter
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.viewer.DefaultNfcAvailabilityChecker
import app.linkpoint.viewer.NfcAvailabilityChecker
import app.linkpoint.viewer.NfcPairingHelper
import app.linkpoint.viewer.NfcWriteResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus

/** ISO/IEC 18004 high-contrast QR quiet zone and dark module colors, invariant across Ktheme palettes. */
private val QrQuietZoneBackground = Color(0xFFFFFFFF) // guardrail-allow-hardcoded-color: ISO/IEC 18004 QR quiet zone requires pure white
private val QrModuleForeground = Color(0xFF000000) // guardrail-allow-hardcoded-color: ISO/IEC 18004 QR modules require pure black

/** A single monospace key-value row shown in [QrPairingSheet]'s summary card. */
data class QrSummaryRow(
    val label: String,
    val value: String,
)

/**
 * Reusable modal bottom sheet for displaying scannable Linkpoint QR codes (SLURLs, LAN Local
 * Region invites, and MCP client configs).
 *
 * Visual design:
 * - Adapts chrome to Ktheme [MaterialTheme.colorScheme] and [LocalLinkpointLook.current.panelShape].
 * - Always renders the QR matrix on a pure [Color.White] quiet-zone frame with [Color.Black]
 *   modules so it remains scannable across all light and dark Ktheme palettes.
 * - Enables [WindowManager.LayoutParams.FLAG_SECURE] on both the modal sheet window and host
 *   Activity window whenever [isSensitive] is `true`, and restores the prior window flag on
 *   dismissal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrPairingSheet(
    title: String,
    qrPayload: String?,
    summaryRows: List<QrSummaryRow>,
    isSensitive: Boolean,
    copyActionLabel: String,
    onCopyClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    showSecretsToggle: Boolean = false,
    includeSecretsChecked: Boolean = false,
    onIncludeSecretsChange: ((Boolean) -> Unit)? = null,
    onScanQrClick: (() -> Unit)? = null,
    nfcAvailabilityChecker: NfcAvailabilityChecker = DefaultNfcAvailabilityChecker,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val panelShape = look.panelShape
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showSecretsWarningDialog by remember { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }
    var waitingForNfcTag by remember { mutableStateOf(false) }
    var nfcStatusMessage by remember { mutableStateOf<String?>(null) }
    var nfcStatusIsError by remember { mutableStateOf(false) }
    val secretsSwitchFocusRequester = remember { FocusRequester() }
    val warningFocusRequester = remember { FocusRequester() }
    val nfcAvailable = remember(context, nfcAvailabilityChecker) {
        nfcAvailabilityChecker.isNfcAvailable(context)
    }

    DisposableEffect(waitingForNfcTag, qrPayload, context, lifecycleOwner) {
        val activity = context.findActivity()
        val adapter = if (waitingForNfcTag) {
            runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
        } else {
            null
        }
        val payloadToWrite = qrPayload
        if (!waitingForNfcTag || activity == null || adapter == null || payloadToWrite == null) {
            return@DisposableEffect onDispose {}
        }

        var readerModeEnabled = false

        fun enableReaderMode() {
            if (readerModeEnabled) return
            val enabled = runCatching {
                adapter.enableReaderMode(
                    activity,
                    { tag ->
                        val result = NfcPairingHelper.writeUriToTag(tag, payloadToWrite)
                        activity.runOnUiThread {
                            waitingForNfcTag = false
                            when (result) {
                                NfcWriteResult.Success -> {
                                    nfcStatusIsError = false
                                    nfcStatusMessage = context.getString(R.string.qr_nfc_write_success)
                                }

                                NfcWriteResult.InvalidPayload -> {
                                    nfcStatusIsError = true
                                    nfcStatusMessage = context.getString(R.string.qr_nfc_error_invalid_payload)
                                }

                                NfcWriteResult.TagNotWritable -> {
                                    nfcStatusIsError = true
                                    nfcStatusMessage = context.getString(R.string.qr_nfc_error_not_writable)
                                }

                                is NfcWriteResult.TagTooSmall -> {
                                    nfcStatusIsError = true
                                    nfcStatusMessage = context.resources.getQuantityString(
                                        R.plurals.qr_nfc_error_too_small,
                                        result.requiredBytes,
                                        result.requiredBytes,
                                        result.maxBytes,
                                    )
                                }

                                is NfcWriteResult.IoError -> {
                                    nfcStatusIsError = true
                                    nfcStatusMessage = context.getString(R.string.qr_nfc_error_failed, result.message)
                                }
                            }
                        }
                    },
                    NfcPairingHelper.READER_MODE_FLAGS,
                    null,
                )
            }.isSuccess
            if (enabled) {
                readerModeEnabled = true
            }
        }

        fun disableReaderMode() {
            if (!readerModeEnabled) return
            readerModeEnabled = false
            val _ = runCatching { adapter.disableReaderMode(activity) }
        }

        val lifecycle = lifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> enableReaderMode()
                Lifecycle.Event.ON_PAUSE -> disableReaderMode()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            enableReaderMode()
        }

        onDispose {
            lifecycle.removeObserver(observer)
            disableReaderMode()
        }
    }

    LaunchedEffect(showSecretsWarningDialog) {
        if (showSecretsWarningDialog) {
            val _ = runCatching { warningFocusRequester.requestFocus() }
        }
    }

    val qrMatrix = remember(qrPayload) { qrPayload?.let(QrCodeCodec::encodeQrMatrix) }
    val qrCd = stringResource(R.string.qr_code_content_description, title)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = title,
        closeTestTag = "qr_sheet_close_button",
        closeContentDescription = stringResource(R.string.qr_action_close),
        scrollableBody = true,
        modifier = modifier.testTag("qr_pairing_sheet"),
    ) {
        SecureWindowEffect(enabled = isSensitive)

        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Centered QR code inside a pure-white quiet-zone frame
            Box(
                modifier =
                Modifier
                    .clip(MaterialTheme.shapes.medium)
                    .background(QrQuietZoneBackground)
                    .padding(16.dp)
                    .testTag("qr_white_quiet_zone"),
                contentAlignment = Alignment.Center,
            ) {
                if (qrMatrix != null) {
                    QrMatrixCanvas(
                        matrix = qrMatrix,
                        size = 184.dp,
                        contentDescriptionText = qrCd,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.qr_encode_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = QrModuleForeground,
                        modifier =
                        Modifier
                            .padding(16.dp)
                            .linkpointPoliteStatus()
                            .testTag("qr_encode_error"),
                    )
                }
            }

            // Screen-capture lock notice when secrets are displayed
            if (isSensitive) {
                ThemedSurface(
                    role = ThemedSurfaceRole.PANEL,
                    shape = panelShape,
                    containerColor = cs.surfaceContainer,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(mergeDescendants = true)
                        .testTag("qr_secure_notice"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.qr_screen_capture_blocked),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            // Optional default-off secret token toggle (MCP pairing)
            if (showSecretsToggle && onIncludeSecretsChange != null) {
                val includeSecretsTitle = stringResource(R.string.qr_mcp_include_secrets_title)
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = includeSecretsTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.qr_mcp_include_secrets_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    ThemedSwitch(
                        checked = includeSecretsChecked,
                        modifier =
                        Modifier
                            .focusRequester(secretsSwitchFocusRequester)
                            .semantics { contentDescription = includeSecretsTitle }
                            .testTag("qr_include_secrets_switch"),
                        onCheckedChange = { checked ->
                            if (checked) {
                                showSecretsWarningDialog = true
                            } else {
                                showSecretsWarningDialog = false
                                onIncludeSecretsChange(false)
                            }
                        },
                    )
                }

                if (showSecretsWarningDialog) {
                    ThemedSurface(
                        role = ThemedSurfaceRole.PANEL,
                        shape = panelShape,
                        containerColor = cs.subtleContainerTint(ContainerTone.ERROR),
                        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.error),
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(warningFocusRequester)
                            .linkpointFocusable(shape = panelShape)
                            .linkpointAssertiveAlert()
                            .testTag("qr_secrets_warning_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.qr_mcp_secrets_warning_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cs.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.qr_mcp_secrets_warning_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            ) {
                                ThemedButton(
                                    onClick = {
                                        showSecretsWarningDialog = false
                                        val _ = runCatching { secretsSwitchFocusRequester.requestFocus() }
                                    },
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("qr_secrets_warning_cancel"),
                                ) {
                                    Text(stringResource(R.string.shell_login_cancel))
                                }
                                ThemedButton(
                                    onClick = {
                                        showSecretsWarningDialog = false
                                        onIncludeSecretsChange(true)
                                        val _ = runCatching { secretsSwitchFocusRequester.requestFocus() }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("qr_secrets_warning_confirm"),
                                ) {
                                    Text(stringResource(R.string.qr_mcp_secrets_warning_confirm))
                                }
                            }
                        }
                    }
                }
            }

            // Monospace summary card
            if (summaryRows.isNotEmpty()) {
                ThemedSurface(
                    role = ThemedSurfaceRole.PANEL,
                    shape = panelShape,
                    containerColor = cs.surface,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("qr_summary_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        summaryRows.forEachIndexed { index, row ->
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {}
                                    .testTag("qr_summary_row_$index"),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = row.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                                Text(
                                    text = row.value,
                                    style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = cs.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            // Bottom 48dp action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = {
                        onCopyClick()
                        copiedFeedback = true
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .then(if (copiedFeedback) Modifier.linkpointPoliteStatus() else Modifier)
                        .testTag("qr_sheet_copy_button"),
                ) {
                    Text(
                        text =
                        if (copiedFeedback) {
                            stringResource(R.string.qr_copied_notice)
                        } else {
                            copyActionLabel
                        },
                    )
                }

                if (onScanQrClick != null) {
                    ThemedButton(
                        onClick = {
                            onDismiss()
                            onScanQrClick()
                        },
                        modifier =
                        Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("qr_sheet_scan_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.qr_action_scan))
                    }
                }
            }

            // Optional NFC tag write controls (shown only when device exposes NfcAdapter)
            if (nfcAvailable && qrPayload != null) {
                if (waitingForNfcTag) {
                    ThemedSurface(
                        role = ThemedSurfaceRole.PANEL,
                        shape = panelShape,
                        containerColor = cs.surfaceContainer,
                        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointPoliteStatus(mergeDescendants = true)
                            .testTag("qr_nfc_waiting_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Nfc,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.qr_nfc_waiting_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = cs.onSurface,
                                )
                            }
                            Text(
                                text = stringResource(R.string.qr_nfc_waiting_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                ThemedButton(
                                    onClick = { waitingForNfcTag = false },
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("qr_nfc_waiting_cancel"),
                                ) {
                                    Text(stringResource(R.string.shell_login_cancel))
                                }
                            }
                        }
                    }
                } else {
                    ThemedButton(
                        onClick = {
                            val adapter = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
                            if (adapter != null && !adapter.isEnabled) {
                                nfcStatusIsError = true
                                nfcStatusMessage = context.getString(R.string.qr_nfc_error_disabled)
                            } else {
                                nfcStatusIsError = false
                                nfcStatusMessage = null
                                waitingForNfcTag = true
                            }
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("qr_sheet_write_nfc_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Nfc,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.qr_action_write_nfc))
                    }
                }

                nfcStatusMessage?.let { statusText ->
                    ThemedSurface(
                        role = ThemedSurfaceRole.PANEL,
                        shape = panelShape,
                        containerColor = if (nfcStatusIsError) cs.subtleContainerTint(ContainerTone.ERROR) else cs.surfaceContainer,
                        border = if (nfcStatusIsError) {
                            BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.error)
                        } else {
                            null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (nfcStatusIsError) {
                                    Modifier.linkpointAssertiveAlert()
                                } else {
                                    Modifier.linkpointPoliteStatus()
                                },
                            )
                            .testTag("qr_nfc_status_banner"),
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (nfcStatusIsError) cs.error else cs.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Confirmation dialog shown after scanning a LAN Local Region QR code so the user explicitly
 * reviews the login URL and 8-digit invite code before pre-filling the custom grid form.
 */
@Composable
fun ScannedLocalRegionConfirmDialog(
    payload: PairingPayload.LocalRegion,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    ThemedDialog(
        title = stringResource(R.string.qr_scan_confirm_local_region_title),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = onConfirm,
                modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("qr_local_region_confirm_button"),
            ) {
                Text(stringResource(R.string.qr_scan_confirm_apply))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier =
                Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("qr_local_region_cancel_button"),
            ) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.qr_scan_confirm_local_region_body),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedSurface(
            role = ThemedSurfaceRole.PANEL,
            shape = look.panelShape,
            containerColor = cs.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.qr_summary_login_url),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                Text(
                    text = payload.loginUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurface,
                )
                Text(
                    text = stringResource(R.string.qr_summary_invite_code),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                Text(
                    text = payload.inviteCode,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurface,
                )
            }
        }
    }
}

@Composable
private fun QrMatrixCanvas(
    matrix: QrMatrix,
    size: Dp,
    contentDescriptionText: String,
) {
    Canvas(
        modifier =
        Modifier
            .size(size)
            .semantics { contentDescription = contentDescriptionText }
            .testTag("qr_matrix_canvas"),
    ) {
        drawRect(color = QrQuietZoneBackground)
        val cellW = this.size.width / matrix.size.toFloat()
        val cellH = this.size.height / matrix.size.toFloat()
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    drawRect(
                        color = QrModuleForeground,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f),
                    )
                }
            }
        }
    }
}

/**
 * Sets [WindowManager.LayoutParams.FLAG_SECURE] on both the host Activity window and any enclosing
 * modal dialog window while [enabled] is `true`, restoring each window's previous `FLAG_SECURE`
 * bit cleanly on dispose or when [enabled] toggles off.
 */
@Composable
internal fun SecureWindowEffect(enabled: Boolean) {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(enabled, view, context) {
        val windows =
            buildList<Window> {
                (view.parent as? DialogWindowProvider)?.window?.let(::add)
                context.findActivity()?.window?.let { hostWindow ->
                    if (none { it === hostWindow }) add(hostWindow)
                }
            }
        val previousStates =
            windows.map { window ->
                val hadSecure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                window to hadSecure
            }
        onDispose {
            if (enabled) {
                for ((window, hadSecure) in previousStates) {
                    if (!hadSecure) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
