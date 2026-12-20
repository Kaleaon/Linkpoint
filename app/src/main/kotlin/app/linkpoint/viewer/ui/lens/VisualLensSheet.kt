package app.linkpoint.viewer.ui.lens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.TranslationSkipReason
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.ViewerUriAction
import app.linkpoint.viewer.R
import app.linkpoint.viewer.lens.VisualLensActionItem
import app.linkpoint.viewer.lens.VisualLensEngineFailure
import app.linkpoint.viewer.lens.VisualLensFallbackReason
import app.linkpoint.viewer.lens.VisualLensScanFailureReason
import app.linkpoint.viewer.lens.VisualLensScanState
import app.linkpoint.viewer.lens.VisualLensSourceKind
import app.linkpoint.viewer.lens.VisualLensStatusNotice
import app.linkpoint.viewer.lens.VisualLensTranslationErrorReason
import app.linkpoint.viewer.lens.VisualLensTranslationState
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus

/**
 * Bottom sheet presenting Visual Lens OCR text, decoded QR payloads, safe SLURL/web link chips,
 * source switching between prim texture and viewport crop, and governed offline translation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisualLensSheet(
    title: String,
    scanState: VisualLensScanState,
    translationState: VisualLensTranslationState,
    canSwitchToPrimTexture: Boolean,
    statusNotice: VisualLensStatusNotice?,
    onSwitchToViewportCrop: () -> Unit,
    onSwitchToPrimTexture: () -> Unit,
    onRetryScan: () -> Unit,
    onRecaptureViewport: () -> Unit,
    onActionItemClick: (VisualLensActionItem) -> Unit,
    onCopyText: (String) -> Unit,
    onShareText: (String) -> Unit,
    onTranslate: () -> Unit,
    onToggleShowOriginal: () -> Unit,
    onConfirmModelDownload: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val sourceKind = scanState.sourceKind
    val sourceLabel = stringResource(
        if (sourceKind == VisualLensSourceKind.PRIM_TEXTURE) {
            R.string.visual_lens_source_prim_texture
        } else {
            R.string.visual_lens_source_viewport_crop
        },
    )

    ThemedToolPanel(
        title = title,
        subtitle = sourceLabel,
        onClose = onDismiss,
        closeTestTag = "visual_lens_close",
        modifier = modifier
            .fillMaxWidth()
            .testTag("visual_lens_sheet"),
    ) {
        val density = look.densityTokens
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            VisualLensSourceControlRow(
                sourceKind = sourceKind,
                canSwitchToPrimTexture = canSwitchToPrimTexture,
                fallbackReason = scanState.fallbackReason,
                onSwitchToViewportCrop = onSwitchToViewportCrop,
                onSwitchToPrimTexture = onSwitchToPrimTexture,
            )

            if (statusNotice != null && statusNotice.message.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2)) {
                    Text(
                        text = statusNotice.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (statusNotice.copyableUri != null) cs.error else cs.primary,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("visual_lens_status"),
                    )
                    val copyableUri = statusNotice.copyableUri
                    if (!copyableUri.isNullOrBlank()) {
                        ThemedHudChip(
                            label = stringResource(R.string.visual_lens_action_copy_link),
                            icon = Icons.Filled.ContentCopy,
                            onClick = { onCopyText(copyableUri) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("visual_lens_status_copy_link"),
                        )
                    }
                }
            }

            when (scanState) {
                is VisualLensScanState.Loading -> {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Inline,
                        size = 20.dp,
                        label = stringResource(R.string.visual_lens_scanning),
                        labelStyle = MaterialTheme.typography.bodyMedium,
                        labelColor = cs.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .testTag("visual_lens_scanning_indicator"),
                    )
                }

                is VisualLensScanState.Error -> {
                    VisualLensErrorCard(
                        reason = scanState.reason,
                        onRetryScan = onRetryScan,
                        onAdjustCrop = onSwitchToViewportCrop,
                        onRecaptureViewport = onRecaptureViewport,
                    )
                }

                is VisualLensScanState.Empty -> {
                    if (scanState.failedEngines.isNotEmpty()) {
                        VisualLensPartialFailureNotice(failedEngines = scanState.failedEngines)
                    }
                    Surface(
                        shape = look.cardShape,
                        color = cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("visual_lens_empty_state"),
                    ) {
                        Column(
                            modifier = Modifier.padding(density.cardContentPadding),
                            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                        ) {
                            Text(
                                text = stringResource(R.string.visual_lens_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .linkpointPoliteStatus()
                                    .testTag("visual_lens_empty_notice"),
                            )
                            ThemedHudChip(
                                label = stringResource(
                                    if (sourceKind == VisualLensSourceKind.PRIM_TEXTURE) {
                                        R.string.visual_lens_try_viewport_crop
                                    } else {
                                        R.string.visual_lens_adjust_crop
                                    },
                                ),
                                icon = Icons.Filled.Crop,
                                active = true,
                                onClick = onSwitchToViewportCrop,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("visual_lens_empty_retry_crop"),
                            )
                        }
                    }
                }

                is VisualLensScanState.Content -> {
                    if (scanState.failedEngines.isNotEmpty()) {
                        VisualLensPartialFailureNotice(failedEngines = scanState.failedEngines)
                    }
                    val scanResult = scanState.result
                    if (scanResult.actionItems.isNotEmpty()) {
                        ThemedSectionTitle(stringResource(R.string.visual_lens_section_links))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("visual_lens_links_row"),
                        ) {
                            scanResult.actionItems.forEachIndexed { index, item ->
                                VisualLensActionChip(
                                    item = item,
                                    index = index,
                                    onClick = { onActionItemClick(item) },
                                )
                            }
                        }
                    }

                    if (scanResult.extractedText.isNotBlank()) {
                        if (scanResult.actionItems.isNotEmpty()) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        }
                        VisualLensExtractedTextSection(
                            extractedText = scanResult.extractedText,
                            translationState = translationState,
                            onCopyText = onCopyText,
                            onShareText = onShareText,
                            onTranslate = onTranslate,
                            onToggleShowOriginal = onToggleShowOriginal,
                            onConfirmModelDownload = onConfirmModelDownload,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualLensErrorCard(
    reason: VisualLensScanFailureReason,
    onRetryScan: () -> Unit,
    onAdjustCrop: () -> Unit,
    onRecaptureViewport: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val density = look.densityTokens
    val errorText = when (reason) {
        VisualLensScanFailureReason.CAPTURE_FAILED -> stringResource(R.string.visual_lens_capture_failed)
        VisualLensScanFailureReason.CROP_FAILED -> stringResource(R.string.visual_lens_error_crop_failed)
        VisualLensScanFailureReason.ENGINES_FAILED -> stringResource(R.string.visual_lens_error_scan_failed)
    }

    ThemedSurface(
        shape = look.cardShape,
        containerColor = cs.subtleContainerTint(ContainerTone.ERROR),
        contentColor = cs.error,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("visual_lens_error_state"),
    ) {
        Column(
            modifier = Modifier.padding(density.cardContentPadding),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.error,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("visual_lens_error_message"),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.visual_lens_action_retry),
                    icon = Icons.Filled.Refresh,
                    active = true,
                    accent = cs.primary,
                    onClick = onRetryScan,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visual_lens_error_retry"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.visual_lens_adjust_crop),
                    icon = Icons.Filled.Crop,
                    onClick = onAdjustCrop,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visual_lens_error_adjust_crop"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.visual_lens_crop_recapture),
                    icon = Icons.Filled.CameraAlt,
                    onClick = onRecaptureViewport,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visual_lens_error_recapture"),
                )
            }
        }
    }
}

@Composable
private fun VisualLensPartialFailureNotice(
    failedEngines: Set<VisualLensEngineFailure>,
) {
    val cs = MaterialTheme.colorScheme
    val message = when {
        VisualLensEngineFailure.OCR in failedEngines -> stringResource(R.string.visual_lens_partial_ocr_failed)
        VisualLensEngineFailure.QR in failedEngines -> stringResource(R.string.visual_lens_partial_qr_failed)
        else -> return
    }
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = cs.error,
        modifier = Modifier
            .linkpointPoliteStatus()
            .testTag("visual_lens_partial_failure_notice"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualLensSourceControlRow(
    sourceKind: VisualLensSourceKind,
    canSwitchToPrimTexture: Boolean,
    fallbackReason: VisualLensFallbackReason,
    onSwitchToViewportCrop: () -> Unit,
    onSwitchToPrimTexture: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            verticalArrangement = Arrangement.spacedBy(density.rowVerticalPadding),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (canSwitchToPrimTexture) {
                ThemedChip(
                    selected = sourceKind == VisualLensSourceKind.PRIM_TEXTURE,
                    onClick = {
                        if (sourceKind != VisualLensSourceKind.PRIM_TEXTURE) {
                            onSwitchToPrimTexture()
                        }
                    },
                    label = { Text(stringResource(R.string.visual_lens_switch_to_prim_texture)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visual_lens_source_prim"),
                )
            }
            ThemedChip(
                selected = sourceKind == VisualLensSourceKind.VIEWPORT_CROP,
                onClick = onSwitchToViewportCrop,
                label = {
                    Text(
                        stringResource(
                            if (sourceKind == VisualLensSourceKind.VIEWPORT_CROP) {
                                R.string.visual_lens_adjust_crop
                            } else {
                                R.string.visual_lens_switch_to_viewport_crop
                            },
                        ),
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("visual_lens_source_crop"),
            )
        }

        val fallbackText = fallbackReasonLabel(fallbackReason)
        if (fallbackText != null) {
            Text(
                text = fallbackText,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("visual_lens_fallback_reason"),
            )
        }
    }
}

@Composable
private fun fallbackReasonLabel(reason: VisualLensFallbackReason): String? = when (reason) {
    VisualLensFallbackReason.NONE -> null

    VisualLensFallbackReason.NO_TEXTURE_ENTRY,
    VisualLensFallbackReason.BLANK_OR_NULL_TEXTURE,
    -> stringResource(R.string.visual_lens_fallback_blank_texture)

    VisualLensFallbackReason.SHARED_MEDIA_FACE -> stringResource(R.string.visual_lens_fallback_shared_media)

    VisualLensFallbackReason.NON_STANDARD_UV -> stringResource(R.string.visual_lens_fallback_non_standard_uv)

    VisualLensFallbackReason.TEXTURE_FETCH_FAILED -> stringResource(R.string.visual_lens_fallback_fetch_failed)
}

@Composable
private fun VisualLensActionChip(
    item: VisualLensActionItem,
    index: Int,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val (label, icon, accent) = when (item) {
        is VisualLensActionItem.ViewerUri -> {
            when (val action = item.action) {
                is ViewerUriAction.Teleport -> Triple(
                    stringResource(R.string.visual_lens_action_open_slurl, action.destination.toDisplayLabel()),
                    if (item.fromQr) Icons.Filled.QrCode2 else Icons.Filled.LocationOn,
                    cs.primary,
                )

                is ViewerUriAction.WorldMap -> Triple(
                    stringResource(R.string.visual_lens_action_open_map, action.destination.toDisplayLabel()),
                    Icons.Filled.Map,
                    cs.primary,
                )

                is ViewerUriAction.WebUrl -> Triple(
                    stringResource(R.string.visual_lens_action_open_web, action.host),
                    if (item.fromQr) Icons.Filled.QrCode2 else Icons.Filled.Public,
                    cs.secondary,
                )

                is ViewerUriAction.Chat -> Triple(
                    stringResource(R.string.visual_lens_action_open_chat_cmd, action.channel),
                    Icons.Filled.Language,
                    cs.tertiary,
                )

                is ViewerUriAction.Agent -> Triple(
                    stringResource(R.string.visual_lens_action_open_agent),
                    Icons.Filled.Person,
                    cs.primary,
                )

                is ViewerUriAction.Group -> Triple(
                    stringResource(R.string.visual_lens_action_open_group),
                    Icons.Filled.Person,
                    cs.primary,
                )

                is ViewerUriAction.Parcel -> Triple(
                    stringResource(R.string.visual_lens_action_open_parcel),
                    Icons.Filled.Map,
                    cs.primary,
                )
            }
        }

        is VisualLensActionItem.Pairing -> {
            val detail = when (val payload = item.payload) {
                is PairingPayload.LocalRegion -> payload.label ?: payload.loginUrl
                is PairingPayload.Slurl -> payload.rawUrl
                is PairingPayload.McpClient -> payload.endpointUrl
                is PairingPayload.RoutineTrigger -> payload.routineId
            }
            Triple(
                stringResource(R.string.visual_lens_action_open_pairing, detail.take(32)),
                Icons.Filled.QrCode2,
                cs.tertiary,
            )
        }

        is VisualLensActionItem.PlainQr -> Triple(
            stringResource(R.string.visual_lens_action_copy_qr, item.text.take(36)),
            Icons.Filled.QrCode2,
            cs.secondary,
        )
    }

    ThemedHudChip(
        label = label,
        icon = icon,
        active = true,
        accent = accent,
        onClick = onClick,
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("visual_lens_action_$index"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualLensExtractedTextSection(
    extractedText: String,
    translationState: VisualLensTranslationState,
    onCopyText: (String) -> Unit,
    onShareText: (String) -> Unit,
    onTranslate: () -> Unit,
    onToggleShowOriginal: () -> Unit,
    onConfirmModelDownload: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val activeText = when (translationState) {
        is VisualLensTranslationState.Translated -> {
            if (translationState.showingOriginal) extractedText else translationState.translatedText
        }

        else -> extractedText
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedSectionTitle(
                title = stringResource(R.string.visual_lens_section_text),
                modifier = Modifier.weight(1f),
            )
            if (translationState is VisualLensTranslationState.Translated && !translationState.showingOriginal) {
                Text(
                    text = stringResource(
                        R.string.visual_lens_translated_badge,
                        translationState.sourceLanguage.uppercase(),
                        translationState.targetLanguage.uppercase(),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("visual_lens_translated_badge"),
                )
            }
        }

        Surface(
            shape = look.cardShape,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SelectionContainer {
                Text(
                    text = activeText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                    modifier = Modifier
                        .padding(12.dp)
                        .testTag("visual_lens_extracted_text"),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.visual_lens_action_copy),
                icon = Icons.Filled.ContentCopy,
                onClick = { onCopyText(activeText) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("visual_lens_copy"),
            )
            ThemedHudChip(
                label = stringResource(R.string.visual_lens_action_share),
                icon = Icons.Filled.Share,
                onClick = { onShareText(activeText) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("visual_lens_share"),
            )
            when (translationState) {
                is VisualLensTranslationState.Translating -> {
                    ThemedHudChip(
                        label = stringResource(R.string.visual_lens_action_translating),
                        icon = Icons.Filled.Translate,
                        enabled = false,
                        onClick = {},
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("visual_lens_translate"),
                    )
                }

                is VisualLensTranslationState.Translated -> {
                    ThemedHudChip(
                        label = stringResource(
                            if (translationState.showingOriginal) {
                                R.string.visual_lens_action_show_translation
                            } else {
                                R.string.visual_lens_action_show_original
                            },
                        ),
                        icon = Icons.Filled.Translate,
                        active = !translationState.showingOriginal,
                        selected = !translationState.showingOriginal,
                        onClick = onToggleShowOriginal,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("visual_lens_toggle_translation"),
                    )
                }

                else -> {
                    ThemedHudChip(
                        label = stringResource(R.string.visual_lens_action_translate),
                        icon = Icons.Filled.Translate,
                        onClick = onTranslate,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("visual_lens_translate"),
                    )
                }
            }
        }

        VisualLensTranslationFeedback(
            translationState = translationState,
            onConfirmModelDownload = onConfirmModelDownload,
            onRetryTranslation = onTranslate,
        )
    }
}

@Composable
private fun VisualLensTranslationFeedback(
    translationState: VisualLensTranslationState,
    onConfirmModelDownload: () -> Unit,
    onRetryTranslation: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    when (translationState) {
        is VisualLensTranslationState.ModelDownloadRequired -> {
            Surface(
                shape = look.cardShape,
                color = cs.subtleContainerTint(ContainerTone.SECONDARY),
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("visual_lens_model_download_prompt"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.visual_lens_model_download_title,
                            translationState.sourceLanguage.uppercase(),
                            translationState.targetLanguage.uppercase(),
                            translationState.estimatedSizeMb,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurface,
                    )
                    if (translationState.isLowStorage) {
                        Text(
                            text = stringResource(R.string.visual_lens_model_download_low_storage),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .linkpointAssertiveAlert()
                                .testTag("visual_lens_model_download_low_storage"),
                        )
                    } else if (translationState.wifiOnlyEnabled && translationState.isMeteredConnection) {
                        Text(
                            text = stringResource(R.string.visual_lens_model_download_metered),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (!translationState.isLowStorage) {
                        ThemedHudChip(
                            label = stringResource(R.string.visual_lens_model_download_confirm),
                            icon = Icons.Filled.Download,
                            active = true,
                            onClick = onConfirmModelDownload,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("visual_lens_model_download_confirm"),
                        )
                    }
                }
            }
        }

        is VisualLensTranslationState.Skipped -> {
            val message = when (translationState.reason) {
                TranslationSkipReason.SAME_LANGUAGE -> stringResource(R.string.visual_lens_translation_same_language)
                else -> stringResource(R.string.visual_lens_translation_unavailable)
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("visual_lens_translation_notice"),
            )
        }

        is VisualLensTranslationState.Error -> {
            val errorMessage = when (translationState.reason) {
                VisualLensTranslationErrorReason.MODEL_UNAVAILABLE ->
                    stringResource(R.string.visual_lens_translation_error_model_unavailable)

                VisualLensTranslationErrorReason.TRANSLATION_FAILED ->
                    stringResource(R.string.visual_lens_translation_error_failed)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("visual_lens_translation_error"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.visual_lens_action_retry),
                    icon = Icons.Filled.Refresh,
                    onClick = onRetryTranslation,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("visual_lens_translation_retry"),
                )
            }
        }

        VisualLensTranslationState.Idle,
        VisualLensTranslationState.Translating,
        is VisualLensTranslationState.Translated,
        -> Unit
    }
}
