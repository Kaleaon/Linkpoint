package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AbuseReportCategory
import app.linkpoint.core.model.AbuseReportRequest
import app.linkpoint.core.model.AbuseReportResult
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.ConfirmDiscardChangesDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointExpandableSemantics
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pure validation and formatting helpers for [ReportAbuseDialog]. */
object ReportAbuseValidation {
    fun canSubmit(
        category: AbuseReportCategory?,
        summary: String,
        isSubmitting: Boolean,
        submitted: Boolean = false,
    ): Boolean = category != null && summary.trim().isNotEmpty() && !isSubmitting && !submitted

    fun formatLocation(regionName: String?, position: Vec3?): String {
        val region = regionName?.takeIf { it.isNotBlank() } ?: "—"
        val coords = position?.let {
            LocaleFormatters.format(
                "(%d, %d, %d)",
                it.x.roundToInt(),
                it.y.roundToInt(),
                it.z.roundToInt(),
            )
        } ?: "—"
        return "$region $coords"
    }
}

/**
 * Guided Report Abuse dialog matching Official Second Life Viewer (`llfloaterreporter.cpp`):
 * - Displays pre-populated offender, object, and region coordinate metadata (rendering unknown
 *   values as `—`).
 * - Requires an explicit category selection and non-empty summary before enabling submission.
 * - Optionally attaches a JPEG2000 viewport screenshot via `SnapshotCapture` + `J2kEncoder` when
 *   `SendUserReportWithScreenshot` is available, falling back cleanly to UDP `UserReport` (Low 133).
 * - Never submits automatically; always requires explicit user confirmation.
 */
@Composable
fun ReportAbuseDialog(
    host: ViewerHost,
    target: ViewerHost.AbuseReportTarget,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val hasScreenshotCap = remember(host.session) { host.session.hasAbuseReportScreenshotCapability() }
    val targetKey = remember(target) {
        "${target.abuserId}|${target.objectId}|${target.regionId}|${target.abuserName}|${target.objectName}"
    }

    var selectedCategory by rememberSaveable(targetKey) { mutableStateOf<AbuseReportCategory?>(null) }
    var categoryMenuOpen by remember(targetKey) { mutableStateOf(false) }
    var summary by rememberSaveable(targetKey) { mutableStateOf("") }
    var details by rememberSaveable(targetKey) { mutableStateOf("") }
    var attachScreenshot by rememberSaveable(targetKey, hasScreenshotCap) { mutableStateOf(hasScreenshotCap) }
    var isSubmitting by remember(targetKey) { mutableStateOf(false) }
    var submittedResult by remember(targetKey) { mutableStateOf<AbuseReportResult?>(null) }
    var errorMessage by remember(targetKey) { mutableStateOf<String?>(null) }
    val submitFailedMsg = stringResource(R.string.report_abuse_error_submit_failed)
    var showDiscardConfirm by remember(targetKey) { mutableStateOf(false) }

    val hasUnsavedDraft = submittedResult == null && (
        selectedCategory != null ||
            summary.isNotEmpty() ||
            details.isNotEmpty() ||
            attachScreenshot != hasScreenshotCap
        )
    val requestDismiss: () -> Unit = {
        if (!isSubmitting) {
            if (hasUnsavedDraft) {
                showDiscardConfirm = true
            } else {
                onDismiss()
            }
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    val offenderDisplay = remember(target) {
        when {
            !target.abuserName.isNullOrBlank() && target.abuserId != null ->
                "${target.abuserName} (${target.abuserId})"

            !target.abuserName.isNullOrBlank() -> target.abuserName

            target.abuserId != null -> target.abuserId.toString()

            else -> "—"
        }
    }
    val objectDisplay = remember(target) {
        when {
            !target.objectName.isNullOrBlank() && target.objectId != null ->
                "${target.objectName} (${target.objectId})"

            !target.objectName.isNullOrBlank() -> target.objectName

            target.objectId != null -> target.objectId.toString()

            else -> null
        }
    }
    val locationDisplay = remember(target) {
        ReportAbuseValidation.formatLocation(target.regionName, target.position)
    }

    ThemedDialog(
        title = stringResource(R.string.report_abuse_title),
        subtitle = stringResource(R.string.report_abuse_subtitle),
        onDismissRequest = onDismiss,
        canDismiss = !isSubmitting && !hasUnsavedDraft,
        onDismissBlocked = {
            if (!isSubmitting && hasUnsavedDraft) {
                showDiscardConfirm = true
            }
        },
        accentColor = cs.error,
        maxWidth = 540.dp,
        maxHeight = 680.dp,
        scrollableBody = false,
        modifier = Modifier.testTag("report_abuse_dialog"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.report_abuse_target_section))
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("report_abuse_metadata_card"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MetadataRow(
                        label = stringResource(R.string.report_abuse_offender_label),
                        value = offenderDisplay,
                    )
                    if (objectDisplay != null) {
                        MetadataRow(
                            label = stringResource(R.string.report_abuse_object_label),
                            value = objectDisplay,
                        )
                    }
                    MetadataRow(
                        label = stringResource(R.string.report_abuse_location_label),
                        value = locationDisplay,
                    )
                }
            }

            // Category selector
            ThemedSectionTitle(stringResource(R.string.report_abuse_category_label))
            Box(modifier = Modifier.fillMaxWidth()) {
                val canSelectCategory = !isSubmitting && submittedResult == null
                Surface(
                    color = cs.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(
                        1.dp,
                        if (selectedCategory != null) cs.primary.copy(alpha = 0.6f) else cs.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .themedEnabledState(canSelectCategory)
                        .linkpointExpandableSemantics(
                            expanded = categoryMenuOpen,
                            role = Role.DropdownList,
                        )
                        .audioClickable(
                            enabled = canSelectCategory,
                            role = Role.DropdownList,
                        ) { categoryMenuOpen = true }
                        .testTag("report_abuse_category_selector"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = selectedCategory?.let { stringResource(it.labelRes()) }
                                ?: stringResource(R.string.report_abuse_category_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selectedCategory != null) cs.onSurface else cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                        )
                    }
                }
                ThemedDropdownMenu(
                    expanded = categoryMenuOpen,
                    onDismissRequest = { categoryMenuOpen = false },
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .testTag("report_abuse_category_menu"),
                ) {
                    AbuseReportCategory.entries.forEach { cat ->
                        ThemedDropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(cat.labelRes()),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            onClick = {
                                selectedCategory = cat
                                categoryMenuOpen = false
                                errorMessage = null
                            },
                            modifier = Modifier.testTag("report_abuse_category_${cat.id}"),
                        )
                    }
                }
            }

            ThemedTextField(
                value = summary,
                onValueChange = {
                    summary = it.take(254)
                    errorMessage = null
                },
                label = { Text(stringResource(R.string.report_abuse_summary_label)) },
                placeholder = { Text(stringResource(R.string.report_abuse_summary_placeholder)) },
                singleLine = true,
                enabled = !isSubmitting && submittedResult == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("report_abuse_summary_field"),
            )

            ThemedTextField(
                value = details,
                onValueChange = {
                    details = it.take(4096)
                    errorMessage = null
                },
                label = { Text(stringResource(R.string.report_abuse_details_label)) },
                placeholder = { Text(stringResource(R.string.report_abuse_details_placeholder)) },
                minLines = 3,
                maxLines = 6,
                enabled = !isSubmitting && submittedResult == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("report_abuse_details_field"),
            )

            ThemedSwitchRow(
                title = stringResource(R.string.report_abuse_screenshot_label),
                summary = stringResource(
                    if (hasScreenshotCap) {
                        R.string.report_abuse_screenshot_hint
                    } else {
                        R.string.report_abuse_screenshot_fallback_hint
                    },
                ),
                checked = attachScreenshot && hasScreenshotCap,
                enabled = hasScreenshotCap && !isSubmitting && submittedResult == null,
                onCheckedChange = { attachScreenshot = it },
                modifier = Modifier.testTag("report_abuse_screenshot_toggle"),
            )

            errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("report_abuse_error_text"),
                )
            }

            submittedResult?.let { res ->
                val successColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
                Surface(
                    color = successColors.container,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("report_abuse_success_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = successColors.content,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = res.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = successColors.content,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                }
            } ?: Text(
                text = stringResource(R.string.report_abuse_confirmation_note),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (submittedResult != null) {
                ThemedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("report_abuse_done_btn"),
                ) {
                    Text(stringResource(R.string.report_abuse_close))
                }
            } else {
                ThemedButton(
                    onClick = requestDismiss,
                    enabled = !isSubmitting,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("report_abuse_cancel_btn"),
                ) {
                    Text(stringResource(R.string.report_abuse_cancel))
                }
                Spacer(Modifier.width(8.dp))
                val canSubmit = ReportAbuseValidation.canSubmit(
                    category = selectedCategory,
                    summary = summary,
                    isSubmitting = isSubmitting,
                    submitted = submittedResult != null,
                )
                ThemedButton(
                    onClick = {
                        val cat = selectedCategory ?: return@ThemedButton
                        isSubmitting = true
                        errorMessage = null
                        scope.launch {
                            val result = runCatching {
                                val j2kBytes = if (attachScreenshot && hasScreenshotCap) {
                                    host.captureAbuseReportScreenshotJ2k()
                                } else {
                                    null
                                }
                                host.session.submitAbuseReport(
                                    AbuseReportRequest(
                                        category = cat,
                                        summary = summary.trim(),
                                        details = details.trim(),
                                        abuserId = target.abuserId,
                                        abuserName = target.abuserName,
                                        objectId = target.objectId,
                                        objectName = target.objectName,
                                        position = target.position,
                                        regionName = target.regionName,
                                        regionId = target.regionId,
                                        screenshotJ2kBytes = j2kBytes,
                                        versionString = "Linkpoint Viewer ${BuildConfig.VERSION_NAME}",
                                    ),
                                )
                            }
                            isSubmitting = false
                            result.onSuccess { res ->
                                submittedResult = res
                            }.onFailure { err ->
                                errorMessage = err.message ?: submitFailedMsg
                            }
                        }
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("report_abuse_submit_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Flag,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (isSubmitting) R.string.report_abuse_submitting else R.string.report_abuse_submit,
                        ),
                    )
                }
            }
        }
    }

    if (showDiscardConfirm && !isSubmitting) {
        ConfirmDiscardChangesDialog(
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
            discardTestTag = "report_abuse_discard_confirm",
            keepEditingTestTag = "report_abuse_discard_keep_editing",
        )
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
