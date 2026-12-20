package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast

/**
 * Standard modal confirmation dialog for irreversible server, session, credential,
 * or cache-root destructive actions. Renders through [ThemedDialog] and [ThemedButton]
 * so both chrome and buttons adapt natively to all 21 layout packs with >= 48dp touch height.
 */
@Composable
fun ConfirmDestructiveDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = stringResource(R.string.settings_cache_settings_cancel),
    confirmTestTag: String = "confirm_destructive_confirm",
    dismissTestTag: String = "confirm_destructive_dismiss",
) {
    val cs = MaterialTheme.colorScheme
    val buttonMinWidth = if (LocalDensity.current.fontScale >= 1.5f) 140.dp else 120.dp
    val destructiveContent = ColorContrast.bestOnColor(
        container = cs.error,
        preferred = cs.onError,
        alternate = cs.onSurface,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    ThemedDialog(
        title = title,
        onDismissRequest = onDismiss,
        equalWidthButtons = true,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minWidth = buttonMinWidth, minHeight = 48.dp)
                    .testTag(dismissTestTag),
            ) {
                Text(dismissLabel)
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = onConfirm,
                variant = ThemedButtonVariant.PRIMARY,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = destructiveContent,
                ),
                modifier = Modifier
                    .defaultMinSize(minWidth = buttonMinWidth, minHeight = 48.dp)
                    .testTag(confirmTestTag),
            ) {
                Text(confirmLabel)
            }
        },
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * Standard unsaved-draft discard confirmation dialog shared across guarded forms.
 * Delegates to [ConfirmDestructiveDialog] so all guarded forms share consistent
 * Keep Editing / Discard Changes copy, >= 48dp touch targets, and TalkBack pane semantics.
 */
@Composable
fun ConfirmDiscardChangesDialog(
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    title: String = stringResource(R.string.form_discard_changes_title),
    message: String = stringResource(R.string.form_discard_changes_body),
    discardLabel: String = stringResource(R.string.form_discard_changes_confirm),
    keepEditingLabel: String = stringResource(R.string.form_discard_changes_keep_editing),
    discardTestTag: String = "form_discard_confirm",
    keepEditingTestTag: String = "form_discard_keep_editing",
) {
    ConfirmDestructiveDialog(
        title = title,
        message = message,
        confirmLabel = discardLabel,
        dismissLabel = keepEditingLabel,
        onConfirm = onDiscard,
        onDismiss = onKeepEditing,
        confirmTestTag = discardTestTag,
        dismissTestTag = keepEditingTestTag,
    )
}
