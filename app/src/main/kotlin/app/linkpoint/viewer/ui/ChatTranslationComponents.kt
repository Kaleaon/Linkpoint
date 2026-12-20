package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.chat.TranslationExclusionPolicy
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.chat.PendingModelDownloadPrompt
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.audioClickable
import kotlinx.coroutines.delay

/**
 * Header chip matching the approved `Auto-translate: ES -> EN` mockup badge.
 */
@Composable
internal fun AutoTranslateHeaderChip(
    enabled: Boolean,
    targetLanguage: String,
    detectedSourceLanguage: String?,
    onToggle: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val label = when {
        enabled && !detectedSourceLanguage.isNullOrBlank() && detectedSourceLanguage != targetLanguage ->
            stringResource(
                R.string.social_chat_auto_translate_pair,
                detectedSourceLanguage.uppercase(),
                targetLanguage.uppercase(),
            )

        enabled ->
            stringResource(
                R.string.social_chat_auto_translate_target,
                targetLanguage.uppercase(),
            )

        else ->
            stringResource(R.string.social_chat_auto_translate_chip)
    }
    ThemedHudChip(
        label = label,
        icon = Icons.Filled.Translate,
        checked = enabled,
        onClick = onToggle,
        contentDescription = stringResource(R.string.social_chat_auto_translate_cd),
        modifier = modifier.testTag(testTag),
    )
}

/**
 * Inline translation footer rendered inside a chat message bubble, matching the approved
 * `Translated from Spanish · Show original` layout with a >= 48dp accessible toggle target.
 */
@Composable
internal fun InlineTranslationFooter(
    messageId: Long,
    state: MessageTranslationState,
    onToggleOriginal: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        HorizontalDivider(color = cs.outlineVariant)
        when (state) {
            MessageTranslationState.Loading -> {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 14.dp,
                    label = stringResource(R.string.social_chat_translating),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    labelColor = cs.onSurfaceVariant,
                    contentPadding = PaddingValues(top = 4.dp),
                    modifier = Modifier.testTag("chat_translation_loading_$messageId"),
                )
            }

            is MessageTranslationState.Translated -> {
                val sourceName = SupportedTranslationLanguages.displayNameFor(state.sourceLanguage)
                val toggleLabel = if (state.showingOriginal) {
                    stringResource(R.string.social_chat_show_translation)
                } else {
                    stringResource(R.string.social_chat_show_original)
                }
                val translatedPrefix = stringResource(R.string.social_chat_translated_from, sourceName)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .audioClickable(
                            role = Role.Button,
                            onClickLabel = toggleLabel,
                            onClick = onToggleOriginal,
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$translatedPrefix. $toggleLabel"
                        }
                        .testTag("chat_translation_toggle_$messageId"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "$translatedPrefix ·",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = toggleLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                        maxLines = 1,
                    )
                }
            }

            is MessageTranslationState.Error -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .testTag("chat_translation_error_$messageId"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedButton(
                        onClick = onRetry,
                        variant = ThemedButtonVariant.TEXT,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("chat_translation_retry_$messageId"),
                    ) {
                        Text(
                            text = stringResource(R.string.social_chat_translation_retry),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * State of the live outgoing composer translation preview.
 */
internal data class OutgoingTranslationPreviewState(
    val translatedText: String? = null,
    val isLoading: Boolean = false,
    val isExcluded: Boolean = false,
    val errorMessage: String? = null,
    val sourceText: String = "",
)

/**
 * Debounced outgoing translation preview helper enforcing slash-command, RLVa, gesture-trigger,
 * and SLURL guardrails before sending.
 */
@Composable
internal fun rememberOutgoingTranslationPreview(
    host: ViewerHost,
    enabled: Boolean,
    draftText: String,
    replyLanguageCode: String,
    isLocalChat: Boolean,
): OutgoingTranslationPreviewState {
    val activeGestures by host.session.activeGestures.collectAsState()
    val chatBarCommandLineEnabled by host.chatBarCommandLineEnabled.collectAsState()
    val chatAutoReplaceEnabled by host.chatAutoReplaceEnabled.collectAsState()
    val chatAutoReplaceLists by host.chatAutoReplaceLists.collectAsState()
    val sessionEpoch by host.chatTranslationController.sessionEpoch.collectAsState()
    var previewState by remember { mutableStateOf(OutgoingTranslationPreviewState()) }

    val packRequiredMessage = stringResource(R.string.social_chat_translation_pack_required)

    LaunchedEffect(
        enabled,
        draftText,
        replyLanguageCode,
        isLocalChat,
        activeGestures,
        chatBarCommandLineEnabled,
        chatAutoReplaceEnabled,
        chatAutoReplaceLists,
        sessionEpoch,
    ) {
        if (!enabled) {
            previewState = OutgoingTranslationPreviewState()
            return@LaunchedEffect
        }
        val trimmed = draftText.trim()
        if (trimmed.isEmpty()) {
            previewState = OutgoingTranslationPreviewState()
            return@LaunchedEffect
        }
        val expandedText = if (chatAutoReplaceEnabled && chatAutoReplaceLists.isNotEmpty()) {
            app.linkpoint.core.chat.ChatAutoReplaceEngine.expandFinalWordOnSend(
                text = trimmed,
                lists = chatAutoReplaceLists,
                isLocalChat = isLocalChat,
                commandLineEnabled = chatBarCommandLineEnabled,
                isViewerCommandInput = { raw -> isViewerChatBarCommandInput(raw, chatBarCommandLineEnabled) },
            )
        } else {
            trimmed
        }
        val rlvaRestricted = isLocalChat && !host.session.rlva.canSendChat(0)
        val matchesGesture = isLocalChat && GestureEngine.matchChatTrigger(expandedText, activeGestures) != null
        val isChatBarCommand = isLocalChat && isViewerChatBarCommandInput(
            raw = expandedText,
            commandLineEnabled = chatBarCommandLineEnabled,
        )
        if (
            isChatBarCommand ||
            TranslationExclusionPolicy.shouldExclude(
                text = expandedText,
                isSystemMessage = false,
                isRlvaRestricted = rlvaRestricted,
                matchesGestureTrigger = matchesGesture,
            )
        ) {
            previewState = OutgoingTranslationPreviewState(isExcluded = true)
            return@LaunchedEffect
        }

        previewState = previewState.copy(isLoading = true, isExcluded = false, errorMessage = null)
        delay(220L)
        when (
            val result = host.chatTranslationController.translateOutgoing(
                text = expandedText,
                replyTargetLanguage = replyLanguageCode,
                isRlvaRestricted = rlvaRestricted,
                matchesGestureTrigger = matchesGesture,
            )
        ) {
            is TranslationResult.Translated -> {
                previewState = OutgoingTranslationPreviewState(
                    translatedText = result.translatedText,
                    sourceText = expandedText,
                )
            }

            is TranslationResult.Skipped -> {
                previewState = OutgoingTranslationPreviewState(
                    isExcluded = result.reason == app.linkpoint.core.chat.TranslationSkipReason.EXCLUDED_CONTENT,
                )
            }

            is TranslationResult.ModelDownloadRequired -> {
                previewState = OutgoingTranslationPreviewState(
                    errorMessage = packRequiredMessage,
                )
            }

            is TranslationResult.Error -> {
                previewState = OutgoingTranslationPreviewState(
                    errorMessage = result.message,
                )
            }
        }
    }

    return previewState
}

/**
 * Slim docked outgoing translation preview strip rendered above the chat composer, matching the
 * approved `Reply in ES` / `Sending in Spanish: ...` Stitch mockup.
 */
@Composable
internal fun OutgoingTranslationPreviewStrip(
    replyLanguageCode: String,
    previewState: OutgoingTranslationPreviewState,
    onPickLanguage: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val langName = SupportedTranslationLanguages.displayNameFor(replyLanguageCode)
    val previewLine = when {
        previewState.isExcluded -> stringResource(R.string.social_chat_reply_preview_excluded)

        previewState.isLoading -> stringResource(R.string.social_chat_translating)

        !previewState.errorMessage.isNullOrBlank() -> previewState.errorMessage

        !previewState.translatedText.isNullOrBlank() ->
            stringResource(R.string.social_chat_reply_preview_sending, langName, previewState.translatedText)

        else -> stringResource(R.string.social_chat_reply_preview_hint, langName)
    }

    Surface(
        color = cs.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_outgoing_translation_preview"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.social_chat_reply_in_chip, replyLanguageCode.uppercase()),
                    checked = true,
                    onClick = onPickLanguage,
                    modifier = Modifier.testTag("chat_reply_language_chip"),
                )
                Text(
                    text = previewLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (previewState.errorMessage != null) cs.error else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_reply_preview_text"),
                )
                ThemedIconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("chat_reply_preview_close"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.social_chat_reply_translate_close_cd),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * Confirmation dialog prompting the resident before downloading an ~30 MB offline ML Kit
 * language pack (especially when Wi-Fi-only downloads are active on a metered network).
 */
@Composable
internal fun ModelDownloadConfirmationDialog(
    prompt: PendingModelDownloadPrompt,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val srcName = SupportedTranslationLanguages.displayNameFor(prompt.sourceLanguage)
    val dstName = SupportedTranslationLanguages.displayNameFor(prompt.targetLanguage)
    val titleRes = if (prompt.isLowStorage) {
        R.string.social_chat_model_download_low_storage_title
    } else {
        R.string.social_chat_model_download_title
    }
    val body = when {
        prompt.isLowStorage -> stringResource(
            R.string.social_chat_model_download_low_storage_body,
            srcName,
            dstName,
            prompt.estimatedSizeMb,
        )

        prompt.isMeteredConnection && prompt.wifiOnlyEnabled -> stringResource(
            R.string.social_chat_model_download_metered_body,
            srcName,
            dstName,
            prompt.estimatedSizeMb,
        )

        else -> stringResource(
            R.string.social_chat_model_download_body,
            srcName,
            dstName,
            prompt.estimatedSizeMb,
        )
    }
    ThemedAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = { Text(body) },
        confirmButton = {
            if (prompt.isLowStorage) {
                ThemedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("model_download_low_storage_dismiss_button"),
                ) {
                    Text(stringResource(R.string.social_chat_model_download_cancel))
                }
            } else {
                ThemedButton(
                    onClick = onConfirm,
                    modifier = Modifier.testTag("model_download_confirm_button"),
                ) {
                    Text(stringResource(R.string.social_chat_model_download_confirm))
                }
            }
        },
        dismissButton = if (prompt.isLowStorage) {
            null
        } else {
            {
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.testTag("model_download_cancel_button"),
                ) {
                    Text(stringResource(R.string.social_chat_model_download_cancel))
                }
            }
        },
        modifier = Modifier.testTag("model_download_confirmation_dialog"),
    )
}
