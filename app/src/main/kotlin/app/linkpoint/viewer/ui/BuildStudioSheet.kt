package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.LocalTextureRegistry
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.PrimPreset
import app.linkpoint.core.model.ScriptRunStatus
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.BLANK_MATERIAL_ASSET_ID
import app.linkpoint.core.scene.BuildCoordinateFrame
import app.linkpoint.core.scene.BuildGridSettings
import app.linkpoint.core.scene.BuildTransformGridSolver
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.MaterialEdit
import app.linkpoint.core.scene.MaterialFaceState
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.core.scene.PlanarTextureAlignSolver
import app.linkpoint.core.scene.PrimAlignSolver
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TransformAxis
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.resolveEditorState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TaskItemCopyResult
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.EditHistoryStack
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSelectionActionBar
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.ThemedUndoRedoHeaderActions
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BuildStudioTab(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    CREATE("Create", labelRes = R.string.enum_build_studio_tab_create),
    OBJECT("Object", labelRes = R.string.enum_build_studio_tab_object),
    PERMISSIONS("Perms", labelRes = R.string.enum_build_studio_tab_permissions),
    SHAPE("Shape", labelRes = R.string.enum_build_studio_tab_shape),
    TEXTURE("Texture", labelRes = R.string.enum_build_studio_tab_texture),
    CONTENTS("Contents", labelRes = R.string.enum_build_studio_tab_contents),
    FEATURES("Features", labelRes = R.string.enum_build_studio_tab_features),
    ALIGN("Align", labelRes = R.string.enum_build_studio_tab_align),
}

internal enum class BuildEditKind {
    TRANSFORM,
    SHAPE,
    TEXTURE,
    FEATURES,
    OBJECT_FLAGS,
    OBJECT_SALE,
}

internal data class BuildTextureSnapshot(
    val default: FaceAppearance,
    val explicitFaces: Map<Int, FaceAppearance>,
) {
    fun toTextureEntry(): TextureEntry = TextureEntry(default, explicitFaces)

    companion object {
        fun from(te: TextureEntry?): BuildTextureSnapshot {
            val entry = te ?: TextureEntry(
                FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                emptyMap(),
            )
            val faceMap = entry.explicitFaces.associateWith { entry.face(it) }
            return BuildTextureSnapshot(default = entry.default, explicitFaces = faceMap)
        }
    }
}

internal data class BuildFeaturesSnapshot(
    val light: LightParams?,
    val lightImage: LightImageParams?,
    val flexible: FlexibleParams?,
    val physicsData: ObjectPhysicsData?,
) {
    companion object {
        fun from(obj: SimObject): BuildFeaturesSnapshot = BuildFeaturesSnapshot(
            light = obj.light,
            lightImage = obj.lightImage,
            flexible = obj.flexible,
            physicsData = obj.physicsData ?: ObjectPhysicsData(),
        )
    }
}

internal data class BuildObjectFlagsSnapshot(
    val physics: Boolean,
    val temporary: Boolean,
    val phantom: Boolean,
    val castShadows: Boolean,
) {
    companion object {
        fun fromUpdateFlags(updateFlags: Long): BuildObjectFlagsSnapshot = BuildObjectFlagsSnapshot(
            physics = (updateFlags and 0x00000001L) != 0L,
            temporary = (updateFlags and 0x00000010L) != 0L,
            phantom = (updateFlags and 0x00000400L) != 0L,
            castShadows = (updateFlags and 0x00800000L) != 0L,
        )
    }
}

internal data class BuildSaleSnapshot(
    val saleType: Int,
    val salePrice: Int,
)

internal data class BuildObjectSnapshot(
    val position: Vec3,
    val rotationEulerDeg: Vec3,
    val scale: Vec3,
    val params: PrimParams,
    val texture: BuildTextureSnapshot,
    val features: BuildFeaturesSnapshot,
    val flags: BuildObjectFlagsSnapshot,
    val sale: BuildSaleSnapshot,
    val kind: BuildEditKind,
)

private class BuildStudioExtendedFields(
    initialFlags: BuildObjectFlagsSnapshot,
    initialSaleType: Int,
    initialSalePrice: Int,
    initialTexture: BuildTextureSnapshot,
    initialFeatures: BuildFeaturesSnapshot,
    initialSnapshot: BuildObjectSnapshot?,
) {
    var historyRevision by mutableIntStateOf(0)
    var physics by mutableStateOf(initialFlags.physics)
    var phantom by mutableStateOf(initialFlags.phantom)
    var temporary by mutableStateOf(initialFlags.temporary)
    var castShadows by mutableStateOf(initialFlags.castShadows)
    var saleType by mutableIntStateOf(initialSaleType)
    var salePrice by mutableStateOf(initialSalePrice.toString())
    var textureSnapshot by mutableStateOf(initialTexture)
    var featuresSnapshot by mutableStateOf(initialFeatures)
    var lastAppliedSnapshot by mutableStateOf(initialSnapshot)

    fun currentFlags(): BuildObjectFlagsSnapshot = BuildObjectFlagsSnapshot(
        physics = physics,
        temporary = temporary,
        phantom = phantom,
        castShadows = castShadows,
    )

    fun applyExtended(snapshot: BuildObjectSnapshot) {
        physics = snapshot.flags.physics
        temporary = snapshot.flags.temporary
        phantom = snapshot.flags.phantom
        castShadows = snapshot.flags.castShadows
        saleType = snapshot.sale.saleType
        salePrice = snapshot.sale.salePrice.toString()
        textureSnapshot = snapshot.texture
        featuresSnapshot = snapshot.features
        lastAppliedSnapshot = snapshot
    }

    fun recordTransition(
        history: EditHistoryStack<BuildObjectSnapshot>?,
        baselineObject: SimObject?,
        initialEuler: Vec3,
        shapeParams: PrimParams,
        kind: BuildEditKind,
        beforeTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot = { it },
        afterTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot,
    ) {
        val base = lastAppliedSnapshot ?: baselineObject?.let { obj ->
            BuildObjectSnapshot(
                position = obj.position,
                rotationEulerDeg = initialEuler,
                scale = obj.scale,
                params = shapeParams,
                texture = textureSnapshot,
                features = featuresSnapshot,
                flags = currentFlags(),
                sale = BuildSaleSnapshot(
                    saleType = saleType,
                    salePrice = salePrice.toIntOrNull() ?: 0,
                ),
                kind = kind,
            )
        } ?: return
        val preSnapshot = beforeTransform(base)
        val afterState = afterTransform(preSnapshot)
        if (afterState == preSnapshot) return
        val postSnapshot = afterState.copy(kind = kind)
        history?.recordTransition(preSnapshot, postSnapshot)
        lastAppliedSnapshot = postSnapshot
        historyRevision += 1
    }
}

private fun replayBuildSnapshotToSimulator(
    session: ViewerSession,
    localId: Long,
    replayKind: BuildEditKind,
    from: BuildObjectSnapshot,
    target: BuildObjectSnapshot,
    disconnectedMsg: String,
    onDisconnected: (String) -> Unit,
): Boolean = runConnectedSessionAction(
    session = session,
    disconnectedMessage = disconnectedMsg,
    onDisconnected = onDisconnected,
) {
    when (replayKind) {
        BuildEditKind.TRANSFORM -> {
            val packedRot = Quat.fromEulerDegrees(
                xDeg = target.rotationEulerDeg.x,
                yDeg = target.rotationEulerDeg.y,
                zDeg = target.rotationEulerDeg.z,
            ).toPackedXyz()
            session.editObjectTransform(
                localId = localId,
                position = target.position,
                rotationXyz = packedRot,
                scale = target.scale,
            )
            if (from.texture != target.texture) {
                session.updateObjectTextureEntry(localId, target.texture.toTextureEntry())
            }
        }

        BuildEditKind.SHAPE -> {
            session.updateObjectShape(localId, target.params)
        }

        BuildEditKind.TEXTURE -> {
            session.updateObjectTextureEntry(localId, target.texture.toTextureEntry())
        }

        BuildEditKind.OBJECT_FLAGS -> {
            session.updateObjectFlags(
                localId = localId,
                usePhysics = target.flags.physics,
                isTemporary = target.flags.temporary,
                isPhantom = target.flags.phantom,
                castShadows = target.flags.castShadows,
            )
        }

        BuildEditKind.OBJECT_SALE -> {
            session.updateObjectSale(
                localId = localId,
                saleType = target.sale.saleType,
                salePrice = target.sale.salePrice,
            )
        }

        BuildEditKind.FEATURES -> {
            if (from.features.light != target.features.light) {
                session.updateObjectLight(localId, target.features.light)
            }
            if (from.features.lightImage != target.features.lightImage) {
                session.updateObjectLightImage(localId, target.features.lightImage)
            }
            if (from.features.flexible != target.features.flexible) {
                session.updateObjectFlexible(localId, target.features.flexible)
            }
            if (from.features.physicsData != target.features.physicsData) {
                session.updateObjectPhysics(
                    localId,
                    target.features.physicsData ?: ObjectPhysicsData(),
                )
            }
        }
    }
}

private data class BuildTransformErrors(
    val px: String? = null,
    val py: String? = null,
    val pz: String? = null,
    val sx: String? = null,
    val sy: String? = null,
    val sz: String? = null,
    val rx: String? = null,
    val ry: String? = null,
    val rz: String? = null,
)

internal data class AxisStepOption(
    val step: Float,
    val label: String,
)

private val POSITION_SIZE_STEPS = listOf(
    AxisStepOption(0.01f, "0.01m"),
    AxisStepOption(0.05f, "0.05m"),
    AxisStepOption(0.1f, "0.1m"),
    AxisStepOption(1f, "1m"),
)

private val ROTATION_STEPS = listOf(
    AxisStepOption(1f, "1°"),
    AxisStepOption(15f, "15°"),
    AxisStepOption(45f, "45°"),
)

private val BUILD_SIZE_RANGE = 0.01f..64f

internal enum class ScaleAxis {
    X,
    Y,
    Z,
}

private fun sanitizeScaleAnchor(
    anchor: Vec3,
    range: ClosedFloatingPointRange<Float> = BUILD_SIZE_RANGE,
): Vec3 = Vec3(
    x = anchor.x.takeIf { it.isFinite() && it > 0f }?.coerceIn(range.start, range.endInclusive) ?: range.start,
    y = anchor.y.takeIf { it.isFinite() && it > 0f }?.coerceIn(range.start, range.endInclusive) ?: range.start,
    z = anchor.z.takeIf { it.isFinite() && it > 0f }?.coerceIn(range.start, range.endInclusive) ?: range.start,
)

private fun hasTrailingDecimalSeparator(
    raw: String,
    locale: Locale = Locale.getDefault(),
): Boolean {
    val trimmed = raw.filterNot(LocaleFormatters::isDirectionalMark).trim()
    if (trimmed.isEmpty()) return false
    val last = trimmed.last()
    val localeSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    return last == '.' || last == ',' || last == '\u066B' || last == localeSeparator
}

internal fun computeProportionalScale(
    editedAxis: ScaleAxis,
    newValue: Float,
    anchor: Vec3,
    range: ClosedFloatingPointRange<Float> = BUILD_SIZE_RANGE,
): Vec3 {
    val ax = anchor.x.takeIf { it.isFinite() && it > 0f } ?: range.start
    val ay = anchor.y.takeIf { it.isFinite() && it > 0f } ?: range.start
    val az = anchor.z.takeIf { it.isFinite() && it > 0f } ?: range.start
    if (!newValue.isFinite() || newValue <= 0f) {
        return Vec3(
            x = ax.coerceIn(range.start, range.endInclusive),
            y = ay.coerceIn(range.start, range.endInclusive),
            z = az.coerceIn(range.start, range.endInclusive),
        )
    }
    val editedAnchor = when (editedAxis) {
        ScaleAxis.X -> ax
        ScaleAxis.Y -> ay
        ScaleAxis.Z -> az
    }
    val minAxis = minOf(ax, ay, az)
    val maxAxis = maxOf(ax, ay, az)
    val minFactor = range.start / minAxis
    val maxFactor = range.endInclusive / maxAxis
    if (minFactor > maxFactor) {
        return Vec3(
            x = ax.coerceIn(range.start, range.endInclusive),
            y = ay.coerceIn(range.start, range.endInclusive),
            z = az.coerceIn(range.start, range.endInclusive),
        )
    }
    val factor = (newValue / editedAnchor).coerceIn(minFactor, maxFactor)
    return Vec3(
        x = (ax * factor).coerceIn(range.start, range.endInclusive),
        y = (ay * factor).coerceIn(range.start, range.endInclusive),
        z = (az * factor).coerceIn(range.start, range.endInclusive),
    )
}

internal fun nudgeAxisDecimal(
    raw: String,
    delta: Float,
    decimals: Int,
    range: ClosedFloatingPointRange<Float>? = null,
): String {
    val current = LocaleFormatters.parseDecimalFloat(raw) ?: 0f
    val unclamped = current + delta
    val next = if (range != null) unclamped.coerceIn(range.start, range.endInclusive) else unclamped
    return LocaleFormatters.formatDecimal(next, decimals = decimals)
}

internal fun filterAddToTaskInventoryCandidates(
    inventoryState: InventoryState,
    query: String,
    limit: Int = 80,
    locale: Locale = Locale.getDefault(),
): List<InventoryItem> {
    if (limit <= 0 || inventoryState.items.isEmpty()) return emptyList()
    val q = query.trim()
    val hasQuery = q.isNotEmpty()
    val trashId = inventoryState.trashFolderId()
    val itemComparator = InventoryActionLogic.itemNameComparator(locale = locale)
    val heap = PriorityQueue(limit, itemComparator.reversed())
    var heapSize = 0
    var worst: InventoryItem? = null

    for ((folderId, folderItems) in inventoryState.items.entries) {
        if (folderId == trashId ||
            inventoryState.isFolderInTrash(folderId) ||
            inventoryState.isLibraryFolder(folderId)
        ) {
            continue
        }
        val isKnownPersonalFolder = folderId in inventoryState.folders
        val folderSize = folderItems.size
        for (i in 0 until folderSize) {
            val item = folderItems[i]
            if (item.isLink) continue
            if (!isKnownPersonalFolder || item.parentId != folderId) {
                if (inventoryState.isItemInTrash(item) || inventoryState.isLibraryItem(item)) continue
            }
            val itemName = item.name
            if (hasQuery &&
                !itemName.contains(q, ignoreCase = true) &&
                !InventoryActionLogic.assetTypeLabel(item.assetType).contains(q, ignoreCase = true)
            ) {
                continue
            }
            if (heapSize < limit) {
                val _ = heap.add(item)
                heapSize++
                if (heapSize == limit) {
                    worst = heap.peek()
                }
            } else {
                val currentWorst = worst ?: continue
                if (itemComparator.compare(item, currentWorst) < 0) {
                    val _ = heap.poll()
                    val _ = heap.add(item)
                    worst = heap.peek()
                }
            }
        }
    }
    if (heapSize == 0) return emptyList()
    val result = ArrayList<InventoryItem>(heapSize)
    val _ = result.addAll(heap)
    if (result.size > 1) {
        result.sortWith(itemComparator)
    }
    return result
}

internal suspend fun filterAddToTaskInventoryCandidatesOffMainThread(
    inventoryState: InventoryState,
    query: String,
    limit: Int = 80,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    locale: Locale = Locale.getDefault(),
): List<InventoryItem> = withContext(dispatcher) {
    filterAddToTaskInventoryCandidates(
        inventoryState = inventoryState,
        query = query,
        limit = limit,
        locale = locale,
    )
}

internal fun canMutateTaskContents(
    isConnected: Boolean,
    inspectInfo: ObjectInspectInfo?,
    agentId: UUID?,
    activeGroupId: UUID?,
): Boolean = isConnected && ObjectPermissionsLogic.canModifyObject(inspectInfo, agentId, activeGroupId)

@Composable
private fun TransformSectionHeader(
    title: String,
    copyContentDescription: String,
    pasteContentDescription: String,
    pasteEnabled: Boolean,
    copyTag: String,
    pasteTag: String,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    leadingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ThemedSectionTitle(
            title = title,
            modifier = Modifier.weight(1f),
        )
        leadingActions?.invoke(this)
        ThemedIconButton(
            onClick = onCopy,
            modifier = Modifier.testTag(copyTag),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = copyContentDescription,
                modifier = Modifier.size(18.dp),
            )
        }
        ThemedIconButton(
            onClick = onPaste,
            enabled = pasteEnabled,
            modifier = Modifier.testTag(pasteTag),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentPaste,
                contentDescription = pasteContentDescription,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun BuildStudioSizeSection(
    host: ViewerHost,
    transformFields: BuildStudioTransformFields,
    gridSettings: BuildGridSettings,
    decimals: Int,
    copiedSize: Vec3?,
    isObjectLocked: Boolean,
    invalidNumberMsg: String,
    fixInvalidNumbersStatus: String,
    copiedSizeStatus: String,
    pastedSizeStatus: String,
    sizeRatioLockedStatus: String,
    sizeRatioUnlockedStatus: String,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val onSizeAxisChange: (ScaleAxis, String) -> Unit = { axis, raw ->
        if (!transformFields.lockSizeAspectRatio) {
            when (axis) {
                ScaleAxis.X -> {
                    transformFields.sx = raw
                    if (transformFields.errors.sx != null) transformFields.errors = transformFields.errors.copy(sx = null)
                }

                ScaleAxis.Y -> {
                    transformFields.sy = raw
                    if (transformFields.errors.sy != null) transformFields.errors = transformFields.errors.copy(sy = null)
                }

                ScaleAxis.Z -> {
                    transformFields.sz = raw
                    if (transformFields.errors.sz != null) transformFields.errors = transformFields.errors.copy(sz = null)
                }
            }
        } else {
            val parsed = if (hasTrailingDecimalSeparator(raw)) null else LocaleFormatters.parseDecimalFloat(raw)
            if (parsed == null || parsed <= 0f) {
                when (axis) {
                    ScaleAxis.X -> {
                        transformFields.sx = raw
                        if (transformFields.errors.sx != null) transformFields.errors = transformFields.errors.copy(sx = null)
                    }

                    ScaleAxis.Y -> {
                        transformFields.sy = raw
                        if (transformFields.errors.sy != null) transformFields.errors = transformFields.errors.copy(sy = null)
                    }

                    ScaleAxis.Z -> {
                        transformFields.sz = raw
                        if (transformFields.errors.sz != null) transformFields.errors = transformFields.errors.copy(sz = null)
                    }
                }
            } else {
                val scaled = computeProportionalScale(
                    editedAxis = axis,
                    newValue = parsed,
                    anchor = transformFields.scaleRatioAnchor,
                    range = BUILD_SIZE_RANGE,
                )
                val scaledEdited = when (axis) {
                    ScaleAxis.X -> scaled.x
                    ScaleAxis.Y -> scaled.y
                    ScaleAxis.Z -> scaled.z
                }
                val wasClamped = abs(scaledEdited - parsed) > 1e-4f
                val editedText = if (wasClamped) LocaleFormatters.formatDecimal(scaledEdited, decimals = decimals) else raw
                transformFields.sx = if (axis == ScaleAxis.X) editedText else LocaleFormatters.formatDecimal(scaled.x, decimals = decimals)
                transformFields.sy = if (axis == ScaleAxis.Y) editedText else LocaleFormatters.formatDecimal(scaled.y, decimals = decimals)
                transformFields.sz = if (axis == ScaleAxis.Z) editedText else LocaleFormatters.formatDecimal(scaled.z, decimals = decimals)
                if (transformFields.errors.sx != null || transformFields.errors.sy != null || transformFields.errors.sz != null) {
                    transformFields.errors = transformFields.errors.copy(sx = null, sy = null, sz = null)
                }
            }
        }
    }
    TransformSectionHeader(
        title = stringResource(R.string.world_build_studio_size_section),
        copyContentDescription = stringResource(R.string.world_build_studio_copy_size_cd),
        pasteContentDescription = stringResource(R.string.world_build_studio_paste_size_cd),
        pasteEnabled = !isObjectLocked && copiedSize != null,
        copyTag = "build_copy_size",
        pasteTag = "build_paste_size",
        leadingActions = {
            ThemedIconButton(
                onClick = {
                    val nextLocked = !transformFields.lockSizeAspectRatio
                    if (nextLocked) {
                        val parsedSx = LocaleFormatters.parseDecimalFloat(transformFields.sx)
                        val parsedSy = LocaleFormatters.parseDecimalFloat(transformFields.sy)
                        val parsedSz = LocaleFormatters.parseDecimalFloat(transformFields.sz)
                        if (parsedSx != null && parsedSx > 0f &&
                            parsedSy != null && parsedSy > 0f &&
                            parsedSz != null && parsedSz > 0f
                        ) {
                            transformFields.reanchorScaleRatio(Vec3(parsedSx, parsedSy, parsedSz))
                        }
                    }
                    transformFields.lockSizeAspectRatio = nextLocked
                    onStatus(
                        if (nextLocked) sizeRatioLockedStatus else sizeRatioUnlockedStatus,
                        false,
                    )
                },
                enabled = !isObjectLocked,
                checked = transformFields.lockSizeAspectRatio,
                stateDescription = stringResource(
                    if (transformFields.lockSizeAspectRatio) {
                        R.string.world_build_studio_size_lock_ratio_state_on
                    } else {
                        R.string.world_build_studio_size_lock_ratio_state_off
                    },
                ),
                modifier = Modifier.testTag("build_size_lock_ratio"),
            ) {
                Icon(
                    imageVector = if (transformFields.lockSizeAspectRatio) {
                        Icons.Filled.Link
                    } else {
                        Icons.Filled.LinkOff
                    },
                    contentDescription = stringResource(
                        if (transformFields.lockSizeAspectRatio) {
                            R.string.world_build_studio_size_unlock_ratio_cd
                        } else {
                            R.string.world_build_studio_size_lock_ratio_cd
                        },
                    ),
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        onCopy = {
            val parsedSx = LocaleFormatters.parseDecimalFloat(transformFields.sx)
            val parsedSy = LocaleFormatters.parseDecimalFloat(transformFields.sy)
            val parsedSz = LocaleFormatters.parseDecimalFloat(transformFields.sz)
            transformFields.errors = transformFields.errors.copy(
                sx = if (parsedSx == null) invalidNumberMsg else null,
                sy = if (parsedSy == null) invalidNumberMsg else null,
                sz = if (parsedSz == null) invalidNumberMsg else null,
            )
            if (parsedSx == null || parsedSy == null || parsedSz == null) {
                onStatus(fixInvalidNumbersStatus, true)
            } else {
                host.buildTransformClipboard.value =
                    host.buildTransformClipboard.value.copy(
                        size = Vec3(parsedSx, parsedSy, parsedSz),
                    )
                onStatus(copiedSizeStatus, false)
            }
        },
        onPaste = {
            val copied = copiedSize ?: return@TransformSectionHeader
            transformFields.sx = LocaleFormatters.formatDecimal(copied.x, decimals = decimals)
            transformFields.sy = LocaleFormatters.formatDecimal(copied.y, decimals = decimals)
            transformFields.sz = LocaleFormatters.formatDecimal(copied.z, decimals = decimals)
            transformFields.reanchorScaleRatio(copied)
            transformFields.errors = transformFields.errors.copy(sx = null, sy = null, sz = null)
            onStatus(pastedSizeStatus, false)
        },
    )
    BuildStudioSizeStretchToggles(
        stretchBothSides = gridSettings.stretchBothSides,
        stretchTextures = gridSettings.stretchTextures,
        enabled = !isObjectLocked,
        onToggleBothSides = { enabled ->
            host.updateBuildGridSettings { it.copy(stretchBothSides = enabled) }
        },
        onToggleStretchTextures = { enabled ->
            host.updateBuildGridSettings { it.copy(stretchTextures = enabled) }
        },
    )
    val snapStepOption = if (gridSettings.snapEnabled) {
        val stepVal = gridSettings.effectiveLinearStepMeters
        AxisStepOption(
            step = stepVal,
            label = "${LocaleFormatters.formatTrimmedDecimal(stepVal.toDouble(), maxDecimals = 3)}m",
        )
    } else {
        null
    }
    ResponsiveAxisTripleRow(
        firstValue = transformFields.sx,
        onFirstChange = { onSizeAxisChange(ScaleAxis.X, it) },
        firstLabel = stringResource(R.string.world_build_studio_size_x),
        secondValue = transformFields.sy,
        onSecondChange = { onSizeAxisChange(ScaleAxis.Y, it) },
        secondLabel = stringResource(R.string.world_build_studio_size_y),
        thirdValue = transformFields.sz,
        onThirdChange = { onSizeAxisChange(ScaleAxis.Z, it) },
        thirdLabel = stringResource(R.string.world_build_studio_size_z),
        host = host,
        firstTag = "build_size_x",
        secondTag = "build_size_y",
        thirdTag = "build_size_z",
        firstError = transformFields.errors.sx,
        secondError = transformFields.errors.sy,
        thirdError = transformFields.errors.sz,
        stepOptions = POSITION_SIZE_STEPS,
        overrideStepOption = snapStepOption,
        decimals = decimals,
        valueRange = BUILD_SIZE_RANGE,
        stepTagPrefix = "build_size",
        enabled = !isObjectLocked,
        onCustomNudge = if (gridSettings.snapEnabled) {
            { axis, direction, step ->
                val raw = when (axis) {
                    TransformAxis.X -> transformFields.sx
                    TransformAxis.Y -> transformFields.sy
                    TransformAxis.Z -> transformFields.sz
                }
                val current = LocaleFormatters.parseDecimalFloat(raw) ?: BUILD_SIZE_RANGE.start
                val snapped = BuildTransformGridSolver.quantize(current + direction * step, step)
                    .coerceIn(BUILD_SIZE_RANGE.start, BUILD_SIZE_RANGE.endInclusive)
                val formatted = LocaleFormatters.formatDecimal(snapped, decimals = decimals)
                val scaleAxis = when (axis) {
                    TransformAxis.X -> ScaleAxis.X
                    TransformAxis.Y -> ScaleAxis.Y
                    TransformAxis.Z -> ScaleAxis.Z
                }
                onSizeAxisChange(scaleAxis, formatted)
            }
        } else {
            null
        },
    )
    if (transformFields.lockSizeAspectRatio) {
        Text(
            text = stringResource(R.string.world_build_studio_size_ratio_locked_hint),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("build_size_lock_ratio_hint"),
        )
    }
}

private data class BuildHistoryUiState(
    val canUndo: Boolean,
    val canRedo: Boolean,
    val nextUndoKind: BuildEditKind?,
    val nextRedoKind: BuildEditKind?,
)

private fun resolveBuildHistoryUiState(
    activeHistory: EditHistoryStack<BuildObjectSnapshot>?,
): BuildHistoryUiState {
    val canUndo = activeHistory?.canUndo == true
    val canRedo = activeHistory?.canRedo == true
    return BuildHistoryUiState(
        canUndo = canUndo,
        canRedo = canRedo,
        nextUndoKind = if (canUndo) activeHistory.current?.kind else null,
        nextRedoKind = activeHistory?.nextRedo?.kind,
    )
}

private fun createBuildStudioTransformFields(
    restoredSnapshot: BuildObjectSnapshot?,
    baselineObject: SimObject?,
    initialEuler: Vec3,
    posSizeDecimals: Int = BuildGridSettings.DEFAULT_DECIMAL_PRECISION,
    rotDecimals: Int = 1,
): BuildStudioTransformFields = BuildStudioTransformFields(
    initialPosition = restoredSnapshot?.position ?: baselineObject?.position ?: Vec3.ZERO,
    initialScale = restoredSnapshot?.scale ?: baselineObject?.scale ?: Vec3(0.5f, 0.5f, 0.5f),
    initialRotation = restoredSnapshot?.rotationEulerDeg ?: initialEuler,
    posSizeDecimals = posSizeDecimals,
    rotDecimals = rotDecimals,
)

private fun initialBuildStudioShapeParams(
    restoredSnapshot: BuildObjectSnapshot?,
    baselineObject: SimObject?,
): PrimParams = restoredSnapshot?.params ?: baselineObject?.params ?: PrimParams()

private fun createBuildStudioExtendedFields(
    restoredSnapshot: BuildObjectSnapshot?,
    baselineObject: SimObject?,
    inspectInfo: ObjectInspectInfo?,
): BuildStudioExtendedFields {
    val initialFlags =
        restoredSnapshot?.flags ?: BuildObjectFlagsSnapshot.fromUpdateFlags(baselineObject?.updateFlags ?: 0L)
    val initialSaleType = inspectInfo?.saleType ?: restoredSnapshot?.sale?.saleType ?: 0
    val initialSalePrice = inspectInfo?.salePrice ?: restoredSnapshot?.sale?.salePrice ?: 0
    val initialTexture = restoredSnapshot?.texture ?: BuildTextureSnapshot.from(baselineObject?.textures)
    val initialFeatures =
        restoredSnapshot?.features
            ?: baselineObject?.let { BuildFeaturesSnapshot.from(it) }
            ?: BuildFeaturesSnapshot(null, null, null, ObjectPhysicsData())
    val initialSnapshot =
        restoredSnapshot ?: baselineObject?.let { obj ->
            BuildObjectSnapshot(
                position = obj.position,
                rotationEulerDeg = obj.rotation.toEulerDegrees(),
                scale = obj.scale,
                params = obj.params,
                texture = initialTexture,
                features = initialFeatures,
                flags = initialFlags,
                sale = BuildSaleSnapshot(
                    saleType = initialSaleType,
                    salePrice = initialSalePrice,
                ),
                kind = BuildEditKind.TRANSFORM,
            )
        }
    return BuildStudioExtendedFields(
        initialFlags = initialFlags,
        initialSaleType = initialSaleType,
        initialSalePrice = initialSalePrice,
        initialTexture = initialTexture,
        initialFeatures = initialFeatures,
        initialSnapshot = initialSnapshot,
    )
}

/**
 * Full Second Life / OpenSim Build Studio panel:
 * - Create / Rez primitives in front of the avatar + Multi-select & Link/Delink
 * - Object transforms (Position, Size, Rotation deg), Quick Permissions, flags, For Sale
 * - Permissions (Group, Everyone, Next Owner) with SL permission mask guardrails
 * - Shape parameters (cuts, hollow, twist, taper, shear, revolutions)
 * - Face Texture & Material parameters (UUID, RGBA tint, repeat U/V, offset U/V, rotation, glow, fullbright)
 * - Contents (Task Inventory: New Script, Add Item, Edit Script, Read Notecard, Remove)
 */
private fun syncBuildTransformFieldsFromSimObject(
    transformFields: BuildStudioTransformFields,
    obj: SimObject,
) {
    val latestEuler = obj.rotation.toEulerDegrees()
    transformFields.px = LocaleFormatters.formatDecimal(obj.position.x, decimals = 3)
    transformFields.py = LocaleFormatters.formatDecimal(obj.position.y, decimals = 3)
    transformFields.pz = LocaleFormatters.formatDecimal(obj.position.z, decimals = 3)
    transformFields.sx = LocaleFormatters.formatDecimal(obj.scale.x, decimals = 3)
    transformFields.sy = LocaleFormatters.formatDecimal(obj.scale.y, decimals = 3)
    transformFields.sz = LocaleFormatters.formatDecimal(obj.scale.z, decimals = 3)
    transformFields.rx = LocaleFormatters.formatDecimal(latestEuler.x, decimals = 1)
    transformFields.ry = LocaleFormatters.formatDecimal(latestEuler.y, decimals = 1)
    transformFields.rz = LocaleFormatters.formatDecimal(latestEuler.z, decimals = 1)
}

@Composable
private fun SyncExternalBuildTransformEffect(
    selectedObjectId: Long?,
    externalTransformSyncRevision: Int,
    resolveObject: (Long) -> SimObject?,
    transformFields: BuildStudioTransformFields,
    batchPositionHistory: BuildBatchPositionHistory,
    onSynced: (Boolean) -> Unit,
) {
    LaunchedEffect(selectedObjectId, externalTransformSyncRevision) {
        if (externalTransformSyncRevision > 0) {
            selectedObjectId?.let(resolveObject)?.let { syncBuildTransformFieldsFromSimObject(transformFields, it) }
            onSynced(batchPositionHistory.canUndo)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BuildStudioSheet(
    host: ViewerHost,
    selectedObject: SimObject?,
    modifier: Modifier = Modifier,
    initialFaceIndex: Int = -1,
    initialTab: BuildStudioTab = if (selectedObject == null) BuildStudioTab.CREATE else BuildStudioTab.OBJECT,
    multiSelectEnabled: Boolean = false,
    selectedLocalIds: List<Long> = selectedObject?.let { listOf(it.localId) } ?: emptyList(),
    editLinkedEnabled: Boolean = false,
    onToggleMultiSelect: (Boolean) -> Unit = {},
    onToggleEditLinked: (Boolean) -> Unit = {},
    onSelectObject: (SimObject) -> Unit = {},
    onSelectTab: (BuildStudioTab) -> Unit = {},
    onLinkSelected: () -> Unit = {},
    onClearMultiSelect: () -> Unit = {},
    onClose: () -> Unit,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
    externalBatchPositionHistory: BuildBatchPositionHistory? = null,
    externalTransformSyncRevision: Int = 0,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    val scope = rememberCoroutineScope()
    val performHaptic = rememberHapticPerformer()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val (editKindLabels, undoAppliedByKind, redoAppliedByKind) = buildStudioEditKindLabels()
    val propsMap by session.objectProperties.collectAsState()
    val groups by session.groups.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val taskInventories by session.taskInventories.collectAsState()
    val taskInventoryStates by session.taskInventoryStates.collectAsState()
    val scriptStatusMap by session.scriptRunningStates.collectAsState()
    val inventoryState by session.inventory.collectAsState()
    val crawlProgress by session.inventoryCrawlProgress.collectAsState()
    val capabilities by session.capabilities.collectAsState()
    val sceneStructuralRevision by session.scene.structuralRevision.collectAsState()

    var assetDisplayNames by remember { mutableStateOf<Map<UUID, String>>(emptyMap()) }
    var hasLoadedAssetNames by remember { mutableStateOf(false) }
    LaunchedEffect(inventoryState) {
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedAssetNames,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        assetDisplayNames = BuildStudioTextureLogic.buildAssetDisplayNameMapOffMainThread(
            state = inventoryState,
            dispatcher = Dispatchers.Default,
        )
        hasLoadedAssetNames = true
    }

    val selectedObjectId = selectedObject?.localId
    val liveSelectedObject =
        remember(selectedObject, sceneStructuralRevision) {
            selectedObject?.let { session.scene.get(it.localId) ?: it }
        }
    val liveSelectedObjectId = liveSelectedObject?.localId
    val liveSelectedObjectParentId = liveSelectedObject?.parentId
    val linksetMembers =
        remember(liveSelectedObjectId, liveSelectedObjectParentId, sceneStructuralRevision) {
            if (liveSelectedObject == null) {
                emptyList()
            } else {
                session.scene.linksetMembers(liveSelectedObject)
            }
        }
    val isChildPrim = (liveSelectedObjectParentId ?: 0L) != 0L

    val objId = selectedObject?.fullId
    val inspectInfo = if (objId != null) propsMap[objId] else null
    val isObjectLocked = ObjectPermissionsLogic.isObjectLocked(inspectInfo?.ownerMask ?: 0L)
    val activeGroupId by session.activeGroupId.collectAsState()
    val canModifyObject =
        remember(inspectInfo, session.selfId, activeGroupId) {
            ObjectPermissionsLogic.canModifyObject(inspectInfo, session.selfId, activeGroupId)
        }
    val canMutateContents = canMutateTaskContents(isConnected, inspectInfo, session.selfId, activeGroupId)
    val readOnlyObjectMsg = stringResource(R.string.world_build_studio_features_read_only)
    var showDeleteConfirm by remember(selectedObjectId) { mutableStateOf(false) }
    val showGroupPickerState = remember(selectedObjectId) { mutableStateOf(false) }
    val showDeedConfirmState = remember(selectedObjectId) { mutableStateOf(false) }
    val hasObjectCostCap = !capabilities["GetObjectCost"].isNullOrBlank()
    val objectCostController = rememberObjectCostUiController(
        session = session,
        selectionKey = selectedObjectId,
        targetFullId = objId ?: liveSelectedObject?.fullId,
        cachedCost = liveSelectedObject?.costData,
        isConnected = isConnected,
        hasObjectCostCap = hasObjectCostCap,
    )

    val availableTabs =
        if (selectedObject == null) {
            listOf(BuildStudioTab.CREATE)
        } else {
            listOf(
                BuildStudioTab.CREATE,
                BuildStudioTab.OBJECT,
                BuildStudioTab.PERMISSIONS,
                BuildStudioTab.SHAPE,
                BuildStudioTab.TEXTURE,
                BuildStudioTab.CONTENTS,
                BuildStudioTab.FEATURES,
                BuildStudioTab.ALIGN,
            )
        }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val hasSelectedObject = selectedObject != null
    var lastAppliedInitialTab by remember { mutableStateOf<BuildStudioTab?>(null) }
    var lastHasSelectedObject by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(initialTab, hasSelectedObject) {
        val target = when {
            !hasSelectedObject -> BuildStudioTab.CREATE

            lastAppliedInitialTab != initialTab || lastHasSelectedObject == false ->
                if (initialTab in availableTabs) initialTab else availableTabs.first()

            else -> null
        }
        lastAppliedInitialTab = initialTab
        lastHasSelectedObject = hasSelectedObject
        if (target != null) {
            host.subViews.select(
                app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD,
                target.name.lowercase(),
            )
        }
    }
    val activeBuildId = subViewSelections[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD]
    val activeTab =
        availableTabs.firstOrNull { it.name.equals(activeBuildId, ignoreCase = true) }
            ?: availableTabs.first()
    var status by remember { mutableStateOf<BuildStudioStatus?>(null) }

    fun setStatus(
        message: String,
        isError: Boolean = false,
    ) {
        status = BuildStudioStatus(message = message, isError = isError)
    }
    var activeAssetPicker by remember { mutableStateOf<AssetPickerRequest?>(null) }
    var copiedFace by remember { mutableStateOf<CopiedFaceParameters?>(null) }
    val unpackProgress by host.unpackProgress.collectAsState()
    var localCopyWearError by remember(selectedObjectId) {
        mutableStateOf<String?>(null)
    }
    val copyWearFeedback: AsyncActionFeedback = when (val progress = unpackProgress) {
        is UnpackProgressState.Working -> AsyncActionFeedback.Running(progress.stepLabel.asString())
        is UnpackProgressState.Done -> AsyncActionFeedback.Success(progress.summary.asString())
        is UnpackProgressState.Unconfirmed -> AsyncActionFeedback.Error(progress.reason.asString())
        is UnpackProgressState.Error -> AsyncActionFeedback.Error(progress.reason.asString())
        UnpackProgressState.Idle -> localCopyWearError?.let { AsyncActionFeedback.Error(it) } ?: AsyncActionFeedback.Idle
    }
    val copyingContents = copyWearFeedback is AsyncActionFeedback.Running
    var pendingDeleteItem by remember { mutableStateOf<TaskInventoryItem?>(null) }
    var editingScript by remember { mutableStateOf<TaskInventoryItem?>(null) }
    var readingNotecard by remember(selectedObjectId, objId) { mutableStateOf<TaskInventoryItem?>(null) }
    var notecardBody by remember(selectedObjectId, objId) { mutableStateOf<String?>(null) }
    var notecardEmbeddedItems by remember(selectedObjectId, objId) {
        mutableStateOf<List<NotecardEmbeddedItem>>(emptyList())
    }
    var notecardLoading by remember(selectedObjectId, objId) { mutableStateOf(false) }
    var notecardError by remember(selectedObjectId, objId) { mutableStateOf<String?>(null) }
    val notecardLoadFailedMsg = stringResource(R.string.world_build_studio_notecard_load_failed)
    var notecardReloadNonce by remember(selectedObjectId, objId) { mutableIntStateOf(0) }
    var showAddItemDialog by remember { mutableStateOf(false) }
    var pendingNoCopyAddItem by remember { mutableStateOf<InventoryItem?>(null) }

    LaunchedEffect(objId, readingNotecard?.itemId, notecardReloadNonce) {
        val card = readingNotecard ?: return@LaunchedEffect
        val taskId = objId ?: run {
            notecardLoading = false
            notecardError = resources.getString(R.string.world_build_studio_notecard_object_id_unavailable)
            return@LaunchedEffect
        }
        notecardLoading = true
        notecardError = null
        notecardBody = null
        notecardEmbeddedItems = emptyList()
        try {
            val parsed = session.fetchTaskNotecard(
                taskId = taskId,
                itemId = card.itemId,
                ownerId = card.ownerId,
                assetId = card.assetId,
            )
            notecardBody = parsed.bodyText
            notecardEmbeddedItems = parsed.embeddedItems
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notecardError = e.message?.takeIf { it.isNotBlank() } ?: notecardLoadFailedMsg
        } finally {
            notecardLoading = false
        }
    }

    LaunchedEffect(selectedObjectId, activeTab, isConnected) {
        if (isConnected && selectedObject != null && activeTab == BuildStudioTab.CONTENTS) {
            val _ = runConnectedSessionAction(session) {
                session.requestTaskInventory(selectedObject.localId)
            }
        }
    }

    val effectiveSelectedIds =
        remember(selectedLocalIds, selectedObjectId) {
            when {
                selectedLocalIds.isNotEmpty() -> selectedLocalIds
                selectedObjectId != null -> listOf(selectedObjectId)
                else -> emptyList()
            }
        }
    val canLink = effectiveSelectedIds.size >= 2
    val rootLocalId = effectiveSelectedIds.lastOrNull() ?: selectedObjectId
    val promotedAlignRoots = remember(effectiveSelectedIds, sceneStructuralRevision) {
        PrimAlignSolver.promoteLinksetRoots(session.scene, effectiveSelectedIds)
    }
    val alignAnchorRootId = resolveAlignAnchorRootId(promotedAlignRoots, rootLocalId)

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    val historyByObject = remember { mutableMapOf<Long, EditHistoryStack<BuildObjectSnapshot>>() }
    val activeHistory = selectedObjectId?.let { id ->
        historyByObject.getOrPut(id) { EditHistoryStack() }
    }
    val batchPositionHistory = remember(externalBatchPositionHistory) { externalBatchPositionHistory ?: BuildBatchPositionHistory() }
    var batchHistoryRevision by remember { mutableIntStateOf(0) }
    var lastEditWasBatch by remember { mutableStateOf(false) }
    val baselineObject = liveSelectedObject ?: selectedObject
    val baselineRotation = baselineObject?.rotation
    val initialEuler = remember(selectedObjectId, baselineRotation) {
        baselineRotation?.toEulerDegrees() ?: Vec3.ZERO
    }
    val gridSettings by host.buildGridSettings.collectAsState()
    val posSizeDecimals = gridSettings.decimalPrecision
    val rotDecimals = if (gridSettings.decimalPrecision == BuildGridSettings.DEFAULT_DECIMAL_PRECISION) {
        1
    } else {
        gridSettings.decimalPrecision
    }
    val restoredSnapshot = remember(selectedObjectId) { activeHistory?.current }
    val transformFields = remember(selectedObjectId) {
        createBuildStudioTransformFields(
            restoredSnapshot = restoredSnapshot,
            baselineObject = baselineObject,
            initialEuler = initialEuler,
            posSizeDecimals = posSizeDecimals,
            rotDecimals = rotDecimals,
        )
    }
    LaunchedEffect(posSizeDecimals, rotDecimals) {
        transformFields.reformatDecimals(posSizeDecimals = posSizeDecimals, rotDecimals = rotDecimals)
    }
    SyncExternalBuildTransformEffect(selectedObjectId, externalTransformSyncRevision, session.scene::get, transformFields, batchPositionHistory) { canUndo ->
        batchHistoryRevision += 1
        if (canUndo) lastEditWasBatch = true
    }
    var shapeParams by remember(selectedObjectId) {
        mutableStateOf(
            initialBuildStudioShapeParams(
                restoredSnapshot = restoredSnapshot,
                baselineObject = baselineObject,
            ),
        )
    }
    val extendedFields = remember(selectedObjectId) {
        createBuildStudioExtendedFields(
            restoredSnapshot = restoredSnapshot,
            baselineObject = baselineObject,
            inspectInfo = inspectInfo,
        )
    }
    val inspectSaleType = inspectInfo?.saleType
    val inspectSalePrice = inspectInfo?.salePrice
    LaunchedEffect(selectedObjectId, inspectSaleType, inspectSalePrice) {
        if (inspectInfo != null && activeHistory?.canUndo != true && activeHistory?.canRedo != true) {
            extendedFields.saleType = inspectInfo.saleType
            extendedFields.salePrice = inspectInfo.salePrice.toString()
            extendedFields.lastAppliedSnapshot = extendedFields.lastAppliedSnapshot?.copy(
                sale = BuildSaleSnapshot(
                    saleType = inspectInfo.saleType,
                    salePrice = inspectInfo.salePrice,
                ),
            )
        }
    }
    val historyRevision = extendedFields.historyRevision
    val historyUiState = remember(activeHistory, historyRevision) {
        resolveBuildHistoryUiState(activeHistory)
    }
    val canUndoBuild = historyUiState.canUndo
    val canRedoBuild = historyUiState.canRedo
    val canUndoBatch = remember(batchPositionHistory, batchHistoryRevision) { batchPositionHistory.canUndo }
    val canRedoBatch = remember(batchPositionHistory, batchHistoryRevision) { batchPositionHistory.canRedo }
    val nextUndoKind = historyUiState.nextUndoKind
    val nextRedoKind = historyUiState.nextRedoKind
    val undoRedoUi = resolveBuildUndoRedoUiState(
        resources = resources,
        activeTab = activeTab,
        hasSelectedObject = selectedObject != null,
        canUndoBuild = canUndoBuild,
        canRedoBuild = canRedoBuild,
        canUndoBatch = canUndoBatch,
        canRedoBatch = canRedoBatch,
        lastEditWasBatch = lastEditWasBatch,
        nextUndoKindLabel = nextUndoKind?.let { editKindLabels.getValue(it) },
        nextRedoKindLabel = nextRedoKind?.let { editKindLabels.getValue(it) },
    )

    fun recordEditTransition(
        kind: BuildEditKind,
        beforeTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot = { it },
        afterTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot,
    ) {
        extendedFields.recordTransition(
            history = activeHistory,
            baselineObject = baselineObject,
            initialEuler = initialEuler,
            shapeParams = shapeParams,
            kind = kind,
            beforeTransform = beforeTransform,
            afterTransform = afterTransform,
        )
        lastEditWasBatch = false
    }

    fun syncPositionFieldsIfSelected(positionsByLocalId: Map<Long, Vec3>) {
        val currentId = selectedObjectId ?: return
        val updatedPos = positionsByLocalId[currentId] ?: return
        transformFields.px = LocaleFormatters.formatDecimal(updatedPos.x, decimals = posSizeDecimals)
        transformFields.py = LocaleFormatters.formatDecimal(updatedPos.y, decimals = posSizeDecimals)
        transformFields.pz = LocaleFormatters.formatDecimal(updatedPos.z, decimals = posSizeDecimals)
    }

    fun applySnapshotToFields(snapshot: BuildObjectSnapshot) {
        transformFields.applySnapshot(
            snapshot = snapshot,
            posSizeDecimals = posSizeDecimals,
            rotDecimals = rotDecimals,
        )
        shapeParams = snapshot.params
        extendedFields.applyExtended(snapshot)
    }

    fun handleBuildUndo() {
        if (undoRedoUi.preferBatchUndo) {
            replayBuildStudioBatchHistory(
                isRedo = false,
                isConnected = session.state.value == ConnectionState.CONNECTED,
                session = session,
                resources = resources,
                disconnectedMsg = disconnectedMsg,
                batchPositionHistory = batchPositionHistory,
                onReject = { performHaptic(HapticEffect.REJECT) },
                onStatus = { msg, isError -> setStatus(msg, isError = isError) },
                onApplied = { positions ->
                    syncPositionFieldsIfSelected(positions)
                    batchHistoryRevision += 1
                },
            )
            return
        }
        val obj = selectedObject ?: return
        val history = activeHistory ?: return
        if (!history.canUndo) return
        if (session.state.value != ConnectionState.CONNECTED) {
            performHaptic(HapticEffect.REJECT)
            setStatus(disconnectedMsg, isError = true)
            return
        }
        val leaving = history.current ?: return
        val target = history.undo() ?: return
        if (replayBuildSnapshotToSimulator(
                session = session,
                localId = obj.localId,
                replayKind = leaving.kind,
                from = leaving,
                target = target,
                disconnectedMsg = disconnectedMsg,
                onDisconnected = {
                    performHaptic(HapticEffect.REJECT)
                    setStatus(it, isError = true)
                },
            )
        ) {
            applySnapshotToFields(target)
            extendedFields.historyRevision += 1
            setStatus(undoAppliedByKind.getValue(leaving.kind))
        } else {
            val _ = history.redo()
        }
    }

    fun handleBuildRedo() {
        if (undoRedoUi.preferBatchRedo) {
            replayBuildStudioBatchHistory(
                isRedo = true,
                isConnected = session.state.value == ConnectionState.CONNECTED,
                session = session,
                resources = resources,
                disconnectedMsg = disconnectedMsg,
                batchPositionHistory = batchPositionHistory,
                onReject = { performHaptic(HapticEffect.REJECT) },
                onStatus = { msg, isError -> setStatus(msg, isError = isError) },
                onApplied = { positions ->
                    syncPositionFieldsIfSelected(positions)
                    batchHistoryRevision += 1
                },
            )
            return
        }
        val obj = selectedObject ?: return
        val history = activeHistory ?: return
        if (!history.canRedo) return
        if (session.state.value != ConnectionState.CONNECTED) {
            performHaptic(HapticEffect.REJECT)
            setStatus(disconnectedMsg, isError = true)
            return
        }
        val from = history.current ?: return
        val target = history.redo() ?: return
        if (replayBuildSnapshotToSimulator(
                session = session,
                localId = obj.localId,
                replayKind = target.kind,
                from = from,
                target = target,
                disconnectedMsg = disconnectedMsg,
                onDisconnected = {
                    performHaptic(HapticEffect.REJECT)
                    setStatus(it, isError = true)
                },
            )
        ) {
            applySnapshotToFields(target)
            extendedFields.historyRevision += 1
            setStatus(redoAppliedByKind.getValue(target.kind))
        } else {
            val _ = history.undo()
        }
    }

    ThemedToolPanel(
        title =
        if (selectedObject ==
            null
        ) {
            stringResource(R.string.world_build_studio_title)
        } else {
            inspectInfo?.name?.ifBlank { null }
                ?: stringResource(R.string.world_build_studio_prim_number, selectedObject.localId)
        },
        subtitle =
        if (liveSelectedObject == null) {
            stringResource(R.string.world_build_studio_create_rez_subtitle)
        } else {
            val formattedX = LocaleFormatters.formatDecimal(liveSelectedObject.position.x, decimals = 1)
            val formattedY = LocaleFormatters.formatDecimal(liveSelectedObject.position.y, decimals = 1)
            val formattedZ = LocaleFormatters.formatDecimal(liveSelectedObject.position.z, decimals = 1)
            if (isChildPrim) {
                stringResource(
                    R.string.world_build_studio_local_offset_subtitle,
                    formattedX,
                    formattedY,
                    formattedZ,
                )
            } else {
                stringResource(
                    R.string.world_build_studio_region_pos_subtitle,
                    formattedX,
                    formattedY,
                    formattedZ,
                )
            }
        },
        accentColor = cs.primary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedUndoRedoHeaderActions(
                canUndo = undoRedoUi.canUndo,
                canRedo = undoRedoUi.canRedo,
                onUndo = ::handleBuildUndo,
                onRedo = ::handleBuildRedo,
                undoTestTag = "build_studio_undo_button",
                redoTestTag = "build_studio_redo_button",
                undoContentDescription = undoRedoUi.undoContentDesc,
                redoContentDescription = undoRedoUi.redoContentDesc,
            )
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "build_studio_collapse_toggle",
            )
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("build_studio_sheet"),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "build_reconnecting_banner")
        }

        // Adaptive multi-select / Link & Delink action bar
        if (selectedObject != null || multiSelectEnabled || effectiveSelectedIds.isNotEmpty()) {
            val densityTokens = LocalLinkpointLook.current.densityTokens
            val summaryText =
                if (rootLocalId != null) {
                    val count = effectiveSelectedIds.size.coerceAtLeast(1)
                    pluralStringResource(
                        R.plurals.world_build_studio_selection_summary,
                        count,
                        count,
                        rootLocalId,
                    )
                } else {
                    stringResource(R.string.world_build_studio_multi_select)
                }
            val loadedCost =
                (objectCostController.state as? ResourceLoadState.Loaded)?.data
                    ?: liveSelectedObject?.costData
            val landImpactLabel = stringResource(
                R.string.world_object_weights_land_impact_short,
                loadedCost?.landImpact?.toString() ?: "—",
            )
            ThemedSelectionActionBar(
                role = ThemedSurfaceRole.TILE,
                containerColor = cs.surfaceContainerLow,
                modifier = Modifier.testTag("build_multiselect_bar"),
                summary = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selectedObject != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = landImpactLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("build_selection_land_impact"),
                                )
                                ThemedButton(
                                    onClick = objectCostController::toggleDetails,
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("build_weights_more_info"),
                                ) {
                                    Text(
                                        stringResource(
                                            if (objectCostController.showDetails) {
                                                R.string.world_object_weights_less_info
                                            } else {
                                                R.string.world_object_weights_more_info
                                            },
                                        ),
                                    )
                                }
                            }
                        }
                    }
                },
                actions = {
                    if (canLink) {
                        ThemedButton(
                            onClick = {
                                host.subViews.select(
                                    app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD,
                                    BuildStudioTab.ALIGN.name.lowercase(),
                                )
                                onSelectTab(BuildStudioTab.ALIGN)
                            },
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_bar_align"),
                        ) {
                            Text(stringResource(R.string.world_build_studio_tab_align))
                        }
                    }
                    ThemedButton(
                        enabled = isConnected && canLink,
                        onClick = {
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    onLinkSelected()
                                }
                            ) {
                                setStatus(
                                    resources.getQuantityString(
                                        R.plurals.world_build_studio_linked_prims,
                                        effectiveSelectedIds.size,
                                        effectiveSelectedIds.size,
                                        rootLocalId ?: 0L,
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_bar_link"),
                    ) {
                        Text(stringResource(R.string.world_build_studio_link))
                    }
                    ThemedButton(
                        enabled = isConnected && selectedObject != null,
                        onClick = {
                            val ids =
                                if (effectiveSelectedIds.isNotEmpty()) {
                                    effectiveSelectedIds
                                } else {
                                    listOfNotNull(
                                        selectedObject?.localId,
                                    )
                                }
                            if (ids.isNotEmpty()) {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.delinkObjects(ids)
                                    }
                                ) {
                                    setStatus(resources.getString(R.string.world_build_studio_status_delink_requested))
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_bar_delink"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.world_build_studio_delink))
                    }
                },
            )
            if (selectedObject != null && objectCostController.showDetails) {
                ObjectWeightsBreakdownCard(
                    state = objectCostController.state,
                    onRefresh = objectCostController.refresh,
                    cardTestTag = "build_weights_breakdown_card",
                    refreshTestTag = "build_weights_refresh",
                )
            }
        }

        // Compact Edit linked toggle and Previous/Next part stepper for multi-prim linksets
        if (liveSelectedObject != null && linksetMembers.size >= 2) {
            BuildStudioEditLinkedBar(
                liveSelectedObject = liveSelectedObject,
                linksetMembers = linksetMembers,
                editLinkedEnabled = editLinkedEnabled,
                onToggleEditLinked = onToggleEditLinked,
                onSelectObject = onSelectObject,
            )
        }

        if (availableTabs.size > 1) {
            val entries =
                availableTabs.mapIndexed { idx, tab ->
                    val tabLabel =
                        when (tab) {
                            BuildStudioTab.CREATE -> stringResource(R.string.world_build_studio_tab_create)
                            BuildStudioTab.OBJECT -> stringResource(R.string.world_build_studio_tab_object)
                            BuildStudioTab.PERMISSIONS -> stringResource(R.string.world_build_studio_tab_perms)
                            BuildStudioTab.SHAPE -> stringResource(R.string.world_build_studio_tab_shape)
                            BuildStudioTab.TEXTURE -> stringResource(R.string.world_build_studio_tab_texture)
                            BuildStudioTab.CONTENTS -> stringResource(R.string.world_build_studio_tab_contents)
                            BuildStudioTab.FEATURES -> stringResource(R.string.world_build_studio_tab_features)
                            BuildStudioTab.ALIGN -> stringResource(R.string.world_build_studio_tab_align)
                        }
                    app.linkpoint.viewer.SubViewEntry(
                        id = tab.name.lowercase(),
                        label = tabLabel,
                        shortLabel = tabLabel.take(3).uppercase(),
                        code = "0${idx + 1}",
                    )
                }
            app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar(
                entries = entries,
                selectedId = activeTab.name.lowercase(),
                onSelect = { id ->
                    host.subViews.select(app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD, id)
                    availableTabs.firstOrNull { it.name.equals(id, ignoreCase = true) }?.let(onSelectTab)
                },
                scrollable = true,
                testTagProvider = { entry -> "build_tab_${entry.id}" },
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            when (activeTab) {
                BuildStudioTab.CREATE -> {
                    BuildStudioCreateTab(
                        session = session,
                        selectedObject = selectedObject,
                        isConnected = isConnected,
                        disconnectedMsg = disconnectedMsg,
                        multiSelectEnabled = multiSelectEnabled,
                        canLink = canLink,
                        effectiveSelectedIds = effectiveSelectedIds,
                        rootLocalId = rootLocalId,
                        onToggleMultiSelect = onToggleMultiSelect,
                        onClearMultiSelect = onClearMultiSelect,
                        onLinkSelected = onLinkSelected,
                        onRequestDelete = { showDeleteConfirm = true },
                        onStatus = ::setStatus,
                    )
                }

                BuildStudioTab.OBJECT -> {
                    if (selectedObject != null) {
                        BuildStudioObjectTab(
                            host = host,
                            session = session,
                            selectedObject = selectedObject,
                            liveSelectedObject = liveSelectedObject,
                            effectiveSelectedIds = effectiveSelectedIds,
                            propsMap = propsMap,
                            inspectInfo = inspectInfo,
                            gridSettings = gridSettings,
                            posSizeDecimals = posSizeDecimals,
                            rotDecimals = rotDecimals,
                            isConnected = isConnected,
                            isChildPrim = isChildPrim,
                            isObjectLocked = isObjectLocked,
                            disconnectedMsg = disconnectedMsg,
                            transformFields = transformFields,
                            extendedFields = extendedFields,
                            onSelectTab = onSelectTab,
                            onRecordEditTransition = ::recordEditTransition,
                            onStatus = ::setStatus,
                        )
                    }
                }

                BuildStudioTab.PERMISSIONS -> {
                    if (selectedObject != null) {
                        BuildStudioPermissionsTab(
                            session = session,
                            selectedObject = selectedObject,
                            inspectInfo = inspectInfo,
                            groups = groups,
                            knownNames = knownNames,
                            isConnected = isConnected,
                            disconnectedMsg = disconnectedMsg,
                            onOpenGroupPicker = { showGroupPickerState.value = true },
                            onOpenDeedConfirm = { showDeedConfirmState.value = true },
                            onStatus = ::setStatus,
                        )
                    }
                }

                BuildStudioTab.SHAPE -> {
                    if (selectedObject != null) {
                        ThemedSectionTitle(stringResource(R.string.world_build_section_prim_type_preset))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            for (preset in PrimPreset.entries) {
                                ThemedChip(
                                    selected =
                                    shapeParams.pathCurve == preset.pathCurve &&
                                        (shapeParams.profileCurve and 0x0F) == preset.profileCurve,
                                    enabled = isConnected,
                                    onClick = {
                                        val nextParams =
                                            shapeParams.copy(
                                                pathCurve = preset.pathCurve,
                                                profileCurve = preset.profileCurve,
                                                pathScaleX = (200 - preset.pathScaleX) * 0.01f,
                                                pathScaleY = (200 - preset.pathScaleY) * 0.01f,
                                            )
                                        if (runConnectedSessionAction(
                                                session = session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { setStatus(it, isError = true) },
                                            ) {
                                                session.updateObjectShape(selectedObject.localId, nextParams)
                                            }
                                        ) {
                                            recordEditTransition(BuildEditKind.SHAPE) { base ->
                                                base.copy(params = nextParams)
                                            }
                                            shapeParams = nextParams
                                            setStatus(resources.getString(R.string.world_build_studio_status_changed_shape, preset.label))
                                        }
                                    },
                                    label = { Text(stringResource(preset.labelRes())) },
                                )
                            }
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_hollow), shapeParams.profileHollow, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(profileHollow = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_path_cut_begin), shapeParams.pathBegin, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(pathBegin = minOf(it, shapeParams.pathEnd - 0.02f))
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_path_cut_end), shapeParams.pathEnd, 0.05f..1f, defaultValue = 1f, host = host) {
                            shapeParams = shapeParams.copy(pathEnd = maxOf(it, shapeParams.pathBegin + 0.02f))
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_profile_cut_begin), shapeParams.profileBegin, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(profileBegin = minOf(it, shapeParams.profileEnd - 0.02f))
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_profile_cut_end), shapeParams.profileEnd, 0.05f..1f, defaultValue = 1f, host = host) {
                            shapeParams = shapeParams.copy(profileEnd = maxOf(it, shapeParams.profileBegin + 0.02f))
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_twist), shapeParams.twist, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(twist = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_twist_begin), shapeParams.twistBegin, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(twistBegin = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_taper_x), shapeParams.taperX, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(taperX = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_taper_y), shapeParams.taperY, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(taperY = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_top_shear_x), shapeParams.shearX, -0.5f..0.5f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(shearX = it)
                        }
                        ShapeSlider(stringResource(R.string.world_build_studio_top_shear_y), shapeParams.shearY, -0.5f..0.5f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(shearY = it)
                        }
                        ThemedButton(
                            enabled = isConnected,
                            onClick = {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectShape(selectedObject.localId, shapeParams)
                                    }
                                ) {
                                    recordEditTransition(BuildEditKind.SHAPE) { base ->
                                        base.copy(params = shapeParams)
                                    }
                                    setStatus(resources.getString(R.string.world_build_studio_status_sent_shape_update))
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_apply_shape"),
                        ) { Text(stringResource(R.string.world_build_studio_apply_shape_parameters)) }
                    }
                }

                BuildStudioTab.TEXTURE -> if (selectedObject != null) {
                    BuildStudioTextureTab(
                        host = host,
                        selectedObject = selectedObject,
                        effectiveSelectedIds = effectiveSelectedIds,
                        isTextureTabActive = activeTab == BuildStudioTab.TEXTURE,
                        initialFaceIndex = initialFaceIndex,
                        extendedFields = extendedFields,
                        historyRevision = historyRevision,
                        copiedFace = copiedFace,
                        onCopiedFaceChange = { copiedFace = it },
                        capabilities = capabilities,
                        assetDisplayNames = assetDisplayNames,
                        isConnected = isConnected,
                        canModifyObject = canModifyObject,
                        disconnectedMsg = disconnectedMsg,
                        readOnlyMsg = readOnlyObjectMsg,
                        onOpenAssetPicker = { assetType, title, onPicked ->
                            activeAssetPicker = AssetPickerRequest(assetType, title, onPicked)
                        },
                        onRecordTextureEdit = { prevTex, nextTex ->
                            recordEditTransition(
                                kind = BuildEditKind.TEXTURE,
                                beforeTransform = { it.copy(texture = prevTex) },
                                afterTransform = { it.copy(texture = nextTex) },
                            )
                        },
                        onStatus = { msg, isError -> setStatus(msg, isError) },
                        onClose = onClose,
                    )
                }

                BuildStudioTab.FEATURES -> {
                    if (selectedObject != null) {
                        val baseObj = liveSelectedObject ?: selectedObject
                        val currentFeatures = extendedFields.featuresSnapshot
                        val effectiveFeaturesObject = remember(baseObj, currentFeatures) {
                            baseObj.copy(
                                light = currentFeatures.light,
                                lightImage = currentFeatures.lightImage,
                                hasFlexible = currentFeatures.flexible != null,
                                flexible = currentFeatures.flexible,
                                physicsData = currentFeatures.physicsData,
                            )
                        }
                        BuildStudioFeaturesTab(
                            host = host,
                            selectedObject = effectiveFeaturesObject,
                            inspectInfo = inspectInfo,
                            assetDisplayNames = assetDisplayNames,
                            capabilities = capabilities,
                            isConnected = isConnected,
                            disconnectedMsg = disconnectedMsg,
                            onOpenAssetPicker = { assetType, title, onPicked ->
                                activeAssetPicker = AssetPickerRequest(assetType, title, onPicked)
                            },
                            onStatus = { msg, isError -> setStatus(msg, isError) },
                            onRecordFeatureEdit = { beforeFeatures, afterFeatures ->
                                extendedFields.featuresSnapshot = afterFeatures
                                recordEditTransition(
                                    kind = BuildEditKind.FEATURES,
                                    beforeTransform = { it.copy(features = beforeFeatures) },
                                    afterTransform = { it.copy(features = afterFeatures) },
                                )
                            },
                        )
                    }
                }

                BuildStudioTab.CONTENTS -> {
                    if (selectedObject != null) {
                        BuildStudioContentsTab(
                            host = host,
                            selectedObject = selectedObject,
                            inspectInfo = inspectInfo,
                            items = objId?.let { taskInventories[it] },
                            loadState = objId?.let { taskInventoryStates[it] },
                            scriptStatusMap = scriptStatusMap,
                            isConnected = isConnected,
                            disconnectedMsg = disconnectedMsg,
                            copyingContents = copyingContents,
                            copyWearFeedback = copyWearFeedback,
                            onClearCopyWearError = { localCopyWearError = null },
                            onCopyWearError = { localCopyWearError = it },
                            onShowAddItemDialog = { showAddItemDialog = true },
                            onEditScript = { editingScript = it },
                            onViewNotecard = { readingNotecard = it },
                            onRequestDeleteItem = { pendingDeleteItem = it },
                            onStatus = { msg, isError -> setStatus(msg, isError) },
                        )
                    }
                }

                BuildStudioTab.ALIGN -> {
                    BuildStudioAlignTab(
                        promotedRoots = promotedAlignRoots,
                        anchorRootId = alignAnchorRootId,
                        isConnected = isConnected,
                        onExecuteAlign = { mode, axis, edge, anchorToRoot ->
                            executeBuildStudioAlign(
                                session = session,
                                resources = resources,
                                effectiveSelectedIds = effectiveSelectedIds,
                                propsMap = propsMap,
                                activeGroupId = activeGroupId,
                                mode = mode,
                                axis = axis,
                                edge = edge,
                                anchorToRoot = anchorToRoot,
                                disconnectedMsg = disconnectedMsg,
                                batchPositionHistory = batchPositionHistory,
                                onReject = { performHaptic(HapticEffect.REJECT) },
                                onStatus = { msg, isError -> setStatus(msg, isError = isError) },
                                onBatchApplied = { afterMap ->
                                    batchHistoryRevision += 1
                                    lastEditWasBatch = true
                                    syncPositionFieldsIfSelected(afterMap)
                                },
                            )
                        },
                    )
                }
            }
        }

        status?.let { currentStatus ->
            BuildStudioStatusBanner(status = currentStatus)
        }
    }

    if (showDeleteConfirm && selectedObject != null) {
        val objectLabel = inspectInfo?.name?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.world_object_fallback_name, selectedObject.localId)
        ConfirmDestructiveDialog(
            title = stringResource(
                if (isObjectLocked) {
                    R.string.world_confirm_delete_locked_object_title
                } else {
                    R.string.world_confirm_delete_object_title
                },
            ),
            message = stringResource(
                if (isObjectLocked) {
                    R.string.world_confirm_delete_locked_object_message
                } else {
                    R.string.world_confirm_delete_object_message
                },
                objectLabel,
            ),
            confirmLabel = stringResource(R.string.world_confirm_delete_action),
            onConfirm = {
                showDeleteConfirm = false
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { setStatus(it, isError = true) },
                    ) {
                        session.deleteObject(selectedObject.localId)
                    }
                ) {
                    onClose()
                }
            },
            onDismiss = { showDeleteConfirm = false },
            confirmTestTag = "build_delete_confirm",
        )
    }

    BuildStudioGroupDeedDialogs(
        session = session,
        selectedObject = selectedObject,
        inspectInfo = inspectInfo,
        groups = groups,
        knownNames = knownNames,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        showGroupPickerState = showGroupPickerState,
        showDeedConfirmState = showDeedConfirmState,
        onStatus = ::setStatus,
    )

    val pickerReq = activeAssetPicker
    if (pickerReq != null) {
        InventoryAssetPickerSheet(
            host = host,
            assetType = pickerReq.assetType,
            title = pickerReq.title,
            onSelect = pickerReq.onPicked,
            onDismiss = { activeAssetPicker = null },
        )
    }

    val deleteTarget = pendingDeleteItem
    if (deleteTarget != null && selectedObject != null && objId != null) {
        ThemedDialog(
            title = stringResource(R.string.world_build_studio_remove_from_object_title),
            onDismissRequest = { pendingDeleteItem = null },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingDeleteItem = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_build_studio_close))
                }
            },
            confirmButton = {
                ThemedButton(
                    enabled = canMutateContents,
                    onClick = {
                        if (!canModifyObject) {
                            setStatus(readOnlyObjectMsg, isError = true)
                        } else {
                            try {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.removeTaskInventoryItem(selectedObject.localId, objId, deleteTarget.itemId)
                                    }
                                ) {
                                    setStatus(resources.getString(R.string.world_build_studio_status_removed_item, deleteTarget.name))
                                }
                            } catch (e: IllegalArgumentException) {
                                setStatus(e.message ?: readOnlyObjectMsg, isError = true)
                            }
                        }
                        pendingDeleteItem = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_delete_confirm"),
                ) {
                    Text(stringResource(R.string.shell_more_remove))
                }
            },
        ) {
            Text(stringResource(R.string.world_build_studio_remove_from_object_body, deleteTarget.name))
        }
    }

    val openScript = editingScript
    if (openScript != null && objId != null) {
        LslScriptEditorDialog(
            host = host,
            objectId = objId,
            scriptItem = openScript,
            canModify = ObjectPermissionsLogic.canModifyTaskItem(
                inspectInfo = inspectInfo,
                item = openScript,
                agentId = session.selfId,
                activeGroupId = activeGroupId,
            ),
            canControlScript = ObjectPermissionsLogic.canControlTaskScripts(
                inspectInfo = inspectInfo,
                agentId = session.selfId,
                activeGroupId = activeGroupId,
            ),
            onDismiss = { editingScript = null },
        )
    }

    val openNotecard = readingNotecard
    if (openNotecard != null && objId != null) {
        NotecardReaderBottomSheet(
            notecardKey = Triple(objId, openNotecard.itemId, notecardReloadNonce),
            title = openNotecard.name,
            loading = notecardLoading,
            error = notecardError,
            body = notecardBody,
            embeddedItems = notecardEmbeddedItems,
            canEdit = false,
            onDismiss = { readingNotecard = null },
            onRetryLoad = { notecardReloadNonce++ },
            onEdit = {},
            onTeleportSlurl = { dest ->
                readingNotecard = null
                host.pendingTeleportPrompt.value = dest
            },
            onCopyItem = { embeddedItem ->
                val _ = session.copyInventoryFromNotecardAsync(
                    notecardItemId = openNotecard.itemId,
                    embeddedItem = embeddedItem,
                    objectId = objId,
                )
            },
        )
    }

    if (showAddItemDialog && selectedObject != null) {
        BuildStudioAddItemDialog(
            host = host,
            session = session,
            selectedObject = selectedObject,
            inventoryState = inventoryState,
            isCrawling = crawlProgress.isCrawling,
            canMutateContents = canMutateContents,
            canModifyObject = canModifyObject,
            readOnlyObjectMsg = readOnlyObjectMsg,
            disconnectedMsg = disconnectedMsg,
            onDismiss = { showAddItemDialog = false },
            onRequestNoCopyMove = { invItem ->
                pendingNoCopyAddItem = invItem
                showAddItemDialog = false
            },
            onStatus = ::setStatus,
        )
    }

    val noCopyTarget = pendingNoCopyAddItem
    if (noCopyTarget != null && selectedObject != null) {
        ThemedDialog(
            title = stringResource(R.string.world_build_studio_move_no_copy_title),
            onDismissRequest = { pendingNoCopyAddItem = null },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingNoCopyAddItem = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_build_studio_close))
                }
            },
            confirmButton = {
                ThemedButton(
                    enabled = canMutateContents,
                    onClick = {
                        if (!canModifyObject) {
                            setStatus(readOnlyObjectMsg, isError = true)
                        } else {
                            try {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.copyInventoryToTask(selectedObject.localId, noCopyTarget)
                                    }
                                ) {
                                    setStatus(resources.getString(R.string.world_build_studio_status_moved_item, noCopyTarget.name))
                                }
                            } catch (e: IllegalArgumentException) {
                                setStatus(e.message ?: readOnlyObjectMsg, isError = true)
                            }
                        }
                        pendingNoCopyAddItem = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_move_no_copy_confirm"),
                ) {
                    Text(stringResource(R.string.world_build_studio_move_no_copy_confirm))
                }
            },
        ) {
            Text(stringResource(R.string.world_build_studio_move_no_copy_body, noCopyTarget.name))
        }
    }
}

private data class BuildStudioEditKindLabels(
    val labels: Map<BuildEditKind, String>,
    val undoApplied: Map<BuildEditKind, String>,
    val redoApplied: Map<BuildEditKind, String>,
)

@Composable
private fun buildStudioEditKindLabels(): BuildStudioEditKindLabels {
    val labels = mapOf(
        BuildEditKind.TRANSFORM to stringResource(R.string.world_build_edit_kind_transform),
        BuildEditKind.SHAPE to stringResource(R.string.world_build_edit_kind_shape),
        BuildEditKind.TEXTURE to stringResource(R.string.world_build_edit_kind_texture),
        BuildEditKind.FEATURES to stringResource(R.string.world_build_edit_kind_features),
        BuildEditKind.OBJECT_FLAGS to stringResource(R.string.world_build_edit_kind_object_flags),
        BuildEditKind.OBJECT_SALE to stringResource(R.string.world_build_edit_kind_object_sale),
    )
    return BuildStudioEditKindLabels(
        labels = labels,
        undoApplied = labels.mapValues { (_, label) ->
            stringResource(R.string.world_build_undo_kind_applied, label)
        },
        redoApplied = labels.mapValues { (_, label) ->
            stringResource(R.string.world_build_redo_kind_applied, label)
        },
    )
}

private class BuildStudioTransformFields(
    initialPosition: Vec3,
    initialScale: Vec3,
    initialRotation: Vec3,
    posSizeDecimals: Int = BuildGridSettings.DEFAULT_DECIMAL_PRECISION,
    rotDecimals: Int = 1,
) {
    var px by mutableStateOf(LocaleFormatters.formatDecimal(initialPosition.x, decimals = posSizeDecimals))
    var py by mutableStateOf(LocaleFormatters.formatDecimal(initialPosition.y, decimals = posSizeDecimals))
    var pz by mutableStateOf(LocaleFormatters.formatDecimal(initialPosition.z, decimals = posSizeDecimals))
    var sx by mutableStateOf(LocaleFormatters.formatDecimal(initialScale.x, decimals = posSizeDecimals))
    var sy by mutableStateOf(LocaleFormatters.formatDecimal(initialScale.y, decimals = posSizeDecimals))
    var sz by mutableStateOf(LocaleFormatters.formatDecimal(initialScale.z, decimals = posSizeDecimals))
    var rx by mutableStateOf(LocaleFormatters.formatDecimal(initialRotation.x, decimals = rotDecimals))
    var ry by mutableStateOf(LocaleFormatters.formatDecimal(initialRotation.y, decimals = rotDecimals))
    var rz by mutableStateOf(LocaleFormatters.formatDecimal(initialRotation.z, decimals = rotDecimals))
    var lockSizeAspectRatio by mutableStateOf(false)
    var scaleRatioAnchor by mutableStateOf(sanitizeScaleAnchor(initialScale))
    var errors by mutableStateOf(BuildTransformErrors())

    fun reanchorScaleRatio(anchor: Vec3) {
        scaleRatioAnchor = sanitizeScaleAnchor(anchor)
    }

    fun reformatDecimals(posSizeDecimals: Int, rotDecimals: Int) {
        LocaleFormatters.parseDecimalFloat(px)?.let { px = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(py)?.let { py = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(pz)?.let { pz = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(sx)?.let { sx = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(sy)?.let { sy = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(sz)?.let { sz = LocaleFormatters.formatDecimal(it, decimals = posSizeDecimals) }
        LocaleFormatters.parseDecimalFloat(rx)?.let { rx = LocaleFormatters.formatDecimal(it, decimals = rotDecimals) }
        LocaleFormatters.parseDecimalFloat(ry)?.let { ry = LocaleFormatters.formatDecimal(it, decimals = rotDecimals) }
        LocaleFormatters.parseDecimalFloat(rz)?.let { rz = LocaleFormatters.formatDecimal(it, decimals = rotDecimals) }
    }

    fun applySnapshot(
        snapshot: BuildObjectSnapshot,
        posSizeDecimals: Int = BuildGridSettings.DEFAULT_DECIMAL_PRECISION,
        rotDecimals: Int = 1,
    ) {
        px = LocaleFormatters.formatDecimal(snapshot.position.x, decimals = posSizeDecimals)
        py = LocaleFormatters.formatDecimal(snapshot.position.y, decimals = posSizeDecimals)
        pz = LocaleFormatters.formatDecimal(snapshot.position.z, decimals = posSizeDecimals)
        sx = LocaleFormatters.formatDecimal(snapshot.scale.x, decimals = posSizeDecimals)
        sy = LocaleFormatters.formatDecimal(snapshot.scale.y, decimals = posSizeDecimals)
        sz = LocaleFormatters.formatDecimal(snapshot.scale.z, decimals = posSizeDecimals)
        reanchorScaleRatio(snapshot.scale)
        rx = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.x, decimals = rotDecimals)
        ry = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.y, decimals = rotDecimals)
        rz = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.z, decimals = rotDecimals)
        errors = BuildTransformErrors()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioCreateTab(
    session: ViewerSession,
    selectedObject: SimObject?,
    isConnected: Boolean,
    disconnectedMsg: String,
    multiSelectEnabled: Boolean,
    canLink: Boolean,
    effectiveSelectedIds: List<Long>,
    rootLocalId: Long?,
    onToggleMultiSelect: (Boolean) -> Unit,
    onClearMultiSelect: () -> Unit,
    onLinkSelected: () -> Unit,
    onRequestDelete: () -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    ThemedSectionTitle(stringResource(R.string.world_build_section_rez_prim))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        for (preset in PrimPreset.entries) {
            val presetLabel = stringResource(preset.labelRes())
            ThemedHudChip(
                label = presetLabel,
                icon = Icons.Filled.AddBox,
                enabled = isConnected,
                onClick = {
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { onStatus(it, true) },
                        ) {
                            session.rezPrim(preset)
                        }
                    ) {
                        onStatus(resources.getString(R.string.world_build_studio_status_rezzed_preset, presetLabel), false)
                    }
                },
                modifier =
                Modifier
                    .defaultMinSize(
                        minHeight = 48.dp,
                    ).testTag("build_rez_${preset.name.lowercase()}"),
            )
        }
    }
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    ThemedSectionTitle(stringResource(R.string.world_build_section_multiselect_linking))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedHudChip(
            label = stringResource(R.string.world_build_studio_multi_select),
            icon = Icons.Filled.SelectAll,
            checked = multiSelectEnabled,
            onClick = {
                val next = !multiSelectEnabled
                onToggleMultiSelect(next)
                onStatus(
                    if (next) {
                        "Multi-select on: tap prims in viewport (last tapped is root)"
                    } else {
                        "Multi-select off"
                    },
                    false,
                )
            },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_multi_select_toggle"),
        )
        if (canLink) {
            ThemedHudChip(
                label = stringResource(R.string.world_build_studio_link),
                icon = Icons.Filled.Link,
                active = true,
                enabled = isConnected,
                onClick = {
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { onStatus(it, true) },
                        ) {
                            onLinkSelected()
                        }
                    ) {
                        onStatus(
                            resources.getQuantityString(
                                R.plurals.world_build_studio_linked_prims,
                                effectiveSelectedIds.size,
                                effectiveSelectedIds.size,
                                rootLocalId ?: 0L,
                            ),
                            false,
                        )
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_link"),
            )
        }
        if (effectiveSelectedIds.size > 1) {
            ThemedHudChip(
                label = stringResource(R.string.world_build_studio_clear_selection),
                icon = Icons.Filled.Refresh,
                onClick = {
                    onClearMultiSelect()
                    onStatus(resources.getString(R.string.world_build_studio_status_cleared_multi_select), false)
                },
                modifier =
                Modifier
                    .defaultMinSize(
                        minHeight = 48.dp,
                    ).testTag("build_clear_multiselect"),
            )
        }
    }
    if (selectedObject != null) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        ThemedSectionTitle(stringResource(R.string.world_build_section_selected_actions))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.automation_duplicate_button),
                icon = Icons.Filled.ContentCopy,
                enabled = isConnected,
                onClick = {
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { onStatus(it, true) },
                        ) {
                            session.duplicateObject(selectedObject.localId)
                        }
                    ) {
                        onStatus(resources.getString(R.string.world_build_studio_status_duplicated_object), false)
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_duplicate"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_build_studio_delink),
                icon = Icons.Filled.LinkOff,
                enabled = isConnected,
                onClick = {
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { onStatus(it, true) },
                        ) {
                            session.delinkObjects(listOf(selectedObject.localId))
                        }
                    ) {
                        onStatus(resources.getString(R.string.world_build_studio_status_delink_requested), false)
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_delink"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_places_action_delete),
                icon = Icons.Filled.Delete,
                accent = cs.error,
                enabled = isConnected,
                onClick = onRequestDelete,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_delete"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioObjectTab(
    host: ViewerHost,
    session: ViewerSession,
    selectedObject: SimObject,
    liveSelectedObject: SimObject?,
    effectiveSelectedIds: List<Long>,
    propsMap: Map<UUID, ObjectInspectInfo>,
    inspectInfo: ObjectInspectInfo?,
    gridSettings: BuildGridSettings,
    posSizeDecimals: Int,
    rotDecimals: Int,
    isConnected: Boolean,
    isChildPrim: Boolean,
    isObjectLocked: Boolean,
    disconnectedMsg: String,
    transformFields: BuildStudioTransformFields,
    extendedFields: BuildStudioExtendedFields,
    onSelectTab: (BuildStudioTab) -> Unit,
    onRecordEditTransition: (
        BuildEditKind,
        (BuildObjectSnapshot) -> BuildObjectSnapshot,
        (BuildObjectSnapshot) -> BuildObjectSnapshot,
    ) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    val inspectName = inspectInfo?.name
    val inspectDescription = inspectInfo?.description
    val defaultObjectName = stringResource(R.string.world_object_fallback_name, selectedObject.localId)
    var name by remember(selectedObject.localId, inspectName, defaultObjectName) {
        mutableStateOf(inspectName ?: defaultObjectName)
    }
    var desc by remember(selectedObject.localId, inspectDescription) {
        mutableStateOf(inspectDescription.orEmpty())
    }
    val invalidNumberMsg = stringResource(R.string.world_build_studio_invalid_number_error)
    val fixInvalidNumbersStatus = stringResource(R.string.world_build_studio_fix_invalid_numbers_status)
    val gridOptionsSavedStatus = stringResource(R.string.world_build_studio_grid_options_saved_status)
    var chosenReferenceLocalId by remember(effectiveSelectedIds) {
        mutableStateOf(effectiveSelectedIds.lastOrNull())
    }
    val resolvedReferenceLocalId = chosenReferenceLocalId?.takeIf { it in effectiveSelectedIds }
        ?: effectiveSelectedIds.lastOrNull()
    val referenceObject = remember(resolvedReferenceLocalId) {
        resolvedReferenceLocalId?.let { session.scene.get(it) }
    }
    BuildStudioGridFrameSection(
        host = host,
        session = session,
        gridSettings = gridSettings,
        effectiveSelectedIds = effectiveSelectedIds,
        propsMap = propsMap,
        selectedReferenceLocalId = resolvedReferenceLocalId,
        enabled = !isObjectLocked,
        gridOptionsSavedStatus = gridOptionsSavedStatus,
        onSelectReferenceLocalId = { chosenReferenceLocalId = it },
        onStatus = onStatus,
    )

    BuildStudioObjectNameDescSection(
        host = host,
        session = session,
        selectedObject = selectedObject,
        name = name,
        desc = desc,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        onNameChange = { name = it },
        onDescChange = { desc = it },
        onStatus = onStatus,
    )

    val transformClipboard by host.buildTransformClipboard.collectAsState()
    val copiedPosStatus = stringResource(R.string.world_build_studio_position_copied)
    val pastedPosStatus = stringResource(R.string.world_build_studio_position_pasted)
    val copiedSizeStatus = stringResource(R.string.world_build_studio_size_copied)
    val pastedSizeStatus = stringResource(R.string.world_build_studio_size_pasted)
    val sizeRatioLockedStatus = stringResource(R.string.world_build_studio_size_ratio_locked_status)
    val sizeRatioUnlockedStatus = stringResource(R.string.world_build_studio_size_ratio_unlocked_status)
    val copiedRotStatus = stringResource(R.string.world_build_studio_rotation_copied)
    val pastedRotStatus = stringResource(R.string.world_build_studio_rotation_pasted)
    val lockedNoticeMsg = stringResource(R.string.world_build_studio_locked_notice)
    val lockedStatusMsg = stringResource(R.string.world_build_studio_locked_status)
    val unlockedStatusMsg = stringResource(R.string.world_build_studio_unlocked_status)

    if (isObjectLocked) {
        Text(
            text = lockedNoticeMsg,
            style = MaterialTheme.typography.bodySmall,
            color = cs.error,
            modifier = Modifier.testTag("build_locked_notice"),
        )
    }

    val positionSectionTitle = when (gridSettings.frame) {
        BuildCoordinateFrame.WORLD -> stringResource(
            if (isChildPrim) {
                R.string.world_build_studio_local_offset_section
            } else {
                R.string.world_build_studio_region_pos_section
            },
        )

        BuildCoordinateFrame.LOCAL -> stringResource(R.string.world_build_studio_position_local_section)

        BuildCoordinateFrame.REFERENCE -> stringResource(R.string.world_build_studio_position_reference_section)
    }
    val snapLinearStepOption = if (gridSettings.snapEnabled) {
        val stepVal = gridSettings.effectiveLinearStepMeters
        AxisStepOption(
            step = stepVal,
            label = "${LocaleFormatters.formatTrimmedDecimal(stepVal.toDouble(), maxDecimals = 3)}m",
        )
    } else {
        null
    }
    val snapRotStepOption = if (gridSettings.snapEnabled) {
        val stepVal = gridSettings.rotationStepDegrees
        AxisStepOption(
            step = stepVal,
            label = "${LocaleFormatters.formatTrimmedDecimal(stepVal.toDouble(), maxDecimals = 2)}°",
        )
    } else {
        null
    }
    TransformSectionHeader(
        title = positionSectionTitle,
        copyContentDescription = stringResource(R.string.world_build_studio_copy_position_cd),
        pasteContentDescription = stringResource(R.string.world_build_studio_paste_position_cd),
        pasteEnabled = !isObjectLocked && transformClipboard.position != null,
        copyTag = "build_copy_pos",
        pasteTag = "build_paste_pos",
        onCopy = {
            val parsedPx = LocaleFormatters.parseDecimalFloat(transformFields.px)
            val parsedPy = LocaleFormatters.parseDecimalFloat(transformFields.py)
            val parsedPz = LocaleFormatters.parseDecimalFloat(transformFields.pz)
            transformFields.errors = transformFields.errors.copy(
                px = if (parsedPx == null) invalidNumberMsg else null,
                py = if (parsedPy == null) invalidNumberMsg else null,
                pz = if (parsedPz == null) invalidNumberMsg else null,
            )
            if (parsedPx == null || parsedPy == null || parsedPz == null) {
                onStatus(fixInvalidNumbersStatus, true)
            } else {
                host.buildTransformClipboard.value =
                    host.buildTransformClipboard.value.copy(
                        position = Vec3(parsedPx, parsedPy, parsedPz),
                    )
                onStatus(copiedPosStatus, false)
            }
        },
        onPaste = {
            val copied = transformClipboard.position ?: return@TransformSectionHeader
            transformFields.px = LocaleFormatters.formatDecimal(copied.x, decimals = posSizeDecimals)
            transformFields.py = LocaleFormatters.formatDecimal(copied.y, decimals = posSizeDecimals)
            transformFields.pz = LocaleFormatters.formatDecimal(copied.z, decimals = posSizeDecimals)
            transformFields.errors = transformFields.errors.copy(px = null, py = null, pz = null)
            onStatus(pastedPosStatus, false)
        },
    )
    ResponsiveAxisTripleRow(
        firstValue = transformFields.px,
        onFirstChange = {
            transformFields.px = it
            if (transformFields.errors.px != null) transformFields.errors = transformFields.errors.copy(px = null)
        },
        firstLabel = "X",
        secondValue = transformFields.py,
        onSecondChange = {
            transformFields.py = it
            if (transformFields.errors.py != null) transformFields.errors = transformFields.errors.copy(py = null)
        },
        secondLabel = "Y",
        thirdValue = transformFields.pz,
        onThirdChange = {
            transformFields.pz = it
            if (transformFields.errors.pz != null) transformFields.errors = transformFields.errors.copy(pz = null)
        },
        thirdLabel = "Z",
        host = host,
        firstTag = "build_pos_x",
        secondTag = "build_pos_y",
        thirdTag = "build_pos_z",
        firstError = transformFields.errors.px,
        secondError = transformFields.errors.py,
        thirdError = transformFields.errors.pz,
        stepOptions = POSITION_SIZE_STEPS,
        overrideStepOption = snapLinearStepOption,
        decimals = posSizeDecimals,
        stepTagPrefix = "build_pos",
        enabled = !isObjectLocked,
        onCustomNudge = if (gridSettings.snapEnabled || gridSettings.frame != BuildCoordinateFrame.WORLD) {
            { axis, direction, step ->
                val curObj = liveSelectedObject ?: selectedObject
                val curPos = Vec3(
                    x = LocaleFormatters.parseDecimalFloat(transformFields.px) ?: curObj.position.x,
                    y = LocaleFormatters.parseDecimalFloat(transformFields.py) ?: curObj.position.y,
                    z = LocaleFormatters.parseDecimalFloat(transformFields.pz) ?: curObj.position.z,
                )
                val curRot = run {
                    val rx = LocaleFormatters.parseDecimalFloat(transformFields.rx)
                    val ry = LocaleFormatters.parseDecimalFloat(transformFields.ry)
                    val rz = LocaleFormatters.parseDecimalFloat(transformFields.rz)
                    if (rx != null && ry != null && rz != null) {
                        Quat.fromEulerDegrees(rx, ry, rz)
                    } else {
                        curObj.rotation
                    }
                }
                val refTransform = referenceObject?.let { session.scene.worldTransform(it) ?: (it.position to it.rotation) }
                val basis = BuildTransformGridSolver.resolveFrameBasis(
                    frame = gridSettings.frame,
                    objectPosition = curPos,
                    objectRotation = curRot,
                    referencePosition = refTransform?.first,
                    referenceRotation = refTransform?.second,
                )
                val nextPos = BuildTransformGridSolver.nudgePositionAlongFrameAxis(
                    worldPosition = curPos,
                    axis = axis,
                    direction = direction,
                    basis = basis,
                    stepMeters = step,
                    settings = gridSettings,
                )
                transformFields.px = LocaleFormatters.formatDecimal(nextPos.x, decimals = posSizeDecimals)
                transformFields.py = LocaleFormatters.formatDecimal(nextPos.y, decimals = posSizeDecimals)
                transformFields.pz = LocaleFormatters.formatDecimal(nextPos.z, decimals = posSizeDecimals)
                transformFields.errors = transformFields.errors.copy(px = null, py = null, pz = null)
            }
        } else {
            null
        },
    )
    BuildStudioSizeSection(
        host = host,
        transformFields = transformFields,
        gridSettings = gridSettings,
        decimals = posSizeDecimals,
        copiedSize = transformClipboard.size,
        isObjectLocked = isObjectLocked,
        invalidNumberMsg = invalidNumberMsg,
        fixInvalidNumbersStatus = fixInvalidNumbersStatus,
        copiedSizeStatus = copiedSizeStatus,
        pastedSizeStatus = pastedSizeStatus,
        sizeRatioLockedStatus = sizeRatioLockedStatus,
        sizeRatioUnlockedStatus = sizeRatioUnlockedStatus,
        onStatus = onStatus,
    )
    TransformSectionHeader(
        title = stringResource(R.string.world_build_studio_rotation_section),
        copyContentDescription = stringResource(R.string.world_build_studio_copy_rotation_cd),
        pasteContentDescription = stringResource(R.string.world_build_studio_paste_rotation_cd),
        pasteEnabled = !isObjectLocked && transformClipboard.rotationDegrees != null,
        copyTag = "build_copy_rot",
        pasteTag = "build_paste_rot",
        onCopy = {
            val parsedRx = LocaleFormatters.parseDecimalFloat(transformFields.rx)
            val parsedRy = LocaleFormatters.parseDecimalFloat(transformFields.ry)
            val parsedRz = LocaleFormatters.parseDecimalFloat(transformFields.rz)
            transformFields.errors = transformFields.errors.copy(
                rx = if (parsedRx == null) invalidNumberMsg else null,
                ry = if (parsedRy == null) invalidNumberMsg else null,
                rz = if (parsedRz == null) invalidNumberMsg else null,
            )
            if (parsedRx == null || parsedRy == null || parsedRz == null) {
                onStatus(fixInvalidNumbersStatus, true)
            } else {
                host.buildTransformClipboard.value =
                    host.buildTransformClipboard.value.copy(
                        rotationDegrees = Vec3(parsedRx, parsedRy, parsedRz),
                    )
                onStatus(copiedRotStatus, false)
            }
        },
        onPaste = {
            val copied = transformClipboard.rotationDegrees ?: return@TransformSectionHeader
            transformFields.rx = LocaleFormatters.formatDecimal(copied.x, decimals = rotDecimals)
            transformFields.ry = LocaleFormatters.formatDecimal(copied.y, decimals = rotDecimals)
            transformFields.rz = LocaleFormatters.formatDecimal(copied.z, decimals = rotDecimals)
            transformFields.errors = transformFields.errors.copy(rx = null, ry = null, rz = null)
            onStatus(pastedRotStatus, false)
        },
    )
    ResponsiveAxisTripleRow(
        firstValue = transformFields.rx,
        onFirstChange = {
            transformFields.rx = it
            if (transformFields.errors.rx != null) transformFields.errors = transformFields.errors.copy(rx = null)
        },
        firstLabel = stringResource(R.string.world_build_studio_rot_x),
        secondValue = transformFields.ry,
        onSecondChange = {
            transformFields.ry = it
            if (transformFields.errors.ry != null) transformFields.errors = transformFields.errors.copy(ry = null)
        },
        secondLabel = stringResource(R.string.world_build_studio_rot_y),
        thirdValue = transformFields.rz,
        onThirdChange = {
            transformFields.rz = it
            if (transformFields.errors.rz != null) transformFields.errors = transformFields.errors.copy(rz = null)
        },
        thirdLabel = stringResource(R.string.world_build_studio_rot_z),
        host = host,
        firstTag = "build_rot_x",
        secondTag = "build_rot_y",
        thirdTag = "build_rot_z",
        firstError = transformFields.errors.rx,
        secondError = transformFields.errors.ry,
        thirdError = transformFields.errors.rz,
        stepOptions = ROTATION_STEPS,
        overrideStepOption = snapRotStepOption,
        decimals = rotDecimals,
        stepTagPrefix = "build_rot",
        enabled = !isObjectLocked,
        onCustomNudge = if (gridSettings.snapEnabled) {
            { axis, direction, step ->
                val raw = when (axis) {
                    TransformAxis.X -> transformFields.rx
                    TransformAxis.Y -> transformFields.ry
                    TransformAxis.Z -> transformFields.rz
                }
                val current = LocaleFormatters.parseDecimalFloat(raw) ?: 0f
                val snapped = BuildTransformGridSolver.quantize(current + direction * step, step)
                val formatted = LocaleFormatters.formatDecimal(snapped, decimals = rotDecimals)
                when (axis) {
                    TransformAxis.X -> transformFields.rx = formatted
                    TransformAxis.Y -> transformFields.ry = formatted
                    TransformAxis.Z -> transformFields.rz = formatted
                }
            }
        } else {
            null
        },
    )
    ThemedButton(
        enabled = isConnected && !isObjectLocked,
        onClick = {
            if (isObjectLocked) {
                onStatus(lockedNoticeMsg, true)
                return@ThemedButton
            }
            val parsedPx = LocaleFormatters.parseDecimalFloat(transformFields.px)
            val parsedPy = LocaleFormatters.parseDecimalFloat(transformFields.py)
            val parsedPz = LocaleFormatters.parseDecimalFloat(transformFields.pz)
            val parsedSx = LocaleFormatters.parseDecimalFloat(transformFields.sx)
            val parsedSy = LocaleFormatters.parseDecimalFloat(transformFields.sy)
            val parsedSz = LocaleFormatters.parseDecimalFloat(transformFields.sz)
            val parsedRx = LocaleFormatters.parseDecimalFloat(transformFields.rx)
            val parsedRy = LocaleFormatters.parseDecimalFloat(transformFields.ry)
            val parsedRz = LocaleFormatters.parseDecimalFloat(transformFields.rz)

            transformFields.errors = BuildTransformErrors(
                px = if (parsedPx == null) invalidNumberMsg else null,
                py = if (parsedPy == null) invalidNumberMsg else null,
                pz = if (parsedPz == null) invalidNumberMsg else null,
                sx = if (parsedSx == null) invalidNumberMsg else null,
                sy = if (parsedSy == null) invalidNumberMsg else null,
                sz = if (parsedSz == null) invalidNumberMsg else null,
                rx = if (parsedRx == null) invalidNumberMsg else null,
                ry = if (parsedRy == null) invalidNumberMsg else null,
                rz = if (parsedRz == null) invalidNumberMsg else null,
            )

            if (parsedPx == null || parsedPy == null || parsedPz == null ||
                parsedSx == null || parsedSy == null || parsedSz == null ||
                parsedRx == null || parsedRy == null || parsedRz == null
            ) {
                onStatus(fixInvalidNumbersStatus, true)
                return@ThemedButton
            }

            val rawPos = Vec3(parsedPx, parsedPy, parsedPz)
            val rawEuler = Vec3(parsedRx, parsedRy, parsedRz)
            val rawScale = Vec3(
                parsedSx.coerceIn(0.01f, 64f),
                parsedSy.coerceIn(0.01f, 64f),
                parsedSz.coerceIn(0.01f, 64f),
            )
            val snappedPos = if (gridSettings.snapEnabled && gridSettings.frame == BuildCoordinateFrame.WORLD) {
                BuildTransformGridSolver.snapVec3(rawPos, gridSettings)
            } else {
                rawPos
            }
            val snappedEuler = if (gridSettings.snapEnabled) {
                BuildTransformGridSolver.snapRotationDegrees(rawEuler, gridSettings)
            } else {
                rawEuler
            }
            val snappedScale = if (gridSettings.snapEnabled) {
                BuildTransformGridSolver.snapSize(rawScale, gridSettings)
            } else {
                rawScale
            }
            val targetQuat = Quat.fromEulerDegrees(
                xDeg = snappedEuler.x,
                yDeg = snappedEuler.y,
                zDeg = snappedEuler.z,
            )
            val previousScale = extendedFields.lastAppliedSnapshot?.scale
                ?: liveSelectedObject?.scale
                ?: selectedObject.scale
            val refRot = referenceObject?.let {
                (session.scene.worldTransform(it)?.second ?: it.rotation)
            }
            val stretchResult = BuildTransformGridSolver.computeStretchTransform(
                currentPosition = snappedPos,
                currentScale = previousScale,
                targetScale = snappedScale,
                objectRotation = targetQuat,
                frame = gridSettings.frame,
                referenceRotation = refRot,
                stretchBothSides = gridSettings.stretchBothSides,
            )
            val targetPos = stretchResult.position
            val targetScale = stretchResult.scale
            val targetRot = targetQuat.toPackedXyz()

            val stretchedTe = if (gridSettings.stretchTextures && targetScale != previousScale) {
                val baseTe = extendedFields.textureSnapshot.toTextureEntry()
                val faceCount = (liveSelectedObject ?: selectedObject).resolvedFaceCount()
                BuildTransformGridSolver.computeStretchedTextureEntry(
                    entry = baseTe,
                    previousScale = previousScale,
                    nextScale = targetScale,
                    faceCount = faceCount,
                )
            } else {
                null
            }
            val nextTexSnapshot = stretchedTe?.let { BuildTextureSnapshot.from(it) }

            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.editObjectTransform(
                        selectedObject.localId,
                        position = targetPos,
                        rotationXyz = targetRot,
                        scale = targetScale,
                    )
                    if (stretchedTe != null) {
                        session.updateObjectTextureEntry(selectedObject.localId, stretchedTe)
                    }
                }
            ) {
                transformFields.px = LocaleFormatters.formatDecimal(targetPos.x, decimals = posSizeDecimals)
                transformFields.py = LocaleFormatters.formatDecimal(targetPos.y, decimals = posSizeDecimals)
                transformFields.pz = LocaleFormatters.formatDecimal(targetPos.z, decimals = posSizeDecimals)
                transformFields.sx = LocaleFormatters.formatDecimal(targetScale.x, decimals = posSizeDecimals)
                transformFields.sy = LocaleFormatters.formatDecimal(targetScale.y, decimals = posSizeDecimals)
                transformFields.sz = LocaleFormatters.formatDecimal(targetScale.z, decimals = posSizeDecimals)
                transformFields.rx = LocaleFormatters.formatDecimal(snappedEuler.x, decimals = rotDecimals)
                transformFields.ry = LocaleFormatters.formatDecimal(snappedEuler.y, decimals = rotDecimals)
                transformFields.rz = LocaleFormatters.formatDecimal(snappedEuler.z, decimals = rotDecimals)
                transformFields.reanchorScaleRatio(targetScale)
                if (nextTexSnapshot != null) {
                    extendedFields.textureSnapshot = nextTexSnapshot
                }
                onRecordEditTransition(BuildEditKind.TRANSFORM, { it }) { base ->
                    base.copy(
                        position = targetPos,
                        rotationEulerDeg = snappedEuler,
                        scale = targetScale,
                        texture = nextTexSnapshot ?: base.texture,
                    )
                }
                onStatus(resources.getString(R.string.world_build_studio_status_applied_transform), false)
            }
        },
        modifier =
        Modifier
            .fillMaxWidth()
            .defaultMinSize(
                minHeight = 48.dp,
            ).testTag("build_apply_transform"),
    ) { Text(stringResource(R.string.world_build_studio_apply_transform)) }

    // Quick Permissions (Next Owner) matching approved Stitch mockup
    BuildStudioQuickPermissionsSection(
        host = host,
        session = session,
        selectedObject = selectedObject,
        inspectInfo = inspectInfo,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        onSelectTab = onSelectTab,
        onStatus = onStatus,
    )

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    BuildStudioPrimFlagsSection(
        session = session,
        selectedObject = selectedObject,
        inspectInfo = inspectInfo,
        extendedFields = extendedFields,
        isObjectLocked = isObjectLocked,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        lockedStatusMsg = lockedStatusMsg,
        unlockedStatusMsg = unlockedStatusMsg,
        onRecordEditTransition = onRecordEditTransition,
        onStatus = onStatus,
    )

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    BuildStudioClickActionSection(
        session = session,
        localId = selectedObject.localId,
        currentClickAction = liveSelectedObject?.clickAction ?: selectedObject.clickAction,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        onStatus = onStatus,
    )

    ThemedSectionTitle(stringResource(R.string.inventory_properties_for_sale))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
        listOf(
            0 to "Not for sale",
            1 to "Original",
            2 to "Copy",
            3 to "Contents",
        ).forEach { (code, lbl) ->
            ThemedChip(
                selected = extendedFields.saleType == code,
                onClick = { extendedFields.saleType = code },
                label = { Text(lbl) },
            )
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedTextField(
            value = extendedFields.salePrice,
            onValueChange = { extendedFields.salePrice = it.filter(Char::isDigit).take(7) },
            label = { Text(stringResource(R.string.world_build_studio_price_l)) },
            enabled = extendedFields.saleType > 0,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).worldTextInputFocus(host.worldInput),
        )
        ThemedButton(
            enabled = isConnected,
            onClick = {
                val nextPrice = extendedFields.salePrice.toIntOrNull() ?: 0
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { onStatus(it, true) },
                    ) {
                        session.updateObjectSale(
                            selectedObject.localId,
                            extendedFields.saleType,
                            nextPrice,
                        )
                    }
                ) {
                    val nextSale = BuildSaleSnapshot(
                        saleType = extendedFields.saleType,
                        salePrice = nextPrice,
                    )
                    onRecordEditTransition(BuildEditKind.OBJECT_SALE, { it }) { base ->
                        base.copy(sale = nextSale)
                    }
                    onStatus(resources.getString(R.string.world_build_studio_status_updated_sale_settings), false)
                }
            },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_save_sale"),
            variant = ThemedButtonVariant.OUTLINED,
        ) { Text(stringResource(R.string.world_build_studio_set_sale)) }
    }
}

@Composable
private fun BuildStudioPrimFlagsSection(
    session: ViewerSession,
    selectedObject: SimObject,
    inspectInfo: ObjectInspectInfo?,
    extendedFields: BuildStudioExtendedFields,
    isObjectLocked: Boolean,
    isConnected: Boolean,
    disconnectedMsg: String,
    lockedStatusMsg: String,
    unlockedStatusMsg: String,
    onRecordEditTransition: (
        kind: BuildEditKind,
        beforeTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot,
        afterTransform: (BuildObjectSnapshot) -> BuildObjectSnapshot,
    ) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    ThemedSectionTitle(stringResource(R.string.world_build_section_prim_flags))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlagToggle(
            label = stringResource(R.string.world_build_studio_flag_physical),
            checked = extendedFields.physics,
            enabled = isConnected,
            modifier = Modifier.testTag("build_flag_physical"),
        ) { next ->
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.updateObjectFlags(
                        selectedObject.localId,
                        next,
                        extendedFields.temporary,
                        extendedFields.phantom,
                        extendedFields.castShadows,
                    )
                }
            ) {
                val prevFlags = extendedFields.currentFlags()
                extendedFields.physics = next
                val nextFlags = prevFlags.copy(physics = next)
                onRecordEditTransition(
                    BuildEditKind.OBJECT_FLAGS,
                    { it.copy(flags = prevFlags) },
                    { it.copy(flags = nextFlags) },
                )
            }
        }
        FlagToggle(
            label = stringResource(R.string.world_build_studio_flag_phantom),
            checked = extendedFields.phantom,
            enabled = isConnected,
            modifier = Modifier.testTag("build_flag_phantom"),
        ) { next ->
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.updateObjectFlags(
                        selectedObject.localId,
                        extendedFields.physics,
                        extendedFields.temporary,
                        next,
                        extendedFields.castShadows,
                    )
                }
            ) {
                val prevFlags = extendedFields.currentFlags()
                extendedFields.phantom = next
                val nextFlags = prevFlags.copy(phantom = next)
                onRecordEditTransition(
                    BuildEditKind.OBJECT_FLAGS,
                    { it.copy(flags = prevFlags) },
                    { it.copy(flags = nextFlags) },
                )
            }
        }
        FlagToggle(
            label = stringResource(R.string.world_build_studio_flag_temporary),
            checked = extendedFields.temporary,
            enabled = isConnected,
            modifier = Modifier.testTag("build_flag_temporary"),
        ) { next ->
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.updateObjectFlags(
                        selectedObject.localId,
                        extendedFields.physics,
                        next,
                        extendedFields.phantom,
                        extendedFields.castShadows,
                    )
                }
            ) {
                val prevFlags = extendedFields.currentFlags()
                extendedFields.temporary = next
                val nextFlags = prevFlags.copy(temporary = next)
                onRecordEditTransition(
                    BuildEditKind.OBJECT_FLAGS,
                    { it.copy(flags = prevFlags) },
                    { it.copy(flags = nextFlags) },
                )
            }
        }
        FlagToggle(
            label = stringResource(R.string.world_build_studio_flag_shadows),
            checked = extendedFields.castShadows,
            enabled = isConnected,
            modifier = Modifier.testTag("build_flag_shadows"),
        ) { next ->
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.updateObjectFlags(
                        selectedObject.localId,
                        extendedFields.physics,
                        extendedFields.temporary,
                        extendedFields.phantom,
                        next,
                    )
                }
            ) {
                val prevFlags = extendedFields.currentFlags()
                extendedFields.castShadows = next
                val nextFlags = prevFlags.copy(castShadows = next)
                onRecordEditTransition(
                    BuildEditKind.OBJECT_FLAGS,
                    { it.copy(flags = prevFlags) },
                    { it.copy(flags = nextFlags) },
                )
            }
        }
        BuildStudioLockedFlagToggle(
            session = session,
            localId = selectedObject.localId,
            inspectInfo = inspectInfo,
            isObjectLocked = isObjectLocked,
            isConnected = isConnected,
            disconnectedMsg = disconnectedMsg,
            lockedStatusMsg = lockedStatusMsg,
            unlockedStatusMsg = unlockedStatusMsg,
            onStatus = onStatus,
        )
    }
}

@Composable
private fun BuildStudioPermissionsTab(
    session: ViewerSession,
    selectedObject: SimObject,
    inspectInfo: ObjectInspectInfo?,
    groups: List<GroupInfo>,
    knownNames: Map<UUID, String>,
    isConnected: Boolean,
    disconnectedMsg: String,
    onOpenGroupPicker: () -> Unit,
    onOpenDeedConfirm: () -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    val ownerMask = inspectInfo?.ownerMask ?: ObjectPermissionsLogic.PERM_ALL
    val effectiveOwner = if (ownerMask == 0L) ObjectPermissionsLogic.PERM_ALL else ownerMask
    val groupMask = inspectInfo?.groupMask ?: 0L
    val everyoneMask = inspectInfo?.everyoneMask ?: 0L
    val nextOwnerMask =
        inspectInfo?.nextOwnerMask
            ?: (ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MOVE)

    val shareWithGroup =
        (groupMask and ObjectPermissionsLogic.PERM_MOVE) != 0L ||
            (groupMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L ||
            (groupMask and ObjectPermissionsLogic.PERM_COPY) != 0L
    val everyoneCopy = (everyoneMask and ObjectPermissionsLogic.PERM_COPY) != 0L
    val everyoneMove = (everyoneMask and ObjectPermissionsLogic.PERM_MOVE) != 0L
    val nextMod = (nextOwnerMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L
    val nextCopy = (nextOwnerMask and ObjectPermissionsLogic.PERM_COPY) != 0L
    val nextTrans = (nextOwnerMask and ObjectPermissionsLogic.PERM_TRANSFER) != 0L

    val ownerSummary =
        buildList {
            if ((effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L) add("Modify")
            if ((effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L) add("Copy")
            if ((effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L) add("Transfer")
        }.ifEmpty { listOf("None") }.joinToString(" · ")

    ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_owner_summary))
    Text(ownerSummary, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    BuildStudioGroupDeedSection(
        inspectInfo = inspectInfo,
        groups = groups,
        knownNames = knownNames,
        isConnected = isConnected,
        onOpenGroupPicker = onOpenGroupPicker,
        onOpenDeedConfirm = onOpenDeedConfirm,
    )
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perms_share_group),
        checked = shareWithGroup,
        enabled = isConnected,
        testTag = "build_perm_group_share",
    ) { enabled ->
        val nextGroupMask = ObjectPermissionsLogic.sanitizeGroupMask(ownerMask, enabled)
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = selectedObject.localId,
                    field = ObjectPermissionsLogic.FIELD_GROUP,
                    newMask = nextGroupMask,
                    previousMask = groupMask,
                )
            }
        ) {
            onStatus(resources.getString(R.string.world_build_studio_status_updated_group_perms), false)
        }
    }

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_everyone))
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perms_everyone_copy),
        checked = everyoneCopy,
        enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
        testTag = "build_perm_everyone_copy",
    ) { allowCopy ->
        val nextEveryone =
            ObjectPermissionsLogic.sanitizeEveryoneMask(
                ownerMask,
                allowCopy,
                everyoneMove,
            )
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = selectedObject.localId,
                    field = ObjectPermissionsLogic.FIELD_EVERYONE,
                    newMask = nextEveryone,
                    previousMask = everyoneMask,
                )
            }
        ) {
            onStatus(resources.getString(R.string.world_build_studio_status_updated_everyone_perms), false)
        }
    }
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perms_everyone_move),
        checked = everyoneMove,
        enabled = isConnected,
        testTag = "build_perm_everyone_move",
    ) { allowMove ->
        val nextEveryone =
            ObjectPermissionsLogic.sanitizeEveryoneMask(
                ownerMask,
                everyoneCopy,
                allowMove,
            )
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = selectedObject.localId,
                    field = ObjectPermissionsLogic.FIELD_EVERYONE,
                    newMask = nextEveryone,
                    previousMask = everyoneMask,
                )
            }
        ) {
            onStatus(resources.getString(R.string.world_build_studio_status_updated_everyone_perms), false)
        }
    }

    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_next_owner))
    val updateNextOwner: (Long, Boolean) -> Unit = { bit, checked ->
        val desired = if (checked) (nextOwnerMask or bit) else (nextOwnerMask and bit.inv())
        val sanitized =
            ObjectPermissionsLogic.sanitizeNextOwnerMask(
                ownerMask = ownerMask,
                desiredNextOwnerMask = desired,
                toggledBit = bit,
            )
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = selectedObject.localId,
                    field = ObjectPermissionsLogic.FIELD_NEXT_OWNER,
                    newMask = sanitized,
                    previousMask = nextOwnerMask,
                )
            }
        ) {
            onStatus(resources.getString(R.string.world_build_studio_status_updated_next_owner_perms), false)
        }
    }
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perm_modify),
        checked = nextMod,
        enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
        testTag = "build_perm_next_modify",
    ) { updateNextOwner(ObjectPermissionsLogic.PERM_MODIFY, it) }
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perm_copy),
        checked = nextCopy,
        enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
        testTag = "build_perm_next_copy",
    ) { updateNextOwner(ObjectPermissionsLogic.PERM_COPY, it) }
    PermissionSwitchRow(
        label = stringResource(R.string.world_build_studio_perm_transfer),
        checked = nextTrans,
        enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
        testTag = "build_perm_next_transfer",
    ) { updateNextOwner(ObjectPermissionsLogic.PERM_TRANSFER, it) }
    Text(
        text = stringResource(R.string.world_build_studio_perms_rule_hint),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant,
    )
}

@Composable
private fun BuildStudioAddItemDialog(
    host: ViewerHost,
    session: ViewerSession,
    selectedObject: SimObject,
    inventoryState: InventoryState,
    isCrawling: Boolean,
    canMutateContents: Boolean,
    canModifyObject: Boolean,
    readOnlyObjectMsg: String,
    disconnectedMsg: String,
    onDismiss: () -> Unit,
    onRequestNoCopyMove: (InventoryItem) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    var filter by remember { mutableStateOf("") }
    val noCopyBadge = stringResource(R.string.world_build_studio_no_copy_badge)
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    var candidates by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedCandidates by remember { mutableStateOf(false) }
    var lastCandidatesQuery by remember { mutableStateOf(filter) }
    LaunchedEffect(inventoryState, filter, activeLocaleTags, defaultLocale) {
        val queryChanged = filter != lastCandidatesQuery
        lastCandidatesQuery = filter
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = isCrawling,
            hasPreviousResult = hasLoadedCandidates,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        candidates = filterAddToTaskInventoryCandidatesOffMainThread(
            inventoryState = inventoryState,
            query = filter,
            dispatcher = Dispatchers.Default,
            locale = defaultLocale,
        )
        hasLoadedCandidates = true
    }
    ThemedDialog(
        title = stringResource(R.string.world_build_studio_add_item_title),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.world_build_studio_close))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedTextField(
                value = filter,
                onValueChange = { filter = it },
                label = { Text(stringResource(R.string.world_build_studio_add_item_search)) },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("contents_add_item_filter"),
            )
            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.world_build_studio_add_item_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (invItem in candidates) {
                        val typeLabel = InventoryActionLogic.assetTypeLabel(invItem.assetType)
                        val subtitle = if (invItem.canOwnerCopy) typeLabel else "$typeLabel · $noCopyBadge"
                        Surface(
                            color = cs.surfaceContainerLow,
                            shape = MaterialTheme.shapes.small,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .themedEnabledState(canMutateContents)
                                .audioClickable(enabled = canMutateContents, role = Role.Button) {
                                    if (!canModifyObject) {
                                        onStatus(readOnlyObjectMsg, true)
                                        onDismiss()
                                    } else if (!invItem.canOwnerCopy) {
                                        onRequestNoCopyMove(invItem)
                                    } else {
                                        try {
                                            if (runConnectedSessionAction(
                                                    session = session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { onStatus(it, true) },
                                                ) {
                                                    session.copyInventoryToTask(selectedObject.localId, invItem)
                                                }
                                            ) {
                                                onStatus(resources.getString(R.string.world_build_studio_status_added_item, invItem.name), false)
                                            }
                                        } catch (e: IllegalArgumentException) {
                                            onStatus(e.message ?: readOnlyObjectMsg, true)
                                        }
                                        onDismiss()
                                    }
                                },
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(
                                    invItem.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (invItem.canOwnerCopy) cs.onSurfaceVariant else cs.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildStudioLockedFlagToggle(
    session: ViewerSession,
    localId: Long,
    inspectInfo: ObjectInspectInfo?,
    isObjectLocked: Boolean,
    isConnected: Boolean,
    disconnectedMsg: String,
    lockedStatusMsg: String,
    unlockedStatusMsg: String,
    onStatus: (String, Boolean) -> Unit,
) {
    FlagToggle(
        label = stringResource(R.string.world_build_studio_flag_locked),
        checked = isObjectLocked,
        enabled = isConnected,
        modifier = Modifier.testTag("build_flag_locked"),
    ) { nextLocked ->
        val previousMask =
            inspectInfo?.ownerMask?.takeIf { it != 0L } ?: ObjectPermissionsLogic.PERM_ALL
        val newMask =
            ObjectPermissionsLogic.computeLockOwnerMask(
                ownerMask = previousMask,
                baseMask = inspectInfo?.baseMask ?: 0L,
                locked = nextLocked,
            )
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = localId,
                    field = ObjectPermissionsLogic.FIELD_OWNER,
                    newMask = newMask,
                    previousMask = previousMask,
                )
            }
        ) {
            onStatus(if (nextLocked) lockedStatusMsg else unlockedStatusMsg, false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioClickActionSection(
    session: ViewerSession,
    localId: Long,
    currentClickAction: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    onStatus: (String, Boolean) -> Unit,
) {
    ThemedSectionTitle(stringResource(R.string.world_build_studio_click_action_section))
    val clickActionOptions = listOf(
        Triple(ClickAction.TOUCH, stringResource(R.string.world_build_studio_click_action_touch), "build_click_action_touch"),
        Triple(ClickAction.SIT, stringResource(R.string.world_build_studio_click_action_sit), "build_click_action_sit"),
        Triple(ClickAction.BUY, stringResource(R.string.world_build_studio_click_action_buy), "build_click_action_buy"),
        Triple(ClickAction.PAY, stringResource(R.string.world_build_studio_click_action_pay), "build_click_action_pay"),
        Triple(ClickAction.OPEN, stringResource(R.string.world_build_studio_click_action_open), "build_click_action_open"),
        Triple(ClickAction.PLAY, stringResource(R.string.world_build_studio_click_action_play_media), "build_click_action_play"),
        Triple(ClickAction.OPEN_MEDIA, stringResource(R.string.world_build_studio_click_action_open_media), "build_click_action_open_media"),
        Triple(ClickAction.ZOOM, stringResource(R.string.world_build_studio_click_action_zoom), "build_click_action_zoom"),
        Triple(ClickAction.DISABLED, stringResource(R.string.world_build_studio_click_action_none), "build_click_action_none"),
        Triple(ClickAction.IGNORE, stringResource(R.string.world_build_studio_click_action_ignore), "build_click_action_ignore"),
    )
    val clickActionUpdatedTemplate =
        stringResource(R.string.world_build_studio_click_action_updated, "%1\$s")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        clickActionOptions.forEach { (actionCode, actionLabel, tag) ->
            ThemedChip(
                selected = currentClickAction == actionCode,
                enabled = isConnected,
                onClick = {
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { onStatus(it, true) },
                        ) {
                            session.updateObjectClickAction(localId, actionCode)
                        }
                    ) {
                        onStatus(clickActionUpdatedTemplate.replace("%1\$s", actionLabel), false)
                    }
                },
                label = { Text(actionLabel) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag(tag),
            )
        }
    }
}

@Composable
private fun BuildStudioGroupDeedDialogs(
    session: ViewerSession,
    selectedObject: SimObject?,
    inspectInfo: ObjectInspectInfo?,
    groups: List<GroupInfo>,
    knownNames: Map<UUID, String>,
    isConnected: Boolean,
    disconnectedMsg: String,
    showGroupPickerState: androidx.compose.runtime.MutableState<Boolean>,
    showDeedConfirmState: androidx.compose.runtime.MutableState<Boolean>,
    onStatus: (String, Boolean) -> Unit,
) {
    if (selectedObject == null) return
    if (showGroupPickerState.value) {
        BuildStudioGroupPickerDialog(
            groups = groups,
            assignedGroupId = inspectInfo?.groupId,
            isConnected = isConnected,
            onSelectGroup = { groupId, statusMessage ->
                showGroupPickerState.value = false
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { onStatus(it, true) },
                    ) {
                        session.setObjectGroup(selectedObject.localId, groupId)
                    }
                ) {
                    onStatus(statusMessage, false)
                }
            },
            onDismiss = { showGroupPickerState.value = false },
        )
    }

    if (showDeedConfirmState.value) {
        BuildStudioDeedConfirmDialog(
            localId = selectedObject.localId,
            inspectInfo = inspectInfo,
            groups = groups,
            knownNames = knownNames,
            onConfirmDeed = { targetGroupId, deededStatusMsg ->
                showDeedConfirmState.value = false
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { onStatus(it, true) },
                    ) {
                        session.deedObjectToGroup(selectedObject.localId, targetGroupId)
                    }
                ) {
                    onStatus(deededStatusMsg, false)
                }
            },
            onDismiss = { showDeedConfirmState.value = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioGroupDeedSection(
    inspectInfo: ObjectInspectInfo?,
    groups: List<GroupInfo>,
    knownNames: Map<UUID, String>,
    isConnected: Boolean,
    onOpenGroupPicker: () -> Unit,
    onOpenDeedConfirm: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_group))
    val assignedGroupId = inspectInfo?.groupId?.takeIf { it != Messages.NULL_UUID }
    val assignedGroupName =
        assignedGroupId?.let { gid ->
            groups.firstOrNull { it.id == gid }?.name ?: knownNames[gid] ?: "—"
        } ?: stringResource(R.string.world_build_studio_perms_group_none)
    val deedEligibility = ObjectPermissionsLogic.evaluateDeedEligibility(inspectInfo, groups)
    val canDeed = isConnected && deedEligibility == ObjectPermissionsLogic.DeedEligibility.ELIGIBLE
    Text(
        text = stringResource(R.string.world_build_studio_perms_group_assigned, assignedGroupName),
        style = MaterialTheme.typography.bodyMedium,
        color = cs.onSurface,
        modifier = Modifier.testTag("build_perm_group_name"),
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedButton(
            enabled = isConnected,
            onClick = onOpenGroupPicker,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_perm_group_select"),
        ) {
            Text(stringResource(R.string.world_build_studio_perms_group_set))
        }
        ThemedButton(
            enabled = canDeed,
            onClick = onOpenDeedConfirm,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_perm_deed"),
        ) {
            Text(stringResource(R.string.world_build_studio_perms_deed))
        }
    }
    if (deedEligibility != ObjectPermissionsLogic.DeedEligibility.ELIGIBLE) {
        val deedHintRes = when (deedEligibility) {
            ObjectPermissionsLogic.DeedEligibility.NO_GROUP_ASSIGNED ->
                R.string.world_build_studio_perms_deed_hint_no_group

            ObjectPermissionsLogic.DeedEligibility.ALREADY_GROUP_OWNED ->
                R.string.world_build_studio_perms_deed_hint_already_owned

            ObjectPermissionsLogic.DeedEligibility.MISSING_GROUP_DEED_POWER ->
                R.string.world_build_studio_perms_deed_hint_no_power

            ObjectPermissionsLogic.DeedEligibility.NOT_SHARED_WITH_GROUP ->
                R.string.world_build_studio_perms_deed_hint_not_shared

            ObjectPermissionsLogic.DeedEligibility.NO_TRANSFER_PERMISSION ->
                R.string.world_build_studio_perms_deed_hint_no_transfer

            ObjectPermissionsLogic.DeedEligibility.ELIGIBLE ->
                R.string.world_build_studio_perms_deed_hint_no_group
        }
        Text(
            text = stringResource(deedHintRes),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("build_perm_deed_hint"),
        )
    }
}

@Composable
private fun BuildStudioGroupPickerDialog(
    groups: List<GroupInfo>,
    assignedGroupId: UUID?,
    isConnected: Boolean,
    onSelectGroup: (UUID, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val groupClearedMsg = stringResource(R.string.world_build_studio_perms_group_cleared)
    val groupUpdatedTemplate = stringResource(R.string.world_build_studio_perms_group_updated, "%1\$s")
    ThemedDialog(
        title = stringResource(R.string.world_build_studio_perms_group_picker_title),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_group_picker_cancel"),
            ) {
                Text(stringResource(R.string.settings_cache_settings_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedButton(
                enabled = isConnected,
                onClick = { onSelectGroup(Messages.NULL_UUID, groupClearedMsg) },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("build_group_option_none"),
            ) {
                Text(stringResource(R.string.world_build_studio_perms_group_clear))
            }
            if (groups.isEmpty()) {
                Text(
                    text = stringResource(R.string.world_build_studio_perms_group_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                groups.forEach { group ->
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            onSelectGroup(group.id, groupUpdatedTemplate.replace("%1\$s", group.name))
                        },
                        selected = assignedGroupId == group.id,
                        variant = if (assignedGroupId == group.id) {
                            ThemedButtonVariant.PRIMARY
                        } else {
                            ThemedButtonVariant.OUTLINED
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_group_option_${group.id}"),
                    ) {
                        Text(group.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildStudioDeedConfirmDialog(
    localId: Long,
    inspectInfo: ObjectInspectInfo?,
    groups: List<GroupInfo>,
    knownNames: Map<UUID, String>,
    onConfirmDeed: (UUID, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val targetGroupId = inspectInfo?.groupId?.takeIf { it != Messages.NULL_UUID } ?: return
    val objectLabel = inspectInfo.name.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.world_object_fallback_name, localId)
    val targetGroupName =
        groups.firstOrNull { it.id == targetGroupId }?.name ?: knownNames[targetGroupId] ?: "—"
    val deededStatusMsg = stringResource(R.string.world_build_studio_perms_deed_status, targetGroupName)
    ConfirmDestructiveDialog(
        title = stringResource(R.string.world_build_studio_perms_deed_confirm_title),
        message = stringResource(
            R.string.world_build_studio_perms_deed_confirm_message,
            objectLabel,
            targetGroupName,
        ),
        confirmLabel = stringResource(R.string.world_build_studio_perms_deed_confirm_action),
        onConfirm = { onConfirmDeed(targetGroupId, deededStatusMsg) },
        onDismiss = onDismiss,
        confirmTestTag = "build_deed_confirm",
        dismissTestTag = "build_deed_dismiss",
    )
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    ThemedSwitchRow(
        title = label,
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
private fun ResponsiveAxisTripleRow(
    firstValue: String,
    onFirstChange: (String) -> Unit,
    firstLabel: String,
    secondValue: String,
    onSecondChange: (String) -> Unit,
    secondLabel: String,
    thirdValue: String,
    onThirdChange: (String) -> Unit,
    thirdLabel: String,
    host: ViewerHost,
    firstTag: String? = null,
    secondTag: String? = null,
    thirdTag: String? = null,
    firstError: String? = null,
    secondError: String? = null,
    thirdError: String? = null,
    stepOptions: List<AxisStepOption> = POSITION_SIZE_STEPS,
    overrideStepOption: AxisStepOption? = null,
    decimals: Int = 3,
    valueRange: ClosedFloatingPointRange<Float>? = null,
    stepTagPrefix: String? = null,
    enabled: Boolean = true,
    onCustomNudge: ((axis: TransformAxis, direction: Int, step: Float) -> Unit)? = null,
) {
    val performHaptic = rememberHapticPerformer()
    var selectedStepIndex by remember(stepOptions) { mutableIntStateOf(0) }
    val activeStep = overrideStepOption ?: stepOptions.getOrElse(selectedStepIndex) { stepOptions.first() }
    val stepGroupLabel = stringResource(R.string.world_build_axis_step_group_cd)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            Text(
                text = stepGroupLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            stepOptions.forEachIndexed { index, option ->
                ThemedChip(
                    selected = selectedStepIndex == index,
                    enabled = enabled,
                    onClick = {
                        selectedStepIndex = index
                        performHaptic(HapticEffect.SELECTION_TICK)
                    },
                    label = { Text(option.label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .then(
                            if (stepTagPrefix != null) {
                                Modifier.testTag("${stepTagPrefix}_step_${option.label}")
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth >= 360.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    AxisNudgeRowChrome(
                        value = firstValue,
                        onValueChange = onFirstChange,
                        label = firstLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_x" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.X, dir, activeStep.step) } },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = firstValue,
                            onValueChange = onFirstChange,
                            label = { Text(firstLabel) },
                            enabled = enabled,
                            isError = firstError != null,
                            errorMessage = firstError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (firstTag != null) Modifier.testTag(firstTag) else Modifier),
                        )
                    }
                    AxisNudgeRowChrome(
                        value = secondValue,
                        onValueChange = onSecondChange,
                        label = secondLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_y" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.Y, dir, activeStep.step) } },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = secondValue,
                            onValueChange = onSecondChange,
                            label = { Text(secondLabel) },
                            enabled = enabled,
                            isError = secondError != null,
                            errorMessage = secondError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (secondTag != null) Modifier.testTag(secondTag) else Modifier),
                        )
                    }
                    AxisNudgeRowChrome(
                        value = thirdValue,
                        onValueChange = onThirdChange,
                        label = thirdLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_z" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.Z, dir, activeStep.step) } },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = thirdValue,
                            onValueChange = onThirdChange,
                            label = { Text(thirdLabel) },
                            enabled = enabled,
                            isError = thirdError != null,
                            errorMessage = thirdError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (thirdTag != null) Modifier.testTag(thirdTag) else Modifier),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    AxisNudgeStackedChrome(
                        value = firstValue,
                        onValueChange = onFirstChange,
                        label = firstLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_x" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.X, dir, activeStep.step) } },
                    ) {
                        ThemedTextField(
                            value = firstValue,
                            onValueChange = onFirstChange,
                            label = { Text(firstLabel) },
                            enabled = enabled,
                            isError = firstError != null,
                            errorMessage = firstError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (firstTag != null) Modifier.testTag(firstTag) else Modifier),
                        )
                    }
                    AxisNudgeStackedChrome(
                        value = secondValue,
                        onValueChange = onSecondChange,
                        label = secondLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_y" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.Y, dir, activeStep.step) } },
                    ) {
                        ThemedTextField(
                            value = secondValue,
                            onValueChange = onSecondChange,
                            label = { Text(secondLabel) },
                            enabled = enabled,
                            isError = secondError != null,
                            errorMessage = secondError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (secondTag != null) Modifier.testTag(secondTag) else Modifier),
                        )
                    }
                    AxisNudgeStackedChrome(
                        value = thirdValue,
                        onValueChange = onThirdChange,
                        label = thirdLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_z" },
                        enabled = enabled,
                        onNudgeDirection = onCustomNudge?.let { handler -> { dir -> handler(TransformAxis.Z, dir, activeStep.step) } },
                    ) {
                        ThemedTextField(
                            value = thirdValue,
                            onValueChange = onThirdChange,
                            label = { Text(thirdLabel) },
                            enabled = enabled,
                            isError = thirdError != null,
                            errorMessage = thirdError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (thirdTag != null) Modifier.testTag(thirdTag) else Modifier),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AxisNudgeRowChrome(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    stepOption: AxisStepOption,
    decimals: Int,
    valueRange: ClosedFloatingPointRange<Float>?,
    nudgeTagPrefix: String?,
    enabled: Boolean = true,
    onNudgeDirection: ((Int) -> Unit)? = null,
    fieldContent: @Composable (Modifier) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val decCd = stringResource(R.string.world_build_axis_decrease_cd, label, stepOption.label)
    val incCd = stringResource(R.string.world_build_axis_increase_cd, label, stepOption.label)
    val decTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_dec") else Modifier
    val incTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_inc") else Modifier

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant),
        ) {
            ThemedIconButton(
                enabled = enabled,
                onClick = {
                    performHaptic(HapticEffect.SLIDER_STEP)
                    if (onNudgeDirection != null) {
                        onNudgeDirection(-1)
                    } else {
                        onValueChange(nudgeAxisDecimal(value, -stepOption.step, decimals, valueRange))
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .then(decTagModifier),
            ) {
                Icon(
                    imageVector = Icons.Filled.Remove,
                    contentDescription = decCd,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        fieldContent(Modifier.weight(1f))
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant),
        ) {
            ThemedIconButton(
                enabled = enabled,
                onClick = {
                    performHaptic(HapticEffect.SLIDER_STEP)
                    if (onNudgeDirection != null) {
                        onNudgeDirection(1)
                    } else {
                        onValueChange(nudgeAxisDecimal(value, stepOption.step, decimals, valueRange))
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .then(incTagModifier),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = incCd,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AxisNudgeStackedChrome(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    stepOption: AxisStepOption,
    decimals: Int,
    valueRange: ClosedFloatingPointRange<Float>?,
    nudgeTagPrefix: String?,
    enabled: Boolean = true,
    onNudgeDirection: ((Int) -> Unit)? = null,
    fieldContent: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val decCd = stringResource(R.string.world_build_axis_decrease_cd, label, stepOption.label)
    val incCd = stringResource(R.string.world_build_axis_increase_cd, label, stepOption.label)
    val decTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_dec") else Modifier
    val incTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_inc") else Modifier

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        fieldContent()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                ThemedIconButton(
                    enabled = enabled,
                    onClick = {
                        performHaptic(HapticEffect.SLIDER_STEP)
                        if (onNudgeDirection != null) {
                            onNudgeDirection(-1)
                        } else {
                            onValueChange(nudgeAxisDecimal(value, -stepOption.step, decimals, valueRange))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .then(decTagModifier),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Remove,
                        contentDescription = decCd,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                ThemedIconButton(
                    enabled = enabled,
                    onClick = {
                        performHaptic(HapticEffect.SLIDER_STEP)
                        if (onNudgeDirection != null) {
                            onNudgeDirection(1)
                        } else {
                            onValueChange(nudgeAxisDecimal(value, stepOption.step, decimals, valueRange))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .then(incTagModifier),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = incCd,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FlagToggle(
    label: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    ThemedSwitchRow(
        title = label,
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
    )
}

@Composable
private fun ShapeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    defaultValue: Float = 0f,
    host: ViewerHost? = null,
    onValueChange: (Float) -> Unit,
) {
    ThemedLabeledSlider(
        label = label,
        value = value.coerceIn(range.start, range.endInclusive),
        onValueChange = onValueChange,
        valueRange = range,
        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
        precisionStep = 0.01f,
        defaultValue = defaultValue.coerceIn(range.start, range.endInclusive),
        allowDirectInput = true,
        worldInput = host?.worldInput,
    )
}

@Composable
private fun TextureModeToggle(
    mode: TextureEditMode,
    onModeChange: (TextureEditMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("build_texture_mode_toggle"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val modes =
                listOf(
                    Triple(TextureEditMode.LEGACY, R.string.world_build_studio_mode_legacy, "build_texture_mode_legacy"),
                    Triple(TextureEditMode.PBR, R.string.world_build_studio_mode_pbr, "build_texture_mode_pbr"),
                    Triple(TextureEditMode.MEDIA, R.string.world_build_studio_mode_media, "build_texture_mode_media"),
                )
            modes.forEach { (entry, labelRes, tag) ->
                val active = mode == entry
                val shape = MaterialTheme.shapes.small
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(shape)
                        .background(if (active) cs.primaryContainer.copy(alpha = 0.22f) else Color.Transparent)
                        .then(
                            if (active) {
                                Modifier.border(1.dp, cs.primaryContainer.copy(alpha = 0.65f), shape)
                            } else {
                                Modifier
                            },
                        ).semantics { selected = active }
                        .audioClickable(
                            role = Role.Tab,
                            sound = if (active) null else UiInteractionSound.TAB_SWITCH,
                        ) { onModeChange(entry) }
                        .testTag(tag),
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private data class AssetPickerRequest(
    val assetType: Int,
    val title: String,
    val onPicked: (assetId: UUID, itemName: String) -> Unit,
)

private enum class BulkScriptAction {
    RESET_ALL,
    STOP_ALL,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BuildStudioContentsTab(
    host: ViewerHost,
    selectedObject: SimObject,
    inspectInfo: ObjectInspectInfo?,
    items: List<TaskInventoryItem>?,
    loadState: TaskInventoryLoadState?,
    scriptStatusMap: Map<Pair<UUID, UUID>, ScriptRunStatus>,
    isConnected: Boolean,
    disconnectedMsg: String,
    copyingContents: Boolean = false,
    copyWearFeedback: AsyncActionFeedback = AsyncActionFeedback.Idle,
    onClearCopyWearError: () -> Unit = {},
    onCopyWearError: (String) -> Unit = {},
    onShowAddItemDialog: () -> Unit = {},
    onEditScript: (TaskInventoryItem) -> Unit = {},
    onViewNotecard: (TaskInventoryItem) -> Unit = {},
    onRequestDeleteItem: (TaskInventoryItem) -> Unit = {},
    onStatus: (String, Boolean) -> Unit = { _, _ -> },
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val resources = context.resources
    val scope = rememberCoroutineScope()
    val objId = selectedObject.fullId
    val activeGroupId by session.activeGroupId.collectAsState()
    val canModify =
        remember(inspectInfo, session.selfId, activeGroupId) {
            ObjectPermissionsLogic.canModifyObject(inspectInfo, session.selfId, activeGroupId)
        }
    val canMutateContents = canMutateTaskContents(isConnected, inspectInfo, session.selfId, activeGroupId)
    val readOnlyMsg = stringResource(R.string.world_build_studio_features_read_only)
    val boxName = inspectInfo?.name?.ifBlank { null } ?: stringResource(R.string.world_object_fallback_name, selectedObject.localId)
    val scriptItems = remember(items) { items?.filter { it.isScript }.orEmpty() }
    var pendingBulkScriptAction by remember(selectedObject.localId) {
        mutableStateOf<BulkScriptAction?>(null)
    }
    val runningLabel = stringResource(R.string.world_build_studio_script_status_running)
    val stoppedLabel = stringResource(R.string.world_build_studio_script_status_stopped)
    val checkingLabel = stringResource(R.string.world_build_studio_script_status_checking)
    val unknownLabel = stringResource(R.string.world_build_studio_script_status_unknown)
    val checkingContentDesc = stringResource(R.string.world_build_studio_script_status_checking_cd)
    val unknownContentDesc = stringResource(R.string.world_build_studio_script_status_unknown_cd)
    val runScriptContentDesc = stringResource(R.string.world_build_studio_script_run)
    val stopScriptContentDesc = stringResource(R.string.world_build_studio_script_stop)
    val resetScriptContentDesc = stringResource(R.string.world_build_studio_script_reset)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedSectionTitle(
            stringResource(R.string.world_build_studio_object_contents_count, items?.size?.toString() ?: "…"),
        )
        ThemedIconButton(
            enabled = isConnected,
            onClick = {
                val _ = runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.requestTaskInventory(selectedObject.localId)
                }
            },
            modifier =
            Modifier
                .defaultMinSize(
                    minWidth = 48.dp,
                    minHeight = 48.dp,
                ).testTag("contents_refresh"),
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.world_build_refresh_contents_cd))
        }
    }
    if (!canModify) {
        LinkpointInlineStatusBanner(
            feedback = AsyncActionFeedback.Error(readOnlyMsg),
            onDismiss = null,
            testTag = "contents_read_only_banner",
        )
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedButton(
            enabled = canMutateContents,
            onClick = {
                if (!canModify) {
                    onStatus(readOnlyMsg, true)
                } else {
                    try {
                        if (runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { onStatus(it, true) },
                            ) {
                                session.createTaskScript(selectedObject.localId)
                            }
                        ) {
                            onStatus(resources.getString(R.string.world_build_studio_status_created_new_script), false)
                        }
                    } catch (e: IllegalArgumentException) {
                        onStatus(e.message ?: readOnlyMsg, true)
                    }
                }
            },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_new_script"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(stringResource(R.string.world_build_studio_new_script))
        }
        ThemedButton(
            enabled = canMutateContents,
            onClick = onShowAddItemDialog,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_add_item"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(
                Icons.Filled.Inventory2,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(stringResource(R.string.world_build_studio_add_item))
        }
    }
    if (scriptItems.isNotEmpty() && objId != null) {
        val runAllStatusMsg = pluralStringResource(
            R.plurals.world_build_studio_scripts_run_all_status,
            scriptItems.size,
            scriptItems.size,
            boxName,
        )
        Surface(
            color = cs.surfaceContainerLow,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().testTag("contents_scripts_strip"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Text(
                    text = stringResource(R.string.world_build_studio_scripts_section_title, scriptItems.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    ThemedButton(
                        enabled = canMutateContents,
                        onClick = { pendingBulkScriptAction = BulkScriptAction.RESET_ALL },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_reset_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_reset_all))
                    }
                    ThemedButton(
                        enabled = canMutateContents,
                        onClick = {
                            if (!canModify) {
                                onStatus(readOnlyMsg, true)
                            } else {
                                try {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { onStatus(it, true) },
                                        ) {
                                            for (script in scriptItems) {
                                                session.setScriptRunning(objId, script.itemId, running = true)
                                            }
                                        }
                                    ) {
                                        onStatus(runAllStatusMsg, false)
                                    }
                                } catch (e: IllegalArgumentException) {
                                    onStatus(e.message ?: readOnlyMsg, true)
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_run_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_run_all))
                    }
                    ThemedButton(
                        enabled = canMutateContents,
                        onClick = { pendingBulkScriptAction = BulkScriptAction.STOP_ALL },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_stop_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.Stop,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_stop_all))
                    }
                }
            }
        }
    }
    if (!items.isNullOrEmpty()) {
        val copyingContentsLabel = stringResource(R.string.world_build_studio_copying_contents)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedButton(
                enabled = isConnected && !copyingContents,
                onClick = {
                    onClearCopyWearError()
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = {
                                onCopyWearError(it)
                                onStatus(it, true)
                            },
                        ) {
                            host.unpackRezzedObject(selectedObject, boxName, alsoWear = false)
                        }
                    ) {
                        onStatus(resources.getQuantityString(R.plurals.world_build_studio_copying_items, items.size, items.size), false)
                    }
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("contents_copy_to_inventory"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.world_build_studio_copy_all_to_inventory))
            }
            ThemedButton(
                enabled = isConnected && !copyingContents,
                onClick = {
                    onClearCopyWearError()
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = {
                                onCopyWearError(it)
                                onStatus(it, true)
                            },
                        ) {
                            host.unpackRezzedObject(selectedObject, boxName, alsoWear = true)
                        }
                    ) {
                        onStatus(resources.getQuantityString(R.plurals.world_build_studio_copying_wearing_items, items.size, items.size), false)
                    }
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("contents_copy_and_wear"),
            ) {
                Text(stringResource(R.string.world_build_studio_copy_and_wear))
            }
        }
        if (copyWearFeedback is AsyncActionFeedback.Running) {
            val runningLabel = copyWearFeedback.label
                ?.takeIf { it.isNotBlank() }
                ?: copyingContentsLabel
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = runningLabel,
                modifier = Modifier.testTag("contents_copying_indicator"),
            )
        } else {
            LinkpointInlineStatusBanner(
                feedback = copyWearFeedback,
                onDismiss = {
                    onClearCopyWearError()
                    host.dismissUnpackProgress()
                },
                testTag = "contents_copy_wear_feedback",
            )
        }
    }
    when {
        loadState is TaskInventoryLoadState.Failed -> {
            Surface(
                color = cs.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier =
                Modifier.fillMaxWidth().linkpointPoliteStatus().testTag(
                    "contents_error_banner",
                ),
            ) {
                Row(
                    modifier =
                    Modifier.fillMaxWidth().padding(
                        horizontal = 12.dp,
                        vertical = 10.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = cs.onErrorContainer,
                    )
                    Text(
                        text = loadState.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            val _ = runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { onStatus(it, true) },
                            ) {
                                session.requestTaskInventory(selectedObject.localId)
                            }
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minHeight = 48.dp,
                            ).testTag("contents_retry"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(
                            stringResource(R.string.action_retry),
                            color = cs.onErrorContainer.copy(alpha = if (isConnected) 1f else 0.5f),
                        )
                    }
                }
            }
        }

        loadState is TaskInventoryLoadState.Loading || items == null -> {
            Text(
                stringResource(R.string.world_build_studio_loading_object_contents_from_simulator),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }

        items.isEmpty() -> {
            Text(
                stringResource(R.string.world_build_studio_object_contains_no_items),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }

        else -> {
            for (item in items) {
                val runStatus = if (item.isScript) scriptStatusMap[objId to item.itemId] else null
                val scriptStartedMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_started_status, item.name)
                } else {
                    ""
                }
                val scriptStoppedMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_stopped_status, item.name)
                } else {
                    ""
                }
                val scriptResetMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_reset_status, item.name)
                } else {
                    ""
                }
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier =
                        Modifier.fillMaxWidth().padding(
                            horizontal = 10.dp,
                            vertical = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            Icon(
                                imageVector =
                                if (item.isScript) {
                                    Icons.Filled.Code
                                } else {
                                    Icons.Filled.Description
                                },
                                contentDescription = item.typeLabel,
                                tint = if (item.isScript) cs.primary else cs.onSurfaceVariant,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val runSuffix = when {
                                    !item.isScript -> ""
                                    runStatus == null -> " · " + if (isConnected) checkingLabel else unknownLabel
                                    else -> " · " + if (runStatus.running) runningLabel else stoppedLabel
                                }
                                Text(
                                    "${item.typeLabel}$runSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (item.isScript) {
                                val isStatusKnown = runStatus != null
                                val isScriptRunning = runStatus?.running == true
                                val canEditScript = ObjectPermissionsLogic.canModifyTaskItem(
                                    inspectInfo = inspectInfo,
                                    item = item,
                                    agentId = session.selfId,
                                    activeGroupId = activeGroupId,
                                )
                                ThemedIconButton(
                                    enabled = canMutateContents && objId != null && isStatusKnown,
                                    onClick = {
                                        if (!isStatusKnown) return@ThemedIconButton
                                        if (!canModify) {
                                            onStatus(readOnlyMsg, true)
                                            return@ThemedIconButton
                                        }
                                        val targetObjectId = objId ?: return@ThemedIconButton
                                        val nextRunning = !isScriptRunning
                                        try {
                                            if (runConnectedSessionAction(
                                                    session = session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { onStatus(it, true) },
                                                ) {
                                                    session.setScriptRunning(targetObjectId, item.itemId, nextRunning)
                                                }
                                            ) {
                                                onStatus(
                                                    if (nextRunning) scriptStartedMsg else scriptStoppedMsg,
                                                    false,
                                                )
                                            }
                                        } catch (e: IllegalArgumentException) {
                                            onStatus(e.message ?: readOnlyMsg, true)
                                        }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minWidth = 48.dp,
                                            minHeight = 48.dp,
                                        ).testTag("contents_script_toggle_running"),
                                ) {
                                    Icon(
                                        imageVector = when {
                                            !isStatusKnown -> Icons.Filled.HourglassEmpty
                                            isScriptRunning -> Icons.Filled.Stop
                                            else -> Icons.Filled.PlayArrow
                                        },
                                        contentDescription = when {
                                            !isStatusKnown -> if (isConnected) checkingContentDesc else unknownContentDesc
                                            isScriptRunning -> stopScriptContentDesc
                                            else -> runScriptContentDesc
                                        },
                                        tint = when {
                                            !isStatusKnown -> cs.onSurfaceVariant
                                            isScriptRunning -> cs.error
                                            else -> cs.primary
                                        },
                                    )
                                }
                                ThemedIconButton(
                                    enabled = canMutateContents && objId != null,
                                    onClick = {
                                        if (!canModify) {
                                            onStatus(readOnlyMsg, true)
                                            return@ThemedIconButton
                                        }
                                        val targetObjectId = objId ?: return@ThemedIconButton
                                        try {
                                            if (runConnectedSessionAction(
                                                    session = session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { onStatus(it, true) },
                                                ) {
                                                    session.resetScript(targetObjectId, item.itemId)
                                                }
                                            ) {
                                                onStatus(scriptResetMsg, false)
                                            }
                                        } catch (e: IllegalArgumentException) {
                                            onStatus(e.message ?: readOnlyMsg, true)
                                        }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minWidth = 48.dp,
                                            minHeight = 48.dp,
                                        ).testTag("contents_script_reset"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = resetScriptContentDesc,
                                        tint = cs.primary,
                                    )
                                }
                                ThemedButton(
                                    onClick = { onEditScript(item) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minHeight = 48.dp,
                                        ).testTag("contents_edit_script"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(
                                        stringResource(
                                            if (canEditScript) {
                                                R.string.world_build_studio_edit
                                            } else {
                                                R.string.world_build_studio_inspect
                                            },
                                        ),
                                    )
                                }
                            } else if (item.isNotecard) {
                                ThemedButton(
                                    onClick = { onViewNotecard(item) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minHeight = 48.dp,
                                        ).testTag("contents_read_notecard"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) { Text(stringResource(R.string.world_build_studio_read)) }
                            }
                            ThemedIconButton(
                                enabled = isConnected,
                                onClick = {
                                    if (!session.isConnected()) {
                                        onStatus(disconnectedMsg, true)
                                        return@ThemedIconButton
                                    }
                                    scope.launch {
                                        val copyResult = runCatching {
                                            host.copyTaskItemToInventory(selectedObject, item)
                                        }
                                        val err = copyResult.exceptionOrNull()
                                        if (err is CancellationException) throw err
                                        if (err != null) {
                                            onStatus(
                                                if (err is IllegalStateException && !session.isConnected()) {
                                                    disconnectedMsg
                                                } else {
                                                    err.message ?: resources.getString(R.string.world_build_studio_copy_to_inventory_failed, item.name)
                                                },
                                                true,
                                            )
                                        } else {
                                            handleTaskItemCopyOutcome(
                                                outcome = copyResult.getOrThrow(),
                                                itemName = item.name,
                                                context = context,
                                                onStatus = onStatus,
                                            )
                                        }
                                    }
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minWidth = 48.dp,
                                        minHeight = 48.dp,
                                    ).testTag("contents_copy_item"),
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = stringResource(R.string.world_build_copy_to_inventory_cd),
                                    tint = cs.primary,
                                )
                            }
                            ThemedIconButton(
                                enabled = canMutateContents,
                                onClick = { onRequestDeleteItem(item) },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minWidth = 48.dp,
                                        minHeight = 48.dp,
                                    ).testTag("contents_delete_item"),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.world_build_remove_item_cd),
                                    tint = cs.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    BuildStudioBulkScriptConfirmDialog(
        pendingBulkScriptAction = pendingBulkScriptAction,
        onPendingBulkScriptActionChange = { pendingBulkScriptAction = it },
        scriptItems = scriptItems,
        objId = objId,
        boxName = boxName,
        canModify = canModify,
        readOnlyMsg = readOnlyMsg,
        session = session,
        disconnectedMsg = disconnectedMsg,
        onStatus = onStatus,
    )
}

@Composable
private fun BuildStudioBulkScriptConfirmDialog(
    pendingBulkScriptAction: BulkScriptAction?,
    onPendingBulkScriptActionChange: (BulkScriptAction?) -> Unit,
    scriptItems: List<TaskInventoryItem>,
    objId: UUID?,
    boxName: String,
    canModify: Boolean,
    readOnlyMsg: String,
    session: ViewerSession,
    disconnectedMsg: String,
    onStatus: (String, Boolean) -> Unit,
) {
    val bulkAction = pendingBulkScriptAction
    if (bulkAction != null && scriptItems.isNotEmpty() && objId != null) {
        val count = scriptItems.size
        val title = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> stringResource(R.string.world_build_studio_scripts_reset_all_confirm_title)
            BulkScriptAction.STOP_ALL -> stringResource(R.string.world_build_studio_scripts_stop_all_confirm_title)
        }
        val message = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_reset_all_confirm_message,
                count,
                count,
                boxName,
            )

            BulkScriptAction.STOP_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_stop_all_confirm_message,
                count,
                count,
                boxName,
            )
        }
        val confirmLabel = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> stringResource(R.string.world_build_studio_scripts_reset_all)
            BulkScriptAction.STOP_ALL -> stringResource(R.string.world_build_studio_scripts_stop_all)
        }
        val statusMsg = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_reset_all_status,
                count,
                count,
                boxName,
            )

            BulkScriptAction.STOP_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_stop_all_status,
                count,
                count,
                boxName,
            )
        }
        ConfirmDestructiveDialog(
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            onConfirm = {
                onPendingBulkScriptActionChange(null)
                if (!canModify) {
                    onStatus(readOnlyMsg, true)
                } else {
                    try {
                        if (runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { onStatus(it, true) },
                            ) {
                                for (script in scriptItems) {
                                    when (bulkAction) {
                                        BulkScriptAction.RESET_ALL -> session.resetScript(objId, script.itemId)
                                        BulkScriptAction.STOP_ALL -> session.setScriptRunning(objId, script.itemId, running = false)
                                    }
                                }
                            }
                        ) {
                            onStatus(statusMsg, false)
                        }
                    } catch (e: IllegalArgumentException) {
                        onStatus(e.message ?: readOnlyMsg, true)
                    }
                }
            },
            onDismiss = { onPendingBulkScriptActionChange(null) },
            confirmTestTag = "contents_scripts_confirm_action",
            dismissTestTag = "contents_scripts_dismiss_action",
        )
    }
}

private fun handleTaskItemCopyOutcome(
    outcome: TaskItemCopyResult,
    itemName: String,
    context: Context,
    onStatus: (String, Boolean) -> Unit,
) {
    when (outcome) {
        is TaskItemCopyResult.Verified -> {
            onStatus(context.getString(R.string.world_build_studio_status_copied_to_inventory, itemName), false)
        }

        is TaskItemCopyResult.PermissionDenied -> {
            onStatus(outcome.reason.asString(context), true)
        }

        is TaskItemCopyResult.Unconfirmed -> {
            onStatus(outcome.reason.asString(context), true)
        }

        is TaskItemCopyResult.Error -> {
            onStatus(outcome.reason.asString(context), true)
        }
    }
}

@Composable
private fun BuildStudioStatusBanner(
    status: BuildStudioStatus,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (status.isError) cs.errorContainer else cs.primaryContainer
    val contentColor = if (status.isError) cs.onErrorContainer else cs.onPrimaryContainer
    val borderColor = if (status.isError) cs.error.copy(alpha = 0.25f) else cs.primary.copy(alpha = 0.25f)
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, borderColor),
        modifier =
        modifier
            .fillMaxWidth()
            .testTag(if (status.isError) "build_status_error" else "build_status_success"),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(LocalLinkpointLook.current.densityTokens.cardContentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Icon(
                imageVector = if (status.isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = contentColor,
            )
            Text(
                text = status.message,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                modifier =
                Modifier
                    .weight(1f)
                    .linkpointPoliteStatus(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioTargetFaceSelector(
    faceIdx: Int,
    faceCount: Int,
    onFaceSelect: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedSectionTitle(stringResource(R.string.world_build_section_target_face))
        Text(
            text =
            if (faceIdx < 0) {
                stringResource(R.string.world_build_studio_all_faces_count, faceCount)
            } else {
                stringResource(R.string.world_build_studio_face_selected, faceIdx)
            },
            style = MaterialTheme.typography.labelSmall,
            color = cs.primary,
            modifier = Modifier.testTag("build_target_face_summary"),
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedChip(
            selected = faceIdx < 0,
            onClick = { onFaceSelect(-1) },
            label = { Text(stringResource(R.string.world_build_studio_all_faces)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_face_all"),
        )
        for (f in 0 until faceCount) {
            ThemedChip(
                selected = faceIdx == f,
                onClick = { onFaceSelect(f) },
                label = { Text(stringResource(R.string.world_build_studio_f, f)) },
                modifier =
                Modifier
                    .defaultMinSize(
                        minWidth = 48.dp,
                        minHeight = 48.dp,
                    ).testTag("build_face_$f"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioTextureTab(
    host: ViewerHost,
    selectedObject: SimObject,
    effectiveSelectedIds: List<Long>,
    isTextureTabActive: Boolean,
    initialFaceIndex: Int,
    extendedFields: BuildStudioExtendedFields,
    historyRevision: Int,
    copiedFace: CopiedFaceParameters?,
    onCopiedFaceChange: (CopiedFaceParameters?) -> Unit,
    capabilities: Map<String, String>,
    assetDisplayNames: Map<UUID, String>,
    isConnected: Boolean,
    canModifyObject: Boolean,
    disconnectedMsg: String,
    readOnlyMsg: String,
    onOpenAssetPicker: (assetType: Int, title: String, onPicked: (UUID, String) -> Unit) -> Unit,
    onRecordTextureEdit: (BuildTextureSnapshot, BuildTextureSnapshot) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    val localTextureEntries by session.localTextures.activeEntries.collectAsState()
    var showLocalTexturePicker by remember { mutableStateOf(false) }
    var sceneVersion by remember(selectedObject.localId) { mutableLongStateOf(session.scene.version) }
    LaunchedEffect(selectedObject.localId, isTextureTabActive) {
        while (isTextureTabActive) {
            val currentVersion = session.scene.version
            if (currentVersion != sceneVersion) {
                sceneVersion = currentVersion
            }
            delay(250L)
        }
    }
    val liveObject =
        remember(selectedObject, sceneVersion) {
            session.scene.get(selectedObject.localId) ?: selectedObject
        }
    val faceCount =
        remember(
            liveObject.localId,
            liveObject.params,
            liveObject.sculpt,
            liveObject.materialIds,
            liveObject.textures,
            sceneVersion,
        ) {
            val meshFaces =
                liveObject.sculpt
                    ?.takeIf { it.kind == SculptKind.MESH }
                    ?.let {
                        host.meshes
                            .peek(it.assetId)
                            ?.faces
                            ?.size
                    }
            liveObject.resolvedFaceCount(meshFaces)
        }
    val te = remember(extendedFields.textureSnapshot) {
        extendedFields.textureSnapshot.toTextureEntry()
    }
    var faceIdx by remember(
        liveObject.localId,
        initialFaceIndex,
    ) { mutableIntStateOf(initialFaceIndex) }
    LaunchedEffect(liveObject.localId, faceCount) {
        if (faceIdx >= faceCount) {
            faceIdx = -1
        }
    }
    var textureMode by remember(liveObject.localId) { mutableStateOf(TextureEditMode.LEGACY) }
    val curFace =
        remember(liveObject.localId, faceIdx, te) {
            if (faceIdx < 0) te.default else te.face(faceIdx)
        }
    var texUuidStr by remember(
        faceIdx,
        liveObject.localId,
        historyRevision,
    ) { mutableStateOf(curFace.textureId.toString()) }
    var pickedLegacyTexName by remember(
        faceIdx,
        liveObject.localId,
        historyRevision,
    ) { mutableStateOf<String?>(null) }
    var showLegacyManualUuid by remember(faceIdx, liveObject.localId) { mutableStateOf(false) }
    var legacyTexUuidError by remember(
        faceIdx,
        liveObject.localId,
        historyRevision,
    ) { mutableStateOf<String?>(null) }
    var repU by remember(
        faceIdx,
        liveObject.localId,
        historyRevision,
    ) { mutableStateOf(LocaleFormatters.formatDecimal(curFace.repeatU, decimals = 2)) }
    var repV by remember(
        faceIdx,
        liveObject.localId,
        historyRevision,
    ) { mutableStateOf(LocaleFormatters.formatDecimal(curFace.repeatV, decimals = 2)) }
    var repUError by remember(faceIdx, liveObject.localId, historyRevision) { mutableStateOf<String?>(null) }
    var repVError by remember(faceIdx, liveObject.localId, historyRevision) { mutableStateOf<String?>(null) }
    var offU by remember(faceIdx, liveObject.localId, historyRevision) { mutableFloatStateOf(curFace.offsetU) }
    var offV by remember(faceIdx, liveObject.localId, historyRevision) { mutableFloatStateOf(curFace.offsetV) }
    var rotationDeg by remember(faceIdx, liveObject.localId, curFace.rotation, historyRevision) {
        mutableFloatStateOf(BuildStudioTextureLogic.radiansToNormalizedDegrees(curFace.rotation))
    }
    var glow by remember(faceIdx, liveObject.localId, historyRevision) { mutableFloatStateOf(curFace.glow) }
    var fullbright by remember(faceIdx, liveObject.localId, historyRevision) { mutableStateOf(curFace.fullbright) }
    var texGen by remember(faceIdx, liveObject.localId, historyRevision) { mutableIntStateOf(curFace.texGen) }
    var shininess by remember(faceIdx, liveObject.localId, historyRevision) { mutableIntStateOf(curFace.shininess) }
    var bumpiness by remember(faceIdx, liveObject.localId, historyRevision) { mutableIntStateOf(curFace.bumpiness) }
    var tintR by remember(faceIdx, liveObject.localId, historyRevision) {
        mutableFloatStateOf(curFace.color.getOrNull(0) ?: 1f)
    }
    var tintG by remember(faceIdx, liveObject.localId, historyRevision) {
        mutableFloatStateOf(curFace.color.getOrNull(1) ?: 1f)
    }
    var tintB by remember(faceIdx, liveObject.localId, historyRevision) {
        mutableFloatStateOf(curFace.color.getOrNull(2) ?: 1f)
    }
    var alpha by remember(faceIdx, liveObject.localId, historyRevision) {
        mutableFloatStateOf(curFace.color.getOrNull(3) ?: 1f)
    }

    val pickTextureTitle = stringResource(R.string.world_build_studio_picker_title_texture)
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)
    val invalidNumberMsg = stringResource(R.string.world_build_studio_invalid_number_error)
    val fixInvalidNumbersStatus =
        stringResource(R.string.world_build_studio_fix_invalid_numbers_status)
    val faceCopiedStatus = stringResource(R.string.world_build_studio_face_copied_status)
    val facePastedStatus = stringResource(R.string.world_build_studio_face_pasted_status)

    BuildStudioTargetFaceSelector(
        faceIdx = faceIdx,
        faceCount = faceCount,
        onFaceSelect = { faceIdx = it },
    )

    TextureModeToggle(
        mode = textureMode,
        onModeChange = { textureMode = it },
    )

    when (textureMode) {
        TextureEditMode.LEGACY -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                ThemedButton(
                    onClick = {
                        val sourceFace = curFace.copy(
                            textureId = BuildStudioTextureLogic.parseRequiredUuid(texUuidStr) ?: curFace.textureId,
                            color = floatArrayOf(tintR, tintG, tintB, alpha),
                            repeatU = LocaleFormatters.parseDecimalFloat(repU) ?: curFace.repeatU,
                            repeatV = LocaleFormatters.parseDecimalFloat(repV) ?: curFace.repeatV,
                            glow = glow,
                            offsetU = offU,
                            offsetV = offV,
                            rotation = BuildStudioTextureLogic.degreesToRadians(rotationDeg),
                            fullbright = fullbright,
                            bumpiness = bumpiness,
                            shininess = shininess,
                            texGen = texGen,
                        )
                        onCopiedFaceChange(BuildStudioTextureLogic.copyFaceParameters(sourceFace))
                        onStatus(faceCopiedStatus, false)
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_copy_face"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_build_studio_copy_face),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                ThemedButton(
                    enabled = copiedFace != null,
                    onClick = {
                        val clipboard = copiedFace ?: return@ThemedButton
                        val pasted = BuildStudioTextureLogic.pasteFaceParameters(curFace, clipboard)
                        texUuidStr = pasted.textureId.toString()
                        pickedLegacyTexName = null
                        legacyTexUuidError = null
                        repU = LocaleFormatters.formatDecimal(pasted.repeatU, decimals = 2)
                        repV = LocaleFormatters.formatDecimal(pasted.repeatV, decimals = 2)
                        repUError = null
                        repVError = null
                        offU = pasted.offsetU
                        offV = pasted.offsetV
                        rotationDeg = BuildStudioTextureLogic.radiansToNormalizedDegrees(pasted.rotation)
                        glow = pasted.glow
                        fullbright = pasted.fullbright
                        tintR = pasted.color.getOrNull(0) ?: 1f
                        tintG = pasted.color.getOrNull(1) ?: 1f
                        tintB = pasted.color.getOrNull(2) ?: 1f
                        alpha = pasted.color.getOrNull(3) ?: 1f
                        texGen = pasted.texGen
                        shininess = pasted.shininess
                        bumpiness = pasted.bumpiness
                        onStatus(facePastedStatus, false)
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_paste_face"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentPaste,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_build_studio_paste_face),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            BuildStudioLegacyTextureCard(
                host = host,
                texUuidStr = texUuidStr,
                pickedLegacyTexName = pickedLegacyTexName,
                assetDisplayNames = assetDisplayNames,
                localTextureEntries = localTextureEntries,
                showLegacyManualUuid = showLegacyManualUuid,
                legacyTexUuidError = legacyTexUuidError,
                onToggleManualUuid = { showLegacyManualUuid = !showLegacyManualUuid },
                onManualUuidChange = {
                    texUuidStr = it.trim()
                    pickedLegacyTexName = null
                    legacyTexUuidError = null
                },
                onBrowseInventory = {
                    onOpenAssetPicker(
                        InventoryActionLogic.ASSET_TEXTURE,
                        pickTextureTitle,
                    ) { assetId, itemName ->
                        texUuidStr = assetId.toString()
                        pickedLegacyTexName = itemName
                        legacyTexUuidError = null
                    }
                },
                onOpenLocalTexturePicker = { showLocalTexturePicker = true },
                onPromoteLocalTexture = { localId ->
                    host.promoteLocalTextureToUpload(localId)
                    onClose()
                },
                onRevertLocalTexture = {
                    session.clearLocalTextureOverride(liveObject.localId, faceIdx)
                    val restoredUuid = session.scene.get(liveObject.localId)
                        ?.textures
                        ?.let { entry ->
                            if (faceIdx < 0) entry.default.textureId else entry.face(faceIdx).textureId
                        }
                    if (restoredUuid != null) {
                        texUuidStr = restoredUuid.toString()
                    }
                    pickedLegacyTexName = null
                    sceneVersion = session.scene.version
                    onStatus(
                        resources.getString(R.string.world_build_studio_local_texture_reverted_status),
                        false,
                    )
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                ThemedTextField(
                    repU,
                    {
                        repU = it
                        repUError = null
                    },
                    label = {
                        Text(stringResource(R.string.world_build_studio_repeat_u))
                    },
                    isError = repUError != null,
                    errorMessage = repUError,
                    singleLine = true,
                    keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                    ),
                    modifier =
                    Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("build_repeat_u"),
                )
                ThemedTextField(
                    repV,
                    {
                        repV = it
                        repVError = null
                    },
                    label = {
                        Text(stringResource(R.string.world_build_studio_repeat_v))
                    },
                    isError = repVError != null,
                    errorMessage = repVError,
                    singleLine = true,
                    keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                    ),
                    modifier =
                    Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("build_repeat_v"),
                )
                ThemedButton(
                    onClick = {
                        texUuidStr = FaceAppearance.BLANK_ID.toString()
                        pickedLegacyTexName = "Blank Texture"
                        legacyTexUuidError = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) { Text(stringResource(R.string.world_build_studio_blank)) }
            }
            ShapeSlider(stringResource(R.string.world_build_studio_offset_u), offU, -1f..1f) { offU = it }
            ShapeSlider(stringResource(R.string.world_build_studio_offset_v), offV, -1f..1f) { offV = it }
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_rotation),
                value = rotationDeg.coerceIn(-180f, 180f),
                onValueChange = { rotationDeg = it },
                valueRange = -180f..180f,
                unit = SliderValueUnit.DEGREES,
                modifier = Modifier.testTag("build_legacy_rotation"),
            )
            ShapeSlider(stringResource(R.string.world_build_studio_glow), glow, 0f..1f) { glow = it }
            ShapeSlider(stringResource(R.string.world_build_studio_red), tintR, 0f..1f) { tintR = it }
            ShapeSlider(stringResource(R.string.world_build_studio_green), tintG, 0f..1f) { tintG = it }
            ShapeSlider(stringResource(R.string.world_build_studio_blue), tintB, 0f..1f) { tintB = it }
            ShapeSlider(stringResource(R.string.world_build_studio_opacity), alpha, 0f..1f) { alpha = it }
            FlagToggle(stringResource(R.string.world_build_studio_fullbright), fullbright) { fullbright = it }
            ThemedSectionTitle(stringResource(R.string.world_build_studio_mapping))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                for (option in LegacyMappingOption.entries) {
                    ThemedChip(
                        selected = (texGen and FaceAppearance.TEM_TEX_GEN_MASK) == option.wireValue,
                        onClick = { texGen = option.wireValue },
                        label = { Text(stringResource(option.labelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_legacy_mapping_${option.testTagSuffix}"),
                    )
                }
            }
            BuildStudioPlanarAlignButton(
                session = session,
                liveObject = liveObject,
                effectiveSelectedIds = effectiveSelectedIds,
                faceIdx = faceIdx,
                texGen = texGen,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                extendedFields = extendedFields,
                onRecordTextureEdit = onRecordTextureEdit,
                onApplyAlignedFace = { updatedFace ->
                    repU = LocaleFormatters.formatDecimal(updatedFace.repeatU, decimals = 2)
                    repV = LocaleFormatters.formatDecimal(updatedFace.repeatV, decimals = 2)
                    offU = updatedFace.offsetU
                    offV = updatedFace.offsetV
                    rotationDeg = BuildStudioTextureLogic.radiansToNormalizedDegrees(updatedFace.rotation)
                },
                onStatus = onStatus,
            )
            BuildStudioLegacySurfaceFinishSection(
                faceIdx = faceIdx,
                objectLocalId = liveObject.localId,
                historyRevision = historyRevision,
                shininess = shininess,
                bumpiness = bumpiness,
                onShininessChange = { shininess = it },
                onBumpinessChange = { bumpiness = it },
            )
            ThemedButton(
                enabled = isConnected,
                onClick = {
                    val parsedTex = BuildStudioTextureLogic.parseRequiredUuid(texUuidStr)
                    val parsedRepU = LocaleFormatters.parseDecimalFloat(repU)
                    val parsedRepV = LocaleFormatters.parseDecimalFloat(repV)
                    repUError = if (parsedRepU == null) invalidNumberMsg else null
                    repVError = if (parsedRepV == null) invalidNumberMsg else null
                    if (parsedTex == null) {
                        legacyTexUuidError = invalidUuidMsg
                        showLegacyManualUuid = true
                        onStatus(resources.getString(R.string.world_build_studio_status_invalid_texture_uuid, invalidUuidMsg), true)
                        return@ThemedButton
                    }
                    legacyTexUuidError = null
                    if (parsedRepU == null || parsedRepV == null) {
                        onStatus(fixInvalidNumbersStatus, true)
                        return@ThemedButton
                    }
                    val updatedTe =
                        buildUpdatedLegacyTextureEntry(
                            te = te,
                            faceIdx = faceIdx,
                            curFace = curFace,
                            textureId = parsedTex,
                            color = floatArrayOf(tintR, tintG, tintB, alpha),
                            repeatU = parsedRepU,
                            repeatV = parsedRepV,
                            glow = glow,
                            offsetU = offU,
                            offsetV = offV,
                            rotationDeg = rotationDeg,
                            fullbright = fullbright,
                            bumpiness = bumpiness,
                            shininess = shininess,
                            texGen = texGen,
                        )
                    applyLegacyTextureEntryUpdate(
                        session = session,
                        localId = liveObject.localId,
                        updatedTe = updatedTe,
                        extendedFields = extendedFields,
                        disconnectedMsg = disconnectedMsg,
                        updatedStatusMsg = resources.getString(R.string.world_build_studio_status_updated_texture),
                        onRecordTextureEdit = onRecordTextureEdit,
                        onStatus = onStatus,
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_apply_texture"),
            ) { Text(stringResource(R.string.world_build_studio_apply_texture_color)) }
        }

        TextureEditMode.PBR -> {
            BuildStudioPbrSection(
                host = host,
                liveObject = liveObject,
                faceIdx = faceIdx,
                faceCount = faceCount,
                sceneVersion = sceneVersion,
                capabilities = capabilities,
                assetDisplayNames = assetDisplayNames,
                isConnected = isConnected,
                disconnectedMsg = disconnectedMsg,
                onOpenAssetPicker = onOpenAssetPicker,
                onStatus = onStatus,
                onSceneVersionRefresh = { sceneVersion = session.scene.version },
            )
        }

        TextureEditMode.MEDIA -> {
            BuildStudioMediaSection(
                host = host,
                liveObject = liveObject,
                faceIdx = faceIdx,
                faceCount = faceCount,
                textureEntry = te,
                capabilities = capabilities,
                isConnected = isConnected,
                canModifyObject = canModifyObject,
                disconnectedMsg = disconnectedMsg,
                readOnlyMsg = readOnlyMsg,
                onTextureEntryUpdated = { prevTe, nextTe ->
                    val prevSnap = BuildTextureSnapshot.from(prevTe)
                    val nextSnap = BuildTextureSnapshot.from(nextTe)
                    extendedFields.textureSnapshot = nextSnap
                    onRecordTextureEdit(prevSnap, nextSnap)
                },
                onStatus = onStatus,
                onSceneVersionRefresh = { sceneVersion = session.scene.version },
            )
        }
    }

    if (showLocalTexturePicker) {
        BuildStudioLocalTexturePickerHost(
            host = host,
            liveObjectLocalId = liveObject.localId,
            faceIdx = faceIdx,
            onApplied = { entry ->
                texUuidStr = entry.id.toString()
                pickedLegacyTexName = entry.displayName
                legacyTexUuidError = null
                sceneVersion = session.scene.version
                showLocalTexturePicker = false
            },
            onStatus = onStatus,
            onPromoteToUpload = { localId ->
                showLocalTexturePicker = false
                host.promoteLocalTextureToUpload(localId)
                onClose()
            },
            onDismiss = { showLocalTexturePicker = false },
        )
    }
}

private fun buildUpdatedLegacyTextureEntry(
    te: TextureEntry,
    faceIdx: Int,
    curFace: FaceAppearance,
    textureId: UUID,
    color: FloatArray,
    repeatU: Float,
    repeatV: Float,
    glow: Float,
    offsetU: Float,
    offsetV: Float,
    rotationDeg: Float,
    fullbright: Boolean,
    bumpiness: Int,
    shininess: Int,
    texGen: Int,
): TextureEntry {
    val updatedFace =
        curFace.copy(
            textureId = textureId,
            color = color,
            repeatU = repeatU,
            repeatV = repeatV,
            glow = glow,
            offsetU = offsetU,
            offsetV = offsetV,
            rotation = BuildStudioTextureLogic.degreesToRadians(rotationDeg),
            fullbright = fullbright,
            bumpiness = bumpiness,
            shininess = shininess,
            texGen = texGen,
        )
    return BuildStudioTextureLogic.applyLegacyFaceToEntry(
        entry = te,
        faceIdx = faceIdx,
        updatedFace = updatedFace,
    )
}

private fun applyLegacyTextureEntryUpdate(
    session: app.linkpoint.core.ViewerSession,
    localId: Long,
    updatedTe: TextureEntry,
    extendedFields: BuildStudioExtendedFields,
    disconnectedMsg: String,
    updatedStatusMsg: String,
    onRecordTextureEdit: (BuildTextureSnapshot, BuildTextureSnapshot) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    if (runConnectedSessionAction(
            session = session,
            disconnectedMessage = disconnectedMsg,
            onDisconnected = { onStatus(it, true) },
        ) {
            session.updateObjectTextureEntry(localId, updatedTe)
        }
    ) {
        val prevTex = extendedFields.textureSnapshot
        val nextTex = BuildTextureSnapshot.from(updatedTe)
        extendedFields.textureSnapshot = nextTex
        onRecordTextureEdit(prevTex, nextTex)
        onStatus(updatedStatusMsg, false)
    }
}

@Composable
private fun BuildStudioLegacySurfaceFinishSection(
    faceIdx: Int,
    objectLocalId: Long,
    historyRevision: Int,
    shininess: Int,
    bumpiness: Int,
    onShininessChange: (Int) -> Unit,
    onBumpinessChange: (Int) -> Unit,
) {
    var bumpinessMenuExpanded by remember(faceIdx, objectLocalId, historyRevision) { mutableStateOf(false) }
    val density = LocalLinkpointLook.current.densityTokens
    ThemedSectionTitle(stringResource(R.string.world_build_studio_shininess))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        for (option in LegacyShininessOption.entries) {
            ThemedChip(
                selected = (shininess and FaceAppearance.TEM_SHINY_MASK) == option.wireValue,
                onClick = { onShininessChange(option.wireValue) },
                label = { Text(stringResource(option.labelRes)) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("build_legacy_shininess_${option.testTagSuffix}"),
            )
        }
    }
    ThemedSectionTitle(stringResource(R.string.world_build_studio_bumpiness))
    Box(modifier = Modifier.fillMaxWidth()) {
        val selectedBumpOption = LegacyBumpinessOption.fromWireValue(bumpiness)
        val bumpLabel = if (selectedBumpOption != null) {
            stringResource(selectedBumpOption.labelRes)
        } else {
            stringResource(
                R.string.world_build_studio_bumpiness_custom,
                bumpiness and FaceAppearance.TEM_BUMP_MASK,
            )
        }
        ThemedButton(
            onClick = { bumpinessMenuExpanded = true },
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("build_legacy_bumpiness_selector"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = bumpLabel)
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                )
            }
        }
        ThemedDropdownMenu(
            expanded = bumpinessMenuExpanded,
            onDismissRequest = { bumpinessMenuExpanded = false },
        ) {
            for (option in LegacyBumpinessOption.entries) {
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(option.labelRes)) },
                    onClick = {
                        onBumpinessChange(option.wireValue)
                        bumpinessMenuExpanded = false
                    },
                    modifier = Modifier.testTag("build_legacy_bumpiness_${option.testTagSuffix}"),
                )
            }
        }
    }
}

@Composable
private fun BuildStudioLocalTexturePickerHost(
    host: ViewerHost,
    liveObjectLocalId: Long,
    faceIdx: Int,
    onApplied: (app.linkpoint.core.image.LocalTextureEntry) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onPromoteToUpload: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val resources = LocalContext.current.resources
    LocalTexturePickerSheet(
        host = host,
        onApplyLocalTexture = { entry ->
            val applied = host.session.applyLocalTextureOverride(liveObjectLocalId, faceIdx, entry.id)
            if (applied) {
                onApplied(entry)
                onStatus(
                    resources.getString(R.string.world_build_studio_local_texture_applied_status, entry.displayName),
                    false,
                )
            } else {
                onStatus(
                    resources.getString(R.string.world_build_studio_local_texture_apply_failed),
                    true,
                )
            }
            applied
        },
        onPromoteToUpload = onPromoteToUpload,
        onDismiss = onDismiss,
    )
}

@Composable
private fun BuildStudioLegacyTextureCard(
    host: ViewerHost,
    texUuidStr: String,
    pickedLegacyTexName: String?,
    assetDisplayNames: Map<UUID, String>,
    localTextureEntries: List<app.linkpoint.core.image.LocalTextureEntry>,
    showLegacyManualUuid: Boolean,
    legacyTexUuidError: String?,
    onToggleManualUuid: () -> Unit,
    onManualUuidChange: (String) -> Unit,
    onBrowseInventory: () -> Unit,
    onOpenLocalTexturePicker: () -> Unit,
    onPromoteLocalTexture: (UUID) -> Unit,
    onRevertLocalTexture: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val parsedLegacyUuid =
        remember(texUuidStr) {
            BuildStudioTextureLogic.parseRequiredUuid(texUuidStr)
        }
    val isLocalLegacyTexture =
        remember(parsedLegacyUuid) {
            parsedLegacyUuid != null && LocalTextureRegistry.isLocalTextureId(parsedLegacyUuid)
        }
    val activeLocalEntry =
        remember(parsedLegacyUuid, localTextureEntries) {
            parsedLegacyUuid?.let { id -> localTextureEntries.firstOrNull { it.id == id } }
        }
    val resolvedLegacyName =
        remember(assetDisplayNames, parsedLegacyUuid, pickedLegacyTexName, activeLocalEntry) {
            activeLocalEntry?.displayName
                ?: pickedLegacyTexName
                ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                    assetDisplayNames,
                    parsedLegacyUuid,
                )
        }
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(
            1.dp,
            if (isLocalLegacyTexture) cs.tertiary.copy(alpha = 0.65f) else cs.outlineVariant.copy(alpha = 0.45f),
        ),
        modifier = Modifier.fillMaxWidth().testTag("build_legacy_texture_card"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = if (isLocalLegacyTexture) cs.tertiary else cs.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text =
                        resolvedLegacyName
                            ?: if (texUuidStr.isBlank()) {
                                stringResource(
                                    R.string.world_build_studio_no_asset_selected,
                                )
                            } else {
                                stringResource(R.string.world_build_studio_custom_uuid)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("build_legacy_tex_name"),
                    )
                    ThemedButton(
                        onClick = onToggleManualUuid,
                        variant = ThemedButtonVariant.TEXT,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_legacy_manual_uuid_toggle"),
                    ) {
                        Text(
                            stringResource(
                                if (showLegacyManualUuid) {
                                    R.string.world_build_studio_hide_uuid
                                } else {
                                    R.string.world_build_studio_manual_uuid
                                },
                            ),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onBrowseInventory,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_legacy_tex_browse"),
                ) {
                    Text(stringResource(R.string.world_build_studio_browse))
                }
                ThemedButton(
                    onClick = onOpenLocalTexturePicker,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_legacy_tex_local"),
                ) {
                    Text(stringResource(R.string.world_build_studio_local_texture))
                }
            }

            if (isLocalLegacyTexture && parsedLegacyUuid != null) {
                Surface(
                    color = cs.subtleContainerTint(ContainerTone.TERTIARY),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().testTag("build_local_tex_banner"),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.world_build_studio_local_texture_badge),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.tertiary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedButton(
                                onClick = { onPromoteLocalTexture(parsedLegacyUuid) },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("build_local_tex_upload"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.world_build_studio_local_texture_upload),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                            ThemedButton(
                                onClick = onRevertLocalTexture,
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("build_local_tex_revert"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Restore,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.world_build_studio_local_texture_revert),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (showLegacyManualUuid || legacyTexUuidError != null) {
                ThemedTextField(
                    value = texUuidStr,
                    onValueChange = onManualUuidChange,
                    label = {
                        Text(
                            stringResource(R.string.world_build_studio_texture_uuid),
                        )
                    },
                    isError = legacyTexUuidError != null,
                    errorMessage = legacyTexUuidError,
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("build_legacy_tex_uuid"),
                )
            }
        }
    }
}

@Composable
private fun BuildStudioPbrSection(
    host: ViewerHost,
    liveObject: SimObject,
    faceIdx: Int,
    faceCount: Int,
    sceneVersion: Long,
    capabilities: Map<String, String>,
    assetDisplayNames: Map<UUID, String>,
    isConnected: Boolean,
    disconnectedMsg: String,
    onOpenAssetPicker: (assetType: Int, title: String, onPicked: (UUID, String) -> Unit) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onSceneVersionRefresh: () -> Unit,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val hasModifyCap = remember(capabilities) { BuildStudioTextureLogic.hasModifyMaterialCapability(capabilities) }
    val capabilityUnavailableMsg = stringResource(R.string.world_build_studio_pbr_capability_unavailable)
    val pickMaterialTitle = stringResource(R.string.world_build_studio_picker_title_material)
    val pickTextureTitle = stringResource(R.string.world_build_studio_picker_title_texture)
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)
    val inspectionFaceIdx =
        remember(faceIdx, liveObject.materialIds, faceCount) {
            BuildStudioTextureLogic.resolveInspectionFaceIndex(faceIdx, liveObject.materialIds, faceCount)
        }
    val sceneFaceMaterialId =
        remember(liveObject.materialIds, inspectionFaceIdx) {
            BuildStudioTextureLogic.resolveFaceMaterialId(liveObject.materialIds, inspectionFaceIdx)
        }
    var appliedBaseMaterialOverride by remember(liveObject.localId, faceIdx, sceneFaceMaterialId) {
        mutableStateOf<UUID?>(null)
    }
    val faceMaterialId = sceneFaceMaterialId ?: appliedBaseMaterialOverride
    val faceOverride =
        remember(liveObject.localId, inspectionFaceIdx, sceneVersion) {
            session.scene.overridesFor(liveObject.localId)?.get(inspectionFaceIdx)
        }

    var fetchedBaseMaterial by remember(faceMaterialId) {
        mutableStateOf<GltfMaterial?>(faceMaterialId?.let { host.materials.peek(it) })
    }
    var loadingBaseMaterial by remember(faceMaterialId) { mutableStateOf(false) }
    val baseMaterialLoadFailedMsg = stringResource(R.string.world_build_studio_base_material_load_failed)
    LaunchedEffect(faceMaterialId) {
        val matId = faceMaterialId
        if (matId == null || matId == Llsd.NIL_UUID || matId == BLANK_MATERIAL_ASSET_ID) {
            fetchedBaseMaterial = null
            loadingBaseMaterial = false
            return@LaunchedEffect
        }
        val cached = host.materials.peek(matId)
        if (cached != null) {
            fetchedBaseMaterial = cached
            loadingBaseMaterial = false
            return@LaunchedEffect
        }
        loadingBaseMaterial = true
        val deferred = host.materials.request(matId)
        val result = deferred?.await()
        loadingBaseMaterial = false
        if (result != null) {
            result
                .onSuccess { fetchedBaseMaterial = it }
                .onFailure { err -> onStatus(err.message ?: baseMaterialLoadFailedMsg, true) }
        }
    }

    val resolvedState =
        remember(fetchedBaseMaterial, faceOverride, faceMaterialId) {
            resolveEditorState(fetchedBaseMaterial, faceOverride, faceMaterialId)
        }
    var editorState by remember(liveObject.localId, faceIdx, resolvedState) {
        mutableStateOf(resolvedState)
    }
    var pbrCommitInFlight by remember(liveObject.localId) { mutableStateOf(false) }

    var baseMatUuidStr by remember(liveObject.localId, faceIdx, faceMaterialId) {
        mutableStateOf(faceMaterialId?.toString().orEmpty())
    }
    var pickedBaseMatName by remember(liveObject.localId, faceIdx, faceMaterialId) {
        mutableStateOf<String?>(null)
    }
    var showBaseManualUuid by remember(liveObject.localId, faceIdx) { mutableStateOf(false) }
    var baseMatUuidError by remember(liveObject.localId, faceIdx) { mutableStateOf<String?>(null) }

    var metallic by remember(editorState) { mutableFloatStateOf(editorState.material.metallicFactor) }
    var roughness by remember(editorState) { mutableFloatStateOf(editorState.material.roughnessFactor) }
    var transparency by remember(editorState) { mutableFloatStateOf(editorState.transparency) }
    var baseR by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(0) { 1f }) }
    var baseG by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(1) { 1f }) }
    var baseB by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(2) { 1f }) }
    var emissiveR by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(0) { 0f }) }
    var emissiveG by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(1) { 0f }) }
    var emissiveB by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(2) { 0f }) }
    var alphaCutoff by remember(editorState) { mutableFloatStateOf(editorState.material.alphaCutoff) }

    var texBaseColorStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.BASE_COLOR]
                ?.toString()
                .orEmpty(),
        )
    }
    var texMetallicRoughnessStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.METALLIC_ROUGHNESS]
                ?.toString()
                .orEmpty(),
        )
    }
    var texNormalStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.NORMAL]
                ?.toString()
                .orEmpty(),
        )
    }
    var texEmissiveStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.EMISSIVE]
                ?.toString()
                .orEmpty(),
        )
    }

    val pbrContext = LocalContext.current
    val controlsEnabled = isConnected && BuildStudioTextureLogic.canCommitPbrEdit(editorState, hasModifyCap, pbrCommitInFlight)

    fun applyBaseMaterial(parsed: UUID) {
        if (!session.isConnected()) {
            onStatus(disconnectedMsg, true)
            return
        }
        if (!hasModifyCap) {
            onStatus(capabilityUnavailableMsg, true)
            return
        }
        val objectId = liveObject.fullId
        if (objectId == null) {
            onStatus(pbrContext.getString(R.string.world_build_studio_status_object_uuid_unavailable), true)
            return
        }
        val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
        val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount).asString(pbrContext)
        scope.launch {
            pbrCommitInFlight = true
            try {
                var queuedAny = false
                for (side in targetFaces) {
                    val queued =
                        try {
                            session.queueFaceMaterialApply(objectId, side, parsed)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                    if (queued) queuedAny = true
                }
                val flushed =
                    queuedAny &&
                        try {
                            session.flushMaterialUpdates()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                if (flushed) {
                    appliedBaseMaterialOverride = parsed
                    host.materials.request(parsed)
                    onSceneVersionRefresh()
                    onStatus(pbrContext.getString(R.string.world_build_studio_status_applied_base_material, targetLabel), false)
                } else {
                    onStatus(pbrContext.getString(R.string.world_build_studio_status_failed_base_material, targetLabel), true)
                }
            } finally {
                pbrCommitInFlight = false
            }
        }
    }

    fun commitPbrEdit(edit: MaterialEdit) {
        if (!session.isConnected()) {
            onStatus(disconnectedMsg, true)
            return
        }
        when (val plan = BuildStudioTextureLogic.preparePbrCommit(editorState, edit, hasModifyCap, pbrCommitInFlight)) {
            is PbrCommitPlan.Blocked -> {
                if (plan.reason == PbrBlockReason.MISSING_CAPABILITY) {
                    onStatus(capabilityUnavailableMsg, true)
                }
                return
            }

            is PbrCommitPlan.Ready -> {
                val objectId = liveObject.fullId
                if (objectId == null) {
                    onStatus(pbrContext.getString(R.string.world_build_studio_status_object_uuid_unavailable), true)
                    return
                }
                val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
                val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount).asString(pbrContext)
                val previousState = editorState
                editorState = plan.nextState
                scope.launch {
                    pbrCommitInFlight = true
                    try {
                        val succeeded =
                            try {
                                session.commitFacesMaterialEdit(objectId, targetFaces, plan.document)
                            } catch (e: CancellationException) {
                                editorState = previousState
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        editorState =
                            BuildStudioTextureLogic.resolvePbrCommitOutcome(
                                previousState = previousState,
                                nextState = plan.nextState,
                                succeeded = succeeded,
                            )
                        if (succeeded) {
                            onSceneVersionRefresh()
                            onStatus(pbrContext.getString(R.string.world_build_studio_status_committed_pbr_override, targetLabel), false)
                        } else {
                            onStatus(pbrContext.getString(R.string.world_build_studio_status_commit_pbr_failed, targetLabel), true)
                        }
                    } finally {
                        pbrCommitInFlight = false
                    }
                }
            }
        }
    }

    if (!hasModifyCap) {
        Surface(
            color = cs.errorContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().testTag("build_pbr_cap_unavailable"),
        ) {
            Text(
                text = capabilityUnavailableMsg,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onErrorContainer,
                modifier = Modifier.padding(10.dp).linkpointPoliteStatus(),
            )
        }
    }

    // Base Material Card
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("build_pbr_base_card"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.world_build_studio_pbr_base_material),
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                )
                val isActiveBadge =
                    editorState.faceState == MaterialFaceState.OVERRIDE ||
                        editorState.faceState == MaterialFaceState.BASE_ONLY
                Surface(
                    color = if (isActiveBadge) cs.primaryContainer.copy(alpha = 0.18f) else cs.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.extraSmall,
                    border =
                    BorderStroke(
                        1.dp,
                        if (isActiveBadge) {
                            cs.primaryContainer.copy(
                                alpha = 0.5f,
                            )
                        } else {
                            cs.outlineVariant.copy(alpha = 0.5f)
                        },
                    ),
                    modifier = Modifier.testTag("build_pbr_face_state"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isActiveBadge) cs.primary else cs.onSurfaceVariant),
                        )
                        Text(
                            text = stringResource(BuildStudioTextureLogic.faceStateLabelRes(editorState.faceState)),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isActiveBadge) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                }
            }

            if (loadingBaseMaterial) {
                Text(
                    text = stringResource(R.string.world_build_studio_pbr_loading_base),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            val resolvedBaseName =
                remember(assetDisplayNames, baseMatUuidStr, pickedBaseMatName) {
                    pickedBaseMatName
                        ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                            assetDisplayNames,
                            BuildStudioTextureLogic.parseRequiredUuid(baseMatUuidStr),
                        )
                }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.Layers,
                    contentDescription = null,
                    tint = cs.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text =
                        resolvedBaseName
                            ?: if (baseMatUuidStr.isBlank()) {
                                stringResource(R.string.world_build_studio_no_asset_selected)
                            } else {
                                stringResource(R.string.world_build_studio_custom_uuid)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("build_pbr_base_name"),
                    )
                    ThemedButton(
                        onClick = { showBaseManualUuid = !showBaseManualUuid },
                        variant = ThemedButtonVariant.TEXT,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_pbr_base_manual_toggle"),
                    ) {
                        Text(
                            stringResource(
                                if (showBaseManualUuid) {
                                    R.string.world_build_studio_hide_uuid
                                } else {
                                    R.string.world_build_studio_manual_uuid
                                },
                            ),
                        )
                    }
                }
                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        onOpenAssetPicker(InventoryActionLogic.ASSET_MATERIAL, pickMaterialTitle) { assetId, itemName ->
                            baseMatUuidStr = assetId.toString()
                            pickedBaseMatName = itemName
                            baseMatUuidError = null
                            applyBaseMaterial(assetId)
                        }
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_base_browse"),
                ) {
                    Text(stringResource(R.string.world_build_studio_browse))
                }
            }

            if (showBaseManualUuid || baseMatUuidError != null) {
                ThemedTextField(
                    value = baseMatUuidStr,
                    onValueChange = {
                        baseMatUuidStr = it.trim()
                        pickedBaseMatName = null
                        baseMatUuidError = null
                    },
                    label = { Text(stringResource(R.string.world_build_studio_pbr_base_material_uuid)) },
                    isError = baseMatUuidError != null,
                    errorMessage = baseMatUuidError,
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("build_pbr_base_uuid"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    onClick = {
                        val parsed = BuildStudioTextureLogic.parseRequiredUuid(baseMatUuidStr)
                        if (parsed == null) {
                            baseMatUuidError = invalidUuidMsg
                            showBaseManualUuid = true
                            onStatus(pbrContext.getString(R.string.world_build_studio_status_enter_valid_base_material_uuid), true)
                            return@ThemedButton
                        }
                        baseMatUuidError = null
                        applyBaseMaterial(parsed)
                    },
                    modifier =
                    Modifier
                        .weight(
                            1f,
                        ).defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_apply_material"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_apply_material))
                }

                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        if (!session.isConnected()) {
                            onStatus(disconnectedMsg, true)
                            return@ThemedButton
                        }
                        if (!hasModifyCap) {
                            onStatus(capabilityUnavailableMsg, true)
                            return@ThemedButton
                        }
                        val objectId = liveObject.fullId
                        if (objectId == null) {
                            onStatus(pbrContext.getString(R.string.world_build_studio_status_object_uuid_unavailable), true)
                            return@ThemedButton
                        }
                        val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
                        val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount).asString(pbrContext)
                        scope.launch {
                            pbrCommitInFlight = true
                            try {
                                var queuedAny = false
                                for (side in targetFaces) {
                                    val queued =
                                        try {
                                            session.queueFaceMaterialApply(objectId, side, Llsd.NIL_UUID)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                    if (queued) queuedAny = true
                                }
                                val flushed =
                                    queuedAny &&
                                        try {
                                            session.flushMaterialUpdates()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                if (flushed) {
                                    appliedBaseMaterialOverride = null
                                    onSceneVersionRefresh()
                                    onStatus(pbrContext.getString(R.string.world_build_studio_status_cleared_pbr_override, targetLabel), false)
                                } else {
                                    onStatus(pbrContext.getString(R.string.world_build_studio_status_failed_clear_pbr_override, targetLabel), true)
                                }
                            } finally {
                                pbrCommitInFlight = false
                            }
                        }
                    },
                    modifier =
                    Modifier
                        .weight(
                            1f,
                        ).defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_clear_override"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_clear_override))
                }
            }
        }
    }

    if (!editorState.editable) {
        Surface(
            color = cs.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth().testTag("build_pbr_disabled_prompt"),
        ) {
            Text(
                text = stringResource(R.string.world_build_studio_pbr_apply_base_prompt),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(10.dp),
            )
        }
    }

    // Surface Overrides
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_surface_overrides))
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_metallic),
        value = metallic.coerceIn(0f, 1f),
        onValueChange = { metallic = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.MetallicFactor(metallic)) },
        modifier = Modifier.testTag("build_pbr_metallic"),
    )
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_roughness),
        value = roughness.coerceIn(0f, 1f),
        onValueChange = { roughness = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.RoughnessFactor(roughness)) },
        modifier = Modifier.testTag("build_pbr_roughness"),
    )
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_transparency),
        value = transparency.coerceIn(0f, 100f),
        onValueChange = { transparency = it },
        valueRange = 0f..100f,
        enabled = controlsEnabled,
        valueFormatter = { "${it.roundToInt()}%" },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.Transparency(transparency)) },
        modifier = Modifier.testTag("build_pbr_transparency"),
    )

    // Base Color Card
    PbrColorCard(
        title = stringResource(R.string.world_build_studio_pbr_base_color),
        r = baseR,
        g = baseG,
        b = baseB,
        enabled = controlsEnabled,
        onRChange = { baseR = it },
        onGChange = { baseG = it },
        onBChange = { baseB = it },
        onCommit = { commitPbrEdit(MaterialEdit.BaseColor(floatArrayOf(baseR, baseG, baseB))) },
        testTagPrefix = "build_pbr_base_color",
    )

    // Emissive Color Card
    PbrColorCard(
        title = stringResource(R.string.world_build_studio_pbr_emissive_color),
        r = emissiveR,
        g = emissiveG,
        b = emissiveB,
        enabled = controlsEnabled,
        onRChange = { emissiveR = it },
        onGChange = { emissiveG = it },
        onBChange = { emissiveB = it },
        onCommit = { commitPbrEdit(MaterialEdit.EmissiveColor(floatArrayOf(emissiveR, emissiveG, emissiveB))) },
        testTagPrefix = "build_pbr_emissive_color",
    )

    // Alpha & Rendering
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_alpha_rendering))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        val alphaModes =
            listOf(
                AlphaMode.OPAQUE to R.string.world_build_studio_pbr_alpha_opaque,
                AlphaMode.MASK to R.string.world_build_studio_pbr_alpha_mask,
                AlphaMode.BLEND to R.string.world_build_studio_pbr_alpha_blend,
            )
        alphaModes.forEach { (mode, labelRes) ->
            ThemedChip(
                selected = editorState.material.alphaMode == mode,
                enabled = controlsEnabled,
                onClick = { commitPbrEdit(MaterialEdit.AlphaMode(mode)) },
                label = { Text(stringResource(labelRes)) },
                modifier =
                Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("build_pbr_alpha_${mode.name.lowercase()}"),
            )
        }
    }
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_alpha_cutoff),
        value = alphaCutoff.coerceIn(0f, 1f),
        onValueChange = { alphaCutoff = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.AlphaCutoff(alphaCutoff)) },
        modifier = Modifier.testTag("build_pbr_alpha_cutoff"),
    )
    ThemedSwitchRow(
        title = stringResource(R.string.world_build_studio_pbr_double_sided),
        checked = editorState.material.doubleSided,
        enabled = controlsEnabled,
        onCheckedChange = { commitPbrEdit(MaterialEdit.DoubleSided(it)) },
        modifier = Modifier.testTag("build_pbr_double_sided"),
    )

    // PBR Textures
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_textures))
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_base_color_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_base_color),
        value = texBaseColorStr,
        onValueChange = { texBaseColorStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        assetDisplayNames = assetDisplayNames,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texBaseColorStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.BaseColorTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texBaseColorStr)
                .onSuccess { commitPbrEdit(MaterialEdit.BaseColorTexture(it)) }
                .onFailure { onStatus(pbrContext.getString(R.string.world_build_studio_status_invalid_base_color_uuid), true) }
        },
        onClear = {
            texBaseColorStr = ""
            commitPbrEdit(MaterialEdit.BaseColorTexture(null))
        },
        testTagPrefix = "build_pbr_tex_base",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_metallic_roughness_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_metallic_roughness),
        value = texMetallicRoughnessStr,
        onValueChange = { texMetallicRoughnessStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        assetDisplayNames = assetDisplayNames,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texMetallicRoughnessStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texMetallicRoughnessStr)
                .onSuccess { commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(it)) }
                .onFailure { onStatus(pbrContext.getString(R.string.world_build_studio_status_invalid_mr_uuid), true) }
        },
        onClear = {
            texMetallicRoughnessStr = ""
            commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(null))
        },
        testTagPrefix = "build_pbr_tex_mr",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_normal_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_normal),
        value = texNormalStr,
        onValueChange = { texNormalStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        assetDisplayNames = assetDisplayNames,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texNormalStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.NormalTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texNormalStr)
                .onSuccess { commitPbrEdit(MaterialEdit.NormalTexture(it)) }
                .onFailure { onStatus(pbrContext.getString(R.string.world_build_studio_status_invalid_normal_uuid), true) }
        },
        onClear = {
            texNormalStr = ""
            commitPbrEdit(MaterialEdit.NormalTexture(null))
        },
        testTagPrefix = "build_pbr_tex_normal",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_emissive_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_emissive),
        value = texEmissiveStr,
        onValueChange = { texEmissiveStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        assetDisplayNames = assetDisplayNames,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texEmissiveStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.EmissiveTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texEmissiveStr)
                .onSuccess { commitPbrEdit(MaterialEdit.EmissiveTexture(it)) }
                .onFailure { onStatus(pbrContext.getString(R.string.world_build_studio_status_invalid_emissive_uuid), true) }
        },
        onClear = {
            texEmissiveStr = ""
            commitPbrEdit(MaterialEdit.EmissiveTexture(null))
        },
        testTagPrefix = "build_pbr_tex_emissive",
    )
}

@Composable
internal fun PbrColorCard(
    title: String,
    r: Float,
    g: Float,
    b: Float,
    enabled: Boolean,
    onRChange: (Float) -> Unit,
    onGChange: (Float) -> Unit,
    onBChange: (Float) -> Unit,
    onCommit: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    val swatchColor = Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), 1f)
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth().testTag(testTagPrefix),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 36.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    val swatchShape = MaterialTheme.shapes.extraSmall
                    Box(
                        modifier =
                        Modifier
                            .size(26.dp)
                            .clip(swatchShape)
                            .background(swatchColor)
                            .border(1.dp, cs.outlineVariant, swatchShape),
                    )
                    Text(
                        text = stringResource(
                            R.string.world_build_studio_rgb_channels,
                            BuildStudioTextureLogic.channelTo255(r),
                            BuildStudioTextureLogic.channelTo255(g),
                            BuildStudioTextureLogic.channelTo255(b),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_red),
                value = r.coerceIn(0f, 1f),
                onValueChange = onRChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_r"),
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_green),
                value = g.coerceIn(0f, 1f),
                onValueChange = onGChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_g"),
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_blue),
                value = b.coerceIn(0f, 1f),
                onValueChange = onBChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_b"),
            )
        }
    }
}

@Composable
private fun PbrTextureSlotRow(
    slotName: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    host: ViewerHost,
    assetDisplayNames: Map<UUID, String>,
    onBrowse: (onPickedName: (String) -> Unit) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    var showManualUuid by remember(testTagPrefix) { mutableStateOf(false) }
    var pickedName by remember(testTagPrefix, value) { mutableStateOf<String?>(null) }
    var uuidError by remember(testTagPrefix, value) { mutableStateOf<String?>(null) }
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)

    val displayName =
        remember(assetDisplayNames, value, pickedName) {
            pickedName
                ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                    assetDisplayNames,
                    BuildStudioTextureLogic.parseRequiredUuid(value),
                )
        }

    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag(testTagPrefix),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = slotName,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.6f),
                )
                ThemedButton(
                    enabled = enabled,
                    onClick = { showManualUuid = !showManualUuid },
                    variant = ThemedButtonVariant.TEXT,
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_manual_toggle"),
                ) {
                    Text(
                        stringResource(
                            if (showManualUuid) {
                                R.string.world_build_studio_hide_uuid
                            } else {
                                R.string.world_build_studio_manual_uuid
                            },
                        ),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = if (enabled) cs.primary else cs.onSurfaceVariant,
                )
                Text(
                    text =
                    displayName
                        ?: if (value.isBlank()) {
                            stringResource(R.string.world_build_studio_no_asset_selected)
                        } else {
                            stringResource(R.string.world_build_studio_custom_uuid)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("${testTagPrefix}_name"),
                )
                ThemedButton(
                    enabled = enabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        onBrowse { name ->
                            pickedName = name
                            uuidError = null
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("${testTagPrefix}_browse"),
                ) {
                    Text(stringResource(R.string.world_build_studio_browse))
                }
                ThemedIconButton(
                    enabled = enabled,
                    onClick = {
                        pickedName = null
                        uuidError = null
                        onClear()
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("${testTagPrefix}_clear"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.world_build_studio_pbr_clear),
                        tint = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }
            }

            if (showManualUuid || uuidError != null) {
                ThemedTextField(
                    value = value,
                    onValueChange = {
                        pickedName = null
                        uuidError = null
                        onValueChange(it)
                    },
                    label = { Text(label) },
                    enabled = enabled,
                    isError = uuidError != null,
                    errorMessage = uuidError,
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("${testTagPrefix}_input"),
                )
                ThemedButton(
                    enabled = enabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        if (BuildStudioTextureLogic.parseOptionalUuid(value).isFailure) {
                            uuidError = invalidUuidMsg
                        } else {
                            uuidError = null
                        }
                        onApply()
                    },
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_apply"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_apply))
                }
            }
        }
    }
}

@Composable
private fun BuildStudioEditLinkedBar(
    liveSelectedObject: SimObject,
    linksetMembers: List<SimObject>,
    editLinkedEnabled: Boolean,
    onToggleEditLinked: (Boolean) -> Unit,
    onSelectObject: (SimObject) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activePartIndex =
        linksetMembers
            .indexOfFirst { it.localId == liveSelectedObject.localId }
            .coerceAtLeast(0)
    val partBadgeText =
        if (activePartIndex == 0) {
            stringResource(R.string.world_build_studio_part_root_badge, linksetMembers.size)
        } else {
            stringResource(
                R.string.world_build_studio_part_child_badge,
                activePartIndex + 1,
                linksetMembers.size,
            )
        }
    ThemedSurface(
        containerColor = cs.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        useDefaultBorder = false,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth().testTag("build_edit_linked_bar"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.world_build_studio_edit_linked),
                checked = editLinkedEnabled,
                onCheckedChange = onToggleEditLinked,
                modifier = Modifier.testTag("build_edit_linked_toggle"),
            )
            if (editLinkedEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedFilledTonalIconButton(
                        onClick = {
                            val prevIndex = (activePartIndex - 1 + linksetMembers.size) % linksetMembers.size
                            onSelectObject(linksetMembers[prevIndex])
                        },
                        modifier = Modifier.testTag("build_edit_linked_prev"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.world_build_studio_prev_part),
                        )
                    }
                    Text(
                        text = partBadgeText,
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp).testTag("build_edit_linked_badge"),
                    )
                    ThemedFilledTonalIconButton(
                        onClick = {
                            val nextIndex = (activePartIndex + 1) % linksetMembers.size
                            onSelectObject(linksetMembers[nextIndex])
                        },
                        modifier = Modifier.testTag("build_edit_linked_next"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.world_build_studio_next_part),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildStudioObjectNameDescSection(
    host: ViewerHost,
    session: ViewerSession,
    selectedObject: SimObject,
    name: String,
    desc: String,
    isConnected: Boolean,
    disconnectedMsg: String,
    onNameChange: (String) -> Unit,
    onDescChange: (String) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val resources = LocalContext.current.resources
    ThemedTextField(
        value = name,
        onValueChange = { onNameChange(it.take(63)) },
        label = { Text(stringResource(R.string.world_build_studio_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
    )
    ThemedTextField(
        value = desc,
        onValueChange = { onDescChange(it.take(127)) },
        label = { Text(stringResource(R.string.world_build_studio_description)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
    )
    ThemedButton(
        enabled = isConnected,
        onClick = {
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.renameObject(selectedObject.localId, name, desc)
                }
            ) {
                onStatus(resources.getString(R.string.world_build_studio_status_saved_object_info), false)
            }
        },
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_save_meta"),
        variant = ThemedButtonVariant.OUTLINED,
    ) { Text(stringResource(R.string.world_build_studio_update_name_description)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildStudioQuickPermissionsSection(
    host: ViewerHost,
    session: ViewerSession,
    selectedObject: SimObject,
    inspectInfo: ObjectInspectInfo?,
    isConnected: Boolean,
    disconnectedMsg: String,
    onSelectTab: (BuildStudioTab) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val resources = LocalContext.current.resources
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
    val ownerMask = inspectInfo?.ownerMask ?: ObjectPermissionsLogic.PERM_ALL
    val curNextMask =
        inspectInfo?.nextOwnerMask
            ?: (ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MOVE)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedSectionTitle(stringResource(R.string.world_build_studio_quick_permissions))
        Text(
            text = stringResource(R.string.world_build_studio_perms_next_owner),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
    }
    val quickToggle: (Long) -> Unit = { bit ->
        val toggled =
            if ((curNextMask and bit) != 0L) {
                (curNextMask and bit.inv())
            } else {
                (curNextMask or bit)
            }
        val sanitized =
            ObjectPermissionsLogic.sanitizeNextOwnerMask(
                ownerMask = ownerMask,
                desiredNextOwnerMask = toggled,
                toggledBit = bit,
            )
        if (runConnectedSessionAction(
                session = session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { onStatus(it, true) },
            ) {
                session.setObjectPermissionMask(
                    localId = selectedObject.localId,
                    field = ObjectPermissionsLogic.FIELD_NEXT_OWNER,
                    newMask = sanitized,
                    previousMask = curNextMask,
                )
            }
        ) {
            onStatus(resources.getString(R.string.world_build_studio_status_updated_next_owner_perms), false)
        }
    }
    val effectiveOwner = if (ownerMask == 0L) ObjectPermissionsLogic.PERM_ALL else ownerMask
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        ThemedChip(
            selected = (curNextMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
            onClick = { quickToggle(ObjectPermissionsLogic.PERM_MODIFY) },
            label = { Text(stringResource(R.string.world_build_studio_perm_modify)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_mod"),
        )
        ThemedChip(
            selected = (curNextMask and ObjectPermissionsLogic.PERM_COPY) != 0L,
            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
            onClick = { quickToggle(ObjectPermissionsLogic.PERM_COPY) },
            label = { Text(stringResource(R.string.world_build_studio_perm_copy)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_copy"),
        )
        ThemedChip(
            selected = (curNextMask and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
            onClick = { quickToggle(ObjectPermissionsLogic.PERM_TRANSFER) },
            label = { Text(stringResource(R.string.world_build_studio_perm_transfer)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_trans"),
        )
        ThemedButton(
            onClick = {
                host.subViews.select(
                    app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD,
                    BuildStudioTab.PERMISSIONS.name.lowercase(),
                )
                onSelectTab(BuildStudioTab.PERMISSIONS)
            },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_open_full_perms"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.world_build_studio_open_full_perms))
        }
    }
}

@Composable
private fun BuildStudioPlanarAlignButton(
    session: ViewerSession,
    liveObject: SimObject,
    effectiveSelectedIds: List<Long>,
    faceIdx: Int,
    texGen: Int,
    isConnected: Boolean,
    disconnectedMsg: String,
    extendedFields: BuildStudioExtendedFields,
    onRecordTextureEdit: (BuildTextureSnapshot, BuildTextureSnapshot) -> Unit,
    onApplyAlignedFace: (FaceAppearance) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val resources = LocalContext.current.resources
    val isPlanarMapping = (texGen and FaceAppearance.TEM_TEX_GEN_MASK) == FaceAppearance.TEX_GEN_PLANAR
    ThemedButton(
        enabled = isConnected && isPlanarMapping,
        variant = ThemedButtonVariant.OUTLINED,
        onClick = {
            if (!isPlanarMapping) {
                onStatus(resources.getString(R.string.world_build_studio_align_planar_requires_planar), true)
                return@ThemedButton
            }
            if (effectiveSelectedIds.size < 2) {
                onStatus(resources.getString(R.string.world_build_studio_align_planar_need_selection), true)
                return@ThemedButton
            }
            val alignResult = PlanarTextureAlignSolver.solve(
                scene = session.scene,
                selectedLocalIds = effectiveSelectedIds,
                faceIndex = faceIdx,
            )
            if (alignResult.updates.isEmpty()) {
                onStatus(resources.getString(R.string.world_build_studio_align_planar_no_changes), false)
                return@ThemedButton
            }
            if (runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    for (update in alignResult.updates) {
                        session.updateObjectTextureEntry(update.localId, update.updatedTextureEntry)
                    }
                }
            ) {
                val selfUpdate = alignResult.updates.firstOrNull { it.localId == liveObject.localId }
                if (selfUpdate != null) {
                    val prevTex = extendedFields.textureSnapshot
                    val nextTex = BuildTextureSnapshot.from(selfUpdate.updatedTextureEntry)
                    extendedFields.textureSnapshot = nextTex
                    onRecordTextureEdit(prevTex, nextTex)
                    val updatedFace = if (faceIdx < 0) {
                        selfUpdate.updatedTextureEntry.default
                    } else {
                        selfUpdate.updatedTextureEntry.face(faceIdx)
                    }
                    onApplyAlignedFace(updatedFace)
                }
                onStatus(
                    resources.getQuantityString(
                        R.plurals.world_build_studio_align_planar_applied_status,
                        alignResult.updates.size,
                        alignResult.updates.size,
                    ),
                    false,
                )
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("build_align_planar_faces"),
    ) {
        Text(stringResource(R.string.world_build_studio_align_planar_faces))
    }
}

@Composable
private fun BuildStudioGridFrameSection(
    host: ViewerHost,
    session: ViewerSession,
    gridSettings: BuildGridSettings,
    effectiveSelectedIds: List<Long>,
    propsMap: Map<UUID, ObjectInspectInfo>,
    selectedReferenceLocalId: Long?,
    enabled: Boolean,
    gridOptionsSavedStatus: String,
    onSelectReferenceLocalId: (Long) -> Unit,
    onStatus: (String, Boolean) -> Unit,
) {
    val resources = LocalContext.current.resources
    var showGridOptionsDialog by remember { mutableStateOf(false) }
    val referenceCandidates = remember(effectiveSelectedIds, propsMap) {
        effectiveSelectedIds.distinct().map { localId ->
            val obj = session.scene.get(localId)
            val label = obj?.fullId?.let { propsMap[it]?.name?.ifBlank { null } }
                ?: resources.getString(R.string.world_build_studio_prim_number, localId)
            BuildReferenceCandidate(localId = localId, label = label)
        }
    }
    BuildStudioGridFrameBar(
        settings = gridSettings,
        referenceCandidates = referenceCandidates,
        selectedReferenceLocalId = selectedReferenceLocalId,
        enabled = enabled,
        onSelectFrame = { frame -> host.updateBuildGridSettings { it.copy(frame = frame) } },
        onToggleSnap = { snapOn -> host.updateBuildGridSettings { it.copy(snapEnabled = snapOn) } },
        onSelectReferenceLocalId = onSelectReferenceLocalId,
        onOpenGridOptions = { showGridOptionsDialog = true },
    )
    if (showGridOptionsDialog) {
        BuildStudioGridOptionsDialog(
            host = host,
            settings = gridSettings,
            onDismiss = { showGridOptionsDialog = false },
            onSave = { updated ->
                host.updateBuildGridSettings { updated }
                showGridOptionsDialog = false
                onStatus(gridOptionsSavedStatus, false)
            },
        )
    }
}
