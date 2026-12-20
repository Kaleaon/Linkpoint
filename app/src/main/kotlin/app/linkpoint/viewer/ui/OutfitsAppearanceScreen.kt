package app.linkpoint.viewer.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.AttachmentComplexity
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import app.linkpoint.core.scene.WearableTextureSlotSpec
import app.linkpoint.viewer.PendingWearableEditRequest
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderNumericInputConfig
import app.linkpoint.viewer.ui.components.SliderNumericInputMode
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

internal data class InventoryTextureProjection(
    val textures: List<InventoryItem> = emptyList(),
    val nameByAssetId: Map<UUID, String> = emptyMap(),
)

internal fun projectInventoryTextures(
    items: Map<UUID, List<InventoryItem>>,
    locale: Locale = Locale.getDefault(),
): InventoryTextureProjection {
    if (items.isEmpty()) return InventoryTextureProjection()
    val seen = HashSet<UUID>()
    val textures = ArrayList<InventoryItem>()
    for (folderItems in items.values) {
        for (item in folderItems) {
            val assetId = item.assetId ?: continue
            if (item.assetType == 0 && seen.add(assetId)) {
                textures.add(item)
            }
        }
    }
    textures.sortWith(InventoryActionLogic.itemNameComparator(locale = locale))
    val nameByAssetId = HashMap<UUID, String>((textures.size * 4) / 3 + 1)
    for (item in textures) {
        val assetId = item.assetId ?: continue
        nameByAssetId[assetId] = item.name
    }
    return InventoryTextureProjection(
        textures = textures,
        nameByAssetId = nameByAssetId,
    )
}

internal suspend fun projectInventoryTexturesOffMainThread(
    items: Map<UUID, List<InventoryItem>>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    locale: Locale = Locale.getDefault(),
): InventoryTextureProjection = withContext(dispatcher) {
    projectInventoryTextures(items, locale = locale)
}

/**
 * Resolve the worn attachment point label (e.g. `"Chest"` or `"HUD Top Right"`) for a COF
 * attachment item by correlating its inventory UUID against live scene objects via `AttachItemID`,
 * with an optional [resolveTrackedPointId] fallback backed by `WornAttachmentTracker`.
 * Falls back to [fallback] (`"Attachment"`) when neither source has a point ID yet.
 */
internal fun resolveWornAttachmentLabel(
    item: InventoryItem,
    scene: SceneStore,
    fallback: String,
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): String {
    val targetId = item.assetId ?: item.id
    val liveObj =
        scene.findByAttachItemId(targetId)
            ?: if (item.id != targetId) scene.findByAttachItemId(item.id) else null
    val pt =
        liveObj?.attachmentPoint?.takeIf { it > 0 }
            ?: resolveTrackedPointId?.invoke(targetId)?.takeIf { it > 0 }
            ?: (if (item.id != targetId) resolveTrackedPointId?.invoke(item.id)?.takeIf { it > 0 } else null)
            ?: 0
    return if (pt > 0) AttachmentPoints.nameOf(pt) else fallback
}

internal data class MergedWornAttachment(
    val key: String,
    val name: String,
    val inventoryItem: InventoryItem? = null,
    val detachItemId: UUID? = null,
    val localId: Long? = null,
    val attachmentPoint: Int = 0,
    val testTagId: String,
    val isTemporary: Boolean = false,
)

internal fun resolveLiveWornAttachmentLocalId(
    entry: MergedWornAttachment,
    scene: SceneStore,
): Long? {
    entry.localId?.let { id ->
        if (scene.get(id) != null) return id
    }
    entry.detachItemId?.let { id ->
        scene.findByAttachItemId(id)?.localId?.let { return it }
    }
    entry.inventoryItem?.let { item ->
        val targetId = item.assetId ?: item.id
        scene.findByAttachItemId(targetId)?.localId?.let { return it }
        if (item.id != targetId) {
            scene.findByAttachItemId(item.id)?.localId?.let { return it }
        }
    }
    return null
}

internal fun resolveWornAttachmentRevealItemId(entry: MergedWornAttachment): UUID? {
    if (entry.inventoryItem != null) return entry.inventoryItem.id
    if (entry.isTemporary) return null
    return entry.detachItemId
}

internal fun matchAttachmentComplexity(
    entry: MergedWornAttachment,
    report: AvatarComplexityReport?,
): AttachmentComplexity? {
    val attachments = report?.attachments
    if (attachments.isNullOrEmpty()) return null
    entry.localId?.let { localId ->
        attachments.firstOrNull { it.localId == localId }?.let { return it }
    }
    entry.detachItemId?.let { detachId ->
        attachments.firstOrNull { it.attachItemId == detachId }?.let { return it }
    }
    entry.inventoryItem?.let { item ->
        val targetId = item.assetId ?: item.id
        attachments.firstOrNull { it.attachItemId == targetId }?.let { return it }
        if (item.id != targetId) {
            attachments.firstOrNull { it.attachItemId == item.id }?.let { return it }
        }
    }
    return null
}

internal fun sortMergedWornAttachmentsByArc(
    attachments: List<MergedWornAttachment>,
    report: AvatarComplexityReport?,
): List<MergedWornAttachment> {
    if (attachments.size <= 1 || report == null || report.attachments.isEmpty()) return attachments
    return attachments
        .withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<MergedWornAttachment>> {
                matchAttachmentComplexity(it.value, report)?.score ?: Int.MIN_VALUE
            }.thenBy { it.index },
        )
        .map { it.value }
}

/**
 * Merge Current Outfit Folder attachments, live [wornAttachmentIds], and live self-avatar
 * [sceneObjects] into a deduplicated list for `OutfitsAndWornTab`, excluding wearables already
 * in [wornWearableItemIds] and falling back to live scene metadata when an attachment is missing
 * from inventory.
 */
internal fun mergeWornAttachments(
    cofItems: List<InventoryItem>,
    inv: InventoryState,
    wornWearableItemIds: Set<UUID>,
    wornAttachmentIds: Set<UUID>,
    sceneObjects: List<SimObject>,
    objectProperties: Map<UUID, ObjectPropertiesInfo>,
    selfLocalId: Long?,
    attachmentFallbackLabel: String = "Attachment",
    isWearableItem: (InventoryItem, InventoryState) -> Boolean = { _, _ -> false },
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): List<MergedWornAttachment> {
    val sceneRoots =
        if (selfLocalId != null) {
            sceneObjects.filter { it.parentId == selfLocalId }
        } else {
            emptyList()
        }
    val sceneByAttachItemId = HashMap<UUID, MutableList<SimObject>>()
    val sceneByLowerName = HashMap<String, MutableList<SimObject>>()
    for (obj in sceneRoots) {
        val attachId = obj.attachItemId
        val propName = obj.fullId?.let { objectProperties[it]?.name }?.takeIf { it.isNotBlank() }
        if (attachId != null) {
            val _ = sceneByAttachItemId.getOrPut(attachId) { ArrayList() }.add(obj)
        } else if (propName != null) {
            val _ = sceneByLowerName.getOrPut(propName.lowercase()) { ArrayList() }.add(obj)
        }
    }

    val out = ArrayList<MergedWornAttachment>(cofItems.size + wornAttachmentIds.size + sceneRoots.size)
    val seenItemIds = HashSet<UUID>()
    val seenSceneLocalIds = HashSet<Long>()

    fun matchSceneObject(
        primaryId: UUID,
        secondaryId: UUID?,
        fallbackName: String?,
    ): SimObject? {
        val byPrimary = sceneByAttachItemId[primaryId]?.firstOrNull { it.localId !in seenSceneLocalIds }
        if (byPrimary != null) return byPrimary
        if (secondaryId != null && secondaryId != primaryId) {
            val bySecondary = sceneByAttachItemId[secondaryId]?.firstOrNull { it.localId !in seenSceneLocalIds }
            if (bySecondary != null) return bySecondary
        }
        if (!fallbackName.isNullOrBlank()) {
            return sceneByLowerName[fallbackName.lowercase()]?.firstOrNull { it.localId !in seenSceneLocalIds }
        }
        return null
    }

    // 1. Current Outfit Folder attachments (preserving existing COF item keys, names, and test tags).
    val cofAttachments =
        InventoryActionLogic.filterCofWornAttachments(
            state = inv,
            cofItems = cofItems,
            wornWearableItemIds = wornWearableItemIds,
            isSessionWearable = { item -> isWearableItem(item, inv) },
        )
    for (item in cofAttachments) {
        val targetId = inv.linkTargetId(item)
        if (item.id in seenItemIds || targetId in seenItemIds) continue
        val _ = seenItemIds.add(item.id)
        val _ = seenItemIds.add(targetId)
        val resolvedName = inv.resolveItem(item).name.ifBlank { item.name }
        val matchedScene = matchSceneObject(targetId, item.id, resolvedName)
        if (matchedScene != null) {
            val _ = seenSceneLocalIds.add(matchedScene.localId)
        }
        val _ = out.add(
            MergedWornAttachment(
                key = "worn_${item.id}",
                name = item.name,
                inventoryItem = item,
                detachItemId = targetId,
                localId = matchedScene?.localId,
                attachmentPoint = matchedScene?.attachmentPoint ?: 0,
                testTagId = item.id.toString(),
                isTemporary = matchedScene?.isTemporaryOnRez == true,
            ),
        )
    }

    // 2. Live attached items from ViewerSession.wornAttachmentIds not already represented in COF.
    for (attachmentId in wornAttachmentIds) {
        if (attachmentId in wornWearableItemIds || attachmentId in seenItemIds) continue
        val raw = inv.findItem(attachmentId)
        val resolved = raw?.let { inv.resolveItem(it) }
        if (resolved != null) {
            val targetId = inv.linkTargetId(resolved)
            if (resolved.id in wornWearableItemIds ||
                targetId in wornWearableItemIds ||
                InventoryActionLogic.isWearable(inv, resolved) ||
                isWearableItem(resolved, inv)
            ) {
                continue
            }
            if (resolved.id in seenItemIds || targetId in seenItemIds) continue
            val _ = seenItemIds.add(attachmentId)
            val _ = seenItemIds.add(resolved.id)
            val _ = seenItemIds.add(targetId)
            if (raw.id != resolved.id) {
                val _ = seenItemIds.add(raw.id)
            }
            val matchedScene = matchSceneObject(targetId, attachmentId, resolved.name)
            if (matchedScene != null) {
                val _ = seenSceneLocalIds.add(matchedScene.localId)
            }
            val _ = out.add(
                MergedWornAttachment(
                    key = "worn_${resolved.id}",
                    name = resolved.name.ifBlank { attachmentFallbackLabel },
                    inventoryItem = resolved,
                    detachItemId = targetId,
                    localId = matchedScene?.localId,
                    attachmentPoint = matchedScene?.attachmentPoint ?: 0,
                    testTagId = resolved.id.toString(),
                    isTemporary = matchedScene?.isTemporaryOnRez == true,
                ),
            )
        } else {
            val matchedScene = matchSceneObject(attachmentId, null, null)
            if (matchedScene != null) {
                val _ = seenSceneLocalIds.add(matchedScene.localId)
            }
            val _ = seenItemIds.add(attachmentId)
            val pt =
                matchedScene?.attachmentPoint?.takeIf { it > 0 }
                    ?: resolveTrackedPointId?.invoke(attachmentId)?.takeIf { it > 0 }
                    ?: 0
            val propName =
                matchedScene?.fullId?.let { objectProperties[it]?.name }?.takeIf { it.isNotBlank() }
            val displayName =
                propName
                    ?: if (pt > 0) "${AttachmentPoints.nameOf(pt)} $attachmentFallbackLabel" else attachmentFallbackLabel
            val _ = out.add(
                MergedWornAttachment(
                    key = "worn_$attachmentId",
                    name = displayName,
                    inventoryItem = null,
                    detachItemId = attachmentId,
                    localId = matchedScene?.localId,
                    attachmentPoint = pt,
                    testTagId = attachmentId.toString(),
                    isTemporary = matchedScene?.isTemporaryOnRez == true,
                ),
            )
        }
    }

    // 3. Live self-avatar scene objects not matched by COF or wornAttachmentIds.
    for (obj in sceneRoots) {
        if (obj.localId in seenSceneLocalIds) continue
        val attachId = obj.attachItemId
        if (attachId != null && (attachId in seenItemIds || attachId in wornWearableItemIds)) {
            val _ = seenSceneLocalIds.add(obj.localId)
            continue
        }
        val resolved = attachId?.let { inv.findItem(it)?.let { item -> inv.resolveItem(item) } }
        if (resolved != null) {
            val targetId = inv.linkTargetId(resolved)
            if (resolved.id in wornWearableItemIds ||
                targetId in wornWearableItemIds ||
                InventoryActionLogic.isWearable(inv, resolved) ||
                isWearableItem(resolved, inv) ||
                resolved.id in seenItemIds ||
                targetId in seenItemIds
            ) {
                val _ = seenSceneLocalIds.add(obj.localId)
                continue
            }
            val _ = seenItemIds.add(attachId)
            val _ = seenItemIds.add(resolved.id)
            val _ = seenItemIds.add(targetId)
            val _ = seenSceneLocalIds.add(obj.localId)
            val _ = out.add(
                MergedWornAttachment(
                    key = "worn_${resolved.id}",
                    name = resolved.name.ifBlank { attachmentFallbackLabel },
                    inventoryItem = resolved,
                    detachItemId = targetId,
                    localId = obj.localId,
                    attachmentPoint = obj.attachmentPoint,
                    testTagId = resolved.id.toString(),
                    isTemporary = obj.isTemporaryOnRez,
                ),
            )
            continue
        }
        val _ = seenSceneLocalIds.add(obj.localId)
        if (attachId != null) {
            val _ = seenItemIds.add(attachId)
        }
        val pt = obj.attachmentPoint
        val propName = obj.fullId?.let { objectProperties[it]?.name }?.takeIf { it.isNotBlank() }
        val displayName =
            propName
                ?: if (pt > 0) "${AttachmentPoints.nameOf(pt)} $attachmentFallbackLabel" else attachmentFallbackLabel
        val _ = out.add(
            MergedWornAttachment(
                key = "worn_scene_${obj.localId}",
                name = displayName,
                inventoryItem = null,
                detachItemId = attachId,
                localId = obj.localId,
                attachmentPoint = pt,
                testTagId = attachId?.toString() ?: "scene_${obj.localId}",
                isTemporary = obj.isTemporaryOnRez,
            ),
        )
    }

    return out
}

internal fun resolveMergedWornAttachmentLabel(
    entry: MergedWornAttachment,
    scene: SceneStore,
    fallback: String,
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): String {
    if (entry.inventoryItem != null) {
        return resolveWornAttachmentLabel(
            item = entry.inventoryItem,
            scene = scene,
            fallback = fallback,
            resolveTrackedPointId = resolveTrackedPointId,
        )
    }
    val pt =
        entry.attachmentPoint.takeIf { it > 0 }
            ?: entry.detachItemId?.let { id ->
                scene.findByAttachItemId(id)?.attachmentPoint?.takeIf { it > 0 }
                    ?: resolveTrackedPointId?.invoke(id)?.takeIf { it > 0 }
            }
            ?: 0
    return if (pt > 0) AttachmentPoints.nameOf(pt) else fallback
}

internal fun filterMergedWornAttachments(
    attachments: List<MergedWornAttachment>,
    query: String,
    slotLabelFor: (MergedWornAttachment) -> String,
): List<MergedWornAttachment> {
    val needle = query.trim()
    if (needle.isEmpty()) return attachments
    return attachments.filter { entry ->
        entry.name.contains(needle, ignoreCase = true) ||
            slotLabelFor(entry).contains(needle, ignoreCase = true)
    }
}

/**
 * Returns `true` when at least one worn attachment in [wornAttachments] or [wornAttachmentIds] is
 * not on a known HUD attachment point (`AttachmentPoints.isHud`). Attachments with an unknown
 * point (`0` or `null`, such as pending default-point attaches) count as detachable so users can
 * still clear pending body attachments.
 */
internal fun hasDetachableBodyAttachments(
    wornAttachments: List<MergedWornAttachment>,
    wornAttachmentIds: Set<UUID> = emptySet(),
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): Boolean {
    val representedIds = HashSet<UUID>(wornAttachments.size * 2)
    for (entry in wornAttachments) {
        entry.detachItemId?.let { val _ = representedIds.add(it) }
        entry.inventoryItem?.let { item ->
            val _ = representedIds.add(item.id)
            item.assetId?.let { val _ = representedIds.add(it) }
        }
        val pt =
            entry.attachmentPoint.takeIf { it > 0 }
                ?: entry.detachItemId?.let { resolveTrackedPointId?.invoke(it)?.takeIf { p -> p > 0 } }
                ?: entry.inventoryItem?.id?.let { id ->
                    if (id != entry.detachItemId) resolveTrackedPointId?.invoke(id)?.takeIf { p -> p > 0 } else null
                }
                ?: 0
        if (pt <= 0 || !AttachmentPoints.isHud(pt)) {
            return true
        }
    }
    for (attachmentId in wornAttachmentIds) {
        if (attachmentId in representedIds) continue
        val pt = resolveTrackedPointId?.invoke(attachmentId)?.takeIf { it > 0 } ?: 0
        if (pt <= 0 || !AttachmentPoints.isHud(pt)) {
            return true
        }
    }
    return false
}

internal fun resolveActiveOutfitTitle(
    activeBaseOutfitId: UUID?,
    inv: InventoryState,
    fallbackTitle: String,
): String {
    val folderName = activeBaseOutfitId?.let { inv.folders[it]?.name?.trim() }
    return folderName?.takeIf { it.isNotEmpty() } ?: fallbackTitle
}

internal fun resolveWornAttachmentPointId(
    entry: MergedWornAttachment,
    scene: SceneStore? = null,
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): Int {
    entry.attachmentPoint.takeIf { it > 0 }?.let { return it }
    entry.inventoryItem?.let { item ->
        val targetId = item.assetId ?: item.id
        scene?.findByAttachItemId(targetId)?.attachmentPoint?.takeIf { it > 0 }?.let { return it }
        if (item.id != targetId) {
            scene?.findByAttachItemId(item.id)?.attachmentPoint?.takeIf { it > 0 }?.let { return it }
        }
        resolveTrackedPointId?.invoke(targetId)?.takeIf { it > 0 }?.let { return it }
        if (item.id != targetId) {
            resolveTrackedPointId?.invoke(item.id)?.takeIf { it > 0 }?.let { return it }
        }
    }
    entry.detachItemId?.let { id ->
        scene?.findByAttachItemId(id)?.attachmentPoint?.takeIf { it > 0 }?.let { return it }
        resolveTrackedPointId?.invoke(id)?.takeIf { it > 0 }?.let { return it }
    }
    return 0
}

internal fun isWornHudAttachment(
    entry: MergedWornAttachment,
    scene: SceneStore? = null,
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): Boolean {
    val pt = resolveWornAttachmentPointId(entry, scene, resolveTrackedPointId)
    return pt > 0 && AttachmentPoints.isHud(pt)
}

internal fun countWornHudAttachments(
    wornAttachments: List<MergedWornAttachment>,
    scene: SceneStore? = null,
    resolveTrackedPointId: ((UUID) -> Int?)? = null,
): Int = wornAttachments.count { isWornHudAttachment(it, scene, resolveTrackedPointId) }

internal data class WornItemGroups(
    val bodyAndShape: List<WornWearable>,
    val clothingAndLayers: List<WornWearable>,
    val attachmentsAndHuds: List<MergedWornAttachment>,
)

internal fun partitionWornItems(
    wearables: List<WornWearable>,
    attachments: List<MergedWornAttachment>,
): WornItemGroups {
    val bodyAndShape = ArrayList<WornWearable>()
    val clothingAndLayers = ArrayList<WornWearable>()
    for (wearable in wearables) {
        if (wearable.wearableType.isMandatoryBodyPart || wearable.wearableType == WearableType.PHYSICS) {
            val _ = bodyAndShape.add(wearable)
        } else {
            val _ = clothingAndLayers.add(wearable)
        }
    }
    return WornItemGroups(
        bodyAndShape = bodyAndShape,
        clothingAndLayers = clothingAndLayers,
        attachmentsAndHuds = attachments,
    )
}

/**
 * Structured status banner message for outfit actions, carrying semantic error classification so
 * failures render in `cs.error` with assertive alerts while confirmations render in `cs.primary`
 * with polite live-region announcements.
 */
internal data class OutfitStatusMessage(
    val text: String,
    val isError: Boolean,
)

/**
 * Runs an outfit Wear/Add coroutine action at the UI boundary so recoverable inventory or network
 * failures surface a clean status message instead of crashing uncaught on the main thread.
 */
internal suspend fun android.content.Context.executeOutfitWearAction(
    folderName: String,
    replace: Boolean,
    action: suspend () -> Any,
): OutfitStatusMessage = executeOutfitWearActionInternal(
    context = this,
    folderName = folderName,
    replace = replace,
    action = action,
)

internal suspend fun executeOutfitWearAction(
    folderName: String,
    replace: Boolean,
    action: suspend () -> Any,
): OutfitStatusMessage = executeOutfitWearActionInternal(
    context = null,
    folderName = folderName,
    replace = replace,
    action = action,
)

private suspend fun executeOutfitWearActionInternal(
    context: android.content.Context?,
    folderName: String,
    replace: Boolean,
    action: suspend () -> Any,
): OutfitStatusMessage = try {
    when (val res = action()) {
        is OutfitActionResult -> {
            val successText = if (context != null) {
                context.getString(
                    if (replace) R.string.outfits_item_wearing else R.string.outfits_item_added,
                    folderName,
                )
            } else if (replace) {
                "Wearing $folderName"
            } else {
                "Added $folderName"
            }
            val text = if (context != null) {
                InventoryActionLogic.formatOutfitActionResult(context, res) { successText }
            } else {
                when (val fb = InventoryActionLogic.resolveOutfitActionResult(res) { OutfitActionFeedback.Text(successText) }) {
                    is OutfitActionFeedback.Text -> fb.message
                    is OutfitActionFeedback.Resource -> ""
                }
            }
            OutfitStatusMessage(
                text = text,
                isError = !res.isSuccess,
            )
        }

        true -> {
            OutfitStatusMessage(
                text = if (context != null) {
                    context.getString(
                        if (replace) R.string.outfits_item_wearing else R.string.outfits_item_added,
                        folderName,
                    )
                } else if (replace) {
                    "Wearing $folderName"
                } else {
                    "Added $folderName"
                },
                isError = false,
            )
        }

        false -> {
            OutfitStatusMessage(
                text = context?.getString(R.string.outfits_action_blocked_by_rlva) ?: "Blocked by RLVa",
                isError = true,
            )
        }

        else -> {
            OutfitStatusMessage(
                text = if (context != null) {
                    context.getString(
                        if (replace) R.string.settings_outfits_error_wear_outfit else R.string.settings_outfits_error_add_outfit,
                        folderName,
                    )
                } else if (replace) {
                    "Could not wear $folderName"
                } else {
                    "Could not add $folderName"
                },
                isError = true,
            )
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    OutfitStatusMessage(
        text = context?.let {
            e.toUserFacingError(
                it,
                fallbackMessage = it.getString(
                    if (replace) R.string.settings_outfits_error_wear_outfit else R.string.settings_outfits_error_add_outfit,
                    folderName,
                ),
            )
        } ?: if (replace) "Could not wear $folderName" else "Could not add $folderName",
        isError = true,
    )
}

/**
 * Runs an outfit folder removal coroutine action at the UI boundary so recoverable inventory or
 * network failures surface a clean status message without crashing the main thread.
 */
internal suspend fun android.content.Context.executeOutfitRemoveAction(
    folderName: String,
    fallbackSuccess: String = getString(R.string.settings_outfits_status_removed_outfit, folderName),
    fallbackError: String = getString(R.string.settings_outfits_error_remove_outfit, folderName),
    action: suspend () -> OutfitActionResult,
): OutfitStatusMessage = executeOutfitRemoveActionInternal(
    context = this,
    fallbackSuccess = fallbackSuccess,
    fallbackError = fallbackError,
    action = action,
)

internal suspend fun executeOutfitRemoveAction(
    folderName: String,
    fallbackSuccess: String = "Removed $folderName",
    fallbackError: String = "Could not remove $folderName",
    action: suspend () -> OutfitActionResult,
): OutfitStatusMessage = executeOutfitRemoveActionInternal(
    context = null,
    fallbackSuccess = fallbackSuccess,
    fallbackError = fallbackError,
    action = action,
)

private suspend fun executeOutfitRemoveActionInternal(
    context: android.content.Context?,
    fallbackSuccess: String,
    fallbackError: String,
    action: suspend () -> OutfitActionResult,
): OutfitStatusMessage = try {
    val res = action()
    val text = if (context != null) {
        InventoryActionLogic.formatOutfitActionResult(context, res) { ok ->
            ok.detail?.takeIf { it.isNotBlank() } ?: fallbackSuccess
        }
    } else {
        when (
            val fb = InventoryActionLogic.resolveOutfitActionResult(res) { ok ->
                OutfitActionFeedback.Text(ok.detail?.takeIf { it.isNotBlank() } ?: fallbackSuccess)
            }
        ) {
            is OutfitActionFeedback.Text -> fb.message
            is OutfitActionFeedback.Resource -> fallbackError
        }
    }
    OutfitStatusMessage(
        text = text,
        isError = res !is OutfitActionResult.Success && res !is OutfitActionResult.NotWorn,
    )
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    OutfitStatusMessage(
        text = context?.let { e.toUserFacingError(it) } ?: fallbackError,
        isError = true,
    )
}

/**
 * Runs an inventory folder fetch at the UI boundary, rethrowing [CancellationException] and
 * returning a user-facing error message on failure (or `null` on success).
 */
internal suspend fun executeInventoryFolderFetch(
    fallbackError: String = "Could not load inventory folder.",
    context: android.content.Context? = null,
    fetch: suspend () -> Unit,
): String? = try {
    fetch()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    context?.let { e.toUserFacingError(it) } ?: fallbackError
}

/**
 * Selects expanded outfit folders that are not yet loaded, not already in-flight, and not
 * suppressed by a prior failure so reactive reload effects deduplicate requests and avoid
 * infinite retry loops.
 */
internal fun selectExpandedOutfitFoldersToReload(
    expandedOutfitIds: Collection<UUID>,
    loadedFolders: Set<UUID>,
    loadingOutfitIds: Set<UUID>,
    failedOutfitIds: Set<UUID> = emptySet(),
): List<UUID> = buildList {
    for (folderId in expandedOutfitIds) {
        if (
            folderId !in loadedFolders &&
            folderId !in loadingOutfitIds &&
            folderId !in failedOutfitIds &&
            folderId !in this
        ) {
            add(folderId)
        }
    }
}

/**
 * Batches the Current Outfit, My Outfits, and optional expanded outfit folder fetches into a
 * single `FetchInventoryDescendents2` request. When [loadedFolders] is provided, already-loaded
 * folders are skipped; when `null`, all non-null folders are refreshed.
 */
internal suspend fun fetchOutfitScreenFolders(
    cofId: UUID?,
    myOutfitsId: UUID?,
    loadedFolders: Set<UUID>?,
    expandedOutfitIds: Collection<UUID> = emptyList(),
    fallbackError: String = "Could not load outfit folders.",
    context: android.content.Context? = null,
    fetchFolders: suspend (List<UUID>) -> Unit,
): String? {
    val folderIds =
        buildList {
            if (cofId != null && (loadedFolders == null || cofId !in loadedFolders)) add(cofId)
            if (myOutfitsId != null && (loadedFolders == null || myOutfitsId !in loadedFolders)) add(myOutfitsId)
            for (outfitId in expandedOutfitIds) {
                if (outfitId !in this && (loadedFolders == null || outfitId !in loadedFolders)) {
                    add(outfitId)
                }
            }
        }
    if (folderIds.isEmpty()) return null
    return executeInventoryFolderFetch(fallbackError, context = context) {
        fetchFolders(folderIds)
    }
}

/**
 * Runs a Shape save-and-sync coroutine action at the UI boundary so disconnected states or
 * unexpected exceptions never crash the main thread while [CancellationException] still propagates.
 */
internal suspend fun executeShapeSyncAction(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save and sync your shape.",
    fallbackError: String = "Shape sync failed.",
    context: android.content.Context? = null,
    action: suspend () -> Boolean,
): String? = if (!isConnected) {
    disconnectedError
} else {
    try {
        val _ = action()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        context?.let { e.toUserFacingError(it, fallbackMessage = fallbackError) } ?: fallbackError
    }
}

/**
 * Outcome of a Shape save-and-sync action at the UI boundary: [persisted] is true when the
 * wearable upload and equip completed, separately from [baked] and any rebake [errorMessage].
 */
internal data class ShapeSyncUiOutcome(
    val persisted: Boolean,
    val baked: Boolean,
    val errorMessage: String? = null,
)

/**
 * Runs a Shape save-and-sync action at the UI boundary, clearing stale sync status beforehand
 * and separating persistence success from post-upload rebake failures while propagating
 * [CancellationException].
 */
internal suspend fun executeShapeSync(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save and sync your shape.",
    clearSyncStatus: () -> Unit = {},
    currentSyncState: () -> AppearanceSyncState = { AppearanceSyncState.Idle },
    fallbackError: String = "Shape sync failed.",
    context: android.content.Context? = null,
    action: suspend () -> Boolean,
): ShapeSyncUiOutcome {
    if (!isConnected) {
        return ShapeSyncUiOutcome(persisted = false, baked = false, errorMessage = disconnectedError)
    }
    clearSyncStatus()
    var syncedOk = false
    val err = executeShapeSyncAction(
        isConnected = true,
        disconnectedError = disconnectedError,
        fallbackError = fallbackError,
        context = context,
    ) {
        syncedOk = action()
        syncedOk
    }
    if (err != null) {
        return ShapeSyncUiOutcome(persisted = false, baked = false, errorMessage = err)
    }
    if (syncedOk) {
        return ShapeSyncUiOutcome(persisted = true, baked = true, errorMessage = null)
    }
    val failed = currentSyncState() as? AppearanceSyncState.Failed
    return ShapeSyncUiOutcome(
        persisted = failed?.persisted == true,
        baked = false,
        errorMessage = failed?.let { state -> context?.let { state.formatLocalized(it) } }
            ?.takeIf { it.isNotBlank() }
            ?: fallbackError,
    )
}

/**
 * Outcome of an in-place wearable save action at the UI boundary: [saved] is true when
 * the wearable asset persisted and was equipped, separately from any [errorMessage]
 * (such as a post-upload [AppearanceSyncState.Failed] rebake error).
 */
internal data class WearableSaveUiOutcome(
    val saved: Boolean,
    val errorMessage: String? = null,
)

/**
 * Runs an in-place wearable save action at the UI boundary so metadata hydration errors,
 * unconfirmed simulator updates, or failed appearance sync states surface an error banner
 * instead of a false "Saved" status while separating persistence from rebake failures and
 * propagating [CancellationException].
 */
internal suspend fun executeWearableInPlaceSave(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save your wearable.",
    clearSyncStatus: () -> Unit = {},
    currentSyncState: () -> AppearanceSyncState = { AppearanceSyncState.Idle },
    fallbackError: String = "Could not save wearable",
    context: android.content.Context? = null,
    action: suspend () -> Unit,
): WearableSaveUiOutcome {
    if (!isConnected) {
        return WearableSaveUiOutcome(saved = false, errorMessage = disconnectedError)
    }
    clearSyncStatus()
    return try {
        action()
        val failed = currentSyncState() as? AppearanceSyncState.Failed
        if (failed != null) {
            WearableSaveUiOutcome(
                saved = failed.persisted,
                errorMessage = context?.let { failed.formatLocalized(it) }?.takeIf { it.isNotBlank() } ?: fallbackError,
            )
        } else {
            WearableSaveUiOutcome(saved = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WearableSaveUiOutcome(
            saved = false,
            errorMessage = context?.let { e.toUserFacingError(it, fallbackMessage = fallbackError) } ?: fallbackError,
        )
    }
}

/**
 * Outcome of a wearable copy-save action at the UI boundary: [newWorn] carries the newly
 * persisted and equipped wearable copy separately from any [errorMessage] (such as an
 * [AppearanceSyncState.Failed] bake error after the copy was already worn).
 */
internal data class WearableCopySaveUiOutcome(
    val newWorn: WornWearable? = null,
    val errorMessage: String? = null,
)

/**
 * Runs a wearable copy-save action at the UI boundary so disconnected sessions are rejected
 * before launching network work, stale sync status is cleared beforehand, bake failures are
 * surfaced alongside the persisted [WornWearable], and [CancellationException] propagates.
 */
internal suspend fun executeWearableCopySave(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save your wearable.",
    clearSyncStatus: () -> Unit = {},
    currentSyncState: () -> AppearanceSyncState = { AppearanceSyncState.Idle },
    fallbackError: String = "Could not save wearable copy",
    context: android.content.Context? = null,
    action: suspend () -> WornWearable,
): WearableCopySaveUiOutcome {
    if (!isConnected) {
        return WearableCopySaveUiOutcome(newWorn = null, errorMessage = disconnectedError)
    }
    clearSyncStatus()
    return try {
        val newWorn = action()
        val latestSync = currentSyncState()
        if (latestSync is AppearanceSyncState.Failed) {
            WearableCopySaveUiOutcome(
                newWorn = newWorn,
                errorMessage = context?.let { latestSync.formatLocalized(it) }?.takeIf { it.isNotBlank() } ?: fallbackError,
            )
        } else {
            WearableCopySaveUiOutcome(newWorn = newWorn)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WearableCopySaveUiOutcome(
            newWorn = null,
            errorMessage = context?.let { e.toUserFacingError(it, fallbackMessage = fallbackError) } ?: fallbackError,
        )
    }
}

/**
 * Runs a BoM / avatar rebake or wearable action safely at the UI boundary without throwing
 * uncaught exceptions when disconnected.
 */
internal fun executeRebakeAction(
    isConnected: Boolean,
    disconnectedError: String = "Not connected to a grid.",
    fallbackError: String = "Rebake unavailable.",
    context: android.content.Context? = null,
    action: () -> Unit,
): String? = if (!isConnected) {
    disconnectedError
} else {
    try {
        action()
        null
    } catch (e: Exception) {
        context?.let { e.toUserFacingError(it, fallbackMessage = fallbackError) } ?: fallbackError
    }
}

internal sealed interface FailedWearableSaveIntent {
    val slot: WearableType
    val itemId: UUID?

    data class InPlace(
        override val slot: WearableType,
        override val itemId: UUID?,
    ) : FailedWearableSaveIntent

    data class Copy(
        override val slot: WearableType,
        override val itemId: UUID?,
        val chosenName: String,
    ) : FailedWearableSaveIntent
}

internal sealed interface AppearanceEditorRetryAction {
    data object Ignore : AppearanceEditorRetryAction

    data object Rebake : AppearanceEditorRetryAction

    data object RetryShapeInPlace : AppearanceEditorRetryAction

    data class RetryShapeSaveAsNew(
        val newShapeName: String?,
    ) : AppearanceEditorRetryAction

    data object RetryWearableInPlace : AppearanceEditorRetryAction

    data class RetryWearableCopy(
        val chosenName: String,
    ) : AppearanceEditorRetryAction

    data object OpenSaveCopyDialog : AppearanceEditorRetryAction
}

internal fun resolveAppearanceEditorRetryAction(
    selectedSlot: WearableType,
    wornItemId: UUID?,
    syncState: AppearanceSyncState,
    lastFailedWearableSave: FailedWearableSaveIntent?,
    canModify: Boolean,
    hasActiveWearable: Boolean,
    savingWearable: Boolean,
    isSyncActive: Boolean,
    shapeSyncRetryRequest: ShapeSyncRetryRequest? = null,
): AppearanceEditorRetryAction {
    val rebakeOnly = (syncState as? AppearanceSyncState.Failed)?.persisted == true
    if (rebakeOnly) {
        return AppearanceEditorRetryAction.Rebake
    }
    if (selectedSlot == WearableType.SHAPE) {
        return if (shapeSyncRetryRequest?.saveAsNew == true) {
            AppearanceEditorRetryAction.RetryShapeSaveAsNew(shapeSyncRetryRequest.newShapeName)
        } else {
            AppearanceEditorRetryAction.RetryShapeInPlace
        }
    }
    if (savingWearable || isSyncActive || !hasActiveWearable) {
        return AppearanceEditorRetryAction.Ignore
    }
    val matchingIntent =
        lastFailedWearableSave?.takeIf { intent ->
            intent.slot == selectedSlot && intent.itemId == wornItemId
        }
    return when (matchingIntent) {
        is FailedWearableSaveIntent.Copy -> {
            AppearanceEditorRetryAction.RetryWearableCopy(matchingIntent.chosenName)
        }

        is FailedWearableSaveIntent.InPlace, null -> {
            if (canModify) {
                AppearanceEditorRetryAction.RetryWearableInPlace
            } else {
                AppearanceEditorRetryAction.OpenSaveCopyDialog
            }
        }
    }
}

internal data class WearableEditTargetResolution(
    val selectedSlot: WearableType,
    val selectedLayerIds: Map<WearableType, UUID>,
)

internal fun resolvePendingWearableEditTarget(
    request: PendingWearableEditRequest,
    availableSlots: List<WearableType>,
    wornWearables: Map<WearableType, List<WornWearable>>,
    currentSelectedLayerIds: Map<WearableType, UUID>,
): WearableEditTargetResolution {
    val targetSlot = if (request.wearableType in availableSlots) {
        request.wearableType
    } else {
        WearableType.SHAPE
    }
    val requestedItemId = request.itemId
    val matchingLayer = requestedItemId != null &&
        wornWearables[targetSlot].orEmpty().any { it.itemId == requestedItemId }
    val nextLayerIds = if (matchingLayer) {
        currentSelectedLayerIds + (targetSlot to requestedItemId)
    } else {
        currentSelectedLayerIds
    }
    return WearableEditTargetResolution(
        selectedSlot = targetSlot,
        selectedLayerIds = nextLayerIds,
    )
}

/**
 * **Outfits & Appearance Editor**:
 * - Tab 0 (`outfits` / `WORN`): **Worn** (Active Outfit Hero Card + grouped Body & Shape, Clothing & Layers, Attachments & Worn HUDs)
 * - Tab 1 (`saved` / `SAVED`): **Saved** (Active Outfit Hero Card + Saved Outfits grid/list with Wear, Add, Expand, Pin, Rename, Delete)
 * - Tab 2 (`appearance` / `APP`): **Appearance** (Body Shape, Skin, Hair, Eyes, worn Clothing/BoM layers, and Live 3D Preview launcher to [BodyShapeStudioSheet])
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutfitsAppearanceScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_OUTFITS] ?: "outfits"
    val pendingWearableEdit by host.pendingWearableEdit.collectAsState()
    var showLayerManager by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(pendingWearableEdit) {
        if (pendingWearableEdit != null) {
            showLayerManager = false
        }
    }

    ResponsiveScreenContainer(
        modifier = modifier.fillMaxSize(),
        maxWidth = 840.dp,
        contentPadding = PaddingValues(0.dp),
        contentModifier = Modifier.testTag("outfits_screen_content"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            when (activeSubView) {
                "outfits", "saved" -> if (showLayerManager) {
                    PredictiveBackContentHost(
                        enabled = true,
                        onBack = { showLayerManager = false },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        BomLayerManagerTab(
                            host = host,
                            onBackToOutfits = { showLayerManager = false },
                        )
                    }
                } else {
                    OutfitsAndWornTab(
                        host = host,
                        subView = if (activeSubView == "saved") OutfitsSubViewMode.SAVED else OutfitsSubViewMode.WORN,
                        onOpenLayerManager = { showLayerManager = true },
                    )
                }

                else -> AppearanceEditorTab(
                    host = host,
                )
            }
        }
    }
}

private enum class OutfitsSubViewMode {
    WORN,
    SAVED,
}

private enum class QuickStripAction {
    REMOVE_ALL_CLOTHES,
    DETACH_ALL_ATTACHMENTS,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutfitsAndWornTab(
    host: ViewerHost,
    subView: OutfitsSubViewMode,
    onOpenLayerManager: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val objectProps by host.session.objectProperties.collectAsState()
    val connState by host.session.state.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val pinnedIds by host.pinnedOutfitIds.collectAsState()
    val thumbnailRevision by host.outfitThumbnailRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var loading by remember { mutableStateOf(false) }
    var savingInPlace by remember { mutableStateOf(false) }
    val busyOutfitId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val isOutfitMutationBusy = isSessionOutfitMutationBusy || busyOutfitId != null
    var status by remember { mutableStateOf<OutfitStatusMessage?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var gridViewMode by rememberSaveable { mutableStateOf(true) }
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    var showSaveOutfit by remember { mutableStateOf(false) }
    var candidateThumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var renameTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var changeThumbnailTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var deleteTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var confirmStripAction by remember { mutableStateOf<QuickStripAction?>(null) }
    var actionSheetAttachmentKey by remember { mutableStateOf<String?>(null) }
    var attachPickerItem by remember { mutableStateOf<InventoryItem?>(null) }
    var expandedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var loadingOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var failedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }

    val ctx = LocalContext.current
    val cofId = host.session.currentOutfitFolderId()
    val myOutfitsId = host.session.myOutfitsFolderId()
    val activeBaseOutfitId = remember(inv, cofId) { host.session.activeBaseOutfitFolderId() }
    val attachmentFallbackLabel = stringResource(R.string.settings_outfits_appearance_attachment)
    val loadContentsFailedMsg = stringResource(R.string.outfits_load_contents_failed)
    val updateInPlaceFallbackMsg = stringResource(R.string.outfits_update_in_place_fallback_success)
    val removeAllClothesFallbackMsg = stringResource(R.string.outfits_remove_all_clothes_fallback_success)
    val detachAllFallbackMsg = stringResource(R.string.outfits_detach_all_fallback_success)

    LaunchedEffect(
        cofId,
        myOutfitsId,
        cofId != null && cofId in inv.loaded,
        myOutfitsId != null && myOutfitsId in inv.loaded,
    ) {
        loading = true
        try {
            val fetchError =
                fetchOutfitScreenFolders(
                    cofId = cofId,
                    myOutfitsId = myOutfitsId,
                    loadedFolders = inv.loaded,
                    fallbackError = ctx.getString(R.string.settings_outfits_error_load_outfit_folders),
                    context = ctx,
                    fetchFolders = host.session::fetchInventoryFolders,
                )
            if (fetchError != null) status = OutfitStatusMessage(fetchError, isError = true)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            failedOutfitIds = emptySet()
        }
    }

    LaunchedEffect(isConnected, expandedOutfitIds, inv.loaded) {
        val clearedFailed = failedOutfitIds.filter { it in inv.loaded || it !in expandedOutfitIds }
        if (clearedFailed.isNotEmpty()) {
            failedOutfitIds = failedOutfitIds - clearedFailed.toSet()
        }
        if (!isConnected) return@LaunchedEffect
        val toReload =
            selectExpandedOutfitFoldersToReload(
                expandedOutfitIds = expandedOutfitIds,
                loadedFolders = inv.loaded,
                loadingOutfitIds = loadingOutfitIds,
                failedOutfitIds = failedOutfitIds,
            )
        if (toReload.isEmpty()) return@LaunchedEffect
        loadingOutfitIds = loadingOutfitIds + toReload
        scope.launch {
            try {
                val err =
                    executeInventoryFolderFetch(loadContentsFailedMsg, context = ctx) {
                        host.session.fetchInventoryFolders(toReload)
                    }
                if (err != null) {
                    failedOutfitIds = failedOutfitIds + toReload
                    status = OutfitStatusMessage(err, isError = true)
                }
            } finally {
                loadingOutfitIds = loadingOutfitIds - toReload.toSet()
            }
        }
    }

    val wornItems = cofId?.let { inv.items[it] }.orEmpty()
    val wornWearablesList =
        remember(wornWearables) {
            wornWearables.entries
                .sortedBy { it.key.code }
                .flatMap { it.value }
        }
    val wornWearableItemIds =
        remember(wornWearablesList) {
            wornWearablesList.map { it.itemId }.toSet()
        }
    val structuralRevision by host.session.scene.structuralRevision.collectAsState()
    val rendererSelfComplexity by host.selfAvatarComplexity.collectAsState()
    val maxAvatarComplexity by host.maxAvatarComplexity.collectAsState()
    var sortWornByArc by rememberSaveable { mutableStateOf(false) }
    val selfId = host.session.selfId
    val selfComplexity =
        remember(rendererSelfComplexity, structuralRevision, maxAvatarComplexity, objectProps, selfId) {
            host.resolveSelfAvatarComplexity(rendererSelfComplexity)
        }
    val meObj =
        remember(selfId, structuralRevision) {
            selfId?.let { host.session.scene.findByFullId(it) }
        }
    val selfSceneObjects =
        remember(meObj, structuralRevision) {
            meObj?.let {
                host.session.scene.bodyAttachmentsOf(it.localId) +
                    host.session.scene.wornHudCandidates(it.localId)
            }.orEmpty()
        }
    val wornAttachments =
        remember(
            inv,
            wornItems,
            wornWearableItemIds,
            wornAttachmentIds,
            selfSceneObjects,
            objectProps,
            meObj,
            attachmentFallbackLabel,
            structuralRevision,
        ) {
            mergeWornAttachments(
                cofItems = wornItems,
                inv = inv,
                wornWearableItemIds = wornWearableItemIds,
                wornAttachmentIds = wornAttachmentIds,
                sceneObjects = selfSceneObjects,
                objectProperties = objectProps,
                selfLocalId = meObj?.localId,
                attachmentFallbackLabel = attachmentFallbackLabel,
                isWearableItem = host.session::isWearableItem,
                resolveTrackedPointId = host.session::resolveAttachmentPointId,
            )
        }
    val totalCurrentlyWorn = wornWearablesList.size + wornAttachments.size
    val wornHudCount =
        remember(wornAttachments, structuralRevision) {
            countWornHudAttachments(
                wornAttachments = wornAttachments,
                scene = host.session.scene,
                resolveTrackedPointId = host.session::resolveAttachmentPointId,
            )
        }
    val customLookFallback = stringResource(R.string.settings_outfits_hero_custom_look)
    val activeOutfitTitle =
        remember(activeBaseOutfitId, inv.folders, customLookFallback) {
            resolveActiveOutfitTitle(
                activeBaseOutfitId = activeBaseOutfitId,
                inv = inv,
                fallbackTitle = customLookFallback,
            )
        }
    val outfitFolders = myOutfitsId?.let { inv.children(it) }.orEmpty()
    val filteredOutfitFolders =
        remember(outfitFolders, inv, searchQuery, pinnedIds) {
            OutfitLookbookStore.sortOutfitsWithPinnedFirst(
                InventoryActionLogic.filterSavedOutfits(outfitFolders, inv, searchQuery),
                pinnedIds,
            )
        }
    val filteredWornWearables =
        remember(wornWearablesList, searchQuery) {
            InventoryActionLogic.filterWornWearables(wornWearablesList, searchQuery)
        }
    val filteredWornAttachments =
        remember(wornAttachments, searchQuery, attachmentFallbackLabel, structuralRevision, sortWornByArc, selfComplexity) {
            val filtered = filterMergedWornAttachments(wornAttachments, searchQuery) { entry ->
                resolveMergedWornAttachmentLabel(
                    entry = entry,
                    scene = host.session.scene,
                    fallback = attachmentFallbackLabel,
                    resolveTrackedPointId = host.session::resolveAttachmentPointId,
                )
            }
            if (sortWornByArc) {
                sortMergedWornAttachmentsByArc(filtered, selfComplexity)
            } else {
                filtered
            }
        }
    val wornGroups =
        remember(filteredWornWearables, filteredWornAttachments) {
            partitionWornItems(
                wearables = filteredWornWearables,
                attachments = filteredWornAttachments,
            )
        }
    val filteredCurrentlyWornCount = filteredWornWearables.size + filteredWornAttachments.size
    val hasRemovableClothes =
        remember(wornWearablesList) {
            wornWearablesList.any { !it.isMandatoryBodyPart }
        }
    val hasDetachableAttachments =
        remember(wornAttachments, wornAttachmentIds, structuralRevision) {
            hasDetachableBodyAttachments(
                wornAttachments = wornAttachments,
                wornAttachmentIds = wornAttachmentIds,
                resolveTrackedPointId = host.session::resolveAttachmentPointId,
            )
        }
    val isSearchActive = searchQuery.isNotBlank()
    val onRebakeAction: () -> Unit = {
        executeRebakeAction(
            isConnected = isConnected,
            disconnectedError = ctx.getString(R.string.settings_outfits_error_not_connected_grid),
            fallbackError = ctx.getString(R.string.bom_layer_error_rebake_unavailable),
            context = ctx,
        ) { host.session.rebakeAvatarTextures() }?.let { status = OutfitStatusMessage(it, isError = true) }
    }
    val onTouchWornAttachment: (MergedWornAttachment, Long) -> Unit = { entry, localId ->
        val touched = try {
            host.session.touchObject(
                localId = localId,
                faceIndex = 0,
                position = Vec3.ZERO,
                uv = Vec3.ZERO,
                st = Vec3.ZERO,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        status = OutfitStatusMessage(
            text = ctx.getString(
                if (touched) {
                    R.string.outfits_worn_attachment_touched
                } else {
                    R.string.outfits_worn_attachment_touch_failed
                },
                entry.name,
            ),
            isError = !touched,
        )
    }
    val onDetachWornAttachment: (MergedWornAttachment, String) -> Unit = { entry, resolvedPointName ->
        val detachId = entry.detachItemId
        val localId = entry.localId
        val res =
            when {
                entry.isTemporary && localId != null -> {
                    host.session.detachWornObjectResult(localId, resolvedPointName)
                }

                detachId != null -> {
                    val pointName =
                        resolvedPointName.ifEmpty {
                            host.session.resolveAttachmentPointName(detachId).orEmpty()
                        }
                    host.session.detachInventoryItemResult(detachId, pointName)
                }

                localId != null -> {
                    host.session.detachWornObjectResult(localId, resolvedPointName)
                }

                else -> null
            }
        if (res != null) {
            status = OutfitStatusMessage(
                text = InventoryActionLogic.formatOutfitActionResult(ctx, res) {
                    ctx.getString(R.string.outfits_item_detached, entry.name)
                },
                isError = !res.isSuccess,
            )
        }
    }

    ResponsiveLazyColumn(
        modifier = Modifier.fillMaxSize(),
        maxWidth = 840.dp,
    ) {
        outfitsReconnectingBannerItem(isConnected)
        item(key = "outfits_header") {
            ActiveOutfitHeroCard(
                host = host,
                activeOutfitTitle = activeOutfitTitle,
                totalCurrentlyWorn = totalCurrentlyWorn,
                wornHudCount = wornHudCount,
                isConnected = isConnected,
                isOutfitMutationBusy = isOutfitMutationBusy,
                hasDetachableAttachments = hasDetachableAttachments,
                canSaveInPlace = activeBaseOutfitId != null && isConnected && !savingInPlace && !isOutfitMutationBusy,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                loading = loading,
                status = status,
                syncState = syncState,
                onRefresh = {
                    scope.launch {
                        loading = true
                        val toRefreshExpanded = expandedOutfitIds.filter { it !in loadingOutfitIds }.toSet()
                        failedOutfitIds = failedOutfitIds - toRefreshExpanded
                        loadingOutfitIds = loadingOutfitIds + toRefreshExpanded
                        try {
                            val fetchError =
                                fetchOutfitScreenFolders(
                                    cofId = cofId,
                                    myOutfitsId = myOutfitsId,
                                    loadedFolders = null,
                                    expandedOutfitIds = toRefreshExpanded,
                                    fallbackError = ctx.getString(R.string.settings_outfits_error_refresh_outfit_folders),
                                    context = ctx,
                                    fetchFolders = host.session::fetchInventoryFolders,
                                )
                            if (fetchError != null) {
                                failedOutfitIds = failedOutfitIds + toRefreshExpanded
                                status = OutfitStatusMessage(fetchError, isError = true)
                            }
                        } finally {
                            loadingOutfitIds = loadingOutfitIds - toRefreshExpanded
                            loading = false
                        }
                    }
                },
                onSaveAs = {
                    scope.launch {
                        candidateThumbnail = runCatching { host.captureOutfitCandidateBitmap() }.getOrNull()
                        showSaveOutfit = true
                    }
                },
                onDetachAll = { confirmStripAction = QuickStripAction.DETACH_ALL_ATTACHMENTS },
                onResetSkeleton = {
                    host.requestAvatarSkeletonReset()
                    status = OutfitStatusMessage(
                        text = ctx.getString(R.string.settings_outfits_hero_reset_skeleton_status),
                        isError = false,
                    )
                },
                onSaveInPlace = {
                    val targetId = activeBaseOutfitId ?: return@ActiveOutfitHeroCard
                    scope.launch {
                        savingInPlace = true
                        try {
                            val res = host.session.updateCurrentOutfitInPlace(targetId)
                            status =
                                OutfitStatusMessage(
                                    text = InventoryActionLogic.formatOutfitActionResult(ctx, res) { ok ->
                                        ok.detail?.takeIf { it.isNotBlank() } ?: updateInPlaceFallbackMsg
                                    },
                                    isError = !res.isSuccess,
                                )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status =
                                OutfitStatusMessage(
                                    text = e.toUserFacingError(ctx, fallbackResId = R.string.world_lsl_script_editor_status_save_failed),
                                    isError = true,
                                )
                        } finally {
                            savingInPlace = false
                        }
                    }
                },
                onOpenDockedSwitcher = {
                    host.requestAppNavigation(
                        tab = "WORLD",
                        clearMoreScreen = true,
                        worldTool = "OUTFITS",
                    )
                },
                onOpenLayerManager = onOpenLayerManager,
                onRebake = onRebakeAction,
            )
        }

        if (subView == OutfitsSubViewMode.SAVED) {
            item(key = "sec_saved_outfits") {
                val savedTitle =
                    if (isSearchActive) {
                        "Saved Outfits (${filteredOutfitFolders.size}/${outfitFolders.size})"
                    } else {
                        "Saved Outfits (${outfitFolders.size})"
                    }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ThemedSectionTitle(savedTitle, modifier = Modifier.weight(1f))
                    ThemedHudChip(
                        label = stringResource(
                            if (gridViewMode) R.string.outfits_view_mode_list else R.string.outfits_view_mode_grid,
                        ),
                        icon = if (gridViewMode) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                        accessibilityLabel = stringResource(R.string.outfits_view_mode_toggle_cd),
                        onClick = { gridViewMode = !gridViewMode },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_view_mode_toggle"),
                    )
                }
            }
            if (filteredOutfitFolders.isEmpty() && !loading) {
                item(key = "no_saved_outfits") {
                    Text(
                        when {
                            myOutfitsId == null -> stringResource(R.string.settings_outfits_no_my_outfits_folder)
                            isSearchActive && outfitFolders.isNotEmpty() -> stringResource(R.string.outfits_no_matching_saved)
                            else -> stringResource(R.string.settings_outfits_no_saved_folders)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            val onWearSavedOutfitItem: (InventoryItem, Boolean) -> Unit = { contentItem, replace ->
                if (!isOutfitMutationBusy && isConnected) {
                    val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                    status = executeOutfitItemWearAction(
                        context = ctx,
                        itemName = resolvedName,
                        replace = replace,
                    ) {
                        host.session.wearItemResult(contentItem, replace = replace)
                    }
                }
            }
            val onTakeOffOrDetachSavedOutfitItem: (InventoryItem) -> Unit = { contentItem ->
                if (!isOutfitMutationBusy && isConnected) {
                    val itemState = InventoryActionLogic.resolveSavedOutfitItemActions(
                        state = inv,
                        item = contentItem,
                        wornWearables = wornWearables,
                        wornAttachmentIds = wornAttachmentIds,
                    )
                    status = executeOutfitItemTakeOffOrDetachAction(
                        context = ctx,
                        itemName = itemState.resolvedName,
                        isAttachment = itemState.isAttachment,
                    ) {
                        host.session.takeOffOrDetachItemResult(contentItem)
                    }
                }
            }
            val onRemoveSavedOutfitItem: (InventoryItem) -> Unit = { contentItem ->
                if (!isOutfitMutationBusy && isConnected) {
                    val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                    scope.launch {
                        status = executeOutfitItemRemoveFromOutfitAction(
                            context = ctx,
                            linkItem = contentItem,
                            isConnected = isConnected,
                            successMessage = ctx.getString(R.string.outfits_item_removed_from_outfit, resolvedName),
                            failureMessage = ctx.getString(R.string.outfits_item_remove_from_outfit_failed, resolvedName),
                            removeItem = { itemId ->
                                host.session.removeOutfitItemLinkResult(itemId, folderId = contentItem.parentId)
                            },
                        )
                    }
                }
            }
            val renderSavedOutfitCard: @Composable (app.linkpoint.core.model.InventoryFolder, Boolean, Modifier) -> Unit =
                { folder, compactMode, cardModifier ->
                    SavedOutfitLookbookCard(
                        host = host,
                        inv = inv,
                        folder = folder,
                        isActiveOutfit = folder.id == activeBaseOutfitId,
                        isPinned = folder.id in pinnedIds,
                        isExpanded = folder.id in expandedOutfitIds,
                        isLoadingContents = folder.id in loadingOutfitIds,
                        isOutfitSwapBusy = isOutfitMutationBusy,
                        isThisOutfitBusy = busyOutfitId == folder.id,
                        thumbnailRevision = thumbnailRevision,
                        wornWearables = wornWearables,
                        wornAttachmentIds = wornAttachmentIds,
                        isConnected = isConnected,
                        onWearItem = onWearSavedOutfitItem,
                        onTakeOffOrDetachItem = onTakeOffOrDetachSavedOutfitItem,
                        onRemoveItemFromOutfit = onRemoveSavedOutfitItem,
                        onToggleExpand = {
                            if (folder.id in expandedOutfitIds) {
                                expandedOutfitIds = expandedOutfitIds - folder.id
                                failedOutfitIds = failedOutfitIds - folder.id
                            } else {
                                expandedOutfitIds = expandedOutfitIds + folder.id
                                failedOutfitIds = failedOutfitIds - folder.id
                                if (folder.id !in inv.loaded && folder.id !in loadingOutfitIds) {
                                    loadingOutfitIds = loadingOutfitIds + folder.id
                                    scope.launch {
                                        try {
                                            val err =
                                                executeInventoryFolderFetch(loadContentsFailedMsg, context = ctx) {
                                                    host.session.fetchInventoryFolders(listOf(folder.id))
                                                }
                                            if (err != null) {
                                                failedOutfitIds = failedOutfitIds + folder.id
                                                status = OutfitStatusMessage(err, isError = true)
                                            }
                                        } finally {
                                            loadingOutfitIds = loadingOutfitIds - folder.id
                                        }
                                    }
                                }
                            }
                        },
                        onTogglePin = { val _ = host.togglePinnedOutfit(folder.id) },
                        onRefreshThumbnail = { changeThumbnailTarget = folder },
                        onWear = {
                            if (!isConnected || isOutfitMutationBusy) return@SavedOutfitLookbookCard
                            scope.launch {
                                status =
                                    ctx.executeOutfitWearAction(folder.name, replace = true) {
                                        host.session.wearOutfitFolderResult(folder.id, replace = true)
                                    }
                            }
                        },
                        onAdd = {
                            if (!isConnected || isOutfitMutationBusy) return@SavedOutfitLookbookCard
                            scope.launch {
                                status =
                                    ctx.executeOutfitWearAction(folder.name, replace = false) {
                                        host.session.wearOutfitFolderResult(folder.id, replace = false)
                                    }
                            }
                        },
                        onRemove = {
                            if (!isConnected || isOutfitMutationBusy) return@SavedOutfitLookbookCard
                            scope.launch {
                                status =
                                    ctx.executeOutfitRemoveAction(
                                        folderName = folder.name,
                                        fallbackSuccess = ctx.getString(R.string.outfits_remove_folder_success_fallback, folder.name),
                                        fallbackError = ctx.getString(R.string.outfits_remove_folder_failed_fallback, folder.name),
                                    ) {
                                        host.session.removeOutfitFolderResult(folder.id)
                                    }
                            }
                        },
                        onRename = { renameTarget = folder },
                        onDelete = { deleteTarget = folder },
                        onFindOriginalItem = { contentItem ->
                            val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                            host.requestInventoryReveal(contentItem.id, fallbackName = resolvedName)
                        },
                        onEditWearableItem = { worn ->
                            host.requestWearableEdit(worn.wearableType, worn.itemId)
                        },
                        compactMode = compactMode,
                        modifier = cardModifier,
                    )
                }
            if (gridViewMode) {
                val rows = filteredOutfitFolders.chunked(2)
                items(rows, key = { pair -> "outfit_row_${pair.first().id}" }) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        verticalAlignment = Alignment.Top,
                    ) {
                        pair.forEach { folder ->
                            renderSavedOutfitCard(folder, true, Modifier.weight(1f))
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                items(filteredOutfitFolders, key = { "outfit_${it.id}" }) { folder ->
                    renderSavedOutfitCard(folder, false, Modifier.fillMaxWidth())
                }
            }
        } else {
            item(key = "sec_currently_worn") {
                CurrentlyWornHeaderSection(
                    isSearchActive = isSearchActive,
                    filteredCurrentlyWornCount = filteredCurrentlyWornCount,
                    totalCurrentlyWorn = totalCurrentlyWorn,
                    selfComplexity = selfComplexity,
                    maxAvatarComplexity = maxAvatarComplexity,
                    sortWornByArc = sortWornByArc,
                    canSortByArc = selfComplexity != null && wornAttachments.isNotEmpty(),
                    onToggleSortByArc = { sortWornByArc = !sortWornByArc },
                    canRemoveAllClothes = isConnected && hasRemovableClothes && !isOutfitMutationBusy,
                    onRemoveAllClothes = { confirmStripAction = QuickStripAction.REMOVE_ALL_CLOTHES },
                )
            }
            if (filteredCurrentlyWornCount == 0 && !loading) {
                item(key = "no_worn_items") {
                    Text(
                        when {
                            cofId == null -> stringResource(R.string.settings_outfits_no_cof_yet)
                            isSearchActive && totalCurrentlyWorn > 0 -> stringResource(R.string.outfits_no_matching_worn)
                            else -> stringResource(R.string.settings_outfits_no_worn_items)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            item(key = "worn_group_body_shape") {
                WornGroupPanel(
                    title = stringResource(R.string.settings_outfits_group_body_shape),
                    count = wornGroups.bodyAndShape.size,
                    testTag = "worn_group_body_shape",
                ) {
                    wornGroups.bodyAndShape.forEach { worn ->
                        val label = worn.name.ifBlank { stringResource(worn.wearableType.labelRes()) }
                        CurrentlyWornWearableRow(
                            worn = worn,
                            label = label,
                            slotLayers = wornWearables[worn.wearableType].orEmpty(),
                            isConnected = isConnected,
                            isOutfitMutationBusy = isOutfitMutationBusy,
                            onEdit = { host.requestWearableEdit(worn.wearableType, worn.itemId) },
                            onFindOriginal = { host.requestInventoryReveal(worn.itemId, fallbackName = label) },
                            onTakeOff = {
                                val res = host.session.takeOffWearableItemResult(worn.itemId)
                                status = OutfitStatusMessage(
                                    text = InventoryActionLogic.formatOutfitActionResult(ctx, res) {
                                        ctx.getString(R.string.outfits_item_took_off, label)
                                    },
                                    isError = !res.isSuccess,
                                )
                            },
                        )
                    }
                }
            }

            item(key = "worn_group_clothing_layers") {
                WornGroupPanel(
                    title = stringResource(R.string.settings_outfits_group_clothing_layers),
                    count = wornGroups.clothingAndLayers.size,
                    testTag = "worn_group_clothing_layers",
                ) {
                    wornGroups.clothingAndLayers.forEach { worn ->
                        val label = worn.name.ifBlank { stringResource(worn.wearableType.labelRes()) }
                        CurrentlyWornWearableRow(
                            worn = worn,
                            label = label,
                            slotLayers = wornWearables[worn.wearableType].orEmpty(),
                            isConnected = isConnected,
                            isOutfitMutationBusy = isOutfitMutationBusy,
                            onEdit = { host.requestWearableEdit(worn.wearableType, worn.itemId) },
                            onFindOriginal = { host.requestInventoryReveal(worn.itemId, fallbackName = label) },
                            onTakeOff = {
                                val res = host.session.takeOffWearableItemResult(worn.itemId)
                                status = OutfitStatusMessage(
                                    text = InventoryActionLogic.formatOutfitActionResult(ctx, res) {
                                        ctx.getString(R.string.outfits_item_took_off, label)
                                    },
                                    isError = !res.isSuccess,
                                )
                            },
                        )
                    }
                }
            }

            item(key = "worn_group_attachments_huds") {
                WornGroupPanel(
                    title = stringResource(R.string.settings_outfits_group_attachments_huds),
                    count = wornGroups.attachmentsAndHuds.size,
                    testTag = "worn_group_attachments_huds",
                ) {
                    wornGroups.attachmentsAndHuds.forEach { entry ->
                        val fallbackLabel = attachmentFallbackLabel
                        val resolvedSlotLabel =
                            remember(entry, fallbackLabel, structuralRevision) {
                                resolveMergedWornAttachmentLabel(
                                    entry = entry,
                                    scene = host.session.scene,
                                    fallback = fallbackLabel,
                                    resolveTrackedPointId = host.session::resolveAttachmentPointId,
                                )
                            }
                        val resolvedPointName = if (resolvedSlotLabel != fallbackLabel) resolvedSlotLabel.lowercase() else ""
                        val matchedComplexity = remember(entry, selfComplexity) {
                            matchAttachmentComplexity(entry, selfComplexity)
                        }
                        val isHud = remember(entry, structuralRevision) {
                            isWornHudAttachment(
                                entry = entry,
                                scene = host.session.scene,
                                resolveTrackedPointId = host.session::resolveAttachmentPointId,
                            )
                        }
                        val liveLocalId = remember(entry, structuralRevision) {
                            resolveLiveWornAttachmentLocalId(entry, host.session.scene)
                        }
                        WornAttachmentRowCard(
                            entry = entry,
                            resolvedSlotLabel = resolvedSlotLabel,
                            matchedComplexity = matchedComplexity,
                            maxAvatarComplexity = maxAvatarComplexity,
                            isHud = isHud,
                            liveLocalId = liveLocalId,
                            canTouch = isConnected && !isOutfitMutationBusy,
                            onTouch = { localId -> onTouchWornAttachment(entry, localId) },
                            canDetach = isConnected && !isOutfitMutationBusy,
                            onDetach = { onDetachWornAttachment(entry, resolvedPointName) },
                            onOpenActions = { actionSheetAttachmentKey = entry.key },
                        )
                    }
                }
            }

            item(key = "sec_appearance_diagnostics") {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .audioClickable(
                                role = Role.Button,
                                onClickLabel = stringResource(if (diagnosticsExpanded) R.string.outfits_diagnostics_collapse_cd else R.string.outfits_diagnostics_expand_cd),
                            ) { diagnosticsExpanded = !diagnosticsExpanded }
                            .linkpointExpandableState(
                                expanded = diagnosticsExpanded,
                                expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                                collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("outfits_diagnostics_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.HealthAndSafety,
                            contentDescription = null,
                            tint = cs.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.outfits_diagnostics_section_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cs.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.outfits_diagnostics_section_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = if (diagnosticsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (diagnosticsExpanded) {
                item(key = "bom_status") {
                    BomWearablesStatusCard(
                        host = host,
                        wornItems = wornItems,
                        onRebake = onRebakeAction,
                        showSyncBanner = false,
                    )
                }

                item(key = "avatar_health_shortcut") {
                    ThemedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.HealthAndSafety,
                                contentDescription = null,
                                tint = cs.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.world_avatar_health_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = cs.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.outfits_avatar_health_card_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            ThemedButton(
                                onClick = {
                                    host.requestAppNavigation(
                                        tab = "WORLD",
                                        clearMoreScreen = true,
                                        worldTool = "AVATAR_HEALTH",
                                    )
                                },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("outfits_open_avatar_health_button"),
                            ) {
                                Text(stringResource(R.string.outfits_avatar_health_open_button))
                            }
                        }
                    }
                }
            }
        }
    }

    SaveOutfitDialogHost(
        visible = showSaveOutfit,
        host = host,
        candidateThumbnail = candidateThumbnail,
        scope = scope,
        onDismiss = {
            showSaveOutfit = false
            candidateThumbnail = null
        },
        onStatus = { status = it },
    )

    val pendingThumbnail = changeThumbnailTarget
    if (pendingThumbnail != null) {
        val latestFolder = inv.folders[pendingThumbnail.id] ?: pendingThumbnail
        ChangeThumbnailSheet(
            host = host,
            target = ChangeThumbnailTarget.OutfitFolder(latestFolder),
            onDismiss = { changeThumbnailTarget = null },
            onStatusMessage = { msg, isErr ->
                status = OutfitStatusMessage(msg, isError = isErr)
            },
        )
    }

    val pendingRename = renameTarget
    if (pendingRename != null) {
        val canConfirmRename = isConnected && !isOutfitMutationBusy
        RenameOutfitDialog(
            host = host,
            initialName = pendingRename.name,
            confirmEnabled = canConfirmRename,
            onDismiss = { renameTarget = null },
            onRename = { newName ->
                if (!isConnected || isOutfitMutationBusy) return@RenameOutfitDialog
                val target = pendingRename
                renameTarget = null
                scope.launch {
                    try {
                        val res = host.session.renameInventoryFolderResult(target.id, newName)
                        status = OutfitStatusMessage(
                            text = InventoryActionLogic.formatOutfitActionResult(ctx, res) { ctx.getString(R.string.settings_outfits_status_renamed_outfit, newName) },
                            isError = !res.isSuccess,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = OutfitStatusMessage(
                            text = e.toUserFacingError(ctx, fallbackResId = R.string.settings_outfits_error_rename_outfit),
                            isError = true,
                        )
                    }
                }
            },
        )
    }

    val pendingDelete = deleteTarget
    if (pendingDelete != null) {
        val canConfirmDelete = isConnected && !isOutfitMutationBusy
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_delete, pendingDelete.name),
            onDismissRequest = { deleteTarget = null },
            confirmButton = {
                ThemedButton(
                    enabled = canConfirmDelete,
                    onClick = {
                        if (!isConnected || isOutfitMutationBusy) return@ThemedButton
                        val target = pendingDelete
                        deleteTarget = null
                        scope.launch {
                            try {
                                val res = host.session.deleteInventoryFolderResult(target.id)
                                if (res is OutfitActionResult.Success) {
                                    host.deleteOutfitLookbookEntry(target.id)
                                }
                                status = OutfitStatusMessage(
                                    text = InventoryActionLogic.formatOutfitActionResult(ctx, res) {
                                        ctx.getString(R.string.settings_outfits_status_deleted_outfit, target.name)
                                    },
                                    isError = !res.isSuccess,
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val fallback = ctx.getString(R.string.settings_outfits_error_delete_outfit, target.name)
                                status = OutfitStatusMessage(text = e.toUserFacingError(ctx, fallbackMessage = fallback), isError = true)
                            }
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("delete_outfit_confirm"),
                ) { Text(stringResource(R.string.settings_outfits_appearance_delete_2)) }
            },
            dismissButton = {
                ThemedButton(onClick = {
                    deleteTarget = null
                }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            Text(stringResource(R.string.settings_outfits_appearance_removes_this_outfit_folder_and))
        }
    }

    val pendingStrip = confirmStripAction
    if (pendingStrip != null) {
        val isClothes = pendingStrip == QuickStripAction.REMOVE_ALL_CLOTHES
        val canConfirmStrip = isConnected && !isOutfitMutationBusy
        ThemedDialog(
            title =
            stringResource(
                if (isClothes) {
                    R.string.outfits_remove_all_clothes_confirm_title
                } else {
                    R.string.outfits_detach_all_confirm_title
                },
            ),
            onDismissRequest = { confirmStripAction = null },
            confirmButton = {
                ThemedButton(
                    enabled = canConfirmStrip,
                    onClick = {
                        if (!isConnected || isOutfitMutationBusy) return@ThemedButton
                        confirmStripAction = null
                        val res =
                            if (isClothes) {
                                host.session.removeAllClothesResult()
                            } else {
                                host.session.detachAllAttachmentsResult(includeHuds = false)
                            }
                        val fallback = if (isClothes) removeAllClothesFallbackMsg else detachAllFallbackMsg
                        status =
                            OutfitStatusMessage(
                                text = InventoryActionLogic.formatOutfitActionResult(ctx, res) { ok ->
                                    ok.detail?.takeIf { it.isNotBlank() } ?: fallback
                                },
                                isError = !res.isSuccess,
                            )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("quick_strip_confirm_button"),
                ) {
                    Text(
                        stringResource(
                            if (isClothes) R.string.outfits_remove_all_clothes else R.string.outfits_detach_all,
                        ),
                    )
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmStripAction = null },
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            Text(
                stringResource(
                    if (isClothes) {
                        R.string.outfits_remove_all_clothes_confirm_body
                    } else {
                        R.string.outfits_detach_all_confirm_body
                    },
                ),
            )
        }
    }

    val activeSheetAttachment = actionSheetAttachmentKey?.let { key ->
        wornAttachments.firstOrNull { it.key == key }
    }
    if (activeSheetAttachment != null) {
        val sheetSlotLabel = remember(activeSheetAttachment, attachmentFallbackLabel, structuralRevision) {
            resolveMergedWornAttachmentLabel(
                entry = activeSheetAttachment,
                scene = host.session.scene,
                fallback = attachmentFallbackLabel,
                resolveTrackedPointId = host.session::resolveAttachmentPointId,
            )
        }
        val sheetPointName = if (sheetSlotLabel != attachmentFallbackLabel) sheetSlotLabel.lowercase() else ""
        val liveLocalId = remember(activeSheetAttachment, structuralRevision) {
            resolveLiveWornAttachmentLocalId(activeSheetAttachment, host.session.scene)
        }
        WornAttachmentActionSheet(
            entry = activeSheetAttachment,
            slotLabel = sheetSlotLabel,
            fallbackSlotLabel = attachmentFallbackLabel,
            liveLocalId = liveLocalId,
            isConnected = isConnected,
            isOutfitMutationBusy = isOutfitMutationBusy,
            onDismiss = { actionSheetAttachmentKey = null },
            onTouch = { localId ->
                actionSheetAttachmentKey = null
                onTouchWornAttachment(activeSheetAttachment, localId)
            },
            onEditInBuildStudio = { localId ->
                actionSheetAttachmentKey = null
                host.requestBuildStudioEdit(localId, BuildStudioTab.OBJECT)
            },
            onAttachTo = { invItem ->
                actionSheetAttachmentKey = null
                attachPickerItem = invItem
            },
            onFindOriginal = { revealId ->
                actionSheetAttachmentKey = null
                host.requestInventoryReveal(revealId, fallbackName = activeSheetAttachment.name)
            },
            onTakeOff = {
                actionSheetAttachmentKey = null
                onDetachWornAttachment(activeSheetAttachment, sheetPointName)
            },
        )
    }

    attachPickerItem?.let { pendingAttach ->
        AttachmentPointPickerDialog(
            itemName = pendingAttach.name,
            onDismiss = { attachPickerItem = null },
            onSelect = { encodedPt, ptName, add ->
                val isLibraryItem = inv.isLibraryItem(inv.resolveItem(pendingAttach))
                val result = host.session.attachInventoryItemResult(pendingAttach, encodedPt)
                val message = InventoryActionLogic.formatOutfitActionResult(ctx, result) { ok ->
                    ok.detail?.takeIf { isLibraryItem && it.isNotBlank() }
                        ?: formatAttachToPointMessage(ctx, add, pendingAttach.name, ptName)
                }
                status = OutfitStatusMessage(text = message, isError = !result.isSuccess)
                attachPickerItem = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentlyWornHeaderSection(
    isSearchActive: Boolean,
    filteredCurrentlyWornCount: Int,
    totalCurrentlyWorn: Int,
    selfComplexity: AvatarComplexityReport?,
    maxAvatarComplexity: Int,
    sortWornByArc: Boolean,
    canSortByArc: Boolean,
    onToggleSortByArc: () -> Unit,
    canRemoveAllClothes: Boolean,
    onRemoveAllClothes: () -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val wornTitle =
        if (isSearchActive) {
            "Currently Worn ($filteredCurrentlyWornCount/$totalCurrentlyWorn)"
        } else {
            "Currently Worn ($totalCurrentlyWorn)"
        }
    Column(verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing)) {
        ThemedSectionTitle(wornTitle)
        SelfAvatarComplexitySummaryCard(
            report = selfComplexity,
            maxAvatarComplexity = maxAvatarComplexity,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.outfits_arc_sort),
                icon = Icons.AutoMirrored.Filled.Sort,
                selected = sortWornByArc,
                enabled = canSortByArc,
                accessibilityLabel = stringResource(R.string.outfits_arc_sort_cd),
                onClick = onToggleSortByArc,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("outfits_sort_by_arc_chip"),
            )
            ThemedHudChip(
                label = stringResource(R.string.outfits_remove_all_clothes),
                icon = Icons.Filled.Checkroom,
                enabled = canRemoveAllClothes,
                onClick = onRemoveAllClothes,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("outfits_remove_all_clothes_button"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveOutfitHeroCard(
    host: ViewerHost,
    activeOutfitTitle: String,
    totalCurrentlyWorn: Int,
    wornHudCount: Int,
    isConnected: Boolean,
    isOutfitMutationBusy: Boolean,
    hasDetachableAttachments: Boolean,
    canSaveInPlace: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    loading: Boolean,
    status: OutfitStatusMessage?,
    syncState: AppearanceSyncState,
    onRefresh: () -> Unit,
    onSaveAs: () -> Unit,
    onDetachAll: () -> Unit,
    onResetSkeleton: () -> Unit,
    onSaveInPlace: () -> Unit,
    onOpenDockedSwitcher: () -> Unit,
    onOpenLayerManager: () -> Unit,
    onRebake: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val densityTokens = LocalLinkpointLook.current.densityTokens
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("outfits_active_hero_card"),
        accentBarColor = cs.primary,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedSurface(
                            role = ThemedSurfaceRole.BADGE,
                            shape = MaterialTheme.shapes.extraSmall,
                            containerColor = cs.primaryContainer,
                            modifier = Modifier.testTag("outfits_hero_active_badge"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_outfits_hero_active_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Text(
                            text = activeOutfitTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("outfits_hero_title"),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.settings_outfits_hero_worn_count,
                                totalCurrentlyWorn,
                                totalCurrentlyWorn,
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("outfits_hero_worn_count"),
                        )
                        Text(
                            text = stringResource(R.string.settings_outfits_hero_hud_count, wornHudCount),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (wornHudCount > 0) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.testTag("outfits_hero_hud_count"),
                        )
                    }
                }
                ThemedIconButton(
                    onClick = onRefresh,
                    modifier =
                    Modifier
                        .defaultMinSize(
                            minWidth = 48.dp,
                            minHeight = 48.dp,
                        ).testTag("outfits_refresh_button"),
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.world_outfits_refresh_cd),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.outfits_save_as),
                    icon = Icons.Filled.SaveAs,
                    active = true,
                    enabled = isConnected && !isOutfitMutationBusy,
                    accessibilityLabel = stringResource(R.string.outfits_save_as_cd),
                    onClick = onSaveAs,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_as_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.outfits_detach_all),
                    icon = Icons.Filled.RemoveCircleOutline,
                    enabled = isConnected && hasDetachableAttachments && !isOutfitMutationBusy,
                    accessibilityLabel = stringResource(R.string.outfits_detach_all),
                    onClick = onDetachAll,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_detach_all_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.settings_outfits_hero_reset_skeleton),
                    icon = Icons.Filled.AccessibilityNew,
                    enabled = isConnected && !isOutfitMutationBusy,
                    accessibilityLabel = stringResource(R.string.settings_outfits_hero_reset_skeleton_cd),
                    onClick = onResetSkeleton,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_reset_skeleton_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.outfits_save_in_place),
                    icon = Icons.Filled.Save,
                    enabled = canSaveInPlace,
                    accessibilityLabel = stringResource(R.string.outfits_save_in_place_cd),
                    onClick = onSaveInPlace,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_in_place_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.outfits_open_docked_switcher),
                    icon = Icons.Filled.ViewInAr,
                    accessibilityLabel = stringResource(R.string.outfits_open_docked_switcher_cd),
                    onClick = onOpenDockedSwitcher,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_open_docked_switcher_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.bom_layer_cat_bom),
                    icon = Icons.Filled.Layers,
                    accessibilityLabel = stringResource(R.string.bom_layer_open_manager_cd),
                    onClick = onOpenLayerManager,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_tab_layers"),
                )
            }

            ThemedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.outfits_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon =
                if (searchQuery.isNotEmpty()) {
                    {
                        ThemedIconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("outfits_search_clear"),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.outfits_search_clear_cd),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput).testTag("outfits_search_field"),
            )
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                    modifier = Modifier.linkpointPoliteStatus("Syncing outfit folders…", mergeDescendants = true),
                ) {
                    CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                    Text(
                        stringResource(R.string.settings_outfits_appearance_syncing_outfit_folders),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            status?.let { message ->
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (message.isError) cs.error else cs.primary,
                    modifier = Modifier
                        .then(
                            if (message.isError) {
                                Modifier.linkpointAssertiveAlert()
                            } else {
                                Modifier.linkpointPoliteStatus()
                            },
                        ).testTag("outfits_status_banner"),
                )
            }
            AppearanceSyncStatusBanner(
                syncState = syncState,
                onRebake = onRebake,
            )
        }
    }
}

@Composable
private fun WornGroupPanel(
    title: String,
    count: Int,
    testTag: String,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val densityTokens = LocalLinkpointLook.current.densityTokens
    ThemedSurface(
        role = ThemedSurfaceRole.PANEL,
        shape = MaterialTheme.shapes.medium,
        containerColor = cs.surfaceContainerLowest,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "$title ($count)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.testTag("${testTag}_header"),
                )
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WornAttachmentRowCard(
    entry: MergedWornAttachment,
    resolvedSlotLabel: String,
    matchedComplexity: AttachmentComplexity?,
    maxAvatarComplexity: Int,
    isHud: Boolean = false,
    liveLocalId: Long? = null,
    canTouch: Boolean = false,
    onTouch: (Long) -> Unit = {},
    canDetach: Boolean,
    onDetach: () -> Unit,
    onOpenActions: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val attachmentActionsLabel = stringResource(R.string.outfits_attachment_actions_cd)
    val touchLabel = stringResource(R.string.outfits_worn_attachment_touch)
    val showInlineTouch = isHud && liveLocalId != null
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .audioClickable(
                role = Role.Button,
                onClickLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                    attachmentActionsLabel,
                    entry.name,
                ),
                onClick = onOpenActions,
            )
            .testTag("cof_attachment_row_${entry.testTagId}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isHud) {
                            ThemedSurface(
                                role = ThemedSurfaceRole.BADGE,
                                shape = MaterialTheme.shapes.extraSmall,
                                containerColor = cs.secondaryContainer,
                                modifier = Modifier.testTag("cof_attachment_hud_badge_${entry.testTagId}"),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_outfits_hud_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = resolvedSlotLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("cof_attachment_slot_${entry.testTagId}"),
                    )
                }
                if (matchedComplexity != null) {
                    val isHeavy = isHeavyAttachmentComplexity(
                        score = matchedComplexity.score,
                        maxAvatarComplexity = maxAvatarComplexity,
                    )
                    Text(
                        text = stringResource(
                            R.string.outfits_arc_item_badge,
                            formatArcInteger(matchedComplexity.score),
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = if (isHeavy) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isHeavy) cs.secondary else cs.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag("cof_attachment_arc_${entry.testTagId}"),
                    )
                }
                if (!showInlineTouch) {
                    ThemedHudChip(
                        label = stringResource(R.string.social_info_detach),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = canDetach,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            stringResource(R.string.social_info_detach),
                            entry.name,
                        ),
                        onClick = onDetach,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("cof_detach_${entry.testTagId}"),
                    )
                }
                ThemedEntityIconButton(
                    icon = Icons.Filled.MoreVert,
                    actionLabel = attachmentActionsLabel,
                    entityName = entry.name,
                    iconSize = 20.dp,
                    onClick = onOpenActions,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("cof_attachment_more_${entry.testTagId}"),
                )
            }
            if (showInlineTouch) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                    verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                ) {
                    ThemedHudChip(
                        label = touchLabel,
                        icon = Icons.Filled.TouchApp,
                        active = true,
                        enabled = canTouch,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            touchLabel,
                            entry.name,
                        ),
                        onClick = { onTouch(liveLocalId) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("cof_attachment_touch_${entry.testTagId}"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.social_info_detach),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = canDetach,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            stringResource(R.string.social_info_detach),
                            entry.name,
                        ),
                        onClick = onDetach,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("cof_detach_${entry.testTagId}"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WornAttachmentActionSheet(
    entry: MergedWornAttachment,
    slotLabel: String,
    fallbackSlotLabel: String,
    liveLocalId: Long?,
    isConnected: Boolean,
    isOutfitMutationBusy: Boolean,
    onDismiss: () -> Unit,
    onTouch: (Long) -> Unit,
    onEditInBuildStudio: (Long) -> Unit,
    onAttachTo: (InventoryItem) -> Unit,
    onFindOriginal: (UUID) -> Unit,
    onTakeOff: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val subtitle = if (slotLabel != fallbackSlotLabel) {
        stringResource(R.string.outfits_worn_attachment_sheet_subtitle, slotLabel)
    } else {
        slotLabel
    }
    val canMutate = isConnected && !isOutfitMutationBusy
    val canActInScene = canMutate && liveLocalId != null
    val sceneUnavailableText = stringResource(R.string.outfits_worn_attachment_scene_unavailable)
    val touchLabel = stringResource(R.string.outfits_worn_attachment_touch)
    val editLabel = stringResource(R.string.outfits_worn_attachment_edit)
    val attachToLabel = stringResource(R.string.outfits_worn_attachment_attach_to)
    val findOriginalLabel = stringResource(R.string.inventory_action_find_original)
    val takeOffLabel = stringResource(R.string.social_info_take_off)
    val revealItemId = resolveWornAttachmentRevealItemId(entry)
    val inventoryItem = entry.inventoryItem
    val canDetach = canMutate && (entry.detachItemId != null || liveLocalId != null || entry.localId != null)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = entry.name,
        subtitle = subtitle,
        modifier = Modifier.testTag("worn_attachment_action_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            SafeListItem(
                headlineContent = { Text(touchLabel) },
                supportingContent = {
                    Text(
                        if (liveLocalId != null) {
                            stringResource(R.string.outfits_worn_attachment_touch_desc)
                        } else {
                            sceneUnavailableText
                        },
                    )
                },
                leadingContent = {
                    Icon(
                        imageVector = Icons.Filled.TouchApp,
                        contentDescription = null,
                        tint = if (canActInScene) cs.primary else cs.onSurfaceVariant,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .alpha(if (canActInScene) 1f else 0.5f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(touchLabel, entry.name)
                    }
                    .audioClickable(enabled = canActInScene, role = Role.Button) {
                        liveLocalId?.let(onTouch)
                    }
                    .testTag("worn_attachment_action_touch"),
            )
            SafeListItem(
                headlineContent = { Text(editLabel) },
                supportingContent = {
                    Text(
                        if (liveLocalId != null) {
                            stringResource(R.string.outfits_worn_attachment_edit_desc)
                        } else {
                            sceneUnavailableText
                        },
                    )
                },
                leadingContent = {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        tint = if (canActInScene) cs.primary else cs.onSurfaceVariant,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .alpha(if (canActInScene) 1f else 0.5f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(editLabel, entry.name)
                    }
                    .audioClickable(enabled = canActInScene, role = Role.Button) {
                        liveLocalId?.let(onEditInBuildStudio)
                    }
                    .testTag("worn_attachment_action_edit"),
            )
            if (inventoryItem != null) {
                SafeListItem(
                    headlineContent = { Text(attachToLabel) },
                    supportingContent = {
                        Text(stringResource(R.string.outfits_worn_attachment_attach_to_desc))
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .alpha(if (canMutate) 1f else 0.5f)
                        .semantics(mergeDescendants = true) {
                            contentDescription =
                                AccessibleControlsDefaults.formatEntityActionLabel(attachToLabel, entry.name)
                        }
                        .audioClickable(enabled = canMutate, role = Role.Button) {
                            onAttachTo(inventoryItem)
                        }
                        .testTag("worn_attachment_action_attach_to"),
                )
            }
            if (revealItemId != null) {
                SafeListItem(
                    headlineContent = { Text(findOriginalLabel) },
                    supportingContent = {
                        Text(stringResource(R.string.outfits_worn_attachment_find_original_desc))
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Filled.MyLocation,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription =
                                AccessibleControlsDefaults.formatEntityActionLabel(findOriginalLabel, entry.name)
                        }
                        .audioClickable(role = Role.Button) {
                            onFindOriginal(revealItemId)
                        }
                        .testTag("cof_find_original_${entry.testTagId}"),
                )
            }
            SafeListItem(
                headlineContent = {
                    Text(
                        text = takeOffLabel,
                        color = if (canDetach) cs.error else cs.onSurfaceVariant,
                    )
                },
                supportingContent = {
                    Text(stringResource(R.string.outfits_worn_attachment_take_off_desc))
                },
                leadingContent = {
                    Icon(
                        imageVector = Icons.Filled.RemoveCircleOutline,
                        contentDescription = null,
                        tint = if (canDetach) cs.error else cs.onSurfaceVariant,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .alpha(if (canDetach) 1f else 0.5f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(takeOffLabel, entry.name)
                    }
                    .audioClickable(enabled = canDetach, role = Role.Button, onClick = onTakeOff)
                    .testTag("worn_attachment_action_take_off"),
            )
        }
    }
}

@Composable
private fun CurrentlyWornWearableRow(
    worn: WornWearable,
    label: String,
    slotLayers: List<WornWearable>,
    isConnected: Boolean,
    isOutfitMutationBusy: Boolean,
    onEdit: () -> Unit,
    onFindOriginal: () -> Unit,
    onTakeOff: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val editActionLabel = stringResource(R.string.social_info_edit)
    val findOriginalActionLabel = stringResource(R.string.inventory_action_find_original)
    val isRequiredBodyPart = worn.isMandatoryBodyPart
    val layerIndex = slotLayers.indexOfFirst { it.itemId == worn.itemId }
    val slotLabel = stringResource(worn.wearableType.labelRes())
    val slotSubtitle =
        when {
            isRequiredBodyPart -> "$slotLabel · Required body part"
            slotLayers.size > 1 && layerIndex >= 0 -> "$slotLabel · Layer ${layerIndex + 1}"
            else -> slotLabel
        }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = slotSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedEntityIconButton(
                icon = Icons.Filled.Edit,
                actionLabel = editActionLabel,
                entityName = label,
                tint = cs.primary,
                iconSize = 18.dp,
                onClick = onEdit,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("worn_edit_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
            )
            ThemedEntityIconButton(
                icon = Icons.Filled.MyLocation,
                actionLabel = findOriginalActionLabel,
                entityName = label,
                iconSize = 18.dp,
                onClick = onFindOriginal,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("worn_find_original_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
            )
            ThemedHudChip(
                label = stringResource(R.string.social_info_take_off),
                icon = Icons.Filled.RemoveCircleOutline,
                enabled = !isRequiredBodyPart && isConnected && !isOutfitMutationBusy,
                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Take Off", label),
                onClick = onTakeOff,
                modifier =
                Modifier
                    .defaultMinSize(
                        minHeight = 48.dp,
                    ).testTag("worn_takeoff_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedOutfitLookbookCard(
    host: ViewerHost,
    inv: app.linkpoint.core.model.InventoryState,
    folder: app.linkpoint.core.model.InventoryFolder,
    isActiveOutfit: Boolean,
    isPinned: Boolean,
    isExpanded: Boolean,
    isLoadingContents: Boolean,
    thumbnailRevision: Long,
    onToggleExpand: () -> Unit,
    onTogglePin: () -> Unit,
    onRefreshThumbnail: () -> Unit,
    onWear: () -> Unit,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    isOutfitSwapBusy: Boolean = false,
    isThisOutfitBusy: Boolean = false,
    wornWearables: Map<WearableType, List<app.linkpoint.core.model.WornWearable>> = emptyMap(),
    wornAttachmentIds: Set<UUID> = emptySet(),
    isConnected: Boolean = true,
    onWearItem: (InventoryItem, Boolean) -> Unit = { _, _ -> },
    onTakeOffOrDetachItem: (InventoryItem) -> Unit = {},
    onRemoveItemFromOutfit: (InventoryItem) -> Unit = {},
    onFindOriginalItem: (InventoryItem) -> Unit = {},
    onEditWearableItem: ((WornWearable) -> Unit)? = null,
    compactMode: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val itemCount =
        remember(inv, folder.id) {
            if (folder.id in inv.loaded) {
                inv.items[folder.id]
                    .orEmpty()
                    .count { it.assetType != InventoryActionLogic.ASSET_LINK_FOLDER }
            } else {
                null
            }
        }
    ThemedCard(
        modifier = modifier.testTag("outfit_card_${folder.id}"),
        border = if (isActiveOutfit) BorderStroke(2.dp, cs.primary) else null,
        accentBarColor = if (isActiveOutfit) cs.primary else null,
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            OutfitLookbookThumbnailBox(
                host = host,
                folder = folder,
                isActive = isActiveOutfit,
                isPinned = isPinned,
                thumbnailRevision = thumbnailRevision,
                itemCount = itemCount,
                onTogglePin = onTogglePin,
                pinButtonTestTag = "outfit_pin_${folder.id}",
                activeBadgeTestTag = "outfit_active_badge_${folder.id}",
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = LocalLinkpointLook.current.densityTokens.cardPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .audioClickable(
                            role = Role.Button,
                            onClickLabel = stringResource(
                                if (isExpanded) R.string.outfits_collapse_contents_cd else R.string.outfits_expand_contents_cd,
                            ),
                            onClick = onToggleExpand,
                        )
                        .linkpointExpandableState(
                            expanded = isExpanded,
                            expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                            collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                        )
                        .testTag("outfit_expand_${folder.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isActiveOutfit) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (isExpanded) {
                    SavedOutfitContentsList(
                        folderId = folder.id,
                        inv = inv,
                        wornWearables = wornWearables,
                        wornAttachmentIds = wornAttachmentIds,
                        isLoadingContents = isLoadingContents,
                        isConnected = isConnected,
                        isOutfitSwapBusy = isOutfitSwapBusy,
                        onWearItem = onWearItem,
                        onTakeOffOrDetachItem = onTakeOffOrDetachItem,
                        onRemoveItemFromOutfit = onRemoveItemFromOutfit,
                        testTagPrefix = "outfit",
                        onFindOriginalItem = onFindOriginalItem,
                        onEditWearableItem = onEditWearableItem,
                    )
                }
                val refreshThumbLabel = stringResource(R.string.outfits_action_refresh_thumbnail)
                val renameLabel = stringResource(R.string.outfits_action_rename)
                val deleteLabel = stringResource(R.string.settings_outfits_appearance_delete_2)
                OutfitFolderActionBar(
                    entityName = folder.name,
                    enabled = isConnected && !isOutfitSwapBusy,
                    layout = if (compactMode) {
                        OutfitFolderActionBarLayout.COMPACT_WITH_OVERFLOW
                    } else {
                        OutfitFolderActionBarLayout.INLINE_CHIPS
                    },
                    wearTestTag = "outfit_wear_${folder.id}",
                    addTestTag = "outfit_add_${folder.id}",
                    removeTestTag = "outfit_remove_${folder.id}",
                    overflowButtonTestTag = "outfit_more_${folder.id}",
                    onWear = onWear,
                    onAdd = onAdd,
                    onRemove = onRemove,
                    extraOverflowActions = listOf(
                        OutfitFolderOverflowAction(
                            label = refreshThumbLabel,
                            icon = Icons.Filled.PhotoCamera,
                            testTag = "outfit_refresh_thumb_${folder.id}",
                            onClick = onRefreshThumbnail,
                        ),
                        OutfitFolderOverflowAction(
                            label = renameLabel,
                            icon = Icons.Filled.Edit,
                            testTag = "outfit_rename_${folder.id}",
                            enabled = isConnected && !isOutfitSwapBusy,
                            onClick = onRename,
                        ),
                        OutfitFolderOverflowAction(
                            label = deleteLabel,
                            icon = Icons.Filled.Delete,
                            testTag = "outfit_delete_${folder.id}",
                            enabled = isConnected && !isOutfitSwapBusy,
                            isDestructive = true,
                            onClick = onDelete,
                        ),
                    ),
                    trailingContent = if (isThisOutfitBusy) {
                        {
                            CrystalLoader(
                                modifier = Modifier
                                    .size(16.dp)
                                    .linkpointPoliteStatus("Updating ${folder.name}…")
                                    .testTag("outfit_busy_loader_${folder.id}"),
                                variant = CrystalLoaderVariant.Inline,
                                contentDescription = null,
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
    }
}

private fun launchAppearanceTabShapeSync(
    host: ViewerHost,
    context: Context,
    selfId: UUID?,
    isConnected: Boolean,
    disconnectedMessage: String,
    fallbackError: String,
    paramsToSave: ByteArray,
    itemIdToSave: UUID?,
    activeShapeAtStart: LLWearable?,
    saveAsNew: Boolean,
    newName: String?,
    saveAndSyncShapeAction: suspend (ByteArray, Boolean, String?) -> Boolean,
    onError: (String) -> Unit,
    onFinished: () -> Unit,
) {
    host.appearanceDraft.onSyncStarted(
        saveAsNew = saveAsNew,
        newShapeName = newName,
    )
    val _ = host.session.launchAppearanceSave(Dispatchers.Main.immediate) {
        try {
            val outcome =
                executeShapeSync(
                    isConnected = isConnected,
                    disconnectedError = disconnectedMessage,
                    clearSyncStatus = host.session::clearAppearanceSyncStatus,
                    currentSyncState = { host.session.appearanceSyncState.value },
                    fallbackError = fallbackError,
                    context = context,
                ) {
                    saveAndSyncShapeAction(
                        paramsToSave,
                        saveAsNew,
                        newName,
                    )
                }
            if (outcome.persisted) {
                val syncedWornShape = host.session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()
                val syncedShapeItemId = syncedWornShape?.itemId ?: itemIdToSave
                val resolvedShapeName =
                    newName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: syncedWornShape?.name?.takeIf { it.isNotBlank() }
                val syncedShape =
                    (
                        host.appearanceDraft.state.value.activeWearableFor(WearableType.SHAPE, syncedShapeItemId)
                            ?: activeShapeAtStart
                        )?.let { shape ->
                        if (saveAsNew) {
                            shape.asOwnedEditableCopy(
                                newName = resolvedShapeName,
                                ownerId = selfId ?: WearablePermissions.NULL_UUID,
                            )
                        } else {
                            shape
                        }
                    }
                host.appearanceDraft.onWearableSaved(
                    slot = WearableType.SHAPE,
                    savedWearable = syncedShape,
                    itemId = itemIdToSave,
                    newItemId = syncedShapeItemId,
                )
                if (!outcome.baked && outcome.errorMessage != null) {
                    onError(outcome.errorMessage)
                }
            } else {
                if (outcome.errorMessage != null) {
                    onError(outcome.errorMessage)
                }
                host.appearanceDraft.onSyncFinishedWithError()
            }
        } finally {
            onFinished()
        }
    }
}

private fun launchAppearanceTabWearableInPlaceSave(
    host: ViewerHost,
    context: Context,
    selfId: UUID?,
    isConnected: Boolean,
    disconnectedMessage: String,
    slotToSave: WearableType,
    wearableToSave: LLWearable,
    itemIdToSave: UUID?,
    displayNameToSave: String,
    saveWearableInPlaceAction: suspend (WearableType, LLWearable, ByteArray?, UUID?) -> UUID,
    onStatus: (String) -> Unit,
    onError: (String) -> Unit,
    onFailedIntent: (FailedWearableSaveIntent?) -> Unit,
    onFinished: () -> Unit,
) {
    val _ = host.session.launchAppearanceSave(Dispatchers.Main.immediate) {
        try {
            val outcome =
                executeWearableInPlaceSave(
                    isConnected = isConnected,
                    disconnectedError = disconnectedMessage,
                    clearSyncStatus = host.session::clearAppearanceSyncStatus,
                    currentSyncState = { host.session.appearanceSyncState.value },
                    fallbackError = context.getString(R.string.settings_outfits_error_save_wearable),
                    context = context,
                ) {
                    val _ =
                        saveWearableInPlaceAction(
                            slotToSave,
                            wearableToSave,
                            null,
                            itemIdToSave,
                        )
                }
            if (outcome.saved) {
                onFailedIntent(null)
                recordAppearanceWearableSaved(
                    host = host,
                    selfId = selfId,
                    slot = slotToSave,
                    savedWearable = wearableToSave,
                    itemId = itemIdToSave,
                )
            } else {
                onFailedIntent(FailedWearableSaveIntent.InPlace(slot = slotToSave, itemId = itemIdToSave))
            }
            if (outcome.errorMessage != null) {
                onError(outcome.errorMessage)
            } else if (outcome.saved) {
                onStatus(context.getString(R.string.social_outfits_status_saved, displayNameToSave))
            } else {
                onError(context.getString(R.string.social_outfits_error_save_wearable_copy))
            }
        } finally {
            onFinished()
        }
    }
}

private fun launchAppearanceTabWearableCopySave(
    host: ViewerHost,
    context: Context,
    selfId: UUID?,
    isConnected: Boolean,
    disconnectedMessage: String,
    slotToCopy: WearableType,
    wearableToCopy: LLWearable,
    chosenName: String,
    itemIdToCopy: UUID?,
    saveWearableAsCopyAction: suspend (WearableType, LLWearable, String, ByteArray?, UUID?) -> WornWearable,
    onSelectNewLayer: (WearableType, UUID) -> Unit,
    onStatus: (String) -> Unit,
    onError: (String) -> Unit,
    onFailedIntent: (FailedWearableSaveIntent?) -> Unit,
    onFinished: () -> Unit,
) {
    val _ = host.session.launchAppearanceSave(Dispatchers.Main.immediate) {
        try {
            val outcome =
                executeWearableCopySave(
                    isConnected = isConnected,
                    disconnectedError = disconnectedMessage,
                    clearSyncStatus = host.session::clearAppearanceSyncStatus,
                    currentSyncState = { host.session.appearanceSyncState.value },
                    fallbackError = context.getString(R.string.settings_outfits_error_save_wearable_copy),
                    context = context,
                ) {
                    saveWearableAsCopyAction(
                        slotToCopy,
                        wearableToCopy,
                        chosenName,
                        null,
                        itemIdToCopy,
                    )
                }
            val newWorn = outcome.newWorn
            if (newWorn != null) {
                onFailedIntent(null)
                val savedCopy = wearableToCopy.asOwnedEditableCopy(
                    newName = newWorn.name,
                    ownerId = selfId ?: WearablePermissions.NULL_UUID,
                )
                onSelectNewLayer(slotToCopy, newWorn.itemId)
                recordAppearanceWearableSaved(
                    host = host,
                    selfId = selfId,
                    slot = slotToCopy,
                    savedWearable = savedCopy,
                    itemId = itemIdToCopy,
                    newItemId = newWorn.itemId,
                )
            } else {
                onFailedIntent(
                    FailedWearableSaveIntent.Copy(
                        slot = slotToCopy,
                        itemId = itemIdToCopy,
                        chosenName = chosenName,
                    ),
                )
            }
            if (outcome.errorMessage != null) {
                onError(outcome.errorMessage)
            } else if (newWorn != null) {
                onStatus(context.getString(R.string.social_outfits_status_saved_and_wearing, newWorn.name))
            } else {
                onError(context.getString(R.string.social_outfits_error_save_wearable_copy))
            }
        } finally {
            onFinished()
        }
    }
}

@Composable
private fun AppearanceWearableFetchEffect(
    host: ViewerHost,
    selectedSlot: WearableType,
    wornItemId: UUID?,
    wornAssetId: UUID?,
    loadRetryNonce: Int,
    onClearError: () -> Unit,
) {
    val ctx = LocalContext.current
    LaunchedEffect(selectedSlot, wornItemId, wornAssetId, loadRetryNonce) {
        val currentDraft = host.appearanceDraft.state.value
        if (BodyShapeEditorLogic.shouldSkipWearableFetch(currentDraft, selectedSlot, wornItemId)) {
            return@LaunchedEffect
        }
        host.appearanceDraft.onWearableLoading(selectedSlot, wornItemId)
        onClearError()
        var failureReason: String? = null
        val loaded =
            try {
                host.session.fetchWornWearable(selectedSlot, wornItemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureReason = e.toUserFacingError(ctx)
                null
            }
        if (loaded != null) {
            host.appearanceDraft.onWearableLoaded(selectedSlot, loaded, wornItemId)
        } else {
            host.appearanceDraft.onWearableLoadFailed(selectedSlot, failureReason, wornItemId)
        }
    }
}

@Composable
internal fun AppearanceEditorTab(
    host: ViewerHost,
    focusShapeSlotNonce: Int = 0,
    canModifyWearableOverride: ((WearableType, UUID?) -> Boolean)? = null,
    canSaveWearableInPlaceOverride: ((WearableType, UUID?) -> Boolean)? = null,
    saveWearableInPlaceAction: suspend (WearableType, LLWearable, ByteArray?, UUID?) -> UUID = { type, wearable, visualParams, itemId ->
        host.session.saveWearableInPlace(
            wearableType = type,
            wearable = wearable,
            visualParams = visualParams,
            itemId = itemId,
        )
    },
    saveWearableAsCopyAction: suspend (
        WearableType,
        LLWearable,
        String,
        ByteArray?,
        UUID?,
    ) -> app.linkpoint.core.model.WornWearable = { type, wearable, newName, visualParams, itemId ->
        host.session.saveWearableAsCopy(
            wearableType = type,
            wearable = wearable,
            newName = newName,
            visualParams = visualParams,
            itemId = itemId,
        )
    },
    saveAndSyncShapeAction: suspend (ByteArray, Boolean, String?) -> Boolean = { visualParams, saveAsNew, newShapeName ->
        host.session.saveAndSyncShape(
            visualParams = visualParams,
            saveAsNew = saveAsNew,
            newShapeName = newShapeName,
        )
    },
    rebakeAction: () -> Unit = { host.session.rebakeAvatarTextures() },
) {
    val selfId = host.session.selfId
    val ctx = LocalContext.current
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val hoverHeight by host.localHoverHeight.collectAsState()
    val connState by host.session.state.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    val sessionSaveActive by host.session.appearanceSaveActive.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val pendingWearableEdit by host.pendingWearableEdit.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isConnected = connState == ConnectionState.CONNECTED
    val isSyncActive = syncState.isActive || sessionSaveActive
    val disconnectedMessage = stringResource(R.string.settings_outfits_appearance_shape_disconnected)

    val baseSlots =
        remember {
            listOf(WearableType.SHAPE, WearableType.SKIN, WearableType.HAIR, WearableType.EYES)
        }
    val availableSlots =
        remember(wornWearables) {
            val wornClothing =
                wornWearables.entries
                    .asSequence()
                    .filter { (slot, layers) -> !slot.isBodyPart && layers.isNotEmpty() }
                    .map { it.key }
                    .sortedBy { it.code }
                    .toList()
            baseSlots + wornClothing
        }

    var selectedSlot by rememberSaveable { mutableStateOf(WearableType.SHAPE) }
    LaunchedEffect(focusShapeSlotNonce) {
        if (focusShapeSlotNonce > 0) {
            selectedSlot = WearableType.SHAPE
        }
    }
    LaunchedEffect(availableSlots) {
        if (selectedSlot !in availableSlots) {
            selectedSlot = WearableType.SHAPE
        }
    }

    val editorState by host.appearanceDraft.state.collectAsState()
    LaunchedEffect(selfId) {
        host.appearanceDraft.bindSelfId(selfId, host.session.scene.avatarAppearance(selfId))
    }
    LaunchedEffect(selfId, appearanceRevision) {
        val latest = host.session.scene.avatarAppearance(selfId)
        host.appearanceDraft.onAppearanceUpdate(selfId, latest)
    }
    val params = editorState.params
    val isMale = editorState.isMale
    val shapeCategories = remember { VisualParams.SHAPE_CATEGORIES }
    var selectedShapeCategory by rememberSaveable { mutableStateOf(shapeCategories.first()) }
    var shapeSearchQuery by rememberSaveable { mutableStateOf("") }

    var loadRetryNonce by remember { mutableStateOf(0) }
    var savingWearable by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lastFailedWearableSave by remember { mutableStateOf<FailedWearableSaveIntent?>(null) }
    LaunchedEffect(syncState) {
        if (syncState is AppearanceSyncState.Succeeded || syncState.isActive) {
            errorMessage = null
        }
    }
    var showSaveCopyDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var copyNameDraft by remember { mutableStateOf("") }
    var pickingTextureSlot by remember { mutableStateOf<WearableTextureSlotSpec?>(null) }
    var manualTextureUuid by remember { mutableStateOf("") }

    val wornShapeItem = remember(inv, wornWearables) { host.session.wornShapeInventoryItem(inv) }
    val defaultShapeFallback = stringResource(R.string.settings_outfits_default_shape_name)
    val baseShapeName = remember(wornShapeItem, wornWearables, defaultShapeFallback) {
        wornShapeItem?.name?.takeIf { it.isNotBlank() }
            ?: wornWearables[WearableType.SHAPE]?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: defaultShapeFallback
    }
    val defaultNewShapeName = stringResource(R.string.settings_outfits_edited_shape_name, baseShapeName).take(63)

    var selectedLayerIds by remember { mutableStateOf<Map<WearableType, UUID>>(emptyMap()) }
    LaunchedEffect(pendingWearableEdit) {
        val request = pendingWearableEdit ?: return@LaunchedEffect
        val resolved = resolvePendingWearableEditTarget(request, availableSlots, wornWearables, selectedLayerIds)
        selectedSlot = resolved.selectedSlot
        selectedLayerIds = resolved.selectedLayerIds
        host.consumeWearableEdit(request.requestId)
    }
    val slotLayers = wornWearables[selectedSlot].orEmpty()
    val selectedLayerId = selectedLayerIds[selectedSlot]
    val wornEntry = slotLayers.firstOrNull { it.itemId == selectedLayerId } ?: slotLayers.lastOrNull()
    val wornItemId = wornEntry?.itemId
    val wornAssetId = wornEntry?.assetId
    LaunchedEffect(selectedSlot, wornItemId) {
        lastFailedWearableSave = null
    }

    AppearanceWearableFetchEffect(
        host = host,
        selectedSlot = selectedSlot,
        wornItemId = wornItemId,
        wornAssetId = wornAssetId,
        loadRetryNonce = loadRetryNonce,
        onClearError = { errorMessage = null },
    )

    val slotLoadState = editorState.loadStateFor(selectedSlot, wornItemId)
    val loadingWearable = slotLoadState is WearableLoadState.Loading
    val wearableLoadFailed = slotLoadState is WearableLoadState.LoadFailed
    val activeWearable = editorState.activeWearableFor(selectedSlot, wornItemId)
    val isSlotDirty = editorState.isSlotDirty(selectedSlot, wornItemId)
    val canModify =
        wornEntry != null &&
            (
                canModifyWearableOverride?.invoke(selectedSlot, wornItemId)
                    ?: host.session.canModifyWearable(selectedSlot, wornItemId)
                ) &&
            (activeWearable?.permissions?.isModifiable != false)
    val canSaveInPlace =
        BodyShapeEditorLogic.canSaveWearableInPlace(
            loadState = slotLoadState,
            isSlotDirty = isSlotDirty,
            canModify = canModify,
            hasRequiredCap =
            isConnected &&
                (
                    canSaveWearableInPlaceOverride?.invoke(selectedSlot, wornItemId)
                        ?: host.session.canSaveWearableInPlace(selectedSlot, wornItemId)
                    ),
            saving = savingWearable,
            syncActive = isSyncActive,
        )
    val canEditSliders =
        BodyShapeEditorLogic.canEditWearableSliders(
            loadState = slotLoadState,
            hasActiveWearable = activeWearable != null,
            saving = savingWearable,
            syncActive = isSyncActive,
        )
    val canSaveAsCopy =
        BodyShapeEditorLogic.canSaveWearableAsCopy(
            isConnected = isConnected,
            selectedSlot = selectedSlot,
            hasActiveWearable = activeWearable != null,
            loading = loadingWearable,
            saving = savingWearable,
            syncActive = isSyncActive,
        )
    val canConfirmCopySave =
        BodyShapeEditorLogic.canConfirmWearableCopySave(
            isConnected = isConnected,
            hasActiveWearable = activeWearable != null,
            saving = savingWearable,
            syncActive = isSyncActive,
        )
    val canEditTextures =
        BodyShapeEditorLogic.canEditWearableTextures(
            hasActiveWearable = activeWearable != null,
            saving = savingWearable,
            syncActive = isSyncActive,
        )

    fun applyPreview(
        nextWearable: LLWearable?,
        nextParams: ByteArray,
        editedSpec: ShapeSliderSpec? = null,
    ) {
        host.appearanceDraft.onWearableEdited(selectedSlot, nextWearable, nextParams, wornItemId)
        statusMessage = null
        errorMessage = null
        applyShapePreviewToScene(
            host = host,
            selfId = selfId,
            nextParams = nextParams,
            editedSpec = editedSpec,
            authoritative = false,
        )
    }

    fun launchShapeSync(
        saveAsNew: Boolean,
        newName: String? = null,
    ) {
        if (isSyncActive || savingWearable || host.session.appearanceSaveActive.value) return
        if (!saveAsNew && slotLoadState !is WearableLoadState.Loaded) return
        statusMessage = null
        errorMessage = null
        savingWearable = true
        launchAppearanceTabShapeSync(
            host = host,
            context = ctx,
            selfId = selfId,
            isConnected = isConnected,
            disconnectedMessage = disconnectedMessage,
            fallbackError = ctx.getString(R.string.settings_outfits_error_shape_sync_failed),
            paramsToSave = host.appearanceDraft.state.value.params.copyOf(),
            itemIdToSave = wornItemId,
            activeShapeAtStart = activeWearable,
            saveAsNew = saveAsNew,
            newName = newName,
            saveAndSyncShapeAction = saveAndSyncShapeAction,
            onError = { errorMessage = it },
            onFinished = { savingWearable = false },
        )
    }

    fun discardCurrentSlot() {
        lastFailedWearableSave = null
        discardAppearanceEditorSlot(
            host = host,
            context = ctx,
            selfId = selfId,
            slot = selectedSlot,
            itemId = wornItemId,
            scope = scope,
            snack = snack,
            onStatus = { statusMessage = it },
            onClearError = { errorMessage = null },
        )
    }

    val groupedSliders =
        remember(selectedSlot, isMale) {
            BodyShapeEditorLogic.groupedSlidersForSlot(selectedSlot, isMale)
        }
    val shapeSliderCount = remember(groupedSliders) { groupedSliders.values.sumOf { it.size } }
    val trimmedShapeQuery = shapeSearchQuery.trim()
    val visibleShapeSliders =
        remember(selectedSlot, selectedShapeCategory, trimmedShapeQuery, isMale) {
            BodyShapeEditorLogic.visibleSliders(
                slot = selectedSlot,
                selectedCategory = selectedShapeCategory,
                query = trimmedShapeQuery,
                isMale = isMale,
            )
        }
    val textureSlots = remember(selectedSlot) { VisualParams.textureSlotsFor(selectedSlot) }
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val textureProjection by produceState(
        initialValue = InventoryTextureProjection(),
        key1 = inv.items,
        key2 = activeLocaleTags,
        key3 = defaultLocale,
    ) {
        value = projectInventoryTexturesOffMainThread(inv.items, Dispatchers.Default)
    }
    val inventoryTextures = textureProjection.textures
    val textureNameByAssetId = textureProjection.nameByAssetId

    val selectedSlotLabel = stringResource(selectedSlot.labelRes())
    val wearableDisplayName =
        activeWearable?.name?.takeIf { it.isNotBlank() }
            ?: wornEntry?.name?.takeIf { it.isNotBlank() }
            ?: selectedSlotLabel

    fun launchWearableInPlaceSave() {
        if (savingWearable || isSyncActive || host.session.appearanceSaveActive.value) return
        val wearableToSave = activeWearable ?: return
        savingWearable = true
        errorMessage = null
        statusMessage = null
        launchAppearanceTabWearableInPlaceSave(
            host = host,
            context = ctx,
            selfId = selfId,
            isConnected = isConnected,
            disconnectedMessage = disconnectedMessage,
            slotToSave = selectedSlot,
            wearableToSave = wearableToSave,
            itemIdToSave = wornItemId,
            displayNameToSave = wearableDisplayName,
            saveWearableInPlaceAction = saveWearableInPlaceAction,
            onStatus = { statusMessage = it },
            onError = { errorMessage = it },
            onFailedIntent = { lastFailedWearableSave = it },
            onFinished = { savingWearable = false },
        )
    }

    fun launchWearableCopySave(chosenName: String) {
        if (savingWearable || isSyncActive || host.session.appearanceSaveActive.value) return
        val wearableToCopy = activeWearable ?: return
        savingWearable = true
        errorMessage = null
        statusMessage = null
        launchAppearanceTabWearableCopySave(
            host = host,
            context = ctx,
            selfId = selfId,
            isConnected = isConnected,
            disconnectedMessage = disconnectedMessage,
            slotToCopy = selectedSlot,
            wearableToCopy = wearableToCopy,
            chosenName = chosenName,
            itemIdToCopy = wornItemId,
            saveWearableAsCopyAction = saveWearableAsCopyAction,
            onSelectNewLayer = { slot, newItemId ->
                selectedLayerIds = selectedLayerIds + (slot to newItemId)
            },
            onStatus = { statusMessage = it },
            onError = { errorMessage = it },
            onFailedIntent = { lastFailedWearableSave = it },
            onFinished = { savingWearable = false },
        )
    }
    val cardTitleRes =
        if (canModify) R.string.settings_outfits_appearance_editable_title else R.string.settings_outfits_appearance_readonly_title
    val cardTitle = stringResource(cardTitleRes, wearableDisplayName)
    val subtitleText =
        when {
            savingWearable || isSyncActive -> {
                stringResource(R.string.settings_outfits_appearance_saving_wearable)
            }

            loadingWearable -> {
                stringResource(R.string.settings_outfits_appearance_loading_wearable)
            }

            errorMessage != null -> {
                errorMessage!!
            }

            isSlotDirty -> {
                stringResource(R.string.settings_outfits_appearance_unsaved_changes)
            }

            statusMessage != null -> {
                statusMessage!!
            }

            !canModify -> {
                stringResource(R.string.settings_outfits_appearance_no_modify_hint)
            }

            else -> {
                stringResource(R.string.settings_outfits_appearance_saved)
            }
        }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("appearance_editor_list"),
            contentPadding = LocalLinkpointLook.current.densityTokens.screenContentPadding,
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        ) {
            // 1. Horizontal Wearable Slot Chips
            item(key = "appearance_slot_chips") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.fillMaxWidth().testTag("appearance_slot_chips"),
                ) {
                    items(availableSlots, key = { it.code }) { slot ->
                        val isSelected = slot == selectedSlot
                        val chipHasDirty = editorState.hasDirtyLayerInSlot(slot)
                        val layerCount = wornWearables[slot].orEmpty().size
                        val slotTitle = stringResource(slot.labelRes()).let { lbl ->
                            if (slot.allowsMultipleLayers && layerCount > 1) "$lbl ($layerCount)" else lbl
                        }
                        ThemedClickableSurface(
                            onClick = { selectedSlot = slot },
                            enabled = !savingWearable && !isSyncActive,
                            shape = LocalLinkpointLook.current.chipShape,
                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainer,
                            contentColor = if (isSelected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            border = if (isSelected) null else BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("appearance_slot_${slot.name.lowercase()}"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = if (chipHasDirty) "$slotTitle •" else slotTitle,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            // 1b. Inline Stacked Layer Selector Chips (shown for multi-layer BoM/clothing slots)
            if (selectedSlot.allowsMultipleLayers && slotLayers.size > 1) {
                item(key = "appearance_layer_chips_${selectedSlot.code}") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_outfits_appearance_layers_header),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text =
                                pluralStringResource(
                                    R.plurals.settings_outfits_appearance_layers_active_count,
                                    slotLayers.size,
                                    slotLayers.size,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            contentPadding = PaddingValues(horizontal = 2.dp),
                            modifier = Modifier.fillMaxWidth().testTag("appearance_layer_chips"),
                        ) {
                            itemsIndexed(slotLayers, key = { _, layer -> layer.itemId }) { index, layer ->
                                val isLayerSelected = layer.itemId == wornItemId
                                val isLayerDirty = editorState.isSlotDirty(selectedSlot, layer.itemId)
                                val layerName = layer.name.ifBlank { selectedSlotLabel }
                                val chipLabel = "${index + 1}. $layerName"
                                ThemedChip(
                                    selected = isLayerSelected,
                                    enabled = !savingWearable && !isSyncActive,
                                    onClick = {
                                        selectedLayerIds = selectedLayerIds + (selectedSlot to layer.itemId)
                                    },
                                    label = {
                                        Text(
                                            text = if (isLayerDirty) "$chipLabel •" else chipLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("appearance_layer_${selectedSlot.name.lowercase()}_$index"),
                                )
                            }
                        }
                    }
                }
            }

            // 2. Compact Action Card (Title, Unsaved Status, Discard, Save, Save As Copy)
            item(key = "appearance_action_card") {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainer,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("appearance_action_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(LocalLinkpointLook.current.densityTokens.screenPadding),
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = cardTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color =
                                    when {
                                        errorMessage != null -> cs.error
                                        isSlotDirty -> cs.primary
                                        else -> cs.onSurfaceVariant
                                    },
                                    modifier = Modifier.linkpointPoliteStatus().testTag("appearance_status_text"),
                                )
                            }
                            ThemedButton(
                                enabled = isSlotDirty && !savingWearable && !isSyncActive,
                                variant = ThemedButtonVariant.TEXT,
                                onClick = { discardCurrentSlot() },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("appearance_discard"),
                            ) {
                                Text(stringResource(R.string.settings_outfits_appearance_discard))
                            }
                        }
                        if (wearableLoadFailed) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.subtleContainerTint(ContainerTone.ERROR),
                                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth().testTag("appearance_load_error_banner"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                                ) {
                                    Icon(
                                        Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = cs.error,
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_outfits_appearance_wearable_load_failed),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onErrorContainer,
                                        modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                                    )
                                    ThemedButton(
                                        onClick = { loadRetryNonce++ },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("appearance_load_retry_button"),
                                        variant = ThemedButtonVariant.TEXT,
                                    ) {
                                        Text(stringResource(R.string.settings_outfits_appearance_retry))
                                    }
                                }
                            }
                        }
                        AppearanceEditorSyncStatusBanner(
                            syncState = syncState,
                            errorMessage = errorMessage,
                            isConnected = isConnected,
                            selectedSlot = selectedSlot,
                            onSaveAsNewShape = { showSaveAsDialog = true },
                            onRetry = {
                                when (
                                    val action =
                                        resolveAppearanceEditorRetryAction(
                                            selectedSlot = selectedSlot,
                                            wornItemId = wornItemId,
                                            syncState = syncState,
                                            lastFailedWearableSave = lastFailedWearableSave,
                                            canModify = canModify,
                                            hasActiveWearable = activeWearable != null,
                                            savingWearable = savingWearable,
                                            isSyncActive = isSyncActive,
                                            shapeSyncRetryRequest = host.appearanceDraft.state.value.shapeSyncRetryRequest,
                                        )
                                ) {
                                    AppearanceEditorRetryAction.Ignore -> Unit

                                    AppearanceEditorRetryAction.Rebake -> {
                                        errorMessage = null
                                        statusMessage = null
                                        executeRebakeAction(
                                            isConnected = isConnected,
                                            disconnectedError = disconnectedMessage,
                                            fallbackError = ctx.getString(R.string.bom_layer_error_rebake_unavailable),
                                            context = ctx,
                                        ) { rebakeAction() }?.let {
                                            errorMessage = it
                                        }
                                    }

                                    AppearanceEditorRetryAction.RetryShapeInPlace -> {
                                        errorMessage = null
                                        statusMessage = null
                                        launchShapeSync(saveAsNew = false)
                                    }

                                    is AppearanceEditorRetryAction.RetryShapeSaveAsNew -> {
                                        errorMessage = null
                                        statusMessage = null
                                        launchShapeSync(
                                            saveAsNew = true,
                                            newName = action.newShapeName,
                                        )
                                    }

                                    AppearanceEditorRetryAction.RetryWearableInPlace -> {
                                        launchWearableInPlaceSave()
                                    }

                                    is AppearanceEditorRetryAction.RetryWearableCopy -> {
                                        launchWearableCopySave(action.chosenName)
                                    }

                                    AppearanceEditorRetryAction.OpenSaveCopyDialog -> {
                                        copyNameDraft = "$wearableDisplayName (Copy)".take(63)
                                        showSaveCopyDialog = true
                                    }
                                }
                            },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                        ) {
                            ThemedButton(
                                enabled = canSaveInPlace,
                                onClick = { launchWearableInPlaceSave() },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("appearance_save"),
                            ) {
                                Text(stringResource(R.string.settings_outfits_appearance_save))
                            }
                            ThemedButton(
                                enabled = canSaveAsCopy,
                                variant =
                                if (!canModify && !loadingWearable && wornEntry != null) {
                                    ThemedButtonVariant.PRIMARY
                                } else {
                                    ThemedButtonVariant.OUTLINED
                                },
                                onClick = {
                                    if (selectedSlot == WearableType.SHAPE) {
                                        showSaveAsDialog = true
                                    } else {
                                        copyNameDraft = "$wearableDisplayName (Copy)".take(63)
                                        showSaveCopyDialog = true
                                    }
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(
                                        if (selectedSlot ==
                                            WearableType.SHAPE
                                        ) {
                                            "shape_save_as_new"
                                        } else {
                                            "appearance_save_as_copy"
                                        },
                                    ),
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text =
                                    if (selectedSlot == WearableType.SHAPE) {
                                        stringResource(R.string.settings_outfits_appearance_save_as_new_shape)
                                    } else {
                                        stringResource(R.string.settings_outfits_appearance_save_as_copy)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selectedSlot == WearableType.SHAPE) {
                            ThemedHudChip(
                                label = stringResource(R.string.settings_outfits_appearance_live_3d_preview),
                                icon = Icons.Filled.ViewInAr,
                                active = true,
                                onClick = {
                                    host.requestAppNavigation(
                                        tab = "WORLD",
                                        worldTool = "BODY_SHAPE",
                                        zenMode = false,
                                    )
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_open_live_preview"),
                            )
                        }
                    }
                }
            }

            // 3. Curated Parameter Sliders Grouped by Category (with search + category filter for 83 Shape params)
            if (selectedSlot == WearableType.SHAPE) {
                item(key = "shape_hover_height") {
                    ThemedToolPanel(
                        title = stringResource(R.string.appearance_grid_hover_title),
                        subtitle = stringResource(R.string.appearance_grid_hover_subtitle),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = LocaleFormatters.formatSignedMeters(hoverHeight),
                                style = MaterialTheme.typography.headlineSmall,
                                color = cs.primary,
                                modifier = Modifier.testTag("shape_hover_value"),
                            )
                            ThemedButton(
                                onClick = { host.setLocalHoverHeight(0f, syncImmediately = true) },
                                enabled = abs(hoverHeight) > 0.004f,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_reset"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_quick_prefs_reset_0_00m))
                            }
                        }
                        ThemedLabeledSlider(
                            label = stringResource(R.string.appearance_grid_hover_title),
                            value = hoverHeight.coerceIn(-2.0f, 2.0f),
                            onValueChange = { next ->
                                val snapped = if (abs(next) < 0.015f) 0f else next
                                host.setLocalHoverHeight(snapped)
                            },
                            valueRange = -2.0f..2.0f,
                            unit = SliderValueUnit.METERS,
                            valueFormatter = { LocaleFormatters.formatSignedMeters(it) },
                            showHeader = false,
                            sliderModifier = Modifier.testTag("shape_hover_slider"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.appearance_grid_hover_min),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.appearance_grid_hover_max),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedButton(
                                onClick = {
                                    host.setLocalHoverHeight(hoverHeight - 0.01f, syncImmediately = true)
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_minus"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Remove,
                                    contentDescription = stringResource(R.string.hover_height_decrease_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.appearance_grid_hover_step_minus))
                            }
                            ThemedButton(
                                onClick = {
                                    host.setLocalHoverHeight(hoverHeight + 0.01f, syncImmediately = true)
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_plus"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = stringResource(R.string.hover_height_increase_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.appearance_grid_hover_step_plus))
                            }
                        }
                    }
                }
                item(key = "shape_history_bar_item") {
                    BodyShapeHistoryBar(
                        editorState = editorState,
                        isSyncInProgress = savingWearable || isSyncActive,
                        onUndo = {
                            val nextState = host.appearanceDraft.onUndo()
                            applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.previewParams)
                            errorMessage = null
                            statusMessage = ctx.getString(R.string.settings_outfits_appearance_undid_edit)
                        },
                        onRedo = {
                            val nextState = host.appearanceDraft.onRedo()
                            applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.previewParams)
                            errorMessage = null
                            statusMessage = ctx.getString(R.string.settings_outfits_appearance_redid_edit)
                        },
                        onToggleCompare = {
                            val nextState = host.appearanceDraft.onToggleCompareBaseline()
                            applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.previewParams)
                            statusMessage = ctx.getString(
                                if (nextState.comparingBaseline) {
                                    R.string.settings_outfits_appearance_comparing_baseline
                                } else {
                                    R.string.settings_outfits_appearance_showing_current_edits
                                },
                            )
                        },
                    )
                }
                item(key = "shape_search_box") {
                    ThemedTextField(
                        value = shapeSearchQuery,
                        onValueChange = { shapeSearchQuery = it },
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .worldTextInputFocus(
                                host.worldInput,
                            ).testTag("appearance_shape_search"),
                        singleLine = true,
                        placeholder = {
                            Text(
                                pluralStringResource(
                                    R.plurals.settings_outfits_appearance_shape_search_placeholder,
                                    shapeSliderCount,
                                    shapeSliderCount,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon =
                        if (shapeSearchQuery.isNotEmpty()) {
                            {
                                ThemedIconButton(onClick = { shapeSearchQuery = "" }) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription =
                                        stringResource(
                                            R.string.settings_outfits_appearance_shape_search_clear_cd,
                                        ),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                item(key = "shape_category_chips") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().testTag("appearance_shape_category_row"),
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            items(shapeCategories, key = { it }) { category ->
                                val count = groupedSliders[category]?.size ?: 0
                                ThemedChip(
                                    selected = trimmedShapeQuery.isEmpty() && selectedShapeCategory == category,
                                    onClick = {
                                        selectedShapeCategory = category
                                        if (shapeSearchQuery.isNotEmpty()) shapeSearchQuery = ""
                                    },
                                    label = { Text("${shapeCategoryLabel(category)} ($count)") },
                                    modifier = Modifier.testTag("appearance_shape_cat_chip_$category"),
                                )
                            }
                        }
                        Text(
                            text = stringResource(BodyShapeEditorLogic.sexFilterCaptionRes(isMale)),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("appearance_sex_filter_caption"),
                        )
                    }
                }
                item(key = "shape_cat_title") {
                    val heading =
                        if (trimmedShapeQuery.isNotEmpty()) {
                            "Matches (${visibleShapeSliders.size})"
                        } else {
                            "$selectedShapeCategory (${visibleShapeSliders.size})"
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedSectionTitle(heading)
                        ThemedButton(
                            onClick = {
                                val itemId = wornItemId
                                val current = host.appearanceDraft.state.value
                                val previousWearable = current.activeWearableFor(WearableType.SHAPE, itemId)
                                val previousParams = current.params.copyOf()
                                val wasSlotDirty = current.isSlotDirty(WearableType.SHAPE, itemId)
                                val nextState = host.appearanceDraft.onResetNeutral(itemId)
                                statusMessage = ctx.getString(R.string.social_outfits_status_reset_sliders)
                                errorMessage = null
                                applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.params)
                                val msg = ctx.getString(R.string.settings_outfits_reset_shape_undo)
                                val undoLabel = ctx.getString(R.string.shell_undo_action)
                                scope.launch {
                                    val _ = showUndoSnackbar(snack, msg, undoLabel) {
                                        val restored =
                                            host.appearanceDraft.restoreSlotSnapshot(
                                                slot = WearableType.SHAPE,
                                                previousWearable = previousWearable,
                                                previousParams = previousParams,
                                                wasSlotDirty = wasSlotDirty,
                                                itemId = itemId,
                                            )
                                        statusMessage = ctx.getString(R.string.social_outfits_status_restored_sliders)
                                        errorMessage = null
                                        applyShapePreviewToScene(host = host, selfId = selfId, nextParams = restored.params)
                                    }
                                }
                            },
                            enabled = canEditSliders,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("shape_reset_defaults"),
                        ) {
                            Text(stringResource(R.string.settings_outfits_appearance_reset_neutral))
                        }
                    }
                }
                if (visibleShapeSliders.isEmpty()) {
                    item(key = "shape_empty_search") {
                        Text(
                            text =
                            stringResource(
                                R.string.settings_outfits_appearance_shape_search_empty,
                                trimmedShapeQuery,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                } else {
                    item(key = "appearance_shape_group_${selectedShapeCategory}_$trimmedShapeQuery") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainer,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            ) {
                                for (spec in visibleShapeSliders) {
                                    val value = BodyShapeEditorLogic.resolveSliderNormalized(activeWearable, params, spec)
                                    val isWearableHover = spec.id == VisualParams.PARAM_ID_HOVER
                                    val isModified = editorState.isSliderModifiedFromBaseline(spec)
                                    val baseLabel =
                                        if (isWearableHover) {
                                            stringResource(R.string.appearance_wearable_shape_hover_label)
                                        } else {
                                            spec.label
                                        }
                                    ThemedLabeledSlider(
                                        label =
                                        if (trimmedShapeQuery.isNotEmpty()) {
                                            "$baseLabel (${shapeCategoryLabel(spec.category)})"
                                        } else {
                                            baseLabel
                                        },
                                        value = value,
                                        onValueChange = { nextVal ->
                                            val nextState = host.appearanceDraft.onSliderChanged(spec, nextVal, wornItemId)
                                            statusMessage = null
                                            errorMessage = null
                                            applyShapePreviewToScene(
                                                host = host,
                                                selfId = selfId,
                                                nextParams = nextState.previewParams,
                                                editedSpec = spec,
                                                authoritative = false,
                                            )
                                        },
                                        onValueChangeFinished = {
                                            host.appearanceDraft.onSliderDragFinished()
                                        },
                                        valueRange = 0f..1f,
                                        enabled = canEditSliders,
                                        unit = if (isWearableHover) SliderValueUnit.METERS else SliderValueUnit.PERCENT,
                                        valueFormatter =
                                        if (isWearableHover) {
                                            { normalized ->
                                                val meters = (-2.0f + normalized * 4.0f).let { if (abs(it) < 0.016f) 0f else it }
                                                AccessibleControlsDefaults.formatSignedMeters(meters)
                                            }
                                        } else {
                                            null
                                        },
                                        summary =
                                        if (isWearableHover) {
                                            stringResource(R.string.appearance_wearable_shape_hover_summary)
                                        } else {
                                            BodyShapeEditorLogic.sliderSummaryRes(spec)?.let { stringResource(it) }
                                        },
                                        sliderModifier = Modifier.testTag("appearance_slider_${spec.id}"),
                                        numericInputConfig = SliderNumericInputConfig(
                                            mode = if (isWearableHover) {
                                                SliderNumericInputMode.SIGNED_METERS_2M
                                            } else {
                                                SliderNumericInputMode.INTEGER_0_TO_100
                                            },
                                            worldInput = host.worldInput,
                                            onNumericCommit = { committedVal ->
                                                val nextState = host.appearanceDraft.onSliderCommitted(spec, committedVal, wornItemId)
                                                statusMessage = null
                                                errorMessage = null
                                                applyShapePreviewToScene(
                                                    host = host,
                                                    selfId = selfId,
                                                    nextParams = nextState.previewParams,
                                                    editedSpec = spec,
                                                    authoritative = false,
                                                )
                                            },
                                        ),
                                        onResetToBaseline = if (isModified) {
                                            {
                                                val nextState = host.appearanceDraft.onResetSliderToBaseline(spec, wornItemId)
                                                errorMessage = null
                                                statusMessage = ctx.getString(
                                                    R.string.settings_outfits_appearance_reset_slider_status,
                                                    baseLabel,
                                                )
                                                applyShapePreviewToScene(
                                                    host = host,
                                                    selfId = selfId,
                                                    nextParams = nextState.previewParams,
                                                    editedSpec = spec,
                                                    authoritative = false,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        valueChipTestTag = "appearance_value_chip_${spec.id}",
                                        numericFieldTestTag = "appearance_numeric_input_${spec.id}",
                                        resetButtonTestTag = "appearance_slider_reset_${spec.id}",
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                for ((category, sliders) in groupedSliders) {
                    item(key = "appearance_cat_${selectedSlot.code}_$category") {
                        ThemedSectionTitle(shapeCategoryLabel(category))
                    }
                    item(key = "appearance_group_${selectedSlot.code}_$category") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainer,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            ) {
                                for (spec in sliders) {
                                    val value = BodyShapeEditorLogic.resolveSliderNormalized(activeWearable, params, spec)
                                    ThemedLabeledSlider(
                                        label = spec.label,
                                        value = value,
                                        onValueChange = { nextVal ->
                                            val updatedWearable = activeWearable?.withSliderNormalized(spec, nextVal)
                                            val nextParams = VisualParams.writeSlider(params, spec, nextVal)
                                            applyPreview(updatedWearable, nextParams, editedSpec = spec)
                                        },
                                        valueRange = 0f..1f,
                                        enabled = canEditSliders,
                                        unit = SliderValueUnit.PERCENT,
                                        sliderModifier = Modifier.testTag("appearance_slider_${spec.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Wearable Texture Slots (Skin, Hair, Eyes, Clothing, Tattoo, Alpha, Universal)
            if (textureSlots.isNotEmpty()) {
                item(key = "appearance_tex_title_${selectedSlot.code}") {
                    ThemedSectionTitle(
                        stringResource(R.string.settings_outfits_appearance_textures_section, selectedSlotLabel),
                    )
                }
                item(key = "appearance_tex_card_${selectedSlot.code}") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainer,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("appearance_textures_card"),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            textureSlots.forEachIndexed { index, slotSpec ->
                                if (index > 0) {
                                    HorizontalDivider(color = cs.outlineVariant)
                                }
                                val currentTexId = activeWearable?.textures?.get(slotSpec.teIndex)
                                val hasTex = currentTexId != null && currentTexId != FaceAppearance.NULL_ID
                                val currentTexLabel =
                                    if (hasTex) {
                                        textureNameByAssetId[currentTexId] ?: currentTexId.toString().take(8)
                                    } else {
                                        "—"
                                    }
                                Row(
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 72.dp)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier =
                                        Modifier
                                            .size(48.dp)
                                            .background(
                                                if (hasTex) cs.surfaceContainerHigh else cs.surfaceContainerLow,
                                                MaterialTheme.shapes.extraSmall,
                                            ).border(1.dp, cs.outlineVariant, MaterialTheme.shapes.extraSmall),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Image,
                                            contentDescription = null,
                                            tint = if (hasTex) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = slotSpec.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = currentTexLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    ThemedButton(
                                        variant = ThemedButtonVariant.OUTLINED,
                                        enabled = canEditTextures,
                                        onClick = {
                                            manualTextureUuid = if (hasTex) currentTexId.toString() else ""
                                            pickingTextureSlot = slotSpec
                                        },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("appearance_pick_texture_${slotSpec.teIndex}"),
                                    ) {
                                        Text(stringResource(R.string.settings_outfits_appearance_pick))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (showSaveAsDialog) {
        SaveShapeAsDialog(
            host = host,
            initialName = defaultNewShapeName,
            onDismiss = { showSaveAsDialog = false },
            onSave = { chosenName ->
                showSaveAsDialog = false
                launchShapeSync(saveAsNew = true, newName = chosenName)
            },
        )
    }

    if (showSaveCopyDialog) {
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_save_copy_dialog_title, selectedSlotLabel),
            onDismissRequest = { showSaveCopyDialog = false },
            confirmButton = {
                ThemedButton(
                    enabled = canConfirmCopySave,
                    onClick = {
                        if (activeWearable == null) return@ThemedButton
                        val chosenName = copyNameDraft.trim().ifBlank { "$wearableDisplayName (Copy)" }
                        showSaveCopyDialog = false
                        launchWearableCopySave(chosenName)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("appearance_confirm_save_copy"),
                ) {
                    Text(stringResource(R.string.settings_outfits_appearance_save_as_copy))
                }
            },
            dismissButton = {
                ThemedButton(
                    variant = ThemedButtonVariant.TEXT,
                    onClick = { showSaveCopyDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
            },
        ) {
            ThemedTextField(
                value = copyNameDraft,
                onValueChange = { copyNameDraft = it.take(63) },
                label = { Text(stringResource(R.string.settings_outfits_appearance_wearable_name_label)) },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("appearance_copy_name_input"),
            )
        }
    }

    val activeTextureSlot = pickingTextureSlot
    if (activeTextureSlot != null) {
        AppearanceTexturePickerDialog(
            host = host,
            activeTextureSlot = activeTextureSlot,
            canEditTextures = canEditTextures,
            manualTextureUuid = manualTextureUuid,
            onManualTextureUuidChange = { manualTextureUuid = it },
            inventoryTextures = inventoryTextures,
            onApplyTexture = { textureUuid ->
                val wearable = activeWearable ?: return@AppearanceTexturePickerDialog
                applyPreview(wearable.withTexture(activeTextureSlot.teIndex, textureUuid), params)
                pickingTextureSlot = null
            },
            onDismiss = { pickingTextureSlot = null },
        )
    }
}

private fun recordAppearanceWearableSaved(
    host: ViewerHost,
    selfId: UUID?,
    slot: WearableType,
    savedWearable: LLWearable,
    itemId: UUID?,
    newItemId: UUID? = null,
) {
    host.appearanceDraft.onWearableSaved(
        slot = slot,
        savedWearable = savedWearable,
        itemId = itemId,
        newItemId = newItemId,
    )
    applyShapePreviewToScene(
        host = host,
        selfId = selfId,
        nextParams = host.appearanceDraft.state.value.previewParams,
        authoritative = false,
    )
}

@Composable
private fun AppearanceTexturePickerDialog(
    host: ViewerHost,
    activeTextureSlot: WearableTextureSlotSpec,
    canEditTextures: Boolean,
    manualTextureUuid: String,
    onManualTextureUuidChange: (String) -> Unit,
    inventoryTextures: List<InventoryItem>,
    onApplyTexture: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedDialog(
        title = stringResource(R.string.settings_outfits_appearance_pick_texture_title, activeTextureSlot.label),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                enabled = canEditTextures && runCatching { UUID.fromString(manualTextureUuid) }.isSuccess,
                onClick = {
                    val parsedUuid =
                        runCatching { UUID.fromString(manualTextureUuid) }.getOrNull() ?: return@ThemedButton
                    onApplyTexture(parsedUuid)
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.settings_outfits_appearance_apply_uuid))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ThemedButton(
                    variant = ThemedButtonVariant.TEXT,
                    enabled = canEditTextures,
                    onClick = { onApplyTexture(FaceAppearance.NULL_ID) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_outfits_appearance_clear_texture))
                }
                ThemedButton(
                    variant = ThemedButtonVariant.TEXT,
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
            if (inventoryTextures.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_outfits_appearance_no_inventory_textures),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                LazyColumn(modifier = Modifier.height(220.dp)) {
                    items(inventoryTextures, key = { it.id }) { texItem ->
                        SafeListItem(
                            headlineContent = {
                                Text(
                                    texItem.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    texItem.assetId.toString().take(8),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            modifier =
                            Modifier.themedEnabledState(canEditTextures).audioClickable(enabled = canEditTextures, role = Role.Button) {
                                val chosenUuid = texItem.assetId ?: return@audioClickable
                                onApplyTexture(chosenUuid)
                            },
                        )
                    }
                }
            }
            ThemedTextField(
                value = manualTextureUuid,
                onValueChange = { onManualTextureUuidChange(it.trim()) },
                label = { Text(stringResource(R.string.settings_outfits_appearance_texture_uuid_label)) },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("appearance_texture_uuid_input"),
            )
        }
    }
}

@Composable
private fun AppearanceEditorSyncStatusBanner(
    syncState: AppearanceSyncState,
    errorMessage: String?,
    isConnected: Boolean,
    selectedSlot: WearableType,
    onSaveAsNewShape: () -> Unit,
    onRetry: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeSyncError = errorMessage ?: (syncState as? AppearanceSyncState.Failed)?.formatLocalized()
    val requiresSaveAsNew = (syncState as? AppearanceSyncState.Failed)?.requiresSaveAsNew == true
    if (!isConnected) {
        SimulatorReconnectingBanner(testTag = "appearance_reconnecting_banner")
    }
    when {
        syncState is AppearanceSyncState.Uploading || syncState is AppearanceSyncState.Baking -> {
            val activeSyncStatusMessage = syncState.formatLocalized()
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().testTag("shape_sync_progress_banner"),
            ) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .linkpointPoliteStatus(
                            activeSyncStatusMessage,
                            mergeDescendants = true,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp),
                        variant = CrystalLoaderVariant.Inline,
                    )
                    Text(
                        text =
                        if (syncState is AppearanceSyncState.Uploading) {
                            stringResource(R.string.settings_outfits_appearance_shape_uploading)
                        } else {
                            stringResource(R.string.settings_outfits_appearance_shape_baking)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.primary,
                    )
                }
            }
        }

        activeSyncError != null -> {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.subtleContainerTint(ContainerTone.ERROR),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth().testTag("shape_sync_error_banner"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = cs.error,
                    )
                    Text(
                        text = activeSyncError,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                    )
                    if (requiresSaveAsNew && selectedSlot == WearableType.SHAPE) {
                        ThemedButton(
                            onClick = onSaveAsNewShape,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("shape_error_save_as_new"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(
                                stringResource(R.string.settings_outfits_appearance_save_as_new_shape),
                            )
                        }
                    } else {
                        ThemedButton(
                            onClick = onRetry,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("shape_sync_retry_button"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(stringResource(R.string.settings_outfits_appearance_retry))
                        }
                    }
                }
            }
        }

        syncState is AppearanceSyncState.Succeeded -> {
            val successMessage = syncState.formatLocalized()
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth().testTag("shape_sync_success_banner"),
            ) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .linkpointPoliteStatus(successMessage, mergeDescendants = true),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Icon(
                        Icons.Filled.CloudDone,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = cs.primary,
                    )
                    Text(
                        text = successMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                    )
                }
            }
        }
    }
}

private fun LazyListScope.outfitsReconnectingBannerItem(isConnected: Boolean) {
    if (!isConnected) {
        item(key = "outfits_reconnecting_banner") {
            SimulatorReconnectingBanner(testTag = "outfits_reconnecting_banner")
        }
    }
}

private fun discardAppearanceEditorSlot(
    host: ViewerHost,
    context: Context,
    selfId: UUID?,
    slot: WearableType,
    itemId: UUID?,
    scope: CoroutineScope,
    snack: SnackbarHostState,
    onStatus: (String) -> Unit,
    onClearError: () -> Unit,
) {
    val current = host.appearanceDraft.state.value
    val previousWearable = current.activeWearableFor(slot, itemId)
    val previousParams = current.params.copyOf()
    val wasSlotDirty = current.isSlotDirty(slot, itemId)
    val nextState = host.appearanceDraft.onWearableDiscarded(slot, itemId)
    onStatus(context.getString(R.string.social_outfits_status_discarded))
    onClearError()
    applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.params)
    val slotLabel = context.getString(slot.labelRes())
    val msg = context.getString(R.string.settings_outfits_discard_slot_undo, slotLabel)
    val undoLabel = context.getString(R.string.shell_undo_action)
    scope.launch {
        val _ = showUndoSnackbar(snack, msg, undoLabel) {
            val restored = host.appearanceDraft.restoreSlotSnapshot(
                slot = slot,
                previousWearable = previousWearable,
                previousParams = previousParams,
                wasSlotDirty = wasSlotDirty,
                itemId = itemId,
            )
            onStatus(context.getString(R.string.settings_outfits_restored_slot_edits, slotLabel))
            onClearError()
            applyShapePreviewToScene(host = host, selfId = selfId, nextParams = restored.params)
        }
    }
}

private fun formatAttachToPointMessage(
    ctx: android.content.Context,
    add: Boolean,
    itemName: String,
    ptName: String,
): String = ctx.getString(
    if (add) R.string.social_info_notice_added_to_point else R.string.social_info_notice_attached_to_point,
    itemName,
    ptName,
)
