package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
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
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearableTextureSlotSpec
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderNumericInputConfig
import app.linkpoint.viewer.ui.components.SliderNumericInputMode
import app.linkpoint.viewer.ui.components.SliderValueUnit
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
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

internal data class InventoryTextureProjection(
    val textures: List<InventoryItem> = emptyList(),
    val nameByAssetId: Map<UUID, String> = emptyMap(),
)

internal fun projectInventoryTextures(
    items: Map<UUID, List<InventoryItem>>,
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
    textures.sortWith(compareBy<InventoryItem> { it.name.lowercase() })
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
): InventoryTextureProjection = withContext(dispatcher) {
    projectInventoryTextures(items)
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
internal suspend fun executeOutfitWearAction(
    folderName: String,
    replace: Boolean,
    action: suspend () -> Any,
): OutfitStatusMessage = try {
    when (val res = action()) {
        is OutfitActionResult -> {
            OutfitStatusMessage(
                text = InventoryActionLogic.formatOutfitActionResult(res) {
                    if (replace) "Wearing $folderName" else "Added $folderName"
                },
                isError = !res.isSuccess,
            )
        }

        true -> {
            OutfitStatusMessage(
                text = if (replace) "Wearing $folderName" else "Added $folderName",
                isError = false,
            )
        }

        false -> {
            OutfitStatusMessage(
                text = "Blocked by RLVa",
                isError = true,
            )
        }

        else -> {
            OutfitStatusMessage(
                text = if (replace) "Could not wear $folderName" else "Could not add $folderName",
                isError = true,
            )
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    OutfitStatusMessage(
        text = e.message?.takeIf { it.isNotBlank() }
            ?: if (replace) "Could not wear $folderName" else "Could not add $folderName",
        isError = true,
    )
}

/**
 * Runs an outfit folder removal coroutine action at the UI boundary so recoverable inventory or
 * network failures surface a clean status message without crashing the main thread.
 */
internal suspend fun executeOutfitRemoveAction(
    folderName: String,
    fallbackSuccess: String = "Removed $folderName",
    fallbackError: String = "Could not remove $folderName",
    action: suspend () -> OutfitActionResult,
): OutfitStatusMessage = try {
    val res = action()
    OutfitStatusMessage(
        text = InventoryActionLogic.formatOutfitActionResult(res) { ok ->
            ok.detail?.takeIf { it.isNotBlank() } ?: fallbackSuccess
        },
        isError = res !is OutfitActionResult.Success && res !is OutfitActionResult.NotWorn,
    )
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    OutfitStatusMessage(
        text = e.message?.takeIf { it.isNotBlank() } ?: fallbackError,
        isError = true,
    )
}

/**
 * Runs an inventory folder fetch at the UI boundary, rethrowing [CancellationException] and
 * returning a user-facing error message on failure (or `null` on success).
 */
internal suspend fun executeInventoryFolderFetch(
    fallbackError: String = "Could not load inventory folder.",
    fetch: suspend () -> Unit,
): String? = try {
    fetch()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    e.message?.takeIf { it.isNotBlank() } ?: fallbackError
}

/**
 * Batches the Current Outfit and My Outfits folder fetches into a single `FetchInventoryDescendents2`
 * request. When [loadedFolders] is provided, already-loaded folders are skipped; when `null`, all
 * non-null folders are refreshed.
 */
internal suspend fun fetchOutfitScreenFolders(
    cofId: UUID?,
    myOutfitsId: UUID?,
    loadedFolders: Set<UUID>?,
    fallbackError: String = "Could not load outfit folders.",
    fetchFolders: suspend (List<UUID>) -> Unit,
): String? {
    val folderIds =
        buildList {
            if (cofId != null && (loadedFolders == null || cofId !in loadedFolders)) add(cofId)
            if (myOutfitsId != null && (loadedFolders == null || myOutfitsId !in loadedFolders)) add(myOutfitsId)
        }
    if (folderIds.isEmpty()) return null
    return executeInventoryFolderFetch(fallbackError) {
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
        e.message?.takeIf { it.isNotBlank() } ?: "Shape sync failed."
    }
}

/**
 * Outcome of an in-place wearable save action at the UI boundary: [saved] is true only when
 * the confirmed save completes without throwing or transitioning [AppearanceSyncState] to `Failed`.
 */
internal data class WearableSaveUiOutcome(
    val saved: Boolean,
    val errorMessage: String? = null,
)

/**
 * Runs an in-place wearable save action at the UI boundary so metadata hydration errors,
 * unconfirmed simulator updates, or failed appearance sync states surface an error banner
 * instead of a false "Saved" status while still propagating [CancellationException].
 */
internal suspend fun executeWearableInPlaceSave(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save your wearable.",
    clearSyncStatus: () -> Unit = {},
    currentSyncState: () -> AppearanceSyncState = { AppearanceSyncState.Idle },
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
                saved = false,
                errorMessage = failed.message.takeIf { it.isNotBlank() } ?: "Could not save wearable",
            )
        } else {
            WearableSaveUiOutcome(saved = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WearableSaveUiOutcome(
            saved = false,
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not save wearable",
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
    action: () -> Unit,
): String? = if (!isConnected) {
    disconnectedError
} else {
    try {
        action()
        null
    } catch (e: Exception) {
        e.message?.takeIf { it.isNotBlank() } ?: "Rebake unavailable."
    }
}

/**
 * **Outfits & Appearance Editor**:
 * - Tab 0: **Outfits & Worn** (`My Outfits` 1-tap Wear/Add + `Current Outfit` live Detach)
 * - Tab 1: **Appearance** (Body Shape, Skin, Hair, Eyes, worn Clothing/BoM layers, and Live 3D Preview launcher to [BodyShapeStudioSheet])
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutfitsAppearanceScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_OUTFITS] ?: "outfits"
    var focusShapeSlotNonce by remember { mutableIntStateOf(0) }
    var showLayerManager by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        when (activeSubView) {
            "outfits" -> if (showLayerManager) {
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
                    onOpenBodyShape = {
                        focusShapeSlotNonce++
                        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "appearance")
                    },
                    onOpenLayerManager = { showLayerManager = true },
                )
            }

            else -> AppearanceEditorTab(
                host = host,
                focusShapeSlotNonce = focusShapeSlotNonce,
            )
        }
    }
}

private enum class QuickStripAction {
    REMOVE_ALL_CLOTHES,
    DETACH_ALL_ATTACHMENTS,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutfitsAndWornTab(
    host: ViewerHost,
    onOpenBodyShape: () -> Unit,
    onOpenLayerManager: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val objectProps by host.session.objectProperties.collectAsState()
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val pinnedIds by host.pinnedOutfitIds.collectAsState()
    val thumbnailRevision by host.outfitThumbnailRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var loading by remember { mutableStateOf(false) }
    var savingInPlace by remember { mutableStateOf(false) }
    val busyOutfitId by host.session.activeOutfitOperationFolderId.collectAsState()
    var status by remember { mutableStateOf<OutfitStatusMessage?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var gridViewMode by rememberSaveable { mutableStateOf(true) }
    var showSaveOutfit by remember { mutableStateOf(false) }
    var candidateThumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var renameTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var deleteTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var confirmStripAction by remember { mutableStateOf<QuickStripAction?>(null) }
    var expandedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var loadingOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }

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
                    fallbackError = "Could not load outfit folders.",
                    fetchFolders = host.session::fetchInventoryFolders,
                )
            if (fetchError != null) status = OutfitStatusMessage(fetchError, isError = true)
        } finally {
            loading = false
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
    val selfId = host.session.selfId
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
    val outfitFolders = myOutfitsId?.let { inv.children(it) }.orEmpty()
    val filteredOutfitFolders =
        remember(outfitFolders, inv, searchQuery, pinnedIds) {
            OutfitLookbookStore.sortOutfitsWithPinnedFirst(
                InventoryActionLogic.filterSavedOutfits(outfitFolders, inv, searchQuery),
                pinnedIds,
            )
        }
    val thumbUnavailableMsg = stringResource(R.string.world_outfit_lookbook_thumb_unavailable)
    val ctx = LocalContext.current
    val filteredWornWearables =
        remember(wornWearablesList, searchQuery) {
            InventoryActionLogic.filterWornWearables(wornWearablesList, searchQuery)
        }
    val filteredWornAttachments =
        remember(wornAttachments, searchQuery, attachmentFallbackLabel, structuralRevision) {
            filterMergedWornAttachments(wornAttachments, searchQuery) { entry ->
                resolveMergedWornAttachmentLabel(
                    entry = entry,
                    scene = host.session.scene,
                    fallback = attachmentFallbackLabel,
                    resolveTrackedPointId = host.session::resolveAttachmentPointId,
                )
            }
        }
    val filteredCurrentlyWornCount = filteredWornWearables.size + filteredWornAttachments.size
    val hasRemovableClothes =
        remember(wornWearablesList) {
            wornWearablesList.any { !it.isMandatoryBodyPart }
        }
    val hasDetachableAttachments = wornAttachments.isNotEmpty() || wornAttachmentIds.isNotEmpty()
    val isSearchActive = searchQuery.isNotBlank()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "outfits_header") {
            ThemedToolPanel(
                title = "Outfits & Currently Worn",
                subtitle = "Save, rename, wear saved outfits, manage BoM layers & rebake textures",
                headerActions = {
                    ThemedIconButton(
                        onClick = {
                            scope.launch {
                                loading = true
                                try {
                                    val fetchError =
                                        fetchOutfitScreenFolders(
                                            cofId = cofId,
                                            myOutfitsId = myOutfitsId,
                                            loadedFolders = null,
                                            fallbackError = "Could not refresh outfit folders.",
                                            fetchFolders = host.session::fetchInventoryFolders,
                                        )
                                    if (fetchError != null) status = OutfitStatusMessage(fetchError, isError = true)
                                } finally {
                                    loading = false
                                }
                            }
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ).testTag("outfits_refresh_button"),
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Refresh outfits",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_save_in_place),
                        icon = Icons.Filled.Save,
                        active = true,
                        enabled = activeBaseOutfitId != null && isConnected && !savingInPlace,
                        accessibilityLabel = stringResource(R.string.outfits_save_in_place_cd),
                        onClick = {
                            val targetId = activeBaseOutfitId ?: return@ThemedHudChip
                            scope.launch {
                                savingInPlace = true
                                try {
                                    val res = host.session.updateCurrentOutfitInPlace(targetId)
                                    status =
                                        OutfitStatusMessage(
                                            text = InventoryActionLogic.formatOutfitActionResult(res) { ok ->
                                                ok.detail?.takeIf { it.isNotBlank() } ?: updateInPlaceFallbackMsg
                                            },
                                            isError = !res.isSuccess,
                                        )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status =
                                        OutfitStatusMessage(
                                            text = e.message?.takeIf { it.isNotBlank() } ?: "Save failed",
                                            isError = true,
                                        )
                                } finally {
                                    savingInPlace = false
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_in_place_button"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_save_as),
                        icon = Icons.Filled.SaveAs,
                        enabled = isConnected,
                        accessibilityLabel = stringResource(R.string.outfits_save_as_cd),
                        onClick = {
                            scope.launch {
                                candidateThumbnail = runCatching { host.captureOutfitCandidateBitmap() }.getOrNull()
                                showSaveOutfit = true
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_as_button"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_open_docked_switcher),
                        icon = Icons.Filled.ViewInAr,
                        accessibilityLabel = stringResource(R.string.outfits_open_docked_switcher_cd),
                        onClick = {
                            host.requestAppNavigation(
                                tab = "WORLD",
                                clearMoreScreen = true,
                                worldTool = "OUTFITS",
                            )
                        },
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
                    onValueChange = { searchQuery = it },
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
                                onClick = { searchQuery = "" },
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
            }
        }

        item(key = "bom_status") {
            BomWearablesStatusCard(
                host = host,
                wornItems = wornItems,
                onRebake = {
                    val err =
                        executeRebakeAction(isConnected = isConnected) {
                            host.session.rebakeAvatarTextures()
                        }
                    if (err != null) {
                        status = OutfitStatusMessage(err, isError = true)
                    }
                },
                onTakeOffWearable = { itemId, _, itemName ->
                    val res = host.session.takeOffWearableItemResult(itemId)
                    status = OutfitStatusMessage(
                        text = InventoryActionLogic.formatOutfitActionResult(res) { "Took off $itemName" },
                        isError = !res.isSuccess,
                    )
                },
                onOpenBodyShape = onOpenBodyShape,
                onManageLayers = onOpenLayerManager,
                onStatusMessage = { status = OutfitStatusMessage(it, isError = false) },
            )
        }

        item(key = "avatar_health_shortcut") {
            ThemedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                        myOutfitsId == null -> "No My Outfits folder received yet."
                        isSearchActive && outfitFolders.isNotEmpty() -> stringResource(R.string.outfits_no_matching_saved)
                        else -> "No saved outfit folders found."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        val onWearSavedOutfitItem: (InventoryItem, Boolean) -> Unit = { contentItem, replace ->
            if (busyOutfitId == null && isConnected) {
                val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                status = executeOutfitItemWearAction(resolvedName, replace = replace) {
                    host.session.wearItemResult(contentItem, replace = replace)
                }
            }
        }
        val onTakeOffOrDetachSavedOutfitItem: (InventoryItem) -> Unit = { contentItem ->
            if (busyOutfitId == null && isConnected) {
                val itemState = InventoryActionLogic.resolveSavedOutfitItemActions(
                    state = inv,
                    item = contentItem,
                    wornWearables = wornWearables,
                    wornAttachmentIds = wornAttachmentIds,
                )
                status = executeOutfitItemTakeOffOrDetachAction(
                    itemName = itemState.resolvedName,
                    isAttachment = itemState.isAttachment,
                ) {
                    host.session.takeOffOrDetachItemResult(contentItem)
                }
            }
        }
        val onRemoveSavedOutfitItem: (InventoryItem) -> Unit = { contentItem ->
            if (busyOutfitId == null && isConnected) {
                val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                scope.launch {
                    status = executeOutfitItemRemoveFromOutfitAction(
                        linkItem = contentItem,
                        isConnected = isConnected,
                        successMessage = ctx.getString(R.string.outfits_item_removed_from_outfit, resolvedName),
                        failureMessage = ctx.getString(R.string.outfits_item_remove_from_outfit_failed, resolvedName),
                        removeItem = host.session::removeInventoryItemAsync,
                    )
                }
            }
        }
        if (gridViewMode) {
            val rows = filteredOutfitFolders.chunked(2)
            items(rows, key = { pair -> "outfit_row_${pair.first().id}" }) { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    pair.forEach { folder ->
                        SavedOutfitLookbookCard(
                            host = host,
                            inv = inv,
                            folder = folder,
                            isActiveOutfit = folder.id == activeBaseOutfitId,
                            isPinned = folder.id in pinnedIds,
                            isExpanded = folder.id in expandedOutfitIds,
                            isLoadingContents = folder.id in loadingOutfitIds,
                            isOutfitSwapBusy = busyOutfitId != null,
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
                                } else {
                                    expandedOutfitIds = expandedOutfitIds + folder.id
                                    if (folder.id !in inv.loaded && folder.id !in loadingOutfitIds) {
                                        loadingOutfitIds = loadingOutfitIds + folder.id
                                        scope.launch {
                                            try {
                                                val err =
                                                    executeInventoryFolderFetch(loadContentsFailedMsg) {
                                                        host.session.fetchInventoryFolders(listOf(folder.id))
                                                    }
                                                if (err != null) status = OutfitStatusMessage(err, isError = true)
                                            } finally {
                                                loadingOutfitIds = loadingOutfitIds - folder.id
                                            }
                                        }
                                    }
                                }
                            },
                            onTogglePin = { val _ = host.togglePinnedOutfit(folder.id) },
                            onRefreshThumbnail = {
                                scope.launch {
                                    val captured = runCatching { host.captureOutfitCandidateBitmap() }.getOrNull()
                                    if (captured != null) {
                                        val ok = withContext(Dispatchers.IO) {
                                            host.saveOutfitThumbnail(folder.id, captured)
                                        }
                                        status = if (ok) {
                                            OutfitStatusMessage(
                                                ctx.getString(R.string.world_outfit_lookbook_thumb_updated, folder.name),
                                                isError = false,
                                            )
                                        } else {
                                            OutfitStatusMessage(thumbUnavailableMsg, isError = true)
                                        }
                                    } else {
                                        status = OutfitStatusMessage(thumbUnavailableMsg, isError = true)
                                    }
                                }
                            },
                            onWear = {
                                if (busyOutfitId != null) return@SavedOutfitLookbookCard
                                scope.launch {
                                    status =
                                        executeOutfitWearAction(folder.name, replace = true) {
                                            host.session.wearOutfitFolderResult(folder.id, replace = true)
                                        }
                                }
                            },
                            onAdd = {
                                if (busyOutfitId != null) return@SavedOutfitLookbookCard
                                scope.launch {
                                    status =
                                        executeOutfitWearAction(folder.name, replace = false) {
                                            host.session.wearOutfitFolderResult(folder.id, replace = false)
                                        }
                                }
                            },
                            onRemove = {
                                if (busyOutfitId != null) return@SavedOutfitLookbookCard
                                scope.launch {
                                    status =
                                        executeOutfitRemoveAction(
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
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            items(filteredOutfitFolders, key = { "outfit_${it.id}" }) { folder ->
                SavedOutfitLookbookCard(
                    host = host,
                    inv = inv,
                    folder = folder,
                    isActiveOutfit = folder.id == activeBaseOutfitId,
                    isPinned = folder.id in pinnedIds,
                    isExpanded = folder.id in expandedOutfitIds,
                    isLoadingContents = folder.id in loadingOutfitIds,
                    isOutfitSwapBusy = busyOutfitId != null,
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
                        } else {
                            expandedOutfitIds = expandedOutfitIds + folder.id
                            if (folder.id !in inv.loaded && folder.id !in loadingOutfitIds) {
                                loadingOutfitIds = loadingOutfitIds + folder.id
                                scope.launch {
                                    try {
                                        val err =
                                            executeInventoryFolderFetch(loadContentsFailedMsg) {
                                                host.session.fetchInventoryFolders(listOf(folder.id))
                                            }
                                        if (err != null) status = OutfitStatusMessage(err, isError = true)
                                    } finally {
                                        loadingOutfitIds = loadingOutfitIds - folder.id
                                    }
                                }
                            }
                        }
                    },
                    onTogglePin = { val _ = host.togglePinnedOutfit(folder.id) },
                    onRefreshThumbnail = {
                        scope.launch {
                            val captured = runCatching { host.captureOutfitCandidateBitmap() }.getOrNull()
                            if (captured != null) {
                                val ok = withContext(Dispatchers.IO) {
                                    host.saveOutfitThumbnail(folder.id, captured)
                                }
                                status = if (ok) {
                                    OutfitStatusMessage(
                                        ctx.getString(R.string.world_outfit_lookbook_thumb_updated, folder.name),
                                        isError = false,
                                    )
                                } else {
                                    OutfitStatusMessage(thumbUnavailableMsg, isError = true)
                                }
                            } else {
                                status = OutfitStatusMessage(thumbUnavailableMsg, isError = true)
                            }
                        }
                    },
                    onWear = {
                        if (busyOutfitId != null) return@SavedOutfitLookbookCard
                        scope.launch {
                            status =
                                executeOutfitWearAction(folder.name, replace = true) {
                                    host.session.wearOutfitFolderResult(folder.id, replace = true)
                                }
                        }
                    },
                    onAdd = {
                        if (busyOutfitId != null) return@SavedOutfitLookbookCard
                        scope.launch {
                            status =
                                executeOutfitWearAction(folder.name, replace = false) {
                                    host.session.wearOutfitFolderResult(folder.id, replace = false)
                                }
                        }
                    },
                    onRemove = {
                        if (busyOutfitId != null) return@SavedOutfitLookbookCard
                        scope.launch {
                            status =
                                executeOutfitRemoveAction(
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
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "sec_currently_worn") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val wornTitle =
                    if (isSearchActive) {
                        "Currently Worn ($filteredCurrentlyWornCount/$totalCurrentlyWorn)"
                    } else {
                        "Currently Worn ($totalCurrentlyWorn)"
                    }
                ThemedSectionTitle(wornTitle)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_remove_all_clothes),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = isConnected && hasRemovableClothes,
                        onClick = { confirmStripAction = QuickStripAction.REMOVE_ALL_CLOTHES },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("outfits_remove_all_clothes_button"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_detach_all),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = isConnected && hasDetachableAttachments,
                        onClick = { confirmStripAction = QuickStripAction.DETACH_ALL_ATTACHMENTS },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("outfits_detach_all_button"),
                    )
                }
            }
        }
        if (filteredCurrentlyWornCount == 0 && !loading) {
            item(key = "no_worn_items") {
                Text(
                    when {
                        cofId == null -> "Current Outfit Folder not available yet."
                        isSearchActive && totalCurrentlyWorn > 0 -> stringResource(R.string.outfits_no_matching_worn)
                        else -> "No wearables or attachments currently worn."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        items(filteredWornWearables, key = { "worn_wearable_${it.wearableType.code}_${it.itemId}" }) { worn ->
            val label = worn.name.ifBlank { worn.wearableType.label }
            val findOriginalActionLabel = stringResource(R.string.inventory_action_find_original)
            val isRequiredBodyPart = worn.isMandatoryBodyPart
            val slotLayers = wornWearables[worn.wearableType].orEmpty()
            val layerIndex = slotLayers.indexOfFirst { it.itemId == worn.itemId }
            val slotSubtitle =
                when {
                    isRequiredBodyPart -> "${worn.wearableType.label} · Required body part"
                    slotLayers.size > 1 && layerIndex >= 0 -> "${worn.wearableType.label} · Layer ${layerIndex + 1}"
                    else -> worn.wearableType.label
                }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        icon = Icons.Filled.MyLocation,
                        actionLabel = findOriginalActionLabel,
                        entityName = label,
                        iconSize = 18.dp,
                        onClick = { host.requestInventoryReveal(worn.itemId, fallbackName = label) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("worn_find_original_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
                    )
                    ThemedHudChip(
                        label = "Take Off",
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = !isRequiredBodyPart,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Take Off", label),
                        onClick = {
                            val res = host.session.takeOffWearableItemResult(worn.itemId)
                            status = OutfitStatusMessage(
                                text = InventoryActionLogic.formatOutfitActionResult(res) { "Took off $label" },
                                isError = !res.isSuccess,
                            )
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minHeight = 48.dp,
                            ).testTag("worn_takeoff_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
                    )
                }
            }
        }
        items(filteredWornAttachments, key = { it.key }) { entry ->
            val fallbackLabel = attachmentFallbackLabel
            val findOriginalActionLabel = stringResource(R.string.inventory_action_find_original)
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
            val revealItemId = entry.inventoryItem?.id ?: entry.detachItemId
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = resolvedSlotLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("cof_attachment_slot_${entry.testTagId}"),
                        )
                    }
                    if (revealItemId != null) {
                        ThemedEntityIconButton(
                            icon = Icons.Filled.MyLocation,
                            actionLabel = findOriginalActionLabel,
                            entityName = entry.name,
                            iconSize = 18.dp,
                            onClick = { host.requestInventoryReveal(revealItemId, fallbackName = entry.name) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("cof_find_original_${entry.testTagId}"),
                        )
                    }
                    ThemedHudChip(
                        label = "Take Off",
                        icon = Icons.Filled.RemoveCircleOutline,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Take Off", entry.name),
                        onClick = {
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

                                    else -> {
                                        return@ThemedHudChip
                                    }
                                }
                            status = OutfitStatusMessage(
                                text = InventoryActionLogic.formatOutfitActionResult(res) { "Detached ${entry.name}" },
                                isError = !res.isSuccess,
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("cof_detach_${entry.testTagId}"),
                    )
                }
            }
        }
    }

    if (showSaveOutfit) {
        val pendingThumb = candidateThumbnail
        SaveOutfitDialog(
            host = host,
            candidateThumbnail = pendingThumb,
            onDismiss = {
                showSaveOutfit = false
                candidateThumbnail = null
            },
            onSave = { outfitName, saveThumb ->
                showSaveOutfit = false
                candidateThumbnail = null
                scope.launch {
                    try {
                        val result = host.session.saveCurrentOutfitResult(outfitName)
                        val savedFolderId = extractSavedOutfitFolderId(result)
                        if (saveThumb && pendingThumb != null && savedFolderId != null) {
                            withContext(Dispatchers.IO) {
                                val _ = host.saveOutfitThumbnail(savedFolderId, pendingThumb)
                            }
                        }
                        status = OutfitStatusMessage(
                            text = InventoryActionLogic.formatSaveOutfitResult(result),
                            isError = !result.isSuccess,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = OutfitStatusMessage(
                            text = e.message?.takeIf { it.isNotBlank() } ?: "Save failed",
                            isError = true,
                        )
                    }
                }
            },
        )
    }

    val pendingRename = renameTarget
    if (pendingRename != null) {
        RenameOutfitDialog(
            host = host,
            initialName = pendingRename.name,
            onDismiss = { renameTarget = null },
            onRename = { newName ->
                val target = pendingRename
                renameTarget = null
                scope.launch {
                    try {
                        val res = host.session.renameInventoryFolderResult(target.id, newName)
                        status = OutfitStatusMessage(
                            text = InventoryActionLogic.formatOutfitActionResult(res) { "Renamed outfit to \"$newName\"" },
                            isError = !res.isSuccess,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = OutfitStatusMessage(
                            text = e.message?.takeIf { it.isNotBlank() } ?: "Could not rename outfit",
                            isError = true,
                        )
                    }
                }
            },
        )
    }

    val pendingDelete = deleteTarget
    if (pendingDelete != null) {
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_delete, pendingDelete.name),
            onDismissRequest = { deleteTarget = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        val target = pendingDelete
                        deleteTarget = null
                        scope.launch {
                            try {
                                val res = host.session.deleteInventoryFolderResult(target.id)
                                if (res is OutfitActionResult.Success) {
                                    host.deleteOutfitLookbookEntry(target.id)
                                }
                                status =
                                    OutfitStatusMessage(
                                        text = InventoryActionLogic.formatOutfitActionResult(
                                            res,
                                        ) { "Deleted outfit \"${target.name}\"" },
                                        isError = !res.isSuccess,
                                    )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status =
                                    OutfitStatusMessage(
                                        text = e.message?.takeIf { it.isNotBlank() }
                                            ?: "Could not delete outfit \"${target.name}\"",
                                        isError = true,
                                    )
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
                    onClick = {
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
                                text = InventoryActionLogic.formatOutfitActionResult(res) { ok ->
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
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(role = Role.Button, onClick = onToggleExpand)
                        .testTag("outfit_expand_${folder.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                        contentDescription =
                        stringResource(
                            if (isExpanded) R.string.outfits_collapse_contents_cd else R.string.outfits_expand_contents_cd,
                        ),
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
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.world_outfit_lookbook_wear),
                        icon = Icons.Filled.Checkroom,
                        active = true,
                        enabled = !isOutfitSwapBusy,
                        accessibilityLabel =
                        AccessibleControlsDefaults.formatEntityActionLabel(
                            stringResource(R.string.world_outfit_lookbook_wear),
                            folder.name,
                        ),
                        onClick = onWear,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfit_wear_${folder.id}"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.world_outfit_lookbook_add),
                        enabled = !isOutfitSwapBusy,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            stringResource(R.string.world_outfit_lookbook_add),
                            folder.name,
                        ),
                        onClick = onAdd,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfit_add_${folder.id}"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.world_outfit_lookbook_remove),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = !isOutfitSwapBusy,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            stringResource(R.string.world_outfit_lookbook_remove),
                            folder.name,
                        ),
                        onClick = onRemove,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfit_remove_${folder.id}"),
                    )
                    if (isThisOutfitBusy) {
                        CrystalLoader(
                            modifier = Modifier
                                .size(16.dp)
                                .linkpointPoliteStatus("Updating ${folder.name}…")
                                .testTag("outfit_busy_loader_${folder.id}"),
                            variant = CrystalLoaderVariant.Inline,
                            contentDescription = null,
                        )
                    }
                    ThemedEntityIconButton(
                        icon = Icons.Filled.PhotoCamera,
                        actionLabel = stringResource(R.string.world_outfit_lookbook_refresh_thumb_action),
                        entityName = folder.name,
                        iconSize = 18.dp,
                        onClick = onRefreshThumbnail,
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ).testTag("outfit_refresh_thumb_${folder.id}"),
                    )
                    ThemedEntityIconButton(
                        icon = Icons.Filled.Edit,
                        actionLabel = "Rename outfit",
                        entityName = folder.name,
                        iconSize = 18.dp,
                        onClick = onRename,
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ).testTag("outfit_rename_${folder.id}"),
                    )
                    ThemedEntityIconButton(
                        icon = Icons.Filled.Delete,
                        actionLabel = "Delete outfit",
                        entityName = folder.name,
                        tint = cs.error,
                        iconSize = 18.dp,
                        onClick = onDelete,
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ).testTag("outfit_delete_${folder.id}"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun AppearanceEditorTab(
    host: ViewerHost,
    focusShapeSlotNonce: Int = 0,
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
    val wornWearables by host.session.wornWearables.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isConnected = connState == ConnectionState.CONNECTED
    val isSyncActive = syncState.isActive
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
    var selectedShapeCategory by rememberSaveable { mutableStateOf(shapeCategories.firstOrNull() ?: "Body") }
    var shapeSearchQuery by rememberSaveable { mutableStateOf("") }

    var loadRetryNonce by remember { mutableStateOf(0) }
    var savingWearable by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showSaveCopyDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var copyNameDraft by remember { mutableStateOf("") }
    var pickingTextureSlot by remember { mutableStateOf<WearableTextureSlotSpec?>(null) }
    var manualTextureUuid by remember { mutableStateOf("") }

    val wornShapeItem = remember(inv, wornWearables) { host.session.wornShapeInventoryItem(inv) }
    val defaultNewShapeName =
        remember(wornShapeItem, wornWearables) {
            val base =
                wornShapeItem?.name?.takeIf { it.isNotBlank() }
                    ?: wornWearables[WearableType.SHAPE]?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
                    ?: "My Shape"
            "$base (Edited)".take(63)
        }

    var selectedLayerIds by remember { mutableStateOf<Map<WearableType, UUID>>(emptyMap()) }
    val slotLayers = wornWearables[selectedSlot].orEmpty()
    val selectedLayerId = selectedLayerIds[selectedSlot]
    val wornEntry = slotLayers.firstOrNull { it.itemId == selectedLayerId } ?: slotLayers.lastOrNull()
    val wornItemId = wornEntry?.itemId
    val wornAssetId = wornEntry?.assetId

    LaunchedEffect(selectedSlot, wornItemId, wornAssetId, loadRetryNonce) {
        val currentDraft = host.appearanceDraft.state.value
        if (BodyShapeEditorLogic.shouldSkipWearableFetch(currentDraft, selectedSlot, wornItemId)) {
            return@LaunchedEffect
        }
        host.appearanceDraft.onWearableLoading(selectedSlot, wornItemId)
        errorMessage = null
        var failureReason: String? = null
        val loaded =
            try {
                host.session.fetchWornWearable(selectedSlot, wornItemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureReason = e.message?.takeIf { it.isNotBlank() }
                null
            }
        if (loaded != null) {
            host.appearanceDraft.onWearableLoaded(selectedSlot, loaded, wornItemId)
        } else {
            host.appearanceDraft.onWearableLoadFailed(selectedSlot, failureReason, wornItemId)
        }
    }

    val slotLoadState = editorState.loadStateFor(selectedSlot, wornItemId)
    val loadingWearable = slotLoadState is WearableLoadState.Loading
    val wearableLoadFailed = slotLoadState is WearableLoadState.LoadFailed
    val activeWearable = editorState.activeWearableFor(selectedSlot, wornItemId)
    val isSlotDirty = editorState.isSlotDirty(selectedSlot, wornItemId)
    val canModify =
        wornEntry != null &&
            host.session.canModifyWearable(selectedSlot, wornItemId) &&
            (activeWearable?.permissions?.isModifiable != false)
    val canSaveInPlace =
        BodyShapeEditorLogic.canSaveWearableInPlace(
            loadState = slotLoadState,
            isSlotDirty = isSlotDirty,
            canModify = canModify,
            hasRequiredCap = isConnected && host.session.canSaveWearableInPlace(selectedSlot, wornItemId),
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
        if (isSyncActive || savingWearable) return
        if (!saveAsNew && slotLoadState !is WearableLoadState.Loaded) return
        statusMessage = null
        errorMessage = null
        savingWearable = true
        host.appearanceDraft.onSyncStarted()
        scope.launch {
            try {
                var syncedOk = false
                val err =
                    executeShapeSyncAction(
                        isConnected = isConnected,
                        disconnectedError = disconnectedMessage,
                    ) {
                        syncedOk =
                            host.session.saveAndSyncShape(
                                visualParams = host.appearanceDraft.state.value.params.copyOf(),
                                saveAsNew = saveAsNew,
                                newShapeName = newName,
                            )
                        syncedOk
                    }
                if (err != null) {
                    errorMessage = err
                    host.appearanceDraft.onSyncFinishedWithError()
                } else if (syncedOk) {
                    val syncedShapeItemId =
                        host.session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.itemId ?: wornItemId
                    val syncedShape =
                        (
                            host.appearanceDraft.state.value.activeWearableFor(WearableType.SHAPE, syncedShapeItemId)
                                ?: activeWearable
                            )?.let { shape ->
                            if (saveAsNew && !newName.isNullOrBlank()) shape.copy(name = newName) else shape
                        }
                    host.appearanceDraft.onWearableSaved(
                        slot = WearableType.SHAPE,
                        savedWearable = syncedShape,
                        itemId = wornItemId,
                        newItemId = syncedShapeItemId,
                    )
                } else {
                    host.appearanceDraft.onSyncFinishedWithError()
                }
            } finally {
                savingWearable = false
            }
        }
    }

    fun discardCurrentSlot() {
        val slot = selectedSlot
        val itemId = wornItemId
        val current = host.appearanceDraft.state.value
        val previousWearable = current.activeWearableFor(slot, itemId)
        val previousParams = current.params.copyOf()
        val wasSlotDirty = current.isSlotDirty(slot, itemId)
        val nextState = host.appearanceDraft.onWearableDiscarded(slot, itemId)
        statusMessage = "Discarded unsaved changes"
        errorMessage = null
        applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.params)
        val msg = ctx.getString(R.string.settings_outfits_discard_slot_undo, slot.label)
        val undoLabel = ctx.getString(R.string.shell_undo_action)
        scope.launch {
            val _ = showUndoSnackbar(snack, msg, undoLabel) {
                val restored = host.appearanceDraft.restoreSlotSnapshot(
                    slot = slot,
                    previousWearable = previousWearable,
                    previousParams = previousParams,
                    wasSlotDirty = wasSlotDirty,
                    itemId = itemId,
                )
                statusMessage = ctx.getString(R.string.settings_outfits_restored_slot_edits, slot.label)
                errorMessage = null
                applyShapePreviewToScene(host = host, selfId = selfId, nextParams = restored.params)
            }
        }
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
    val textureProjection by produceState(
        initialValue = InventoryTextureProjection(),
        key1 = inv.items,
    ) {
        value = projectInventoryTexturesOffMainThread(inv.items, Dispatchers.Default)
    }
    val inventoryTextures = textureProjection.textures
    val textureNameByAssetId = textureProjection.nameByAssetId

    val wearableDisplayName =
        activeWearable?.name?.takeIf { it.isNotBlank() }
            ?: wornEntry?.name?.takeIf { it.isNotBlank() }
            ?: selectedSlot.label
    val cardTitle =
        if (canModify) {
            stringResource(R.string.settings_outfits_appearance_editable_title, wearableDisplayName)
        } else {
            stringResource(R.string.settings_outfits_appearance_readonly_title, wearableDisplayName)
        }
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
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Horizontal Wearable Slot Chips
            item(key = "appearance_slot_chips") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.fillMaxWidth().testTag("appearance_slot_chips"),
                ) {
                    items(availableSlots, key = { it.code }) { slot ->
                        val isSelected = slot == selectedSlot
                        val chipHasDirty = editorState.hasDirtyLayerInSlot(slot)
                        val layerCount = wornWearables[slot].orEmpty().size
                        val slotTitle =
                            if (slot.allowsMultipleLayers && layerCount > 1) {
                                "${slot.label} ($layerCount)"
                            } else {
                                slot.label
                            }
                        ThemedClickableSurface(
                            onClick = { selectedSlot = slot },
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
                        verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 2.dp),
                            modifier = Modifier.fillMaxWidth().testTag("appearance_layer_chips"),
                        ) {
                            itemsIndexed(slotLayers, key = { _, layer -> layer.itemId }) { index, layer ->
                                val isLayerSelected = layer.itemId == wornItemId
                                val isLayerDirty = editorState.isSlotDirty(selectedSlot, layer.itemId)
                                val layerName = layer.name.ifBlank { selectedSlot.label }
                                val chipLabel = "${index + 1}. $layerName"
                                ThemedChip(
                                    selected = isLayerSelected,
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
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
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
                                color = cs.errorContainer.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth().testTag("appearance_load_error_banner"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        val activeSyncError = errorMessage ?: (syncState as? AppearanceSyncState.Failed)?.message
                        val requiresSaveAsNew = (syncState as? AppearanceSyncState.Failed)?.requiresSaveAsNew == true
                        when {
                            syncState is AppearanceSyncState.Uploading || syncState is AppearanceSyncState.Baking -> {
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
                                                if (syncState is AppearanceSyncState.Uploading) {
                                                    (syncState as AppearanceSyncState.Uploading).message
                                                } else {
                                                    (syncState as AppearanceSyncState.Baking).message
                                                },
                                                mergeDescendants = true,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                    color = cs.errorContainer.copy(alpha = 0.35f),
                                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_sync_error_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                                onClick = { showSaveAsDialog = true },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(
                                                        minHeight = 48.dp,
                                                    ).testTag("shape_error_save_as_new"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(
                                                    stringResource(
                                                        R.string.settings_outfits_appearance_save_as_new_shape,
                                                    ),
                                                )
                                            }
                                        } else {
                                            ThemedButton(
                                                onClick = {
                                                    if (selectedSlot == WearableType.SHAPE) {
                                                        launchShapeSync(saveAsNew = false)
                                                    } else {
                                                        executeRebakeAction(
                                                            isConnected = isConnected,
                                                            disconnectedError = disconnectedMessage,
                                                        ) { host.session.rebakeAvatarTextures() }?.let {
                                                            errorMessage =
                                                                it
                                                        }
                                                    }
                                                },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(
                                                        minHeight = 48.dp,
                                                    ).testTag("shape_sync_retry_button"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.settings_outfits_appearance_retry))
                                            }
                                        }
                                    }
                                }
                            }

                            !isConnected -> {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.errorContainer.copy(alpha = 0.25f),
                                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_disconnected_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.ErrorOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = cs.error,
                                        )
                                        Text(
                                            text = disconnectedMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onErrorContainer,
                                            modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                                        )
                                    }
                                }
                            }

                            syncState is AppearanceSyncState.Succeeded -> {
                                val succeeded = syncState as AppearanceSyncState.Succeeded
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
                                            .linkpointPoliteStatus(succeeded.message, mergeDescendants = true),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.CloudDone,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = cs.primary,
                                        )
                                        Text(
                                            text = succeeded.message,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.primary,
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ThemedButton(
                                enabled = canSaveInPlace,
                                onClick = {
                                    val wearableToSave = activeWearable ?: return@ThemedButton
                                    savingWearable = true
                                    errorMessage = null
                                    statusMessage = null
                                    scope.launch {
                                        try {
                                            val outcome =
                                                executeWearableInPlaceSave(
                                                    isConnected = isConnected,
                                                    disconnectedError = disconnectedMessage,
                                                    clearSyncStatus = host.session::clearAppearanceSyncStatus,
                                                    currentSyncState = { host.session.appearanceSyncState.value },
                                                ) {
                                                    val _ =
                                                        host.session.saveWearableInPlace(
                                                            wearableType = selectedSlot,
                                                            wearable = wearableToSave,
                                                            visualParams = params,
                                                            itemId = wornItemId,
                                                        )
                                                }
                                            if (outcome.saved) {
                                                host.appearanceDraft.onWearableSaved(
                                                    slot = selectedSlot,
                                                    savedWearable = wearableToSave,
                                                    itemId = wornItemId,
                                                )
                                                statusMessage = "Saved $wearableDisplayName"
                                            } else {
                                                errorMessage = outcome.errorMessage ?: "Could not save wearable"
                                            }
                                        } finally {
                                            savingWearable = false
                                        }
                                    }
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("appearance_save"),
                            ) {
                                Text(stringResource(R.string.settings_outfits_appearance_save))
                            }
                            ThemedButton(
                                enabled =
                                !savingWearable && !isSyncActive && !loadingWearable &&
                                    (selectedSlot == WearableType.SHAPE || activeWearable != null),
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
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().testTag("appearance_shape_category_row"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(shapeCategories, key = { it }) { category ->
                                val count = groupedSliders[category]?.size ?: 0
                                ThemedChip(
                                    selected = trimmedShapeQuery.isEmpty() && selectedShapeCategory == category,
                                    onClick = {
                                        selectedShapeCategory = category
                                        if (shapeSearchQuery.isNotEmpty()) shapeSearchQuery = ""
                                    },
                                    label = { Text("$category ($count)") },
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
                                statusMessage = "Reset local shape sliders"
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
                                        statusMessage = "Restored previous shape sliders"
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
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (spec in visibleShapeSliders) {
                                    val value =
                                        activeWearable?.readSliderNormalized(spec)
                                            ?: VisualParams.readSlider(params, spec)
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
                                            "$baseLabel (${spec.category})"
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
                                            null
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
                        ThemedSectionTitle(category)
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
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (spec in sliders) {
                                    val value =
                                        activeWearable?.readSliderNormalized(spec)
                                            ?: VisualParams.readSlider(params, spec)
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
                        stringResource(R.string.settings_outfits_appearance_textures_section, selectedSlot.label),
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
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                                        enabled = activeWearable != null,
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
            title = stringResource(R.string.settings_outfits_appearance_save_copy_dialog_title, selectedSlot.label),
            onDismissRequest = { showSaveCopyDialog = false },
            confirmButton = {
                ThemedButton(
                    enabled = !savingWearable && !isSyncActive && activeWearable != null,
                    onClick = {
                        val wearableToCopy = activeWearable ?: return@ThemedButton
                        val chosenName = copyNameDraft.trim().ifBlank { "$wearableDisplayName (Copy)" }
                        showSaveCopyDialog = false
                        savingWearable = true
                        errorMessage = null
                        statusMessage = null
                        scope.launch {
                            try {
                                val newWorn =
                                    host.session.saveWearableAsCopy(
                                        wearableType = selectedSlot,
                                        wearable = wearableToCopy,
                                        newName = chosenName,
                                        visualParams = params,
                                        itemId = wornItemId,
                                    )
                                val latestSync = host.session.appearanceSyncState.value
                                if (latestSync is AppearanceSyncState.Failed) {
                                    errorMessage = latestSync.message
                                } else {
                                    val savedCopy = wearableToCopy.copy(name = newWorn.name)
                                    selectedLayerIds = selectedLayerIds + (selectedSlot to newWorn.itemId)
                                    host.appearanceDraft.onWearableSaved(
                                        slot = selectedSlot,
                                        savedWearable = savedCopy,
                                        itemId = wornItemId,
                                        newItemId = newWorn.itemId,
                                    )
                                    statusMessage = "Saved and wearing \"${newWorn.name}\""
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                errorMessage = e.message ?: "Could not save wearable copy"
                            } finally {
                                savingWearable = false
                            }
                        }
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
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_pick_texture_title, activeTextureSlot.label),
            onDismissRequest = { pickingTextureSlot = null },
            scrollableBody = false,
            confirmButton = {
                ThemedButton(
                    enabled = activeWearable != null && runCatching { UUID.fromString(manualTextureUuid) }.isSuccess,
                    onClick = {
                        val wearable = activeWearable ?: return@ThemedButton
                        val parsedUuid =
                            runCatching { UUID.fromString(manualTextureUuid) }.getOrNull() ?: return@ThemedButton
                        applyPreview(wearable.withTexture(activeTextureSlot.teIndex, parsedUuid), params)
                        pickingTextureSlot = null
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
                        enabled = activeWearable != null,
                        onClick = {
                            val wearable = activeWearable ?: return@ThemedButton
                            applyPreview(
                                wearable.withTexture(activeTextureSlot.teIndex, FaceAppearance.NULL_ID),
                                params,
                            )
                            pickingTextureSlot = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_outfits_appearance_clear_texture))
                    }
                    ThemedButton(
                        variant = ThemedButtonVariant.TEXT,
                        onClick = { pickingTextureSlot = null },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_cache_settings_cancel))
                    }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                Modifier.clickable(role = Role.Button) {
                                    val chosenUuid = texItem.assetId ?: return@clickable
                                    val wearable = activeWearable ?: return@clickable
                                    applyPreview(
                                        wearable.withTexture(activeTextureSlot.teIndex, chosenUuid),
                                        params,
                                    )
                                    pickingTextureSlot = null
                                },
                            )
                        }
                    }
                }
                ThemedTextField(
                    value = manualTextureUuid,
                    onValueChange = { manualTextureUuid = it.trim() },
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
}
