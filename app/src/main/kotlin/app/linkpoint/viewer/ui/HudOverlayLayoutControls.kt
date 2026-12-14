package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.HudOverlayLayoutSettings
import app.linkpoint.viewer.data.HudOverlayPaddingPreset
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import kotlin.math.roundToInt

private const val SCALE_STEP = 0.05f
private const val PADDING_STEP = 0.02f
private const val SCALE_SLIDER_STEPS = 24 // 0.50..1.75 in 0.05 (5%) increments
private const val PADDING_SLIDER_STEPS = 14 // 0.00..0.30 in 0.02 (2%) increments

/**
 * Reusable global HUD scaling slider, edge-padding preset chips, per-edge padding sliders,
 * and live viewport inset preview shared by [QuickPrefsDrawer] and Settings.
 */
@Composable
fun HudOverlayLayoutControls(
    settings: HudOverlayLayoutSettings,
    onGlobalScaleChange: (Float) -> Unit,
    onHorizontalPaddingChange: (Float) -> Unit,
    onTopPaddingChange: (Float) -> Unit,
    onBottomPaddingChange: (Float) -> Unit,
    onSelectPreset: (HudOverlayPaddingPreset) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "hud_layout",
    showSummary: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val normalized = settings.normalized()
    val activePreset = normalized.matchingPreset()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_controls"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSummary) {
            Text(
                text = stringResource(R.string.hud_layout_panel_summary),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }

        HudOverlayLayoutPreview(
            settings = normalized,
            modifier = Modifier.testTag("${tagPrefix}_preview"),
        )

        ThemedLabeledSlider(
            label = stringResource(R.string.hud_layout_global_scale_label),
            summary = stringResource(R.string.hud_layout_global_scale_summary),
            value = normalized.globalScale,
            onValueChange = { raw ->
                val snapped = ((raw / SCALE_STEP).roundToInt() * SCALE_STEP)
                    .coerceIn(HudOverlayLayoutSettings.MIN_GLOBAL_SCALE, HudOverlayLayoutSettings.MAX_GLOBAL_SCALE)
                onGlobalScaleChange(snapped)
            },
            valueRange = HudOverlayLayoutSettings.MIN_GLOBAL_SCALE..HudOverlayLayoutSettings.MAX_GLOBAL_SCALE,
            steps = SCALE_SLIDER_STEPS,
            unit = SliderValueUnit.PERCENT,
            valueFormatter = { "${(it * 100f).roundToInt()}%" },
            sliderModifier = Modifier.testTag("${tagPrefix}_global_scale_slider"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.hud_layout_padding_presets_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
            )
            if (activePreset == null) {
                Surface(
                    shape = LocalLinkpointLook.current.badgeShape,
                    color = cs.secondaryContainer,
                    contentColor = cs.onSecondaryContainer,
                    modifier = Modifier.testTag("${tagPrefix}_padding_custom_badge"),
                ) {
                    Text(
                        text = stringResource(R.string.hud_layout_padding_custom_badge),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (preset in HudOverlayPaddingPreset.entries) {
                ThemedChip(
                    selected = activePreset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(stringResource(presetLabelRes(preset))) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${tagPrefix}_preset_${preset.key}"),
                )
            }
        }

        ThemedLabeledSlider(
            label = stringResource(R.string.hud_layout_padding_horizontal_label),
            value = normalized.horizontalPadding,
            onValueChange = { raw ->
                val snapped = ((raw / PADDING_STEP).roundToInt() * PADDING_STEP)
                    .coerceIn(0f, HudOverlayLayoutSettings.MAX_PADDING)
                onHorizontalPaddingChange(snapped)
            },
            valueRange = 0f..HudOverlayLayoutSettings.MAX_PADDING,
            steps = PADDING_SLIDER_STEPS,
            unit = SliderValueUnit.PERCENT,
            valueFormatter = { "${(it * 100f).roundToInt()}%" },
            sliderModifier = Modifier.testTag("${tagPrefix}_padding_horizontal_slider"),
        )

        ThemedLabeledSlider(
            label = stringResource(R.string.hud_layout_padding_top_label),
            value = normalized.topPadding,
            onValueChange = { raw ->
                val snapped = ((raw / PADDING_STEP).roundToInt() * PADDING_STEP)
                    .coerceIn(0f, HudOverlayLayoutSettings.MAX_PADDING)
                onTopPaddingChange(snapped)
            },
            valueRange = 0f..HudOverlayLayoutSettings.MAX_PADDING,
            steps = PADDING_SLIDER_STEPS,
            unit = SliderValueUnit.PERCENT,
            valueFormatter = { "${(it * 100f).roundToInt()}%" },
            sliderModifier = Modifier.testTag("${tagPrefix}_padding_top_slider"),
        )

        ThemedLabeledSlider(
            label = stringResource(R.string.hud_layout_padding_bottom_label),
            value = normalized.bottomPadding,
            onValueChange = { raw ->
                val snapped = ((raw / PADDING_STEP).roundToInt() * PADDING_STEP)
                    .coerceIn(0f, HudOverlayLayoutSettings.MAX_PADDING)
                onBottomPaddingChange(snapped)
            },
            valueRange = 0f..HudOverlayLayoutSettings.MAX_PADDING,
            steps = PADDING_SLIDER_STEPS,
            unit = SliderValueUnit.PERCENT,
            valueFormatter = { "${(it * 100f).roundToInt()}%" },
            sliderModifier = Modifier.testTag("${tagPrefix}_padding_bottom_slider"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            ThemedButton(
                onClick = onReset,
                enabled = !normalized.isDefault,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("${tagPrefix}_reset_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.hud_layout_reset_button))
            }
        }
    }
}

/**
 * Compact schematic preview illustrating how global HUD scale and horizontal/top/bottom padding
 * reposition and resize HUD overlays inside the viewport.
 */
@Composable
private fun HudOverlayLayoutPreview(
    settings: HudOverlayLayoutSettings,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val previewCd = stringResource(
        R.string.hud_layout_preview_cd,
        settings.globalScalePercent,
        settings.horizontalPaddingPercent,
        settings.topPaddingPercent,
        settings.bottomPaddingPercent,
    )

    Surface(
        shape = look.cardShape,
        color = cs.surfaceContainerLowest,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = previewCd },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp)
                .padding(8.dp),
        ) {
            val frameRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            val padLeft = size.width * settings.horizontalPadding
            val padRight = size.width * settings.horizontalPadding
            val padTop = size.height * settings.topPadding
            val padBottom = size.height * settings.bottomPadding
            val safeWidth = (size.width - padLeft - padRight).coerceAtLeast(12.dp.toPx())
            val safeHeight = (size.height - padTop - padBottom).coerceAtLeast(12.dp.toPx())

            // Outer viewport frame
            drawRoundRect(
                color = cs.surfaceContainerLow,
                topLeft = Offset.Zero,
                size = size,
                cornerRadius = frameRadius,
            )

            // Padded safe-area guide
            drawRoundRect(
                color = cs.primary.copy(alpha = 0.09f),
                topLeft = Offset(padLeft, padTop),
                size = Size(safeWidth, safeHeight),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = cs.primary.copy(alpha = 0.65f),
                topLeft = Offset(padLeft, padTop),
                size = Size(safeWidth, safeHeight),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                style = Stroke(
                    width = 1.25.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                ),
            )

            // Scaled representative HUD overlay chips inside the safe area
            val scaleFactor = settings.globalScale.coerceIn(
                HudOverlayLayoutSettings.MIN_GLOBAL_SCALE,
                HudOverlayLayoutSettings.MAX_GLOBAL_SCALE,
            )
            val blockRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            val innerGap = 4.dp.toPx()
            val topBlockW = (30.dp.toPx() * scaleFactor).coerceAtMost((safeWidth - innerGap * 3f) * 0.48f)
            val topBlockH = (12.dp.toPx() * scaleFactor).coerceAtMost((safeHeight - innerGap * 3f) * 0.42f)
            val bottomBlockW = (46.dp.toPx() * scaleFactor).coerceAtMost((safeWidth - innerGap * 2f).coerceAtLeast(12.dp.toPx()))
            val bottomBlockH = (10.dp.toPx() * scaleFactor).coerceAtMost((safeHeight - innerGap * 3f) * 0.36f)

            // Top-left HUD overlay sample
            drawRoundRect(
                color = cs.primary.copy(alpha = 0.85f),
                topLeft = Offset(padLeft + innerGap, padTop + innerGap),
                size = Size(topBlockW, topBlockH),
                cornerRadius = blockRadius,
            )
            // Top-right HUD overlay sample
            drawRoundRect(
                color = cs.tertiary.copy(alpha = 0.85f),
                topLeft = Offset(padLeft + safeWidth - innerGap - topBlockW, padTop + innerGap),
                size = Size(topBlockW, topBlockH),
                cornerRadius = blockRadius,
            )
            // Bottom-center HUD overlay sample
            drawRoundRect(
                color = cs.secondary.copy(alpha = 0.85f),
                topLeft = Offset(
                    padLeft + (safeWidth - bottomBlockW) * 0.5f,
                    padTop + safeHeight - innerGap - bottomBlockH,
                ),
                size = Size(bottomBlockW, bottomBlockH),
                cornerRadius = blockRadius,
            )
        }
    }
}

private fun presetLabelRes(preset: HudOverlayPaddingPreset): Int = when (preset) {
    HudOverlayPaddingPreset.NONE -> R.string.hud_layout_padding_preset_none
    HudOverlayPaddingPreset.COMPACT -> R.string.hud_layout_padding_preset_compact
    HudOverlayPaddingPreset.COMFORTABLE -> R.string.hud_layout_padding_preset_comfortable
    HudOverlayPaddingPreset.SAFE_INSET -> R.string.hud_layout_padding_preset_safe_inset
}
