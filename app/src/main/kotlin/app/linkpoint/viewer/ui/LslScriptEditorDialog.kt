package app.linkpoint.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

internal enum class LslEditorDismissAction {
    DISMISS,
    CONFIRM_DISCARD,
    BLOCK,
}

internal enum class LslScriptLoadMode {
    /** Explicitly created brand-new script item; seed with DEFAULT_LSL_SOURCE. */
    NEW_SCRIPT_TEMPLATE,

    /** Non-modifiable task script; do not fetch source or inject boilerplate. */
    TASK_RESTRICTED_READ_ONLY,

    /** Existing script with a concrete non-zero asset UUID; fetch via ViewerAsset. */
    VIEWER_ASSET,

    /** Existing modifiable task script with a masked asset UUID; fetch via UDP SIM_INV_ITEM transfer. */
    TASK_TRANSFER,

    /** Existing non-task script whose asset UUID is missing/masked; fail closed without boilerplate. */
    MISSING_ASSET_ERROR,
}

internal object LslScriptEditorLogic {
    const val DEFAULT_LSL_SOURCE =
        "// New LSL Script\ndefault\n{\n    state_entry()\n    {\n        llSay(0, \"Hello, Avatar!\");\n    }\n}\n"

    fun canSave(
        saving: Boolean,
        loading: Boolean,
        loadError: String?,
        hasLoadedSource: Boolean = true,
        readOnly: Boolean = false,
    ): Boolean = !readOnly && hasLoadedSource && !saving && !loading && loadError == null

    fun isDirty(
        hasLoadedSource: Boolean,
        loadError: String?,
        source: String,
        initialSource: String,
    ): Boolean = hasLoadedSource && loadError == null && source != initialSource

    fun dismissAction(saving: Boolean, isDirty: Boolean): LslEditorDismissAction = when {
        saving -> LslEditorDismissAction.BLOCK
        isDirty -> LslEditorDismissAction.CONFIRM_DISCARD
        else -> LslEditorDismissAction.DISMISS
    }

    fun shouldFetchSource(hasLoadedSource: Boolean, loadAttempt: Int): Boolean = !hasLoadedSource || loadAttempt > 0

    fun isMaskedOrMissingAssetId(assetId: UUID?): Boolean = assetId == null || (assetId.mostSignificantBits == 0L && assetId.leastSignificantBits == 0L)

    fun resolveLoadMode(
        isTaskScript: Boolean,
        assetId: UUID?,
        isNewScript: Boolean = false,
        readOnly: Boolean = false,
    ): LslScriptLoadMode = when {
        isNewScript && !readOnly -> LslScriptLoadMode.NEW_SCRIPT_TEMPLATE
        isTaskScript && readOnly -> LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY
        !isMaskedOrMissingAssetId(assetId) -> LslScriptLoadMode.VIEWER_ASSET
        isTaskScript -> LslScriptLoadMode.TASK_TRANSFER
        else -> LslScriptLoadMode.MISSING_ASSET_ERROR
    }
}

/**
 * Full-screen/adaptive LSL Script Editor IDE modal for reading, editing, syntax-highlighting,
 * resetting, toggling Running state, and saving/compiling scripts inside an in-world object.
 */
@Composable
fun LslScriptEditorDialog(
    host: ViewerHost,
    objectId: UUID,
    scriptItem: TaskInventoryItem,
    onDismiss: () -> Unit,
    canModify: Boolean = scriptItem.canModify,
    isNewScript: Boolean = false,
) {
    LslScriptEditorDialogContent(
        host = host,
        objectId = objectId,
        itemId = scriptItem.itemId,
        assetId = scriptItem.assetId,
        ownerId = scriptItem.ownerId,
        scriptName = scriptItem.name,
        onDismiss = onDismiss,
        readOnly = !canModify,
        isNewScript = isNewScript,
    )
}

/**
 * Full-screen/adaptive LSL Script Editor IDE modal for reading, editing, syntax-highlighting,
 * and saving/compiling LSL scripts stored in the resident's Inventory via `UpdateScriptAgent`.
 */
@Composable
fun LslScriptEditorDialog(
    host: ViewerHost,
    inventoryItem: InventoryItem,
    onDismiss: () -> Unit,
    readOnly: Boolean = !inventoryItem.canOwnerModify || inventoryItem.isLink,
    isNewScript: Boolean = false,
) {
    LslScriptEditorDialogContent(
        host = host,
        objectId = null,
        itemId = inventoryItem.id,
        assetId = inventoryItem.assetId,
        ownerId = null,
        scriptName = inventoryItem.name,
        onDismiss = onDismiss,
        readOnly = readOnly,
        isNewScript = isNewScript,
    )
}

@Composable
private fun LslScriptEditorDialogContent(
    host: ViewerHost,
    objectId: UUID?,
    itemId: UUID,
    assetId: UUID?,
    ownerId: UUID?,
    scriptName: String,
    onDismiss: () -> Unit,
    readOnly: Boolean = false,
    isNewScript: Boolean = false,
) {
    val isTaskScript = objectId != null
    val loadMode = LslScriptEditorLogic.resolveLoadMode(
        isTaskScript = isTaskScript,
        assetId = assetId,
        isNewScript = isNewScript,
        readOnly = readOnly,
    )
    val isRestrictedTaskReadOnly = loadMode == LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val runningMap by host.session.scriptRunningStates.collectAsState()
    val runState = if (objectId != null) runningMap[objectId to itemId] else null

    var source by rememberSaveable(itemId) { mutableStateOf("") }
    var initialSource by rememberSaveable(itemId) { mutableStateOf("") }
    var hasLoadedSource by rememberSaveable(itemId) { mutableStateOf(false) }
    var isMono by rememberSaveable(itemId) { mutableStateOf(runState?.mono ?: true) }
    var running by rememberSaveable(itemId) { mutableStateOf(runState?.running ?: true) }

    var loading by remember(itemId) { mutableStateOf(!hasLoadedSource && !isRestrictedTaskReadOnly) }
    var saving by remember(itemId) { mutableStateOf(false) }
    var loadError by remember(itemId) { mutableStateOf<String?>(null) }
    var loadAttempt by remember(itemId) { mutableIntStateOf(0) }
    var compileErrors by remember(itemId) { mutableStateOf<List<String>>(emptyList()) }
    var statusText by remember(itemId) { mutableStateOf<String?>(null) }
    var statusIsError by remember(itemId) { mutableStateOf(false) }
    var showDiscardConfirm by remember(itemId) { mutableStateOf(false) }

    val isDirty = !readOnly && LslScriptEditorLogic.isDirty(
        hasLoadedSource = hasLoadedSource,
        loadError = loadError,
        source = source,
        initialSource = initialSource,
    )
    val canSave = LslScriptEditorLogic.canSave(
        saving = saving,
        loading = loading,
        loadError = loadError,
        hasLoadedSource = hasLoadedSource,
        readOnly = readOnly,
    )
    val dismissAction = LslScriptEditorLogic.dismissAction(saving = saving, isDirty = isDirty)
    val requestDismiss = {
        when (dismissAction) {
            LslEditorDismissAction.BLOCK -> Unit
            LslEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            LslEditorDismissAction.DISMISS -> onDismiss()
        }
    }

    LaunchedEffect(runState) {
        if (runState != null) {
            running = runState.running
            isMono = runState.mono
        }
    }

    LaunchedEffect(itemId, assetId, objectId, loadMode, loadAttempt) {
        if (objectId != null) {
            val _ = runConnectedSessionAction(host.session) {
                host.session.queryScriptRunning(objectId, itemId)
            }
        }
        if (loadMode == LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY) {
            hasLoadedSource = false
            loadError = null
            statusText = null
            statusIsError = false
            loading = false
            return@LaunchedEffect
        }
        if (!LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = hasLoadedSource, loadAttempt = loadAttempt)) {
            loading = false
            return@LaunchedEffect
        }
        when (loadMode) {
            LslScriptLoadMode.NEW_SCRIPT_TEMPLATE -> {
                source = LslScriptEditorLogic.DEFAULT_LSL_SOURCE
                initialSource = LslScriptEditorLogic.DEFAULT_LSL_SOURCE
                hasLoadedSource = true
                loadError = null
                statusText = null
                statusIsError = false
                loading = false
            }

            LslScriptLoadMode.MISSING_ASSET_ERROR -> {
                val detail = context.getString(R.string.world_lsl_script_editor_missing_asset_error)
                hasLoadedSource = false
                loadError = detail
                statusText = context.getString(R.string.world_lsl_script_editor_download_failed, detail)
                statusIsError = true
                loading = false
            }

            LslScriptLoadMode.VIEWER_ASSET,
            LslScriptLoadMode.TASK_TRANSFER,
            -> {
                loading = true
                loadError = null
                try {
                    val text = if (loadMode == LslScriptLoadMode.TASK_TRANSFER) {
                        host.session.fetchTaskAssetText(
                            taskId = requireNotNull(objectId),
                            itemId = itemId,
                            assetType = 10,
                            ownerId = ownerId,
                            assetId = assetId,
                        )
                    } else {
                        host.session.fetchAssetText(requireNotNull(assetId), assetType = 10)
                    }
                    source = text
                    initialSource = text
                    hasLoadedSource = true
                    loadError = null
                    statusText = null
                    statusIsError = false
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    val detail = err.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.world_lsl_script_editor_load_error_fallback)
                    hasLoadedSource = false
                    loadError = detail
                    statusText = context.getString(R.string.world_lsl_script_editor_download_failed, detail)
                    statusIsError = true
                } finally {
                    loading = false
                }
            }

            LslScriptLoadMode.TASK_RESTRICTED_READ_ONLY -> {
                loading = false
            }
        }
    }

    val lslTransformation = remember(cs.primary, cs.secondary, cs.tertiary, cs.error) {
        LslSyntaxTransformation(
            keywordColor = cs.primary,
            eventColor = cs.secondary,
            builtinColor = cs.tertiary,
            stringColor = cs.secondary.copy(alpha = 0.9f),
            commentColor = cs.onSurfaceVariant.copy(alpha = 0.72f),
        )
    }

    val vmLabel = if (isMono) {
        stringResource(R.string.world_lsl_script_editor_mono)
    } else {
        stringResource(R.string.world_lsl_script_editor_lsl2)
    }
    val scriptStatusLabel = if (isTaskScript) {
        if (running) {
            stringResource(R.string.world_lsl_script_editor_status_running, vmLabel)
        } else {
            stringResource(R.string.world_lsl_script_editor_status_stopped, vmLabel)
        }
    } else {
        stringResource(R.string.world_lsl_script_editor_status_inventory, vmLabel)
    }

    ThemedDialog(
        title = scriptName,
        subtitle = scriptStatusLabel,
        onDismissRequest = requestDismiss,
        canDismiss = dismissAction == LslEditorDismissAction.DISMISS,
        onDismissBlocked = {
            if (dismissAction == LslEditorDismissAction.CONFIRM_DISCARD) {
                showDiscardConfirm = true
            }
        },
        accentColor = if (!isTaskScript || running) cs.primary else cs.error,
        widthFraction = 0.96f,
        maxWidth = 920.dp,
        maxHeight = Dp.Unspecified,
        fillMaxHeight = true,
        scrollableBody = false,
        closeTestTag = "lsl_close_button",
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
        headerActions = {
            if (readOnly) {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_read_only_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.testTag("lsl_read_only_badge"),
                )
            }
            if (isDirty) {
                Text(
                    text = stringResource(R.string.world_lsl_script_editor_unsaved_changes),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.testTag("lsl_unsaved_indicator"),
                )
            }
            if (objectId != null) {
                ThemedChip(
                    selected = running,
                    enabled = isConnected,
                    onClick = {
                        val next = !running
                        if (runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = {
                                    statusText = it
                                    statusIsError = true
                                },
                            ) {
                                host.session.setScriptRunning(objectId, itemId, next)
                            }
                        ) {
                            running = next
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (running) Icons.Filled.PlayArrow else Icons.Filled.Stop,
                            contentDescription = if (running) {
                                stringResource(R.string.world_lsl_script_editor_running)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_stopped)
                            },
                        )
                    },
                    label = {
                        Text(
                            if (running) {
                                stringResource(R.string.world_lsl_script_editor_running)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_stopped)
                            },
                        )
                    },
                    modifier = Modifier.testTag("lsl_running_toggle"),
                )
            }
            if (!readOnly) {
                ThemedChip(
                    selected = isMono,
                    onClick = { isMono = !isMono },
                    label = {
                        Text(
                            if (isMono) {
                                stringResource(R.string.world_lsl_script_editor_mono)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_lsl2)
                            },
                        )
                    },
                    modifier = Modifier.testTag("lsl_mono_toggle"),
                )
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            if (!isConnected) {
                SimulatorReconnectingBanner(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    testTag = "lsl_reconnecting_banner",
                )
            }

            // Persistent label for the LSL source editor (WCAG 2.2 SC 3.3.2)
            Text(
                text = "LSL",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("lsl_source_label"),
            )

            // Code editor body with tabular line numbers or non-destructive load recovery
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLowest),
            ) {
                val currentLoadError = loadError
                when {
                    isRestrictedTaskReadOnly -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 340.dp)
                                .padding(horizontal = 24.dp, vertical = 16.dp)
                                .testTag("lsl_read_only_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(cs.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_read_only_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_read_only_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    loading -> {
                        LinkpointLoadingState(
                            label = stringResource(R.string.world_lsl_script_editor_loading),
                            layout = LinkpointLoadingLayout.Block,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    currentLoadError != null -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .widthIn(max = 320.dp)
                                .padding(horizontal = 24.dp, vertical = 16.dp)
                                .testTag("lsl_load_error_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(cs.errorContainer.copy(alpha = 0.35f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = cs.error,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.world_lsl_script_editor_load_error_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(
                                    R.string.world_lsl_script_editor_load_error_body,
                                    currentLoadError.trimEnd('.'),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            ThemedButton(
                                onClick = {
                                    loadError = null
                                    statusText = null
                                    statusIsError = false
                                    loading = true
                                    loadAttempt += 1
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("lsl_retry_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Text(stringResource(R.string.world_lsl_script_editor_retry))
                            }
                        }
                    }

                    else -> {
                        val vScroll = rememberScrollState()
                        val hScroll = rememberScrollState()
                        val lineCount = remember(source) { maxOf(1, source.count { it == '\n' } + 1) }
                        val lineNumbersText = remember(lineCount) {
                            (1..lineCount).joinToString("\n")
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(vScroll)
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = lineNumbersText,
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    fontFeatureSettings = "tnum",
                                    color = lp.mutedOnSurface,
                                ),
                                modifier = Modifier
                                    .width(44.dp)
                                    .padding(horizontal = 8.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(cs.outlineVariant.copy(alpha = 0.4f)),
                            )
                            BasicTextField(
                                value = source,
                                onValueChange = { if (!readOnly) source = it },
                                readOnly = readOnly,
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = cs.onSurface,
                                ),
                                cursorBrush = SolidColor(cs.primary),
                                visualTransformation = lslTransformation,
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(hScroll)
                                    .padding(horizontal = 10.dp)
                                    .worldTextInputFocus(host.worldInput)
                                    .semantics {
                                        contentDescription = "LSL script source code"
                                    }
                                    .testTag("lsl_source_input"),
                            )
                        }
                    }
                }
            }

            if (compileErrors.isNotEmpty() || !statusText.isNullOrBlank()) {
                val hasErrorStatus = statusIsError || compileErrors.isNotEmpty()
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 120.dp)
                        .verticalScroll(rememberScrollState())
                        .background(
                            if (hasErrorStatus) cs.errorContainer.copy(alpha = 0.4f) else cs.surfaceContainerLow,
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .linkpointPoliteStatus()
                        .testTag("lsl_status_banner"),
                ) {
                    statusText?.let { status ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasErrorStatus) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = status,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (hasErrorStatus) cs.error else cs.primary,
                            )
                        }
                    }
                    for (err in compileErrors) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.error,
                        )
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (objectId != null) {
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        statusText = it
                                        statusIsError = true
                                    },
                                ) {
                                    host.session.resetScript(objectId, itemId)
                                }
                            ) {
                                statusText = context.getString(R.string.world_lsl_script_editor_status_reset_sent)
                                statusIsError = false
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("lsl_reset_button"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(stringResource(R.string.world_lsl_script_editor_reset))
                    }
                }
                if (readOnly) {
                    ThemedButton(
                        onClick = requestDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.world_lsl_script_editor_close))
                    }
                } else {
                    ThemedButton(
                        enabled = isConnected && canSave,
                        onClick = {
                            if (!host.session.isConnected()) {
                                statusText = disconnectedMsg
                                statusIsError = true
                                return@ThemedButton
                            }
                            saving = true
                            compileErrors = emptyList()
                            statusText = context.getString(R.string.world_lsl_script_editor_status_compiling)
                            statusIsError = false
                            scope.launch {
                                try {
                                    val res = if (objectId != null) {
                                        host.session.saveTaskScript(
                                            taskId = objectId,
                                            itemId = itemId,
                                            source = source,
                                            isMono = isMono,
                                            running = running,
                                        )
                                    } else {
                                        host.session.saveAgentScript(
                                            itemId = itemId,
                                            source = source,
                                            isMono = isMono,
                                        )
                                    }
                                    compileErrors = res.errors
                                    if (res.compiled) {
                                        initialSource = source
                                        statusIsError = false
                                        statusText = when {
                                            isTaskScript && res.running ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_running)

                                            isTaskScript ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_stopped)

                                            else ->
                                                context.getString(R.string.world_lsl_script_editor_status_compiled_inventory)
                                        }
                                    } else {
                                        statusIsError = true
                                        statusText = context.resources.getQuantityString(
                                            R.plurals.world_lsl_script_editor_status_compile_failed,
                                            res.errors.size,
                                            res.errors.size,
                                        )
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (err: Exception) {
                                    statusIsError = true
                                    statusText = if (err is IllegalStateException) {
                                        disconnectedMsg
                                    } else {
                                        err.message?.takeIf { it.isNotBlank() }
                                            ?: context.getString(R.string.world_lsl_script_editor_status_save_failed)
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("lsl_save_compile_button"),
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(
                            if (saving) {
                                stringResource(R.string.world_lsl_script_editor_saving)
                            } else {
                                stringResource(R.string.world_lsl_script_editor_save_compile)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_lsl_script_editor_discard_title),
            message = stringResource(R.string.world_lsl_script_editor_discard_body, scriptName),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "lsl_discard_confirm",
            dismissTestTag = "lsl_discard_cancel",
        )
    }
}

private class LslSyntaxTransformation(
    private val keywordColor: Color,
    private val eventColor: Color,
    private val builtinColor: Color,
    private val stringColor: Color,
    private val commentColor: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val styled = buildAnnotatedString {
            append(raw)
            // Comments: // line and /* block */
            for (m in COMMENT_REGEX.findAll(raw)) {
                addStyle(SpanStyle(color = commentColor), m.range.first, m.range.last + 1)
            }
            // String literals
            for (m in STRING_REGEX.findAll(raw)) {
                addStyle(SpanStyle(color = stringColor), m.range.first, m.range.last + 1)
            }
            // Keywords & types
            for (m in KEYWORD_REGEX.findAll(raw)) {
                addStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
            }
            // Standard LSL events
            for (m in EVENT_REGEX.findAll(raw)) {
                addStyle(SpanStyle(color = eventColor, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
            }
            // Built-in ll* / os* calls
            for (m in BUILTIN_REGEX.findAll(raw)) {
                addStyle(SpanStyle(color = builtinColor), m.range.first, m.range.last + 1)
            }
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }

    companion object {
        private val COMMENT_REGEX = Regex("//[^\\n]*|/\\*.*?\\*/", setOf(RegexOption.DOT_MATCHES_ALL))
        private val STRING_REGEX = Regex("\"([^\"\\\\]|\\\\.)*\"")
        private val KEYWORD_REGEX = Regex("\\b(default|state|integer|float|string|key|vector|rotation|list|if|else|for|do|while|jump|return|TRUE|FALSE|NULL_KEY)\\b")
        private val EVENT_REGEX = Regex("\\b(state_entry|state_exit|touch_start|touch|touch_end|collision_start|collision|collision_end|listen|timer|on_rez|changed|attach|dataserver|http_response|link_message|money|run_time_permissions|control|sensor|no_sensor|moving_start|moving_end|object_rez)\\b")
        private val BUILTIN_REGEX = Regex("\\b(ll|os)[A-Z][A-Za-z0-9_]*\\b")
    }
}
