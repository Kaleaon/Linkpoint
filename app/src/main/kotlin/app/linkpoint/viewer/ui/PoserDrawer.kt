package app.linkpoint.viewer.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.UploadedAssetResult
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.core.scene.PoseBoneGroup
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.PoseRetargetOptions
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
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
import app.linkpoint.viewer.ui.poser.PoseCaptureDialog
import app.linkpoint.viewer.ui.poser.PoserPublishActions
import app.linkpoint.viewer.ui.poser.PoserPublishDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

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
    publishActionsOverride: PoserPublishActions? = null,
    hasCameraHardwareOverride: Boolean? = null,
    cameraPermissionGrantedOverride: Boolean? = null,
    photoPoseDetectorOverride: (suspend (Uri) -> Result<Map<BodyLandmarkType, BodyLandmark3D>>)? = null,
    photoFaceDetectorOverride: (suspend (Uri) -> Result<FaceCaptureFrame?>)? = null,
    liveFaceFrameOverride: FaceCaptureFrame? = null,
    liveCameraPreviewOverride: (@Composable (app.linkpoint.viewer.ui.poser.PoseCaptureMode, Boolean) -> Unit)? = null,
    onLiveCaptureCallbacksReadyOverride: (
        (
            onLandmarksDetected: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit,
            onDetectionError: (Throwable) -> Unit,
        ) -> Unit
    )? = null,
    selectedGroupOverride: PoseBoneGroup? = null,
    onSelectGroupOverride: ((PoseBoneGroup) -> Unit)? = null,
    selectedBoneOverride: String? = null,
    onSelectBoneOverride: ((String) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = LocalSnackbarHostState.current
    val poseState by host.avatarPoseState.collectAsState()
    val canUndoPose by host.canUndoAvatarPose.collectAsState()
    val canRedoPose by host.canRedoAvatarPose.collectAsState()
    val customPresets by host.customPosePresets.collectAsState()

    var localSelectedGroup by remember { mutableStateOf(PoseBoneGroup.HEAD_SPINE) }
    var localSelectedBone by remember { mutableStateOf(localSelectedGroup.joints.first().boneName) }
    val selectedGroup = selectedGroupOverride ?: localSelectedGroup
    val selectedBone = selectedBoneOverride ?: localSelectedBone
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
        title = stringResource(R.string.world_poser_panel_title),
        subtitle =
        if (poseState.enabled) {
            pluralStringResource(R.plurals.world_poser_panel_subtitle_active, poseState.activeBoneCount, poseState.activeBoneCount)
        } else {
            stringResource(R.string.world_poser_panel_subtitle_idle)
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
                title = stringResource(R.string.world_poser_enable_local_title),
                summary =
                if (poseState.activeBoneCount >
                    0
                ) {
                    pluralStringResource(R.plurals.world_poser_bones_posed_locally, poseState.activeBoneCount, poseState.activeBoneCount)
                } else {
                    stringResource(R.string.world_poser_override_joints_summary)
                },
                checked = poseState.enabled,
                onCheckedChange = { host.setAvatarPoserEnabled(it) },
                modifier = Modifier.testTag("poser_enable_switch"),
            )

            ThemedSwitchRow(
                title = stringResource(R.string.world_poser_mirror_lr_title),
                summary = stringResource(R.string.world_poser_mirror_lr_summary),
                checked = poseState.mirrorSymmetry,
                onCheckedChange = { host.setAvatarPoserMirror(it) },
                modifier = Modifier.testTag("poser_mirror_switch"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            PoserPublishAndCaptureSection(
                host = host,
                hasActiveBones = poseState.activeBoneCount > 0,
                suggestedName = saveName.ifBlank {
                    poseState.activePresetName ?: stringResource(R.string.world_poser_publish_default_name)
                },
                suggestedFileBaseName = saveName.ifBlank { poseState.activePresetName ?: "custom_pose" },
                publishActionsOverride = publishActionsOverride,
                hasCameraHardwareOverride = hasCameraHardwareOverride,
                cameraPermissionGrantedOverride = cameraPermissionGrantedOverride,
                photoPoseDetectorOverride = photoPoseDetectorOverride,
                photoFaceDetectorOverride = photoFaceDetectorOverride,
                liveFaceFrameOverride = liveFaceFrameOverride,
                liveCameraPreviewOverride = liveCameraPreviewOverride,
                onLiveCaptureCallbacksReadyOverride = onLiveCaptureCallbacksReadyOverride,
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle(stringResource(R.string.world_poser_section_quick_presets))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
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
                ThemedFlowActionRow(
                    horizontalSpacing = 6.dp,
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
                                    contentDescription = stringResource(R.string.world_poser_delete_preset_cd, preset.name),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle(stringResource(R.string.world_poser_section_body_group_joint))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (group in PoseBoneGroup.entries) {
                    ThemedChip(
                        selected = selectedGroup == group,
                        onClick = {
                            val firstBone = group.joints.first().boneName
                            if (onSelectGroupOverride != null) {
                                onSelectGroupOverride(group)
                            } else {
                                localSelectedGroup = group
                            }
                            if (onSelectBoneOverride != null) {
                                onSelectBoneOverride(firstBone)
                            } else {
                                localSelectedBone = firstBone
                            }
                        },
                        label = { Text(stringResource(group.labelRes())) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("poser_group_${group.name.lowercase()}"),
                    )
                }
            }
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (joint in selectedGroup.joints) {
                    ThemedChip(
                        selected = activeJoint.boneName == joint.boneName,
                        onClick = {
                            if (onSelectBoneOverride != null) {
                                onSelectBoneOverride(joint.boneName)
                            } else {
                                localSelectedBone = joint.boneName
                            }
                        },
                        label = { Text(stringResource(joint.labelRes())) },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("poser_joint_${joint.boneName}"),
                    )
                }
            }

            val activeJointLabel = stringResource(activeJoint.labelRes())
            ThemedLabeledSlider(
                label = stringResource(R.string.world_poser_joint_pitch, activeJointLabel),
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
                label = stringResource(R.string.world_poser_joint_yaw, activeJointLabel),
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
                label = stringResource(R.string.world_poser_joint_roll, activeJointLabel),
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
                    label = stringResource(R.string.world_poser_reset_joint_chip),
                    icon = Icons.Filled.RestartAlt,
                    onClick = { host.resetAvatarPoseBone(activeJoint.boneName) },
                    modifier = Modifier.testTag("poser_reset_joint_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.world_build_studio_scripts_reset_all),
                    icon = Icons.Filled.RestartAlt,
                    onClick = {
                        val previousPose = poseState
                        host.resetAvatarPose()
                        if (snack != null && previousPose.activeBoneCount > 0) {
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
                    enabled = saveName.isNotBlank() && poseState.activeBoneCount > 0,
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

@Composable
private fun PoserPublishAndCaptureSection(
    host: ViewerHost,
    hasActiveBones: Boolean,
    suggestedName: String,
    suggestedFileBaseName: String,
    publishActionsOverride: PoserPublishActions?,
    hasCameraHardwareOverride: Boolean?,
    cameraPermissionGrantedOverride: Boolean?,
    photoPoseDetectorOverride: (suspend (Uri) -> Result<Map<BodyLandmarkType, BodyLandmark3D>>)?,
    photoFaceDetectorOverride: (suspend (Uri) -> Result<FaceCaptureFrame?>)?,
    liveFaceFrameOverride: FaceCaptureFrame?,
    liveCameraPreviewOverride: (@Composable (app.linkpoint.viewer.ui.poser.PoseCaptureMode, Boolean) -> Unit)?,
    onLiveCaptureCallbacksReadyOverride: (
        (
            onLandmarksDetected: (Map<BodyLandmarkType, BodyLandmark3D>) -> Unit,
            onDetectionError: (Throwable) -> Unit,
        ) -> Unit
    )?,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = LocalSnackbarHostState.current

    val showPublishDialog = rememberSaveable { mutableStateOf(false) }
    val showCaptureDialog = rememberSaveable { mutableStateOf(false) }
    val pendingExportAnim = remember { mutableStateOf<CompiledPoseAnim?>(null) }

    val exportAnimLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val compiled = pendingExportAnim.value
        pendingExportAnim.value = null
        if (uri == null || compiled == null) return@rememberLauncherForActivityResult
        scope.launch {
            val writeResult = withContext(Dispatchers.IO) {
                SafDocumentWriter.writeBytes(
                    context = ctx,
                    uri = uri,
                    bytes = compiled.animBytes,
                    openErrorMessage = ctx.getString(R.string.world_poser_export_open_failed),
                )
            }
            if (snack != null) {
                val msg = writeResult.fold(
                    onSuccess = { ctx.resources.getQuantityString(R.plurals.world_poser_export_success, compiled.jointCount, compiled.jointCount) },
                    onFailure = { err ->
                        ctx.getString(
                            R.string.world_poser_export_failed,
                            err.message ?: ctx.getString(R.string.world_poser_export_io_error),
                        )
                    },
                )
                val _ = snack.showSnackbar(msg)
            }
        }
    }

    val publishActions = publishActionsOverride ?: remember(host) {
        object : PoserPublishActions {
            override fun compilePose(options: PoseAnimExportOptions): CompiledPoseAnim = host.compileCurrentPoseAnim(options)

            override suspend fun requestAnimationUploadQuote(
                name: String,
                description: String,
            ): AssetUploadQuote = host.requestPoseAnimationUploadQuote(name, description)

            override suspend fun uploadAnimationAsset(
                name: String,
                animBytes: ByteArray,
                description: String,
                quote: AssetUploadQuote,
            ): UploadedAssetResult = host.uploadPoseAnimationAsset(name, animBytes, description, quote)

            override fun finishPublish(assetId: UUID, playInWorld: Boolean) {
                host.finishPublishedPoseUpload(assetId, playInWorld)
            }
        }
    }

    ThemedSectionTitle(stringResource(R.string.world_poser_section_publish_capture))
    ThemedFlowActionRow(
        horizontalSpacing = 8.dp,
    ) {
        ThemedButton(
            onClick = { showCaptureDialog.value = true },
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("poser_capture_pose_button"),
        ) {
            Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.world_poser_capture_pose_action))
        }
        ThemedButton(
            onClick = { showPublishDialog.value = true },
            enabled = hasActiveBones,
            variant = ThemedButtonVariant.PRIMARY,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("poser_publish_anim_button"),
        ) {
            Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.world_poser_publish_anim_action))
        }
        ThemedButton(
            onClick = {
                val compiled = runCatching {
                    host.compileCurrentPoseAnim(PoseAnimExportOptions())
                }.getOrElse { err ->
                    if (snack != null) {
                        scope.launch {
                            val _ = snack.showSnackbar(
                                ctx.getString(
                                    R.string.world_poser_export_failed,
                                    err.message ?: ctx.getString(R.string.world_poser_invalid_pose),
                                ),
                            )
                        }
                    }
                    return@ThemedButton
                }
                pendingExportAnim.value = compiled
                val baseName = suggestedFileBaseName
                    .trim()
                    .replace(Regex("[^A-Za-z0-9_-]+"), "_")
                    .trim('_')
                    .ifBlank { "custom_pose" }
                val _ = exportAnimLauncher.safeLaunch("$baseName.anim") {
                    pendingExportAnim.value = null
                    if (snack != null) {
                        scope.launch {
                            val _ = snack.showSnackbar(ctx.getString(R.string.picker_file_unavailable))
                        }
                    }
                }
            },
            enabled = hasActiveBones,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("poser_export_anim_button"),
        ) {
            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.world_poser_export_anim_action))
        }
    }

    if (showPublishDialog.value) {
        PoserPublishDialog(
            initialName = suggestedName,
            actions = publishActions,
            onDismiss = { showPublishDialog.value = false },
            onPublished = { uploadedName, _, playedInWorld ->
                showPublishDialog.value = false
                if (snack != null) {
                    val msg = if (playedInWorld) {
                        ctx.getString(R.string.world_poser_publish_success_playing, uploadedName)
                    } else {
                        ctx.getString(R.string.world_poser_publish_success, uploadedName)
                    }
                    scope.launch { val _ = snack.showSnackbar(msg) }
                }
            },
        )
    }

    if (showCaptureDialog.value) {
        PoseCaptureDialog(
            onLandmarksCaptured = { landmarks, mirrorCamera ->
                val result = host.applyCapturedPoseLandmarks(
                    landmarks = landmarks,
                    options = PoseRetargetOptions(mirrorCamera = mirrorCamera),
                )
                showCaptureDialog.value = false
                if (snack != null) {
                    val msg = if (result.updatedBones.isNotEmpty()) {
                        ctx.resources.getQuantityString(R.plurals.world_poser_capture_success, result.updatedBones.size, result.updatedBones.size)
                    } else {
                        ctx.getString(R.string.world_poser_capture_no_pose)
                    }
                    scope.launch { val _ = snack.showSnackbar(msg) }
                }
            },
            onFaceCaptured = { frame, mirrorCamera ->
                val result = host.applyCapturedFaceFrame(
                    frame = frame,
                    options = FaceRetargetOptions(mirrorCamera = mirrorCamera),
                )
                showCaptureDialog.value = false
                if (snack != null) {
                    val msg = if (result.updatedBones.isNotEmpty()) {
                        ctx.resources.getQuantityString(R.plurals.world_poser_capture_success, result.updatedBones.size, result.updatedBones.size)
                    } else {
                        ctx.getString(R.string.world_poser_capture_no_face)
                    }
                    scope.launch { val _ = snack.showSnackbar(msg) }
                }
            },
            onDismiss = { showCaptureDialog.value = false },
            hasCameraHardwareOverride = hasCameraHardwareOverride,
            cameraPermissionGrantedOverride = cameraPermissionGrantedOverride,
            hasRequestedCameraPermission = { host.hasRequestedCameraPermission() },
            markCameraPermissionRequested = { host.markCameraPermissionRequested() },
            photoPoseDetector = photoPoseDetectorOverride,
            photoFaceDetector = photoFaceDetectorOverride,
            liveFaceFrameOverride = liveFaceFrameOverride,
            liveCameraPreviewOverride = liveCameraPreviewOverride,
            onLiveCaptureCallbacksReady = onLiveCaptureCallbacksReadyOverride,
        )
    }
}
