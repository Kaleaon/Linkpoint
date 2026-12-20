package app.linkpoint.viewer.ui.poser

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.UploadedAssetResult
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.AssetUploadLogic
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** Hand pose presets supported by Second Life `.anim` v1.0 headers (`handPose`). */
data class HandPoseOption(
    val id: Int,
    @param:StringRes val labelRes: Int,
)

// Canonical Second Life LLHandMotion::eHandPose enum IDs for .anim v1.0 headers.
private const val HAND_POSE_SPREAD = 0
private const val HAND_POSE_RELAXED = 1
private const val HAND_POSE_POINT_BOTH = 2
private const val HAND_POSE_FIST = 3
private const val HAND_POSE_PEACE_R = 12
private const val HAND_POSE_PALM_R = 13

val POSER_HAND_POSE_OPTIONS: List<HandPoseOption> = listOf(
    HandPoseOption(HAND_POSE_RELAXED, R.string.world_poser_publish_hand_pose_relaxed),
    HandPoseOption(HAND_POSE_SPREAD, R.string.world_poser_publish_hand_pose_spread),
    HandPoseOption(HAND_POSE_FIST, R.string.world_poser_publish_hand_pose_fist),
    HandPoseOption(HAND_POSE_POINT_BOTH, R.string.world_poser_publish_hand_pose_point),
    HandPoseOption(HAND_POSE_PEACE_R, R.string.world_poser_publish_hand_pose_peace),
    HandPoseOption(HAND_POSE_PALM_R, R.string.world_poser_publish_hand_pose_open_palm),
)

/** Optional classic Second Life `.anim` v1.0 facial emote fallback (`emoteName`). */
data class EmoteFallbackOption(
    val emoteName: String,
    val label: String,
)

val POSER_EMOTE_OPTIONS: List<EmoteFallbackOption> = listOf(
    EmoteFallbackOption("", "None"),
    EmoteFallbackOption("express_smile", "Smile"),
    EmoteFallbackOption("express_toothsmile", "Tooth Smile"),
    EmoteFallbackOption("express_laugh", "Laugh"),
    EmoteFallbackOption("express_frown", "Frown"),
    EmoteFallbackOption("express_surprise", "Surprise"),
    EmoteFallbackOption("express_wink", "Wink"),
    EmoteFallbackOption("express_sad", "Sad"),
    EmoteFallbackOption("express_anger", "Anger"),
    EmoteFallbackOption("express_kiss", "Kiss"),
)

/**
 * Injectable backend actions for [PoserPublishDialog], delegating to [app.linkpoint.viewer.ViewerHost]
 * and [app.linkpoint.core.ViewerSession] in production and fakes in Robolectric tests.
 */
interface PoserPublishActions {
    fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim

    suspend fun requestAnimationUploadQuote(
        name: String,
        description: String,
    ): AssetUploadQuote

    suspend fun uploadAnimationAsset(
        name: String,
        animBytes: ByteArray,
        description: String,
        quote: AssetUploadQuote,
    ): UploadedAssetResult

    fun finishPublish(
        assetId: UUID,
        playInWorld: Boolean,
    )
}

private sealed interface PublishDialogStep {
    data object Configure : PublishDialogStep
    data object Quoting : PublishDialogStep
    data class ConfirmFee(
        val compiled: CompiledPoseAnim,
        val quote: AssetUploadQuote,
        val cleanName: String,
        val description: String,
        val options: PoseAnimExportOptions,
    ) : PublishDialogStep
    data class Uploading(val quote: AssetUploadQuote) : PublishDialogStep
}

private const val SAVED_CONFIRM_FEE_FIELD_COUNT = 23

/**
 * Two-step Poser Studio animation publish dialog:
 * 1. Configure `.anim` v1.0 options (name, priority 0..6, loop, ease-in/out, hand pose, play-in-world).
 * 2. Request server L$ fee quote via `requestAnimationUploadQuote` and require explicit user
 *    confirmation before invoking `uploadAnimationAsset` (never auto-spends Linden Dollars).
 */
@Composable
fun PoserPublishDialog(
    initialName: String,
    actions: PoserPublishActions,
    onDismiss: () -> Unit,
    onPublished: (name: String, result: UploadedAssetResult, playedInWorld: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()

    val defaultPoseName = stringResource(R.string.world_poser_publish_default_name)
    val compileErrorFallback = stringResource(R.string.world_poser_publish_error_compile)
    val quoteErrorFallback = stringResource(R.string.world_poser_publish_error_quote)
    val uploadErrorFallback = stringResource(R.string.world_poser_publish_error_upload)

    val animNameState = rememberSaveable(initialName) {
        mutableStateOf(initialName.ifBlank { defaultPoseName }.take(63))
    }
    val priorityState = rememberSaveable { mutableIntStateOf(4) }
    val loopState = rememberSaveable { mutableStateOf(true) }
    val easeInState = rememberSaveable { mutableFloatStateOf(0.3f) }
    val easeOutState = rememberSaveable { mutableFloatStateOf(0.3f) }
    val handPoseState = rememberSaveable { mutableIntStateOf(HAND_POSE_RELAXED) }
    val emoteNameState = rememberSaveable { mutableStateOf("") }
    val playAfterUploadState = rememberSaveable { mutableStateOf(true) }
    val stepSaver = remember(actions) {
        listSaver<PublishDialogStep, Any?>(
            save = { step ->
                when (step) {
                    is PublishDialogStep.ConfirmFee -> listOf(
                        step.cleanName,
                        step.description,
                        step.quote.assetType,
                        step.quote.inventoryType,
                        step.quote.assetTypeCode,
                        step.quote.invTypeCode,
                        step.quote.folderId.toString(),
                        step.quote.name,
                        step.quote.description,
                        step.quote.nextOwnerMask,
                        step.quote.uploaderUrl,
                        step.quote.uploadPrice,
                        step.quote.state,
                        step.quote.resourceCost,
                        step.quote.downloadCost,
                        step.quote.physicsCost,
                        step.quote.serverCost,
                        step.options.priority,
                        step.options.loop,
                        step.options.easeInSec,
                        step.options.easeOutSec,
                        step.options.handPose,
                        step.options.emoteName,
                    )

                    PublishDialogStep.Configure,
                    PublishDialogStep.Quoting,
                    is PublishDialogStep.Uploading,
                    -> emptyList()
                }
            },
            restore = { saved ->
                if (saved.size < SAVED_CONFIRM_FEE_FIELD_COUNT) {
                    PublishDialogStep.Configure
                } else {
                    runCatching {
                        val options = PoseAnimExportOptions(
                            priority = saved[17] as Int,
                            loop = saved[18] as Boolean,
                            easeInSec = saved[19] as Float,
                            easeOutSec = saved[20] as Float,
                            handPose = saved[21] as Int,
                            emoteName = saved[22] as String,
                        )
                        val quote = AssetUploadQuote(
                            assetType = saved[2] as String,
                            inventoryType = saved[3] as String,
                            assetTypeCode = saved[4] as Int,
                            invTypeCode = saved[5] as Int,
                            folderId = UUID.fromString(saved[6] as String),
                            name = saved[7] as String,
                            description = saved[8] as String,
                            nextOwnerMask = saved[9] as Int,
                            uploaderUrl = saved[10] as String,
                            uploadPrice = saved[11] as Int,
                            state = saved[12] as String,
                            resourceCost = saved[13] as Double?,
                            downloadCost = saved[14] as Double?,
                            physicsCost = saved[15] as Double?,
                            serverCost = saved[16] as Double?,
                        )
                        val compiled = actions.compilePose(options)
                        PublishDialogStep.ConfirmFee(
                            compiled = compiled,
                            quote = quote,
                            cleanName = saved[0] as String,
                            description = saved[1] as String,
                            options = options,
                        )
                    }.getOrElse { PublishDialogStep.Configure }
                }
            },
        )
    }
    val stepState = rememberSaveable(stateSaver = stepSaver) {
        mutableStateOf<PublishDialogStep>(PublishDialogStep.Configure)
    }
    val errorMessageState = rememberSaveable { mutableStateOf<String?>(null) }

    val currentStep = stepState.value
    val title = when (currentStep) {
        is PublishDialogStep.ConfirmFee -> stringResource(R.string.world_poser_publish_confirm_title)
        else -> stringResource(R.string.world_poser_publish_dialog_title)
    }

    ThemedDialog(
        title = title,
        onDismissRequest = {
            if (currentStep !is PublishDialogStep.Uploading) onDismiss()
        },
        canDismiss = currentStep !is PublishDialogStep.Uploading,
        confirmButton = {
            when (currentStep) {
                PublishDialogStep.Configure -> {
                    ThemedButton(
                        onClick = {
                            val cleanName = animNameState.value.trim().ifBlank { defaultPoseName }.take(63)
                            val desc = "Created in Linkpoint Poser Studio"
                            val options = PoseAnimExportOptions(
                                priority = priorityState.intValue,
                                loop = loopState.value,
                                easeInSec = easeInState.floatValue,
                                easeOutSec = easeOutState.floatValue,
                                handPose = handPoseState.intValue,
                                emoteName = emoteNameState.value,
                            )
                            errorMessageState.value = null
                            val compiled = runCatching { actions.compilePose(options) }.getOrElse { err ->
                                errorMessageState.value = err.message?.takeIf { it.isNotBlank() } ?: compileErrorFallback
                                return@ThemedButton
                            }
                            stepState.value = PublishDialogStep.Quoting
                            scope.launch {
                                try {
                                    val quote = actions.requestAnimationUploadQuote(cleanName, desc)
                                    stepState.value = PublishDialogStep.ConfirmFee(
                                        compiled = compiled,
                                        quote = quote,
                                        cleanName = cleanName,
                                        description = desc,
                                        options = options,
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (err: Exception) {
                                    stepState.value = PublishDialogStep.Configure
                                    errorMessageState.value = err.message?.takeIf { it.isNotBlank() } ?: quoteErrorFallback
                                }
                            }
                        },
                        enabled = animNameState.value.isNotBlank(),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("poser_publish_request_quote_button"),
                    ) {
                        Text(stringResource(R.string.world_poser_publish_request_quote))
                    }
                }

                is PublishDialogStep.ConfirmFee -> {
                    val feeText = AssetUploadLogic.formatLindenOrPlaceholder(currentStep.quote.uploadPrice)
                    ThemedButton(
                        onClick = {
                            errorMessageState.value = null
                            stepState.value = PublishDialogStep.Uploading(currentStep.quote)
                            val playAfter = playAfterUploadState.value
                            scope.launch {
                                try {
                                    val uploaded = actions.uploadAnimationAsset(
                                        name = currentStep.cleanName,
                                        animBytes = currentStep.compiled.animBytes,
                                        description = currentStep.description,
                                        quote = currentStep.quote,
                                    )
                                    actions.finishPublish(uploaded.assetId, playAfter)
                                    onPublished(currentStep.cleanName, uploaded, playAfter)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (err: Exception) {
                                    stepState.value = PublishDialogStep.Configure
                                    errorMessageState.value = err.message?.takeIf { it.isNotBlank() } ?: uploadErrorFallback
                                }
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("poser_publish_confirm_upload_button"),
                    ) {
                        Text(stringResource(R.string.world_poser_publish_confirm_action, feeText))
                    }
                }

                PublishDialogStep.Quoting, is PublishDialogStep.Uploading -> {}
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = {
                    if (currentStep is PublishDialogStep.ConfirmFee) {
                        stepState.value = PublishDialogStep.Configure
                    } else if (currentStep !is PublishDialogStep.Uploading) {
                        onDismiss()
                    }
                },
                enabled = currentStep !is PublishDialogStep.Uploading,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("poser_publish_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("poser_publish_dialog_body"),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            when (currentStep) {
                PublishDialogStep.Configure -> {
                    ThemedTextField(
                        value = animNameState.value,
                        onValueChange = { animNameState.value = it.take(63) },
                        label = { Text(stringResource(R.string.world_poser_publish_name_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("poser_publish_name_input"),
                    )

                    Text(
                        text = stringResource(R.string.world_poser_publish_priority_label),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (p in 0..6) {
                            ThemedChip(
                                selected = priorityState.intValue == p,
                                onClick = { priorityState.intValue = p },
                                label = { Text(stringResource(R.string.world_poser_publish_priority_chip, p)) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("poser_publish_priority_$p"),
                            )
                        }
                    }

                    ThemedSwitchRow(
                        title = stringResource(R.string.world_poser_publish_loop_title),
                        summary = stringResource(R.string.world_poser_publish_loop_summary),
                        checked = loopState.value,
                        onCheckedChange = { loopState.value = it },
                        modifier = Modifier.testTag("poser_publish_loop_switch"),
                    )

                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_poser_publish_ease_in_label),
                        value = easeInState.floatValue,
                        onValueChange = { easeInState.floatValue = it },
                        valueRange = 0f..2f,
                        valueFormatter = { "${LocaleFormatters.formatDecimal(it, decimals = 1)}s" },
                        precisionStep = 0.1f,
                        defaultValue = 0.3f,
                        testTagPrefix = "poser_publish_ease_in",
                        sliderModifier = Modifier.testTag("poser_publish_ease_in_slider"),
                    )

                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_poser_publish_ease_out_label),
                        value = easeOutState.floatValue,
                        onValueChange = { easeOutState.floatValue = it },
                        valueRange = 0f..2f,
                        valueFormatter = { "${LocaleFormatters.formatDecimal(it, decimals = 1)}s" },
                        precisionStep = 0.1f,
                        defaultValue = 0.3f,
                        testTagPrefix = "poser_publish_ease_out",
                        sliderModifier = Modifier.testTag("poser_publish_ease_out_slider"),
                    )

                    Text(
                        text = stringResource(R.string.world_poser_publish_hand_pose_label),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in POSER_HAND_POSE_OPTIONS) {
                            ThemedChip(
                                selected = handPoseState.intValue == opt.id,
                                onClick = { handPoseState.intValue = opt.id },
                                label = { Text(stringResource(opt.labelRes)) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("poser_publish_hand_pose_${opt.id}"),
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.world_poser_publish_emote_label),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (opt in POSER_EMOTE_OPTIONS) {
                            val tagSuffix = opt.emoteName.ifEmpty { "none" }
                            ThemedChip(
                                selected = emoteNameState.value == opt.emoteName,
                                onClick = { emoteNameState.value = opt.emoteName },
                                label = {
                                    Text(
                                        if (opt.emoteName.isEmpty()) {
                                            stringResource(R.string.world_poser_publish_emote_none)
                                        } else {
                                            opt.label
                                        },
                                    )
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("poser_publish_emote_$tagSuffix"),
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    ThemedSwitchRow(
                        title = stringResource(R.string.world_poser_publish_play_after_title),
                        summary = stringResource(R.string.world_poser_publish_play_after_summary),
                        checked = playAfterUploadState.value,
                        onCheckedChange = { playAfterUploadState.value = it },
                        modifier = Modifier.testTag("poser_publish_play_after_switch"),
                    )
                }

                PublishDialogStep.Quoting -> {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Inline,
                        size = 18.dp,
                        label = stringResource(R.string.world_poser_publish_quoting),
                        labelStyle = MaterialTheme.typography.bodyMedium,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: LinkpointLoadingLayout.Inline embedded inside dialog column
                        modifier = Modifier.testTag("poser_publish_quoting_indicator"),
                    )
                }

                is PublishDialogStep.ConfirmFee -> {
                    val feeText = AssetUploadLogic.formatLindenOrPlaceholder(currentStep.quote.uploadPrice)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                        modifier = Modifier.testTag("poser_publish_fee_confirm_section"),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.world_poser_publish_confirm_body,
                                currentStep.cleanName,
                                feeText,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("poser_publish_quoted_fee_text"),
                        )
                        val loopModeLabel = stringResource(
                            if (currentStep.compiled.loop) {
                                R.string.world_poser_publish_looping
                            } else {
                                R.string.world_poser_publish_one_shot
                            },
                        )
                        Text(
                            text = pluralStringResource(
                                R.plurals.world_poser_publish_anim_summary,
                                currentStep.compiled.jointCount,
                                currentStep.compiled.jointCount,
                                currentStep.compiled.priority,
                                loopModeLabel,
                                currentStep.compiled.animBytes.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is PublishDialogStep.Uploading -> {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Inline,
                        size = 18.dp,
                        label = stringResource(R.string.world_poser_publish_uploading),
                        labelStyle = MaterialTheme.typography.bodyMedium,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: LinkpointLoadingLayout.Inline embedded inside dialog column
                        modifier = Modifier.testTag("poser_publish_uploading_indicator"),
                    )
                }
            }

            errorMessageState.value?.let { err ->
                ThemedInlineStatusText(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("poser_publish_error_text"),
                )
            }
        }
    }
}
