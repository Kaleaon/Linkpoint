package app.linkpoint.viewer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.ThemedUndoRedoHeaderActions
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.launch

/**
 * Black Dragon–inspired **Avatar Poser Studio** drawer docked inside the 3D World viewport.
 * Offers grouped body-region tabs, Pitch/Yaw/Roll joint sliders, L↔R mirroring, 4 built-in poses,
 * and persistent custom user pose presets.
 */
@Composable
fun PoserDrawer(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = LocalSnackbarHostState.current
    val poseState by host.avatarPoseState.collectAsState()
    val canUndoPose by host.canUndoAvatarPose.collectAsState()
    val canRedoPose by host.canRedoAvatarPose.collectAsState()
    val customPresets by host.customPosePresets.collectAsState()

    var selectedGroup by remember { mutableStateOf(PoseBoneGroup.HEAD_SPINE) }
    var selectedBone by remember { mutableStateOf(selectedGroup.joints.first().boneName) }
    var saveName by remember { mutableStateOf("") }
    var pendingDeletePreset by remember { mutableStateOf<PosePreset?>(null) }

    val activeJoint = selectedGroup.joints.firstOrNull { it.boneName == selectedBone } ?: selectedGroup.joints.first()
    val currentRot = poseState.rotations[activeJoint.boneName] ?: BoneRotationDeg.ZERO

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    ThemedToolPanel(
        title = "Avatar Poser Studio",
        subtitle =
        if (poseState.enabled) {
            "${poseState.activeBoneCount} bones active · Local preview"
        } else {
            "Live joint overrides & presets"
        },
        accentColor = cs.secondary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedUndoRedoHeaderActions(
                canUndo = canUndoPose,
                canRedo = canRedoPose,
                onUndo = { val _ = host.undoAvatarPose() },
                onRedo = { val _ = host.redoAvatarPose() },
                undoTestTag = "poser_undo_button",
                redoTestTag = "poser_redo_button",
            )
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "poser_collapse_toggle",
            )
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("poser_drawer_panel"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSwitchRow(
                title = "Enable Local Poser",
                summary =
                if (poseState.activeBoneCount >
                    0
                ) {
                    "${poseState.activeBoneCount} bones posed locally"
                } else {
                    "Overrides avatar joints for photography"
                },
                checked = poseState.enabled,
                onCheckedChange = { host.setAvatarPoserEnabled(it) },
                modifier = Modifier.testTag("poser_enable_switch"),
            )

            ThemedSwitchRow(
                title = "Mirror Left ↔ Right",
                summary = "Applies symmetric yaw/roll to paired limbs.",
                checked = poseState.mirrorSymmetry,
                onCheckedChange = { host.setAvatarPoserMirror(it) },
                modifier = Modifier.testTag("poser_mirror_switch"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle("Quick Pose Presets")
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (preset in AvatarPoser.BUILT_IN_PRESETS) {
                    ThemedChip(
                        selected = poseState.activePresetName == preset.name,
                        onClick = { host.applyPosePreset(preset) },
                        label = { Text(preset.name) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("poser_preset_${preset.id}"),
                    )
                }
            }

            if (customPresets.isNotEmpty()) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (preset in customPresets) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ThemedChip(
                                selected = poseState.activePresetName == preset.name,
                                onClick = { host.applyPosePreset(preset) },
                                label = { Text(preset.name) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                            ThemedIconButton(
                                onClick = { pendingDeletePreset = preset },
                                modifier = Modifier.size(48.dp).testTag("poser_delete_preset_${preset.id}"),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Delete preset ${preset.name}",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle("Body Group & Joint")
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (group in PoseBoneGroup.entries) {
                    ThemedChip(
                        selected = selectedGroup == group,
                        onClick = {
                            selectedGroup = group
                            selectedBone = group.joints.first().boneName
                        },
                        label = { Text(group.label) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("poser_group_${group.name.lowercase()}"),
                    )
                }
            }
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (joint in selectedGroup.joints) {
                    ThemedChip(
                        selected = activeJoint.boneName == joint.boneName,
                        onClick = { selectedBone = joint.boneName },
                        label = { Text(joint.displayName) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("poser_joint_${joint.boneName}"),
                    )
                }
            }

            ThemedLabeledSlider(
                label = "${activeJoint.displayName} Pitch",
                value = currentRot.pitchDeg,
                onValueChange = { host.setAvatarPoseBone(activeJoint.boneName, currentRot.copy(pitchDeg = it)) },
                onValueChangeFinished = { host.commitAvatarPoseEdit() },
                valueRange = -120f..120f,
                unit = SliderValueUnit.DEGREES,
                precisionStep = 1f,
                defaultValue = 0f,
                allowDirectInput = true,
                worldInput = host.worldInput,
                testTagPrefix = "poser_pitch",
                sliderModifier = Modifier.testTag("poser_pitch_slider"),
            )
            ThemedLabeledSlider(
                label = "${activeJoint.displayName} Yaw",
                value = currentRot.yawDeg,
                onValueChange = { host.setAvatarPoseBone(activeJoint.boneName, currentRot.copy(yawDeg = it)) },
                onValueChangeFinished = { host.commitAvatarPoseEdit() },
                valueRange = -120f..120f,
                unit = SliderValueUnit.DEGREES,
                precisionStep = 1f,
                defaultValue = 0f,
                allowDirectInput = true,
                worldInput = host.worldInput,
                testTagPrefix = "poser_yaw",
                sliderModifier = Modifier.testTag("poser_yaw_slider"),
            )
            ThemedLabeledSlider(
                label = "${activeJoint.displayName} Roll",
                value = currentRot.rollDeg,
                onValueChange = { host.setAvatarPoseBone(activeJoint.boneName, currentRot.copy(rollDeg = it)) },
                onValueChangeFinished = { host.commitAvatarPoseEdit() },
                valueRange = -120f..120f,
                unit = SliderValueUnit.DEGREES,
                precisionStep = 1f,
                defaultValue = 0f,
                allowDirectInput = true,
                worldInput = host.worldInput,
                testTagPrefix = "poser_roll",
                sliderModifier = Modifier.testTag("poser_roll_slider"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedHudChip(
                    label = "Reset Joint",
                    icon = Icons.Filled.RestartAlt,
                    onClick = { host.resetAvatarPoseBone(activeJoint.boneName) },
                    modifier = Modifier.testTag("poser_reset_joint_button"),
                )
                ThemedHudChip(
                    label = "Reset All",
                    icon = Icons.Filled.RestartAlt,
                    onClick = {
                        val previousPose = poseState
                        host.resetAvatarPose()
                        if (snack != null && previousPose.rotations.isNotEmpty()) {
                            val msg = ctx.getString(R.string.world_poser_reset_all_undo)
                            val undoLabel = ctx.getString(R.string.shell_undo_action)
                            scope.launch {
                                showUndoSnackbar(snack, msg, undoLabel) {
                                    host.restoreAvatarPose(previousPose)
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("poser_reset_all_button"),
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = saveName,
                    onValueChange = { saveName = it.take(32) },
                    label = { Text(stringResource(R.string.world_poser_save_pose_name)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("poser_save_name_input"),
                )
                ThemedButton(
                    onClick = {
                        host.saveCurrentPosePreset(saveName)
                        saveName = ""
                    },
                    enabled = saveName.isNotBlank() && poseState.rotations.isNotEmpty(),
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("poser_save_preset_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.world_poser_save))
                }
            }
        }
    }

    pendingDeletePreset?.let { preset ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_poser_confirm_delete_preset_title),
            message = stringResource(R.string.world_poser_confirm_delete_preset_message, preset.name),
            confirmLabel = stringResource(R.string.world_confirm_delete_action),
            onConfirm = {
                pendingDeletePreset = null
                host.deleteCustomPosePreset(preset.id)
            },
            onDismiss = { pendingDeletePreset = null },
            confirmTestTag = "poser_delete_preset_confirm",
        )
    }
}
