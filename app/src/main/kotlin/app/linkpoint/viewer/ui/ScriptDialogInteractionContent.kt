package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus

internal data class ScriptDialogButtonItem(
    val wireIndex: Int,
    val label: String,
)

internal data class ScriptTextBoxByteState(
    val byteCount: Int,
    val maxBytes: Int = ScriptDialog.MAX_REPLY_BYTES,
) {
    val isOverLimit: Boolean get() = byteCount > maxBytes
    val canSubmit: Boolean get() = byteCount in 0..maxBytes
}

internal object ScriptDialogLayoutLogic {
    const val GRID_COLUMNS = 3

    /**
     * Arrange visible `llDialog` buttons into rows of up to [GRID_COLUMNS] columns ordered
     * bottom-to-top, matching the official Second Life viewer:
     * - Wire indices `0, 1, 2` sit on the bottom row (left to right)
     * - Wire indices `3, 4, 5` sit on the next row up, etc.
     * - For 12 buttons, the top row is `[9, 10, 11]` and the bottom row is `[0, 1, 2]`.
     * Each item retains its original wire index in [ScriptDialog.buttons].
     */
    fun buildButtonRows(dialog: ScriptDialog): List<List<ScriptDialogButtonItem>> {
        val items = dialog.buttons.mapIndexedNotNull { index, label ->
            if (dialog.isTextBox && index == dialog.textBoxIndex) {
                null
            } else {
                ScriptDialogButtonItem(wireIndex = index, label = label)
            }
        }
        if (items.isEmpty()) return emptyList()
        return items.chunked(GRID_COLUMNS).asReversed()
    }

    fun measureTextBoxBytes(
        text: String,
        maxBytes: Int = ScriptDialog.MAX_REPLY_BYTES,
    ): ScriptTextBoxByteState = ScriptTextBoxByteState(
        byteCount = text.toByteArray(Charsets.UTF_8).size,
        maxBytes = maxBytes,
    )
}

/**
 * Shared interactive body for both `llDialog` (3-column bottom-to-top button grid) and
 * `llTextBox` (live UTF-8 byte counter against [ScriptDialog.MAX_REPLY_BYTES] with inline error).
 * Reused by both [SystemDialogSheetHost] and [NotificationCenterUi] to prevent UI drift.
 */
@Composable
internal fun ScriptDialogInteractionContent(
    dialog: ScriptDialog,
    worldInput: WorldInputController,
    isConnected: Boolean,
    onSelectButton: (wireIndex: Int) -> Unit,
    onSubmitText: (text: String) -> Boolean,
    modifier: Modifier = Modifier,
    reconnectingNotice: String? = null,
    secondaryTextBoxAction: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "script_dialog_reconnecting_banner")
        } else if (!reconnectingNotice.isNullOrBlank()) {
            ThemedInlineStatusText(
                text = reconnectingNotice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                liveRegionMode = LiveRegionMode.Assertive,
                modifier = Modifier.testTag("script_dialog_disconnected_notice"),
            )
        }

        if (dialog.isTextBox) {
            var typed by remember(dialog) { mutableStateOf("") }
            val byteState = remember(typed) { ScriptDialogLayoutLogic.measureTextBoxBytes(typed) }
            val overLimitMessage = if (byteState.isOverLimit) {
                "Reply exceeds the ${byteState.maxBytes}-byte UTF-8 limit."
            } else {
                null
            }

            ThemedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text(stringResource(R.string.shell_notification_center_response)) },
                singleLine = true,
                isError = byteState.isOverLimit,
                errorMessage = overLimitMessage,
                supportingText = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.world_script_dialog_byte_count,
                                byteState.maxBytes,
                                byteState.byteCount,
                                byteState.maxBytes,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (byteState.isOverLimit) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.testTag("script_dialog_textbox_byte_counter"),
                        )
                        if (byteState.isOverLimit) {
                            ThemedInlineStatusText(
                                text = overLimitMessage.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                liveRegionMode = LiveRegionMode.Polite,
                                modifier = Modifier.testTag("script_dialog_textbox_error"),
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (isConnected && byteState.canSubmit && onSubmitText(typed)) {
                            typed = ""
                        }
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(worldInput)
                    .testTag("script_dialog_textbox_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        if (isConnected && byteState.canSubmit && onSubmitText(typed)) {
                            typed = ""
                        }
                    },
                    enabled = isConnected && byteState.canSubmit,
                    modifier = Modifier
                        .then(if (secondaryTextBoxAction != null) Modifier.weight(1f) else Modifier)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("script_dialog_textbox_submit"),
                ) {
                    Text(stringResource(R.string.shell_notification_center_submit))
                }
                secondaryTextBoxAction?.invoke(this)
            }
        } else {
            val rows = remember(dialog) { ScriptDialogLayoutLogic.buildButtonRows(dialog) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("script_dialog_button_grid"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rows.forEachIndexed { rowIndex, row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("script_dialog_button_row_$rowIndex"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { item ->
                            ThemedButton(
                                onClick = { onSelectButton(item.wireIndex) },
                                enabled = isConnected,
                                variant = ThemedButtonVariant.TONAL,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("script_dialog_button_${item.wireIndex}"),
                            ) {
                                Text(
                                    text = item.label,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        repeat(ScriptDialogLayoutLogic.GRID_COLUMNS - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
