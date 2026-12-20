package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.BuildCoordinateFrame
import app.linkpoint.core.scene.BuildGridSettings
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus

/** Display candidate for the Build Studio Reference coordinate frame picker. */
internal data class BuildReferenceCandidate(
    val localId: Long,
    val label: String,
)

/**
 * Compact inline Grid & Frame bar placed at the top of [BuildStudioObjectTab]:
 * - World / Local / Reference coordinate frame chips (equal-width row, >= 48dp tall)
 * - Snap toggle chip (showing effective grid unit) + Grid Options dialog button
 * - Optional Reference prim picker row when [BuildCoordinateFrame.REFERENCE] is active
 */
@Composable
internal fun BuildStudioGridFrameBar(
    settings: BuildGridSettings,
    referenceCandidates: List<BuildReferenceCandidate>,
    selectedReferenceLocalId: Long?,
    enabled: Boolean,
    onSelectFrame: (BuildCoordinateFrame) -> Unit,
    onToggleSnap: (Boolean) -> Unit,
    onSelectReferenceLocalId: (Long) -> Unit,
    onOpenGridOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    var referenceMenuExpanded by remember { mutableStateOf(false) }

    val formattedStep = LocaleFormatters.formatTrimmedDecimal(
        value = settings.effectiveLinearStepMeters.toDouble(),
        maxDecimals = 3,
    )
    val snapLabel = if (settings.snapEnabled) {
        stringResource(R.string.world_build_studio_grid_snap_on, formattedStep)
    } else {
        stringResource(R.string.world_build_studio_grid_snap_off)
    }

    ThemedSurface(
        containerColor = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("build_grid_frame_bar"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.world_build_studio_grid_frame_title),
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BuildCoordinateFrame.entries.forEach { frame ->
                    val labelRes = when (frame) {
                        BuildCoordinateFrame.WORLD -> R.string.world_build_studio_grid_frame_world
                        BuildCoordinateFrame.LOCAL -> R.string.world_build_studio_grid_frame_local
                        BuildCoordinateFrame.REFERENCE -> R.string.world_build_studio_grid_frame_reference
                    }
                    val tag = when (frame) {
                        BuildCoordinateFrame.WORLD -> "build_grid_frame_world"
                        BuildCoordinateFrame.LOCAL -> "build_grid_frame_local"
                        BuildCoordinateFrame.REFERENCE -> "build_grid_frame_reference"
                    }
                    ThemedChip(
                        selected = settings.frame == frame,
                        enabled = enabled,
                        onClick = {
                            performHaptic(HapticEffect.SELECTION_TICK)
                            onSelectFrame(frame)
                        },
                        label = {
                            Text(
                                text = stringResource(labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag(tag),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedChip(
                    selected = settings.snapEnabled,
                    enabled = enabled,
                    onClick = {
                        performHaptic(HapticEffect.SELECTION_TICK)
                        onToggleSnap(!settings.snapEnabled)
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.GridOn,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = {
                        Text(
                            text = snapLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_grid_snap_toggle"),
                )

                ThemedButton(
                    onClick = onOpenGridOptions,
                    enabled = enabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_grid_options_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_build_studio_grid_options),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }

            if (settings.frame == BuildCoordinateFrame.REFERENCE) {
                val activeCandidate = referenceCandidates.firstOrNull { it.localId == selectedReferenceLocalId }
                    ?: referenceCandidates.lastOrNull()
                val selectorText = activeCandidate?.label
                    ?: stringResource(R.string.world_build_studio_grid_reference_none)
                Box(modifier = Modifier.fillMaxWidth()) {
                    ThemedButton(
                        onClick = { referenceMenuExpanded = true },
                        enabled = enabled && referenceCandidates.isNotEmpty(),
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_grid_reference_selector"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${stringResource(R.string.world_build_studio_grid_reference_label)}: $selectorText",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.Filled.ArrowDropDown,
                                contentDescription = null,
                            )
                        }
                    }
                    ThemedDropdownMenu(
                        expanded = referenceMenuExpanded,
                        onDismissRequest = { referenceMenuExpanded = false },
                    ) {
                        referenceCandidates.forEach { candidate ->
                            ThemedDropdownMenuItem(
                                text = {
                                    Text(
                                        text = candidate.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    onSelectReferenceLocalId(candidate.localId)
                                    referenceMenuExpanded = false
                                },
                                modifier = Modifier.testTag("build_grid_reference_item_${candidate.localId}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Toggle chips for Stretch Both Sides (default on) and Stretch Textures inside [BuildStudioSizeSection].
 */
@Composable
internal fun BuildStudioSizeStretchToggles(
    stretchBothSides: Boolean,
    stretchTextures: Boolean,
    enabled: Boolean,
    onToggleBothSides: (Boolean) -> Unit,
    onToggleStretchTextures: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val performHaptic = rememberHapticPerformer()
    ThemedFlowActionRow(
        modifier = modifier.fillMaxWidth(),
        horizontalSpacing = LocalLinkpointLook.current.densityTokens.listSpacing,
    ) {
        ThemedChip(
            selected = stretchBothSides,
            enabled = enabled,
            onClick = {
                performHaptic(HapticEffect.SELECTION_TICK)
                onToggleBothSides(!stretchBothSides)
            },
            label = {
                Text(
                    text = stringResource(R.string.world_build_studio_size_stretch_both_sides),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("build_size_stretch_both_sides"),
        )
        ThemedChip(
            selected = stretchTextures,
            enabled = enabled,
            onClick = {
                performHaptic(HapticEffect.SELECTION_TICK)
                onToggleStretchTextures(!stretchTextures)
            },
            label = {
                Text(
                    text = stringResource(R.string.world_build_studio_size_stretch_textures),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("build_size_stretch_textures"),
        )
    }
}

/**
 * Grid Options dialog modeled on Firestorm `floater_build_options.xml`:
 * Units (0.01m..5.0m), Snap to sub-units, Rotation step (0.01..359.99 deg), and Decimal precision (0..7).
 */
@Composable
internal fun BuildStudioGridOptionsDialog(
    host: ViewerHost,
    settings: BuildGridSettings,
    onDismiss: () -> Unit,
    onSave: (BuildGridSettings) -> Unit,
) {
    var unitsText by remember(settings) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                value = settings.gridUnitMeters.toDouble(),
                maxDecimals = 3,
            ),
        )
    }
    var rotationStepText by remember(settings) {
        mutableStateOf(
            LocaleFormatters.formatTrimmedDecimal(
                value = settings.rotationStepDegrees.toDouble(),
                maxDecimals = 2,
            ),
        )
    }
    var snapSubUnits by remember(settings) { mutableStateOf(settings.snapToSubUnits) }
    var decimalPrecision by remember(settings) { mutableIntStateOf(settings.decimalPrecision) }
    var unitsError by remember { mutableStateOf<String?>(null) }
    var rotStepError by remember { mutableStateOf<String?>(null) }

    val unitsRangeError = stringResource(R.string.world_build_studio_grid_units_range_error)
    val rotRangeError = stringResource(R.string.world_build_studio_grid_rotation_step_range_error)

    ThemedDialog(
        title = stringResource(R.string.world_build_studio_grid_options_title),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("build_grid_opt_cancel"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    val parsedUnits = LocaleFormatters.parseDecimalFloat(unitsText)
                    val parsedRot = LocaleFormatters.parseDecimalFloat(rotationStepText)
                    val validUnits = parsedUnits != null &&
                        parsedUnits >= BuildGridSettings.MIN_GRID_UNIT_METERS &&
                        parsedUnits <= BuildGridSettings.MAX_GRID_UNIT_METERS
                    val validRot = parsedRot != null &&
                        parsedRot >= BuildGridSettings.MIN_ROTATION_STEP_DEGREES &&
                        parsedRot <= BuildGridSettings.MAX_ROTATION_STEP_DEGREES
                    unitsError = if (validUnits) null else unitsRangeError
                    rotStepError = if (validRot) null else rotRangeError
                    if (validUnits && validRot) {
                        onSave(
                            settings.copy(
                                gridUnitMeters = parsedUnits,
                                snapToSubUnits = snapSubUnits,
                                rotationStepDegrees = parsedRot,
                                decimalPrecision = decimalPrecision,
                            ).sanitized(),
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("build_grid_opt_save"),
            ) {
                Text(stringResource(R.string.automation_save_button))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("build_grid_options_dialog"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedTextField(
                value = unitsText,
                onValueChange = {
                    unitsText = it
                    unitsError = null
                },
                label = { Text(stringResource(R.string.world_build_studio_grid_units_label)) },
                isError = unitsError != null,
                errorMessage = unitsError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("build_grid_opt_units"),
            )

            ThemedSwitchRow(
                title = stringResource(R.string.world_build_studio_grid_sub_units_label),
                checked = snapSubUnits,
                onCheckedChange = { snapSubUnits = it },
                modifier = Modifier.testTag("build_grid_opt_sub_units"),
            )

            ThemedTextField(
                value = rotationStepText,
                onValueChange = {
                    rotationStepText = it
                    rotStepError = null
                },
                label = { Text(stringResource(R.string.world_build_studio_grid_rotation_step_label)) },
                isError = rotStepError != null,
                errorMessage = rotStepError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("build_grid_opt_rotation_step"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.world_build_studio_grid_decimal_precision_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedIconButton(
                        enabled = decimalPrecision > BuildGridSettings.MIN_DECIMAL_PRECISION,
                        onClick = {
                            decimalPrecision = (decimalPrecision - 1).coerceAtLeast(
                                BuildGridSettings.MIN_DECIMAL_PRECISION,
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("build_grid_opt_precision_dec"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Remove,
                            contentDescription = stringResource(R.string.world_build_studio_grid_precision_dec_cd),
                        )
                    }
                    Text(
                        text = LocaleFormatters.formatInteger(decimalPrecision),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("build_grid_opt_precision_value"),
                    )
                    ThemedIconButton(
                        enabled = decimalPrecision < BuildGridSettings.MAX_DECIMAL_PRECISION,
                        onClick = {
                            decimalPrecision = (decimalPrecision + 1).coerceAtMost(
                                BuildGridSettings.MAX_DECIMAL_PRECISION,
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("build_grid_opt_precision_inc"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.world_build_studio_grid_precision_inc_cd),
                        )
                    }
                }
            }
        }
    }
}
