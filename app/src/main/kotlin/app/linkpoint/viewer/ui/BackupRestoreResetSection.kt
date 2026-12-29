package app.linkpoint.viewer.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.SafDocumentReadResult
import app.linkpoint.viewer.data.SafDocumentReader
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupDocument
import app.linkpoint.viewer.data.SettingsBackupError
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedCheckboxRow
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Categorized settings backup, previewed selective restore, and scoped/global reset panel
 * mounted inside [SettingsScreen] (accessible both pre-login and during an active session).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupRestoreResetSection(
    host: ViewerHost,
    accentColor: Color,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    collapseToggleTestTag: String? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val activeLayout = LocalLinkpointLayout.current
    val buttonShape = SettingsThemeStyle.buttonShape(activeLayout)
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack

    var statusBanner by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    val autoBackupSettingsEnabled by host.autoBackupSettingsEnabled.collectAsState()

    // Export state
    var showExportSheet by remember { mutableStateOf(false) }
    var exportSelectedCategories by remember { mutableStateOf(SettingsCategory.entries.toSet()) }
    var pendingExportJson by remember { mutableStateOf<String?>(null) }
    var pendingExportName by remember { mutableStateOf("") }

    // Restore preview state
    var pendingRestoreDoc by remember { mutableStateOf<SettingsBackupDocument?>(null) }
    var restoreSelectedCategories by remember { mutableStateOf<Set<SettingsCategory>>(emptySet()) }

    // Reset state
    var showResetSheet by remember { mutableStateOf(false) }
    var resetSelectedCategories by remember { mutableStateOf(SettingsCategory.entries.toSet()) }
    var confirmResetDialog by remember { mutableStateOf(false) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(SettingsBackupCodec.MIME_TYPE_JSON),
    ) { uri: Uri? ->
        val json = pendingExportJson
        val fileName = pendingExportName
        pendingExportJson = null
        pendingExportName = ""
        if (uri != null && json != null) {
            scope.launch {
                val writeOutcome = withContext(Dispatchers.IO) {
                    SafDocumentWriter.writeText(ctx, uri, json)
                }
                writeOutcome.fold(
                    onSuccess = {
                        statusIsError = false
                        statusBanner = ctx.getString(R.string.settings_backup_export_success, fileName)
                    },
                    onFailure = { err ->
                        statusIsError = true
                        statusBanner = ctx.getString(
                            R.string.settings_backup_export_failed,
                            err.message ?: err::class.simpleName.orEmpty(),
                        )
                    },
                )
            }
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val readResult = withContext(Dispatchers.IO) {
                    SafDocumentReader.readDocument(
                        context = ctx,
                        uri = uri,
                        maxBytes = SettingsBackupCodec.MAX_BACKUP_FILE_BYTES,
                    )
                }
                when (readResult) {
                    is SafDocumentReadResult.Success -> {
                        val raw = readResult.bytes.toString(Charsets.UTF_8)
                        when (val parsed = SettingsBackupCodec.decode(raw)) {
                            is SettingsBackupParseResult.Success -> {
                                statusIsError = false
                                statusBanner = null
                                pendingRestoreDoc = parsed.document
                                restoreSelectedCategories = parsed.document.nonEmptyCategories()
                            }

                            is SettingsBackupParseResult.Failure -> {
                                statusIsError = true
                                statusBanner = formatBackupError(ctx, parsed.error)
                            }
                        }
                    }

                    is SafDocumentReadResult.TooLarge -> {
                        val maxMb = (readResult.maxBytes / (1024L * 1024L)).coerceAtLeast(1L)
                        statusIsError = true
                        statusBanner = ctx.getString(
                            R.string.settings_backup_restore_too_large,
                            maxMb,
                        )
                    }

                    is SafDocumentReadResult.Unreadable -> {
                        statusIsError = true
                        statusBanner = ctx.getString(
                            R.string.settings_backup_restore_read_failed,
                            readResult.message,
                        )
                    }
                }
            }
        }
    }

    ThemedToolPanel(
        title = stringResource(R.string.settings_backup_panel_title),
        subtitle = stringResource(R.string.settings_backup_panel_subtitle),
        accentColor = accentColor,
        collapsible = collapsible,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        collapseToggleTestTag = collapseToggleTestTag,
        modifier = Modifier.testTag("settings_backup_restore_reset_panel"),
    ) {
        Text(
            text = stringResource(R.string.settings_backup_security_note),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )

        ThemedSwitchRow(
            title = stringResource(R.string.settings_backup_auto_backup_title),
            summary = stringResource(R.string.settings_backup_auto_backup_summary),
            checked = autoBackupSettingsEnabled,
            onCheckedChange = { host.setAutoBackupSettingsEnabled(it) },
            modifier = Modifier.testTag("settings_backup_auto_backup_toggle"),
        )

        statusBanner?.let { message ->
            ThemedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_backup_status_banner"),
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) cs.error else cs.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = {
                    exportSelectedCategories = SettingsCategory.entries.toSet()
                    showExportSheet = true
                },
                shape = buttonShape,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_backup_export_button"),
                variant = ThemedButtonVariant.TONAL,
            ) {
                Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_backup_export_button))
            }

            ThemedButton(
                onClick = {
                    val _ = openDocLauncher.safeLaunch(arrayOf(SettingsBackupCodec.MIME_TYPE_JSON, "text/plain")) {
                        statusIsError = true
                        statusBanner = ctx.getString(R.string.picker_file_unavailable)
                    }
                },
                shape = buttonShape,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_backup_restore_button"),
                variant = ThemedButtonVariant.TONAL,
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_backup_restore_button))
            }
        }

        ThemedButton(
            onClick = {
                resetSelectedCategories = SettingsCategory.entries.toSet()
                showResetSheet = true
            },
            shape = buttonShape,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_backup_reset_button"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.settings_backup_reset_button))
        }

        if (hostSnack == null) {
            LinkpointSnackbarHost(hostState = fallbackSnack)
        }
    }

    if (showExportSheet) {
        val snapshotCounts = remember(showExportSheet) {
            host.prefs.captureSettingsSnapshot().mapValues { it.value.size }
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showExportSheet = false },
            sheetState = sheetState,
            paneTitleText = stringResource(R.string.settings_backup_export_sheet_title),
            modifier = Modifier.testTag("settings_backup_export_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_export_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.settings_backup_export_sheet_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                SelectAllNoneRow(
                    onSelectAll = { exportSelectedCategories = SettingsCategory.entries.toSet() },
                    onSelectNone = { exportSelectedCategories = emptySet() },
                    buttonShape = buttonShape,
                )
                HorizontalDivider(color = cs.outlineVariant)
                for (category in SettingsCategory.entries) {
                    val count = snapshotCounts[category] ?: 0
                    val summaryText = "${stringResource(category.summaryRes)} · ${
                        pluralStringResource(R.plurals.settings_backup_entry_count, count, count)
                    }"
                    ThemedCheckboxRow(
                        title = stringResource(category.titleRes),
                        summary = summaryText,
                        checked = category in exportSelectedCategories,
                        onCheckedChange = { checked ->
                            exportSelectedCategories = if (checked) {
                                exportSelectedCategories + category
                            } else {
                                exportSelectedCategories - category
                            }
                        },
                        modifier = Modifier.testTag("settings_backup_export_cat_${category.wireKey}"),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { showExportSheet = false },
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.settings_backup_cancel))
                    }
                    ThemedButton(
                        onClick = {
                            val selected = exportSelectedCategories
                            showExportSheet = false
                            val suggestedName = SettingsBackupCodec.defaultBackupFileName()
                            pendingExportName = suggestedName
                            pendingExportJson = host.exportSettingsBackupJson(selected)
                            val _ = createDocLauncher.safeLaunch(suggestedName) {
                                pendingExportJson = null
                                pendingExportName = ""
                                statusIsError = true
                                statusBanner = ctx.getString(R.string.picker_file_unavailable)
                            }
                        },
                        enabled = exportSelectedCategories.isNotEmpty(),
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_backup_export_confirm_button"),
                    ) {
                        Text(stringResource(R.string.settings_backup_export_confirm))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    pendingRestoreDoc?.let { doc ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { pendingRestoreDoc = null },
            sheetState = sheetState,
            paneTitleText = stringResource(R.string.settings_backup_restore_sheet_title),
            modifier = Modifier.testTag("settings_backup_restore_preview_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_restore_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        R.string.settings_backup_restore_sheet_meta,
                        doc.appVersion.ifBlank { "—" },
                        doc.exportedAtUtc.ifBlank { "—" },
                        doc.schemaVersion,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.settings_backup_restore_sheet_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                if (doc.totalEntryCount == 0) {
                    Text(
                        text = stringResource(R.string.settings_backup_restore_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    SelectAllNoneRow(
                        onSelectAll = { restoreSelectedCategories = doc.nonEmptyCategories() },
                        onSelectNone = { restoreSelectedCategories = emptySet() },
                        buttonShape = buttonShape,
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    for (category in SettingsCategory.entries) {
                        val count = doc.entryCountFor(category)
                        if (count <= 0) continue
                        val summaryText = "${stringResource(category.summaryRes)} · ${
                            pluralStringResource(R.plurals.settings_backup_entry_count, count, count)
                        }"
                        ThemedCheckboxRow(
                            title = stringResource(category.titleRes),
                            summary = summaryText,
                            checked = category in restoreSelectedCategories,
                            onCheckedChange = { checked ->
                                restoreSelectedCategories = if (checked) {
                                    restoreSelectedCategories + category
                                } else {
                                    restoreSelectedCategories - category
                                }
                            },
                            modifier = Modifier.testTag("settings_backup_restore_cat_${category.wireKey}"),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { pendingRestoreDoc = null },
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.settings_backup_cancel))
                    }
                    ThemedButton(
                        onClick = {
                            val selected = restoreSelectedCategories
                            pendingRestoreDoc = null
                            val result = host.importSettingsBackup(doc, selected)
                            statusIsError = false
                            val msg = ctx.resources.getQuantityString(
                                R.plurals.settings_backup_restore_success_undo,
                                result.appliedEntryCount,
                                result.appliedEntryCount,
                            )
                            statusBanner = msg
                            val undoLabel = ctx.getString(R.string.shell_undo_action)
                            scope.launch {
                                val _ = showUndoSnackbar(snack, msg, undoLabel) {
                                    host.restoreSettingsRollback(result.rollbackSnapshot)
                                }
                            }
                        },
                        enabled = doc.totalEntryCount > 0 && restoreSelectedCategories.isNotEmpty(),
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_backup_restore_confirm_button"),
                    ) {
                        Text(stringResource(R.string.settings_backup_restore_confirm))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showResetSheet) {
        val allSelected = resetSelectedCategories.size == SettingsCategory.entries.size
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showResetSheet = false },
            sheetState = sheetState,
            paneTitleText = stringResource(R.string.settings_backup_reset_sheet_title),
            modifier = Modifier.testTag("settings_backup_reset_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_reset_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.settings_backup_reset_sheet_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                ThemedCheckboxRow(
                    title = stringResource(R.string.settings_backup_reset_all_option),
                    summary = stringResource(R.string.settings_backup_reset_all_summary),
                    checked = allSelected,
                    onCheckedChange = { checked ->
                        resetSelectedCategories = if (checked) {
                            SettingsCategory.entries.toSet()
                        } else {
                            emptySet()
                        }
                    },
                    modifier = Modifier.testTag("settings_backup_reset_all_checkbox"),
                )
                HorizontalDivider(color = cs.outlineVariant)
                for (category in SettingsCategory.entries) {
                    ThemedCheckboxRow(
                        title = stringResource(category.titleRes),
                        summary = stringResource(category.summaryRes),
                        checked = category in resetSelectedCategories,
                        onCheckedChange = { checked ->
                            resetSelectedCategories = if (checked) {
                                resetSelectedCategories + category
                            } else {
                                resetSelectedCategories - category
                            }
                        },
                        modifier = Modifier.testTag("settings_backup_reset_cat_${category.wireKey}"),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { showResetSheet = false },
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.settings_backup_cancel))
                    }
                    ThemedButton(
                        onClick = {
                            showResetSheet = false
                            confirmResetDialog = true
                        },
                        enabled = resetSelectedCategories.isNotEmpty(),
                        shape = buttonShape,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_backup_reset_continue_button"),
                    ) {
                        Text(stringResource(R.string.settings_backup_reset_continue))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (confirmResetDialog) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_backup_reset_confirm_title),
            message = stringResource(R.string.settings_backup_reset_confirm_message),
            confirmLabel = stringResource(R.string.settings_backup_reset_confirm_action),
            onConfirm = {
                val targetCategories = resetSelectedCategories
                confirmResetDialog = false
                val rollback = host.resetSettingsCategories(targetCategories)
                statusIsError = false
                val msg = ctx.resources.getQuantityString(
                    R.plurals.settings_backup_reset_success_undo,
                    targetCategories.size,
                    targetCategories.size,
                )
                statusBanner = msg
                val undoLabel = ctx.getString(R.string.shell_undo_action)
                scope.launch {
                    val _ = showUndoSnackbar(snack, msg, undoLabel) {
                        host.restoreSettingsRollback(rollback)
                    }
                }
            },
            onDismiss = { confirmResetDialog = false },
            confirmTestTag = "settings_backup_reset_confirm_dialog",
        )
    }
}

@Composable
private fun SelectAllNoneRow(
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    buttonShape: androidx.compose.ui.graphics.Shape,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedButton(
            onClick = onSelectAll,
            shape = buttonShape,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.settings_backup_select_all))
        }
        ThemedButton(
            onClick = onSelectNone,
            shape = buttonShape,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.settings_backup_select_none))
        }
    }
}

private fun formatBackupError(ctx: Context, error: SettingsBackupError): String = when (error) {
    SettingsBackupError.MALFORMED_JSON -> ctx.getString(R.string.settings_backup_error_malformed)
    SettingsBackupError.UNSUPPORTED_SCHEMA_VERSION -> ctx.getString(R.string.settings_backup_error_schema)
    SettingsBackupError.MISSING_CATEGORIES -> ctx.getString(R.string.settings_backup_error_missing_categories)
    SettingsBackupError.UNKNOWN_CATEGORY -> ctx.getString(R.string.settings_backup_error_unknown_category)
    SettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY -> ctx.getString(R.string.settings_backup_error_forbidden_key)
    SettingsBackupError.TYPE_MISMATCH -> ctx.getString(R.string.settings_backup_error_type_mismatch)
}
