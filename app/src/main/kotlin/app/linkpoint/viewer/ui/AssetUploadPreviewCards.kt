package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import java.util.UUID

/** Record of a completed upload in the current studio session. */
internal data class UploadedAssetReceipt(
    val kind: UploadAssetKind,
    val name: String,
    val assetId: UUID,
    val convertedFromCollada: Boolean,
)

/**
 * Interactive Collada (`.dae`) -> glTF 2.0 (`.glb`) -> Grid LLMesh conversion card.
 * Shows the 3-stage pipeline progress, conversion toggles, pre-flight 3D diagnostics,
 * glTF 2.0 JSON inspector, and local `.glb` export action.
 */
@Composable
internal fun ColladaToGltfPipelineCard(
    fileName: String,
    rawByteSize: Int,
    stage: MeshConversionStage,
    options: ColladaToGltfOptions,
    meshInspection: AssetInspection.Mesh?,
    onOptionsChanged: (ColladaToGltfOptions) -> Unit,
    onRunConversion: () -> Unit,
    onExportGlb: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    var showGltfJson by remember(fileName) { mutableStateOf(false) }

    val isCollada = meshInspection?.isColladaSource
        ?: (
            stage == MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION ||
                stage == MeshConversionStage.CONVERTING_COLLADA_TO_GLTF ||
                fileName.lowercase().endsWith(".dae")
            )

    val accent = when (stage) {
        MeshConversionStage.GLTF_READY, MeshConversionStage.DIRECT_GLTF_READY -> lp.ok
        MeshConversionStage.CONVERSION_FAILED -> cs.error
        MeshConversionStage.CONVERTING_COLLADA_TO_GLTF -> cs.primary
        else -> cs.secondary
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("collada_gltf_pipeline_card"),
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerHigh.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (stage == MeshConversionStage.CONVERSION_FAILED) {
                            Icons.Filled.ErrorOutline
                        } else if (stage == MeshConversionStage.GLTF_READY || stage == MeshConversionStage.DIRECT_GLTF_READY) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Filled.Transform
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (isCollada) {
                            stringResource(R.string.commerce_upload_collada_to_gltf_pipeline)
                        } else {
                            stringResource(R.string.commerce_upload_gltf_mesh_pipeline)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                PipelineStageBadge(stage = stage)
            }

            // 3-step visual pipeline indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PipelineStepPill(
                    stepNumber = "1",
                    label = stringResource(
                        if (isCollada) {
                            R.string.commerce_mesh_pipeline_step_collada
                        } else {
                            R.string.commerce_mesh_pipeline_step_gltf_source
                        },
                    ),
                    done = rawByteSize > 0,
                    active = stage == MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION,
                    modifier = Modifier.weight(1f),
                )
                PipelineStepPill(
                    stepNumber = "2",
                    label = stringResource(R.string.commerce_mesh_pipeline_step_gltf_glb),
                    done = stage == MeshConversionStage.GLTF_READY || stage == MeshConversionStage.DIRECT_GLTF_READY,
                    active = stage == MeshConversionStage.CONVERTING_COLLADA_TO_GLTF,
                    modifier = Modifier.weight(1f),
                )
                PipelineStepPill(
                    stepNumber = "3",
                    label = stringResource(R.string.commerce_mesh_pipeline_step_llmesh),
                    done = meshInspection?.llMeshBytes?.isNotEmpty() == true &&
                        (stage == MeshConversionStage.GLTF_READY || stage == MeshConversionStage.DIRECT_GLTF_READY),
                    active = false,
                    modifier = Modifier.weight(1f),
                )
            }

            if (stage == MeshConversionStage.CONVERTING_COLLADA_TO_GLTF) {
                val convertDesc = stringResource(R.string.commerce_asset_upload_preview_c_converting_collada_xml_geometries_normal)
                SkeletonDetail(
                    contentDescription = convertDesc,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("collada_conversion_progress"),
                )
                Text(
                    text = convertDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }

            if (isCollada && rawByteSize > 0) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSwitchRow(
                    title = stringResource(R.string.world_upload_convert_z_up_title),
                    summary = stringResource(R.string.world_upload_convert_z_up_summary),
                    checked = options.convertToYUp,
                    onCheckedChange = { checked ->
                        onOptionsChanged(options.copy(convertToYUp = checked))
                    },
                    modifier = Modifier.testTag("collada_convert_yup_switch"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.world_upload_normalize_unit_title),
                    summary = stringResource(R.string.world_upload_normalize_unit_summary),
                    checked = options.applyUnitScale,
                    onCheckedChange = { checked ->
                        onOptionsChanged(options.copy(applyUnitScale = checked))
                    },
                    modifier = Modifier.testTag("collada_unit_scale_switch"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val needsConvert = stage == MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION ||
                        stage == MeshConversionStage.CONVERSION_FAILED
                    if (needsConvert) {
                        ThemedButton(
                            onClick = onRunConversion,
                            enabled = stage != MeshConversionStage.CONVERTING_COLLADA_TO_GLTF,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("collada_convert_now_btn"),
                        ) {
                            Icon(Icons.Filled.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.commerce_asset_upload_preview_c_convert_dae_gltf_2_0))
                        }
                    } else {
                        ThemedButton(
                            onClick = onRunConversion,
                            enabled = stage != MeshConversionStage.CONVERTING_COLLADA_TO_GLTF,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("collada_reconvert_btn"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.commerce_asset_upload_preview_c_re_convert_to_gltf))
                        }
                    }
                    if (meshInspection?.glbBytes != null) {
                        ThemedButton(
                            onClick = onExportGlb,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("collada_save_glb_btn"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.commerce_asset_upload_preview_c_save_glb))
                        }
                    }
                }
            }

            meshInspection?.let { mesh ->
                val conv = mesh.conversionResult
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle(stringResource(R.string.world_upload_section_geometry_telemetry))

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (conv != null) {
                        TelemetryStatRow("Source Axis / Unit", "${conv.sourceUpAxis} · ${conv.unitMeterScale}m (${conv.authoringTool})")
                        TelemetryStatRow(
                            "glTF 2.0 Binary (.glb)",
                            "${AssetUploadLogic.formatByteSize(conv.glbBytes.size)} · ${conv.materials.size} material(s) · ${conv.conversionMs} ms",
                        )
                    } else {
                        TelemetryStatRow("Source Payload", AssetUploadLogic.formatByteSize(rawByteSize))
                    }
                    TelemetryStatRow(
                        "Geometry",
                        "${mesh.parsedModel.submeshes.size} face(s) · ${mesh.parsedModel.totalVertices} verts · ${mesh.parsedModel.totalTriangles} tris",
                    )
                    TelemetryStatRow(
                        "Grid LLMesh Payload",
                        AssetUploadLogic.formatByteSize(mesh.llMeshBytes.size),
                    )
                }

                // Multi-LOD & Physics Hull breakdown (matching Local Asset Upload Studio spec)
                val pkg = mesh.lodPackage
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upload_mesh_lod_breakdown"),
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.commerce_upload_multi_lod_physics_hull),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.primary,
                        )
                        TelemetryStatRow("High LOD", "${pkg.highTriangles} tris")
                        TelemetryStatRow("Medium LOD", "${pkg.mediumTriangles} tris")
                        TelemetryStatRow("Low LOD", "${pkg.lowTriangles} tris")
                        TelemetryStatRow("Lowest LOD", "${pkg.lowestTriangles} tris")
                        TelemetryStatRow(
                            "Physics Hull",
                            "${pkg.physicsHullVertices} verts · 1 convex hull",
                        )
                    }
                }

                // Pre-flight 3D asset diagnostics summary (reversed normals / inverted UVs)
                val diag = mesh.diagnostics
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (diag.isHealthy) lp.ok.copy(alpha = 0.14f) else cs.subtleContainerTint(ContainerTone.ERROR),
                    border = BorderStroke(1.dp, if (diag.isHealthy) lp.ok.copy(alpha = 0.5f) else cs.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upload_mesh_diagnostics_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (diag.isHealthy) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = if (diag.isHealthy) lp.ok else cs.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (diag.isHealthy) {
                                stringResource(R.string.commerce_upload_preflight_healthy)
                            } else {
                                stringResource(
                                    R.string.commerce_upload_preflight_warning,
                                    diag.anomalies.joinToString { it.label },
                                )
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (diag.isHealthy) cs.onSurface else cs.onErrorContainer,
                        )
                    }
                }

                if (conv != null) {
                    ThemedButton(
                        onClick = { showGltfJson = !showGltfJson },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("collada_toggle_gltf_json_btn"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (showGltfJson) {
                                stringResource(R.string.commerce_upload_hide_gltf_json)
                            } else {
                                stringResource(R.string.commerce_upload_inspect_gltf_json)
                            },
                        )
                    }
                    AnimatedVisibility(visible = showGltfJson) {
                        Surface(
                            color = cs.surfaceContainerLowest,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .testTag("collada_gltf_json_preview"),
                        ) {
                            Text(
                                text = conv.gltfJson,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = cs.onSurface,
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PipelineStageBadge(stage: MeshConversionStage) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val (label, tint) = when (stage) {
        MeshConversionStage.NO_FILE -> "Idle" to cs.onSurfaceVariant
        MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION -> "Needs glTF Convert" to lp.warn
        MeshConversionStage.CONVERTING_COLLADA_TO_GLTF -> "Converting…" to cs.primary
        MeshConversionStage.GLTF_READY -> "glTF 2.0 Ready" to lp.ok
        MeshConversionStage.DIRECT_GLTF_READY -> "glTF Ready" to lp.ok
        MeshConversionStage.CONVERSION_FAILED -> "Error" to cs.error
    }
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = lp.hudScrim,
        border = BorderStroke(1.dp, tint),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun PipelineStepPill(
    stepNumber: String,
    label: String,
    done: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val border = when {
        done -> lp.ok.copy(alpha = 0.7f)
        active -> cs.primary
        else -> cs.outlineVariant
    }
    val bg = when {
        done -> lp.ok.copy(alpha = 0.14f)
        active -> cs.subtleContainerTint(ContainerTone.PRIMARY)
        else -> cs.surfaceContainerLowest
    }
    val milestoneState = when {
        done -> "Completed"
        active -> "In progress"
        else -> "Pending"
    }
    val stepGlyph = when {
        done -> "✓"
        active -> "▶"
        else -> stepNumber
    }
    Surface(
        modifier = modifier.semantics(
            mergeDescendants = true,
            properties = AccessibleControlsDefaults.buildMilestoneSemantics(
                label = label,
                state = milestoneState,
                description = stringResource(R.string.world_slider_milestone_cd, label),
            ),
        ),
        shape = MaterialTheme.shapes.small,
        color = bg,
        border = BorderStroke(if (active) 1.5.dp else 1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stepGlyph,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = if (done) {
                    lp.ok
                } else if (active) {
                    cs.primary
                } else {
                    cs.onSurfaceVariant
                },
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Pre-flight inspection card for Image, Animation, Sound, Material, and Text/LSL assets. */
@Composable
internal fun NonMeshAssetInspectionCard(
    inspection: AssetInspection,
    imagePreviewBitmap: Bitmap?,
    modifier: Modifier = Modifier,
    bvhOptions: BvhEncodeOptions = BvhEncodeOptions(),
    onBvhOptionsChanged: ((BvhEncodeOptions) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("asset_inspection_card"),
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (inspection) {
                is AssetInspection.Image -> {
                    ThemedSectionTitle(stringResource(R.string.world_upload_section_image_preflight))
                    if (imagePreviewBitmap != null && !imagePreviewBitmap.isRecycled) {
                        Image(
                            bitmap = imagePreviewBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.world_upload_selected_image_preview_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(cs.surfaceContainerLowest)
                                .border(1.dp, cs.outlineVariant, MaterialTheme.shapes.small),
                        )
                    }
                    TelemetryStatRow("Source Format", inspection.formatLabel)
                    TelemetryStatRow(
                        "Source Dimensions",
                        if (inspection.widthPx > 0 && inspection.heightPx > 0) {
                            "${inspection.widthPx} × ${inspection.heightPx} px"
                        } else {
                            AssetUploadLogic.UNKNOWN_PLACEHOLDER
                        },
                    )
                    TelemetryStatRow(
                        "Encoded .j2c Output",
                        if (inspection.encodedJ2cBytes != null) {
                            val alphaTag = if (inspection.hasAlpha) " · Lossless Alpha" else ""
                            val resizeTag = if (inspection.wasResizedForPot) " (Resized POT)" else " (POT)"
                            "${inspection.encodedWidthPx} × ${inspection.encodedHeightPx}$resizeTag$alphaTag"
                        } else {
                            "Encoding…"
                        },
                    )
                    TelemetryStatRow(
                        "Encoded Payload",
                        inspection.encodedJ2cBytes?.let { AssetUploadLogic.formatByteSize(it.size) }
                            ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER,
                    )
                }

                is AssetInspection.Animation -> {
                    ThemedSectionTitle(stringResource(R.string.world_upload_section_animation_encoder))
                    TelemetryStatRow("Format", inspection.formatLabel)
                    inspection.jointCount?.let { TelemetryStatRow("Skeleton Joints", "$it") }
                    inspection.frameCount?.let { TelemetryStatRow("Frames", "$it") }
                    inspection.priority?.let { TelemetryStatRow("Priority", "$it") }
                    TelemetryStatRow("Duration", AssetUploadLogic.formatDuration(inspection.durationSec))
                    TelemetryStatRow(
                        "Encoded .anim Size",
                        inspection.encodedAnimBytes?.let { AssetUploadLogic.formatByteSize(it.size) }
                            ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER,
                    )
                    if (inspection.isBvhSource && onBvhOptionsChanged != null) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        Text(
                            text = stringResource(R.string.commerce_upload_animation_priority_range),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (p in 0..6) {
                                ThemedHudChip(
                                    label = "$p",
                                    selected = bvhOptions.priority == p,
                                    role = Role.RadioButton,
                                    onClick = { onBvhOptionsChanged(bvhOptions.copy(priority = p)) },
                                    modifier = Modifier.testTag("upload_anim_priority_$p"),
                                )
                            }
                        }
                        ThemedSwitchRow(
                            title = stringResource(R.string.world_upload_loop_animation_title),
                            summary = stringResource(R.string.world_upload_loop_animation_summary),
                            checked = bvhOptions.loop,
                            onCheckedChange = { checked ->
                                onBvhOptionsChanged(bvhOptions.copy(loop = checked))
                            },
                            modifier = Modifier.testTag("upload_anim_loop_switch"),
                        )
                    }
                    (inspection.warningIssue?.formatLocalized() ?: inspection.warning)?.let { warn ->
                        InlineWarningBanner(warn)
                    }
                }

                is AssetInspection.Sound -> {
                    ThemedSectionTitle(stringResource(R.string.world_upload_section_sound_transcoder))
                    TelemetryStatRow("Format", inspection.formatLabel)
                    inspection.channels?.let { ch ->
                        TelemetryStatRow(
                            "Source Channels",
                            if (ch == 1) {
                                "Mono (1)"
                            } else if (ch == 2) {
                                "Stereo (2)"
                            } else {
                                "$ch"
                            },
                        )
                    }
                    inspection.sampleRateHz?.let { TelemetryStatRow("Source Sample Rate", "$it Hz") }
                    inspection.bitsPerSample?.let { TelemetryStatRow("Bit Depth", "$it-bit") }
                    TelemetryStatRow("Duration", AssetUploadLogic.formatDuration(inspection.durationSec))
                    TelemetryStatRow(
                        "Ogg Vorbis Output",
                        inspection.encodedVorbisBytes?.let {
                            val tag = if (inspection.wasTranscoded) "44.1 kHz Mono · " else ""
                            "$tag${AssetUploadLogic.formatByteSize(it.size)}"
                        } ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER,
                    )
                    (inspection.warningIssue?.formatLocalized() ?: inspection.warning)?.let { warn ->
                        InlineWarningBanner(warn)
                    }
                }

                is AssetInspection.Material -> {
                    ThemedSectionTitle(stringResource(R.string.world_upload_section_pbr_preflight))
                    val bc = inspection.parsed.baseColor
                    val swatchColor = Color(
                        red = bc.getOrElse(0) { 1f }.coerceIn(0f, 1f),
                        green = bc.getOrElse(1) { 1f }.coerceIn(0f, 1f),
                        blue = bc.getOrElse(2) { 1f }.coerceIn(0f, 1f),
                        alpha = bc.getOrElse(3) { 1f }.coerceIn(0f, 1f),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(swatchColor)
                                .border(1.dp, cs.outline, CircleShape),
                        )
                        Text(
                            text = stringResource(
                                R.string.commerce_upload_base_color_rgba,
                                LocaleFormatters.formatDecimal(bc.getOrElse(0) { 1f }, decimals = 2),
                                LocaleFormatters.formatDecimal(bc.getOrElse(1) { 1f }, decimals = 2),
                                LocaleFormatters.formatDecimal(bc.getOrElse(2) { 1f }, decimals = 2),
                                LocaleFormatters.formatDecimal(bc.getOrElse(3) { 1f }, decimals = 2),
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                    TelemetryStatRow(
                        "Metallic / Roughness",
                        LocaleFormatters.format("%.2f / %.2f", inspection.parsed.metallicFactor, inspection.parsed.roughnessFactor),
                    )
                    TelemetryStatRow("Alpha Mode", inspection.parsed.alphaMode.name)
                    TelemetryStatRow("Payload Size", AssetUploadLogic.formatByteSize(inspection.byteSize))
                }

                is AssetInspection.Text -> {
                    val preflightTitle = when {
                        inspection.isSluaScript -> stringResource(R.string.commerce_upload_slua_preflight_title)
                        inspection.isLslScript -> stringResource(R.string.commerce_upload_lsl_preflight_title)
                        else -> stringResource(R.string.commerce_upload_notecard_preflight_title)
                    }
                    val detectedType = when {
                        inspection.isSluaScript -> "SLua Script (.luau / .slua)"
                        inspection.isLslScript -> "LSL Script (.lsl)"
                        else -> "Notecard (.txt)"
                    }
                    ThemedSectionTitle(preflightTitle)
                    TelemetryStatRow("Detected Type", detectedType)
                    TelemetryStatRow("Lines / Characters", "${inspection.lineCount} lines · ${inspection.charCount} chars")
                    TelemetryStatRow("Payload Size", AssetUploadLogic.formatByteSize(inspection.byteSize))
                    if (inspection.previewSnippet.isNotBlank()) {
                        Surface(
                            color = cs.surfaceContainerLowest,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = inspection.previewSnippet,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                ),
                                color = cs.onSurface,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }

                is AssetInspection.Mesh -> {
                    // Rendered by ColladaToGltfPipelineCard
                    Text(
                        text = stringResource(R.string.commerce_asset_upload_preview_c_mesh_ready_tris, inspection.parsedModel.totalTriangles),
                        style = MaterialTheme.typography.bodySmall,
                        color = lp.ok,
                    )
                }
            }
        }
    }
}

@Composable
internal fun UploadReceiptsCard(
    receipts: List<UploadedAssetReceipt>,
    onCopyUuid: (UUID) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (receipts.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("upload_receipts_card"),
        shape = MaterialTheme.shapes.medium,
        color = lp.ok.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, lp.ok.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.world_upload_section_uploaded_inventory, receipts.size))
            for (r in receipts) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (r.convertedFromCollada) {
                                stringResource(
                                    R.string.commerce_upload_receipt_converted_label,
                                    r.name,
                                    r.kind.shortLabelLocalized(),
                                )
                            } else {
                                stringResource(
                                    R.string.commerce_upload_receipt_label,
                                    r.name,
                                    r.kind.shortLabelLocalized(),
                                )
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = r.assetId.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedEntityIconButton(
                        icon = Icons.Filled.ContentCopy,
                        actionLabel = stringResource(R.string.commerce_upload_copy_uuid),
                        entityName = r.name,
                        onClick = { onCopyUuid(r.assetId) },
                        iconSize = 18.dp,
                        modifier = Modifier.testTag("upload_copy_uuid_${r.assetId}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatRow(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.Medium,
            ),
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InlineWarningBanner(message: String) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Surface(
        shape = MaterialTheme.shapes.small,
        color = lp.warn.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, lp.warn.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = lp.warn,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurface,
            )
        }
    }
}

/**
 * Pinned sticky bottom tray displaying the live server fee quote, Land Impact weights (for meshes),
 * remaining L$ balance, insufficient-funds shortfall + balance refresh, and two-step actions
 * (`Request Fee Quote` / `Recalculate` + `Confirm & Pay L$ X`).
 */
@Composable
internal fun ServerFeeQuoteTray(
    quoteState: UploadQuoteState,
    balanceLinden: Int?,
    payloadReadyForQuote: Boolean,
    canConfirmUpload: Boolean,
    hasUploadCap: Boolean,
    uploading: Boolean,
    onRequestQuote: () -> Unit,
    onConfirmUpload: () -> Unit,
    onRefreshBalance: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    val quote: AssetUploadQuote? = when (quoteState) {
        is UploadQuoteState.Quoted -> quoteState.quote
        is UploadQuoteState.Confirming -> quoteState.quote
        is UploadQuoteState.Uploading -> quoteState.quote
        else -> null
    }
    val quoting = quoteState is UploadQuoteState.Quoting
    val shortfall = AssetUploadLogic.balanceShortfall(balanceLinden, quote)
    val remaining = AssetUploadLogic.remainingBalance(balanceLinden, quote)
    val needsBalanceForPaidQuote = quote != null && quote.uploadPrice > 0 && balanceLinden == null

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("server_fee_quote_tray"),
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                shortfall > 0 || quoteState is UploadQuoteState.Failed || quoteState is UploadQuoteState.Expired -> cs.error.copy(alpha = 0.65f)
                quote != null -> lp.ok.copy(alpha = 0.55f)
                else -> cs.outlineVariant
            },
        ),
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.commerce_upload_server_fee_quote),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                    ),
                    color = cs.onSurfaceVariant,
                )
                val (badgeLabel, badgeTint) = when (quoteState) {
                    UploadQuoteState.Idle -> stringResource(R.string.upload_quote_badge_unquoted) to cs.onSurfaceVariant

                    UploadQuoteState.Quoting -> stringResource(R.string.upload_quote_badge_quoting) to cs.primary

                    is UploadQuoteState.Quoted -> if (quoteState.quote.uploadPrice == 0) {
                        stringResource(R.string.upload_quote_badge_free) to lp.ok
                    } else {
                        stringResource(R.string.upload_quote_badge_quoted) to lp.ok
                    }

                    is UploadQuoteState.Confirming -> stringResource(R.string.upload_quote_badge_confirming) to cs.primary

                    is UploadQuoteState.Uploading -> stringResource(R.string.upload_quote_badge_uploading) to cs.primary

                    is UploadQuoteState.Expired -> stringResource(R.string.upload_quote_badge_expired) to cs.error

                    is UploadQuoteState.Failed -> stringResource(R.string.upload_quote_badge_failed) to cs.error
                }
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = badgeTint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, badgeTint.copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = badgeTint,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            if (quoting) {
                SkeletonDetail(
                    contentDescription = stringResource(R.string.loading_state_default),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (quote != null && quote.landImpact != null) {
                val li = quote.landImpact
                val dl = quote.downloadCost?.let { LocaleFormatters.formatDecimal(it, decimals = 1) }
                    ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER
                val ph = quote.physicsCost?.let { LocaleFormatters.formatDecimal(it, decimals = 1) }
                    ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER
                val sv = quote.serverCost?.let { LocaleFormatters.formatDecimal(it, decimals = 1) }
                    ?: AssetUploadLogic.UNKNOWN_PLACEHOLDER
                Text(
                    text = stringResource(R.string.commerce_upload_land_impact_breakdown, li.toString(), dl, ph, sv),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("quote_land_impact_row"),
                )
            }

            // Quoted Fee -> Remaining Balance row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val feeText = AssetUploadLogic.formatLindenOrPlaceholder(quote?.uploadPrice)
                val remText = AssetUploadLogic.formatLindenOrPlaceholder(remaining)
                Text(
                    text = stringResource(R.string.commerce_upload_quoted_fee_remaining, feeText, remText),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (shortfall > 0) cs.error else cs.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quote_fee_summary"),
                )
            }

            if (quoteState is UploadQuoteState.Failed) {
                Text(
                    text = quoteState.reason.formatLocalized(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("quote_error_text"),
                )
            } else if (quoteState is UploadQuoteState.Expired) {
                Text(
                    text = quoteState.reason.formatLocalized(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("quote_error_text"),
                )
            }

            if (shortfall > 0 || needsBalanceForPaidQuote) {
                val shortfallMessage = if (shortfall > 0) {
                    stringResource(
                        R.string.upload_quote_insufficient_balance,
                        AssetUploadLogic.formatLindenOrPlaceholder(shortfall),
                    )
                } else {
                    stringResource(R.string.upload_quote_balance_unavailable)
                }
                ThemedInlineStatusBanner(
                    message = shortfallMessage,
                    icon = null,
                    textStyle = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("quote_insufficient_balance_banner"),
                    trailingAction = {
                        ThemedButton(
                            onClick = onRefreshBalance,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("quote_refresh_balance_btn"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.commerce_upload_refresh_balance))
                        }
                    },
                )
            }

            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                ThemedButton(
                    onClick = onRequestQuote,
                    enabled = payloadReadyForQuote && hasUploadCap && !quoting && !uploading,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("upload_request_quote_btn"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (quote != null) {
                            stringResource(R.string.commerce_upload_recalculate_quote)
                        } else {
                            stringResource(R.string.commerce_upload_request_quote)
                        },
                    )
                }

                val confirmLabel = when {
                    uploading -> "Uploading…"
                    quote == null -> "Get Fee Quote First"
                    quote.uploadPrice == 0 -> "Confirm Free Upload"
                    else -> "Confirm & Pay ${AssetUploadLogic.formatLindenOrPlaceholder(quote.uploadPrice)}"
                }
                ThemedButton(
                    onClick = onConfirmUpload,
                    enabled = canConfirmUpload && hasUploadCap && !quoting && !uploading,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("upload_submit_btn"),
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(text = confirmLabel)
                }
            }
        }
    }
}
