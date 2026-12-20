package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.AutoReplaceEdit
import app.linkpoint.core.chat.AutoReplaceSuppression
import app.linkpoint.core.chat.ChatAutoReplaceEngine
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.resolveAccessibleTimeoutMs
import kotlinx.coroutines.delay

private const val AUTO_REPLACE_UNDO_TIMEOUT_MS = 6_000L

/**
 * Coordinates live word-boundary auto-replace, IME composing-span deferral, one-tap Undo,
 * undone-token suppression, and send-time final-word expansion for a chat input field.
 */
internal class ChatAutoReplaceController(
    val fieldValue: TextFieldValue,
    val pendingUndo: AutoReplaceEdit?,
    val onFieldValueChange: (TextFieldValue) -> Unit,
    val replaceFieldValue: (TextFieldValue) -> Unit,
    val onUndo: () -> Unit,
    val expandForSend: (String) -> String,
    val resetTransientState: () -> Unit,
)

@Composable
internal fun rememberChatAutoReplaceController(
    host: ViewerHost,
    text: String,
    onTextChange: (String) -> Unit,
    isLocalChat: Boolean,
    resetKey: Any = Unit,
): ChatAutoReplaceController {
    val autoReplaceEnabled by host.chatAutoReplaceEnabled.collectAsState()
    val autoReplaceLists by host.chatAutoReplaceLists.collectAsState()
    val commandLineEnabled by host.chatBarCommandLineEnabled.collectAsState()

    var fieldValue by remember(resetKey) {
        mutableStateOf(TextFieldValue(text = text, selection = TextRange(text.length)))
    }
    var pendingUndo by remember(resetKey) { mutableStateOf<AutoReplaceEdit?>(null) }
    var suppressed by remember(resetKey) { mutableStateOf<AutoReplaceSuppression?>(null) }

    // Synchronize when external state updates the draft (e.g. clear on send, dictation, draft switch).
    if (fieldValue.text != text) {
        fieldValue = TextFieldValue(text = text, selection = TextRange(text.length))
        if (text.isEmpty()) {
            pendingUndo = null
            suppressed = null
        }
    }

    // Clear pending Undo chip when Auto-Replace is turned off.
    LaunchedEffect(autoReplaceEnabled) {
        if (!autoReplaceEnabled) {
            pendingUndo = null
        }
    }

    // Auto-dismiss Undo banner after an accessible timeout so it stays unobtrusive.
    val accessibilityManager = LocalAccessibilityManager.current
    val undoTimeoutMs = resolveAccessibleTimeoutMs(
        baseTimeoutMs = AUTO_REPLACE_UNDO_TIMEOUT_MS,
        accessibilityManager = accessibilityManager,
        containsText = true,
        containsControls = true,
    )
    LaunchedEffect(pendingUndo, undoTimeoutMs) {
        if (pendingUndo != null) {
            delay(undoTimeoutMs)
            pendingUndo = null
        }
    }

    val isViewerCommand: (String) -> Boolean = remember(commandLineEnabled) {
        { raw -> isViewerChatBarCommandInput(raw, commandLineEnabled) }
    }

    val handleValueChange: (TextFieldValue) -> Unit = { incoming ->
        val previousText = fieldValue.text
        val currentSuppression = suppressed?.takeIf { sup ->
            sup.startIndex + sup.keyword.length <= incoming.text.length &&
                incoming.text.regionMatches(sup.startIndex, sup.keyword, 0, sup.keyword.length)
        }
        if (currentSuppression != suppressed) {
            suppressed = currentSuppression
        }

        // Never mutate text while an Android IME composing span is active.
        if (incoming.composition != null || !autoReplaceEnabled || autoReplaceLists.isEmpty()) {
            fieldValue = incoming
            if (incoming.text != text) {
                onTextChange(incoming.text)
            }
        } else {
            val edit = ChatAutoReplaceEngine.tryLiveReplace(
                previousText = previousText,
                currentText = incoming.text,
                cursorPosition = incoming.selection.end,
                lists = autoReplaceLists,
                isLocalChat = isLocalChat,
                commandLineEnabled = commandLineEnabled,
                isViewerCommandInput = isViewerCommand,
                suppressed = currentSuppression,
            )
            if (edit != null) {
                fieldValue = TextFieldValue(
                    text = edit.text,
                    selection = TextRange(edit.cursorPosition),
                )
                pendingUndo = edit
                onTextChange(edit.text)
            } else {
                fieldValue = incoming
                if (incoming.text != text) {
                    if (pendingUndo != null && incoming.text.length < previousText.length) {
                        pendingUndo = null
                    }
                    onTextChange(incoming.text)
                }
            }
        }
    }

    val handleUndo: () -> Unit = {
        val edit = pendingUndo
        if (edit != null) {
            fieldValue = TextFieldValue(
                text = edit.originalText,
                selection = TextRange(edit.originalCursorPosition.coerceIn(0, edit.originalText.length)),
            )
            suppressed = AutoReplaceSuppression(
                startIndex = edit.replacementStart,
                keyword = edit.originalKeyword,
            )
            pendingUndo = null
            onTextChange(edit.originalText)
        }
    }

    val expandForSend: (String) -> String = { outgoing ->
        if (!autoReplaceEnabled || autoReplaceLists.isEmpty()) {
            outgoing
        } else {
            ChatAutoReplaceEngine.expandFinalWordOnSend(
                text = outgoing,
                lists = autoReplaceLists,
                isLocalChat = isLocalChat,
                commandLineEnabled = commandLineEnabled,
                isViewerCommandInput = isViewerCommand,
                suppressed = suppressed,
            )
        }
    }

    val replaceFieldValue: (TextFieldValue) -> Unit = { updated ->
        fieldValue = updated
        pendingUndo = null
        if (updated.text != text) {
            onTextChange(updated.text)
        }
    }

    val resetTransient: () -> Unit = {
        pendingUndo = null
        suppressed = null
    }

    return ChatAutoReplaceController(
        fieldValue = fieldValue,
        pendingUndo = pendingUndo,
        onFieldValueChange = handleValueChange,
        replaceFieldValue = replaceFieldValue,
        onUndo = handleUndo,
        expandForSend = expandForSend,
        resetTransientState = resetTransient,
    )
}

/**
 * Compact transient one-tap Undo banner shown above chat composers after a live auto-replace.
 * Keeps the Undo action at a 48dp minimum touch target to match [AccessibleControlsDefaults].
 */
@Composable
internal fun ChatAutoReplaceUndoBanner(
    edit: AutoReplaceEdit?,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (edit == null) return
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val summary = stringResource(
        R.string.social_chat_auto_replace_banner_summary,
        edit.originalKeyword,
        edit.replacementText,
    )
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.secondaryContainer,
        contentColor = cs.onSecondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_autoreplace_undo_banner")
            .linkpointPoliteStatus(summary),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = density.cardPadding, end = density.rowVerticalPadding / 2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = summary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ThemedButton(
                onClick = onUndo,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("chat_autoreplace_undo_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Undo,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.social_chat_auto_replace_undo),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}
