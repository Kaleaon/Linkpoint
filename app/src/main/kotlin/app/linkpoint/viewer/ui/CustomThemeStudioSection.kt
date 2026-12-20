package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.CustomTheme
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.EditableThemeToken
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.ThemeContrastWarning
import app.linkpoint.viewer.theme.ThemeValidationError
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LocalAdaptiveSheetSpec
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedAlertDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class QuickPickerSwatch(
    val hex: String,
    @param:StringRes val nameRes: Int,
)

private val QUICK_PICKER_SWATCHES = listOf(
    QuickPickerSwatch("#22FF88", R.string.theme_studio_swatch_neon_green),
    QuickPickerSwatch("#00E477", R.string.theme_studio_swatch_emerald),
    QuickPickerSwatch("#FFBD58", R.string.theme_studio_swatch_amber),
    QuickPickerSwatch("#6EC1FF", R.string.theme_studio_swatch_sky_blue),
    QuickPickerSwatch("#D278FF", R.string.theme_studio_swatch_violet),
    QuickPickerSwatch("#FF6B7A", R.string.theme_studio_swatch_coral_red),
    QuickPickerSwatch("#DFE3E1", R.string.theme_studio_swatch_soft_white),
    QuickPickerSwatch("#0A0F0E", R.string.theme_studio_swatch_obsidian),
)

@Composable
internal fun ThemeValidationError.formatLocalized(): String = when (this) {
    ThemeValidationError.EmptyInput ->
        stringResource(R.string.theme_studio_error_empty_input)

    is ThemeValidationError.FileTooLarge ->
        stringResource(R.string.theme_studio_error_file_too_large, sizeKb, maxKb)

    is ThemeValidationError.InvalidJsonSyntax ->
        stringResource(
            R.string.theme_studio_error_invalid_json,
            detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.theme_studio_error_malformed_json),
        )

    is ThemeValidationError.NonObjectRoot ->
        stringResource(R.string.theme_studio_error_non_object_root, actualType)

    is ThemeValidationError.UnsupportedVersion ->
        stringResource(R.string.theme_studio_error_unsupported_version, version, supportedVersion)

    ThemeValidationError.MissingColorsObject ->
        stringResource(R.string.theme_studio_error_missing_colors)

    is ThemeValidationError.MissingRequiredToken ->
        stringResource(
            R.string.theme_studio_error_missing_required_token,
            tokenKey,
            stringResource(labelRes),
        )

    is ThemeValidationError.NonStringToken ->
        stringResource(R.string.theme_studio_error_non_string_token, tokenKey, actualType)

    is ThemeValidationError.InvalidHexColor ->
        stringResource(R.string.theme_studio_error_invalid_hex, tokenKey, rawValue)
}

/**
 * Scrollable body of the Customize tab inside [AppearanceBottomSheet].
 * Matches the approved Theme Studio layout: dismissible error alert, live WCAG AA
 * Low contrast banner, 48-character Theme name input, and 2-column grid of all 15
 * editable color token swatches.
 */
@Composable
internal fun CustomThemeStudioTabContent(
    draftTheme: CustomTheme,
    fallbackColors: Map<String, String>,
    contrastWarnings: List<ThemeContrastWarning>,
    errorMessage: String?,
    statusMessage: String?,
    onDismissError: () -> Unit,
    onRenameTheme: (String) -> Unit,
    onSelectToken: (EditableThemeToken) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val performHaptic = rememberHapticPerformer()
    val adaptiveSpec = LocalAdaptiveSheetSpec.current

    val metadataColumn: @Composable (Modifier) -> Unit = { colModifier ->
        Column(
            modifier = colModifier,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!errorMessage.isNullOrBlank()) {
                ThemedInlineStatusBanner(
                    message = errorMessage,
                    tone = StatusBadgeTone.ERROR,
                    icon = Icons.Filled.Warning,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("theme_studio_error_alert"),
                    trailingAction = {
                        ThemedIconButton(
                            onClick = onDismissError,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("theme_studio_error_dismiss"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.theme_studio_dismiss_error),
                                tint = cs.error,
                            )
                        }
                    },
                )
            }

            if (!statusMessage.isNullOrBlank()) {
                ThemedInlineStatusBanner(
                    message = statusMessage,
                    tone = StatusBadgeTone.POSITIVE,
                    icon = Icons.Filled.Check,
                    textStyle = MaterialTheme.typography.labelMedium,
                    liveRegionMode = LiveRegionMode.Polite,
                    modifier = Modifier.testTag("theme_studio_status_banner"),
                )
            }

            if (contrastWarnings.isNotEmpty()) {
                val warningLook = LocalLinkpointLook.current
                ThemedSurface(
                    role = ThemedSurfaceRole.TILE,
                    containerColor = lp.warn.copy(alpha = 0.12f),
                    border = BorderStroke(warningLook.controlBorderWidth.coerceAtLeast(1.dp), lp.warn.copy(alpha = 0.40f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointPoliteStatus(mergeDescendants = true)
                        .testTag("theme_studio_contrast_warning"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = lp.warn,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.theme_studio_low_contrast_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = lp.warn,
                            )
                            val warningSummary = contrastWarnings.map { warning ->
                                "${stringResource(warning.labelRes)}: ${LocaleFormatters.formatDecimal(warning.ratio, decimals = 1)}:1"
                            }.joinToString(" · ")
                            Text(
                                text = warningSummary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.theme_studio_name_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = "${draftTheme.name.length}/${CustomThemeCodec.MAX_THEME_NAME_LENGTH}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("theme_studio_name_counter"),
                    )
                }
                ThemedTextField(
                    value = draftTheme.name,
                    onValueChange = { updated ->
                        onRenameTheme(updated.take(CustomThemeCodec.MAX_THEME_NAME_LENGTH))
                    },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.theme_studio_name_placeholder)) },
                    accessibilityLabel = stringResource(R.string.theme_studio_name_label),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("theme_studio_name_input"),
                )
            }
        }
    }

    val swatchesColumn: @Composable (Modifier) -> Unit = { colModifier ->
        Column(
            modifier = colModifier,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (pair in CustomThemeCodec.EDITABLE_THEME_TOKENS.chunked(2)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (token in pair) {
                        val resolvedHex = (
                            draftTheme.colors[token.key]
                                ?: fallbackColors[token.key]
                                ?: draftTheme.colors["ink"]
                                ?: "#FFFFFF"
                            ).uppercase(Locale.ROOT)
                        val swatchColor = CustomThemeCodec.parseHexToColor(resolvedHex) ?: cs.primary
                        TokenSwatchTile(
                            token = token,
                            hex = resolvedHex,
                            swatchColor = swatchColor,
                            onClick = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onSelectToken(token)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val useTwoColumn = adaptiveSpec.twoColumn || maxWidth >= 600.dp
        if (useTwoColumn) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("theme_studio_two_column_layout"),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                metadataColumn(Modifier.weight(0.42f))
                swatchesColumn(Modifier.weight(0.58f))
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                metadataColumn(Modifier.fillMaxWidth())
                swatchesColumn(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun TokenSwatchTile(
    token: EditableThemeToken,
    hex: String,
    swatchColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small

    Surface(
        shape = shape,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .audioClickable(role = Role.Button, onClick = onClick)
            .testTag("theme_token_${token.key}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(1.dp, cs.outlineVariant, CircleShape),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(token.labelRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = hex,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Pinned bottom action bar for the Customize tab: full-width Save to device primary CTA
 * above a four-action secondary row (Share link, Export JSON, Import, Reset), all meeting
 * the 48 dp minimum touch target height.
 */
@Composable
internal fun CustomThemeStudioFooter(
    onSave: () -> Unit,
    onShareLink: () -> Unit,
    onExportJson: () -> Unit,
    onImportJson: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val buttonShape = MaterialTheme.shapes.small

    Surface(
        color = cs.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = cs.outlineVariant)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ThemedButton(
                    onClick = {
                        performHaptic(HapticEffect.CHIP_TAP)
                        onSave()
                    },
                    variant = ThemedButtonVariant.PRIMARY,
                    shape = buttonShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("theme_studio_save"),
                ) {
                    Text(
                        text = stringResource(R.string.theme_studio_action_save),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioSecondaryFooterButton(
                            label = stringResource(R.string.theme_studio_action_share_link),
                            tag = "theme_studio_share",
                            onClick = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onShareLink()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        StudioSecondaryFooterButton(
                            label = stringResource(R.string.theme_studio_action_export_json),
                            tag = "theme_studio_export",
                            onClick = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onExportJson()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioSecondaryFooterButton(
                            label = stringResource(R.string.theme_studio_action_import),
                            tag = "theme_studio_import",
                            onClick = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onImportJson()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        StudioSecondaryFooterButton(
                            label = stringResource(R.string.theme_studio_action_reset),
                            tag = "theme_studio_reset",
                            onClick = {
                                performHaptic(HapticEffect.CHIP_TAP)
                                onReset()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioSecondaryFooterButton(
    label: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small

    Surface(
        shape = shape,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .audioClickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurface,
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * In-sheet color picker dialog with HSV sliders, quick preset swatches, and direct
 * `#RGB` / `#RRGGBB` hex editing. Emits live updates immediately on valid changes
 * and reverts to [initialHex] when cancelled or dismissed without tapping Done.
 */
@Composable
internal fun TokenColorPickerDialog(
    token: EditableThemeToken,
    initialHex: String,
    onColorChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val originalHex = remember(token.key) { CustomThemeCodec.normalizeHexColor(initialHex) }
    val initialColor = remember(originalHex, cs.surface) {
        CustomThemeCodec.parseHexToColor(originalHex) ?: cs.surface
    }
    val initialHsv = remember(initialColor) { colorToHsv(initialColor) }
    var hue by remember(token.key) { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember(token.key) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(token.key) { mutableFloatStateOf(initialHsv[2]) }
    var hexText by remember(token.key) { mutableStateOf(originalHex) }
    var hexInvalid by remember(token.key) { mutableStateOf(false) }

    val currentColor = hsvToColor(hue, saturation, value)

    val handleCancel: () -> Unit = {
        if (onCancel != null) {
            onCancel()
        } else {
            onColorChange(originalHex)
            onDismiss()
        }
    }

    fun applyHsv(nextH: Float, nextS: Float, nextV: Float) {
        hue = nextH
        saturation = nextS
        value = nextV
        val nextHex = CustomThemeCodec.colorToHex(hsvToColor(nextH, nextS, nextV))
        hexText = nextHex
        hexInvalid = false
        onColorChange(nextHex)
    }

    ThemedAlertDialog(
        onDismissRequest = handleCancel,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(currentColor)
                        .border(1.dp, cs.outlineVariant, CircleShape),
                )
                Column {
                    Text(
                        text = stringResource(token.labelRes),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = token.key,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ThemedTextField(
                    value = hexText,
                    onValueChange = { input ->
                        hexText = input
                        val trimmed = input.trim()
                        if (CustomThemeCodec.isValidHexColor(trimmed)) {
                            val normalized = CustomThemeCodec.normalizeHexColor(trimmed)
                            val parsed = CustomThemeCodec.parseHexToColor(normalized)
                            if (parsed != null) {
                                val hsv = colorToHsv(parsed)
                                hue = hsv[0]
                                saturation = hsv[1]
                                value = hsv[2]
                                hexInvalid = false
                                onColorChange(normalized)
                            }
                        } else {
                            hexInvalid = true
                        }
                    },
                    label = { Text(stringResource(R.string.theme_studio_color_picker_hex_label)) },
                    singleLine = true,
                    isError = hexInvalid,
                    errorMessage = if (hexInvalid) stringResource(R.string.theme_studio_color_picker_hex_error) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("color_picker_hex_input"),
                )

                ColorChannelSlider(
                    label = stringResource(R.string.theme_studio_color_picker_hue),
                    valueText = "${hue.roundToInt()}°",
                    value = hue,
                    valueRange = 0f..360f,
                    onValueChange = { applyHsv(it, saturation, value) },
                )
                ColorChannelSlider(
                    label = stringResource(R.string.theme_studio_color_picker_saturation),
                    valueText = "${(saturation * 100f).roundToInt()}%",
                    value = saturation,
                    valueRange = 0f..1f,
                    onValueChange = { applyHsv(hue, it, value) },
                )
                ColorChannelSlider(
                    label = stringResource(R.string.theme_studio_color_picker_brightness),
                    valueText = "${(value * 100f).roundToInt()}%",
                    value = value,
                    valueRange = 0f..1f,
                    onValueChange = { applyHsv(hue, saturation, it) },
                )

                val normalizedCurrentHex = CustomThemeCodec.colorToHex(currentColor)
                val swatchShape = MaterialTheme.shapes.extraSmall
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (rowSwatches in QUICK_PICKER_SWATCHES.chunked(4)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (swatch in rowSwatches) {
                                val presetColor = CustomThemeCodec.parseHexToColor(swatch.hex) ?: cs.surface
                                val swatchDescription = stringResource(
                                    R.string.theme_studio_swatch_cd,
                                    stringResource(swatch.nameRes),
                                    swatch.hex,
                                )
                                val isSelected = normalizedCurrentHex.equals(swatch.hex, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .widthIn(min = 48.dp)
                                        .heightIn(min = 48.dp)
                                        .clip(swatchShape)
                                        .semantics {
                                            contentDescription = swatchDescription
                                            selected = isSelected
                                        }
                                        .audioClickable(
                                            role = Role.Button,
                                            sound = UiInteractionSound.SELECTION_TICK,
                                        ) {
                                            val hsv = colorToHsv(presetColor)
                                            applyHsv(hsv[0], hsv[1], hsv[2])
                                        }
                                        .testTag("color_picker_swatch_${swatch.hex.removePrefix("#").lowercase(Locale.ROOT)}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(32.dp)
                                            .clip(swatchShape)
                                            .background(presetColor)
                                            .border(
                                                width = if (isSelected) 2.dp else 1.dp,
                                                color = if (isSelected) cs.primary else cs.outlineVariant,
                                                shape = swatchShape,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = handleCancel,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("color_picker_cancel"),
            ) {
                Text(stringResource(R.string.theme_studio_color_picker_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("color_picker_done"),
            ) {
                Text(stringResource(R.string.theme_studio_color_picker_done))
            }
        },
    )
}

@Composable
private fun ColorChannelSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    ThemedLabeledSlider(
        label = label,
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        valueFormatter = { valueText },
    )
}

private fun colorToHsv(color: Color): FloatArray {
    val r = color.red.coerceIn(0f, 1f)
    val g = color.green.coerceIn(0f, 1f)
    val b = color.blue.coerceIn(0f, 1f)
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC

    val h = when {
        delta <= 1e-6f -> 0f
        maxC == r -> (60f * (((g - b) / delta) % 6f) + 360f) % 360f
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val s = if (maxC <= 1e-6f) 0f else delta / maxC
    return floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), maxC.coerceIn(0f, 1f))
}

private fun hsvToColor(h: Float, s: Float, v: Float): Color {
    val hue = ((h % 360f) + 360f) % 360f
    val sat = s.coerceIn(0f, 1f)
    val valComp = v.coerceIn(0f, 1f)
    val c = valComp * sat
    val x = c * (1f - abs((hue / 60f) % 2f - 1f))
    val m = valComp - c
    val (r1, g1, b1) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = 1f,
    )
}
